package io.github.halimdakir.maintenance.customerstatus;

import static io.github.halimdakir.maintenance.customerstatus.Refusals.waitsFor;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.JANUARY;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.row;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.halimdakir.maintenance.accountsuspension.AccountSuspension;
import io.github.halimdakir.maintenance.accountsuspension.AccountSuspension.Outcome;
import io.github.halimdakir.maintenance.accountsuspension.AccountSuspension.Reason;
import io.github.halimdakir.maintenance.accountsuspension.AccountSuspension.Target;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.NestedRuntimeException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/** Runs as the application login. Lou and Nina hold the platform mandate. Camille does not. */
class AccountSuspensionDatabaseTest {

    private static final String ISSUER = "https://issuer.example/realm";

    private MaintenancePostgres database;
    private SyntheticRows rows;
    private Account lou;
    private Account nina;
    private Account camille;

    private record Account(UUID person, UUID login, String subject) {
        UUID target(Target target) {
            return target == Target.PERSON ? person : login;
        }
    }

    @BeforeEach
    void addPeople() throws Exception {
        database = MaintenancePostgres.shared();
        rows = new SyntheticRows(database);
        lou = login(rows.mandateHolder());
        nina = login(rows.mandateHolder());
        camille = login(rows.person());
    }

    // Suspending -------------------------------------------------------------------

    @ParameterizedTest
    @EnumSource(Target.class)
    void savesTheSuspensionWithItsAuditRecord(Target target) throws Exception {
        assertEquals(Outcome.SUSPENDED, suspend(lou, target, camille));

        assertEquals("SUSPENDED", status(target, camille));
        assertEquals("ACTIVE", status(target == Target.PERSON ? Target.LOGIN : Target.PERSON, camille));
        assertEquals(List.of(String.join(" ", lou.person().toString(), "SUSPEND_" + target,
                camille.target(target).toString(), "PLATFORM", "SUSPECTED_COMPROMISE", "COMPLETED")), audit(camille));
    }

    /** A suspended person loses every login. A suspended login leaves the person's other login usable. */
    @ParameterizedTest
    @EnumSource(Target.class)
    void refusesTheNextRead(Target target) throws Exception {
        var otherLogin = login(camille.person());
        var customer = rows.customer("ATLAS");
        var reference = readableRequest(customer);
        assertEquals(new CustomerStatus.NoUpdate(), read(camille, customer, reference), "readable before");

        suspend(lou, target, camille);

        assertEquals(new CustomerStatus.NoAccess(), read(camille, customer, reference));
        assertEquals(target == Target.PERSON ? new CustomerStatus.NoAccess() : new CustomerStatus.NoUpdate(),
                read(otherLogin, customer, reference));
    }

    @ParameterizedTest
    @EnumSource(Target.class)
    void changesNothingWhenAlreadySuspended(Target target) throws Exception {
        suspend(lou, target, camille);

        assertEquals(Outcome.ALREADY_SUSPENDED, suspend(nina, target, camille));

        assertEquals(1, audit(camille).size(), "only the first suspension is recorded");
        assertEquals(List.of(lou.person().toString()), database.query("SELECT suspended_by_principal_id FROM "
                + table(target) + " WHERE id = ?", camille.target(target)));
    }

    @Test
    void changesNothingWhenRetired() throws Exception {
        var retired = database.insert("principal", row("status", "RETIRED"));

        assertEquals(Outcome.ALREADY_RETIRED, service(database.runtime())
                .suspend(ISSUER, lou.subject(), Target.PERSON, retired, Reason.LEFT_ORGANIZATION));
    }

    // Refusing ---------------------------------------------------------------------

    @ParameterizedTest
    @CsvSource({"no mandate, PERSON", "no mandate, LOGIN", "mandate revoked, PERSON", "person suspended, PERSON",
            "login suspended, PERSON", "login suspended, LOGIN"})
    void recordsARefusedAttempt(String problem, Target target) throws Exception {
        var caller = problem.equals("no mandate") ? login(rows.person()) : nina;
        switch (problem) {
            case "mandate revoked" -> database.execute(
                    "UPDATE maintenance.platform_mandate SET revoked_at = CURRENT_TIMESTAMP WHERE principal_id = ?",
                    nina.person());
            case "person suspended" -> suspend(lou, Target.PERSON, nina);
            case "login suspended" -> suspend(lou, Target.LOGIN, nina);
            default -> { }
        }

        assertEquals(Outcome.REFUSED, suspend(caller, target, camille));

        assertEquals("ACTIVE", status(target, camille));
        assertEquals(List.of(String.join(" ", caller.person().toString(), "SUSPEND_" + target,
                camille.target(target).toString(), "PLATFORM", "SUSPECTED_COMPROMISE", "REFUSED")), audit(camille));
    }

    /** Also when the caller uses one login to suspend another login of their own. */
    @ParameterizedTest
    @EnumSource(Target.class)
    void refusesSuspendingOneself(Target target) throws Exception {
        var own = target == Target.PERSON ? lou : login(lou.person());

        assertEquals(Outcome.REFUSED, suspend(lou, target, own));

        assertEquals("ACTIVE", status(target, own));
        assertTrue(audit(lou).getFirst().endsWith("REFUSED"));
    }

    @Test
    void refusesAnUnknownLogin() throws Exception {
        var stranger = new Account(null, null, "unknown-" + UUID.randomUUID());

        assertEquals(Outcome.REFUSED, suspend(stranger, Target.PERSON, camille));

        assertEquals("ACTIVE", status(Target.PERSON, camille));
        assertEquals(List.of(), audit(camille));
    }

    /** Someone without the mandate must not learn which accounts exist. */
    @ParameterizedTest
    @EnumSource(Target.class)
    void namesAnUnknownTargetOnlyToAMandateHolder(Target target) throws Exception {
        var missing = new Account(UUID.randomUUID(), UUID.randomUUID(), "missing");

        assertEquals(Outcome.UNKNOWN_TARGET, suspend(lou, target, missing));
        assertEquals(Outcome.REFUSED, suspend(camille, target, missing));
    }

    // Failures ---------------------------------------------------------------------

    /** PostgreSQL really refuses the audit record here, after the suspension was accepted. */
    @ParameterizedTest
    @EnumSource(Target.class)
    void savesNothingWhenTheAuditRecordFails(Target target) throws Exception {
        assertThrows(DataIntegrityViolationException.class, () -> service(refusingAuditRecords())
                .suspend(ISSUER, lou.subject(), target, camille.target(target), Reason.ACCESS_MISUSED));

        assertEquals("ACTIVE", status(target, camille));
        assertEquals(List.of(), audit(camille));
    }

    /** One error that Spring recognises and one that it does not, because it handles them differently. */
    @ParameterizedTest
    @ValueSource(strings = {"08006", "99999"})
    void savesNothingWhenTheCommitFails(String sqlState) throws Exception {
        var failing = new HookedSource(database.runtime()) {
            @Override
            void beforeCommit() throws SQLException {
                throw new SQLException("Synthetic commit failure", sqlState);
            }
        };

        assertThrows(NestedRuntimeException.class, () -> service(failing)
                .suspend(ISSUER, lou.subject(), Target.PERSON, camille.person(), Reason.ACCESS_MISUSED));

        assertEquals("ACTIVE", status(Target.PERSON, camille));
        assertEquals(List.of(), audit(camille));
        assertEquals(Outcome.SUSPENDED, suspend(lou, Target.PERSON, camille), "trying again works");
    }

    @Test
    void reportsARefusalThatCouldNotBeRecorded() throws Exception {
        assertThrows(DataIntegrityViolationException.class, () -> service(refusingAuditRecords())
                .suspend(ISSUER, camille.subject(), Target.PERSON, nina.person(), Reason.ACCESS_MISUSED));

        assertEquals("ACTIVE", status(Target.PERSON, nina));
        assertEquals(List.of(), audit(nina));
    }

    // Two sessions at the same time ----------------------------------------------------

    @ParameterizedTest
    @CsvSource({"PERSON, true", "PERSON, false", "LOGIN, true", "LOGIN, false"})
    void letsOnlyTheFirstOfTwoHoldersSuspendTheOther(Target target, boolean louFirst) throws Exception {
        var winner = louFirst ? lou : nina;
        var loser = louFirst ? nina : lou;

        assertEquals(List.of(Outcome.SUSPENDED, Outcome.REFUSED),
                secondWaitsForFirst(winner, loser, loser, winner, target));

        assertEquals("ACTIVE", status(target, winner));
        assertEquals("SUSPENDED", status(target, loser));
        assertTrue(audit(winner).getFirst().endsWith("REFUSED"));
    }

    @Test
    void keepsTheFirstOfTwoSuspensionsOfTheSamePerson() throws Exception {
        assertEquals(List.of(Outcome.SUSPENDED, Outcome.ALREADY_SUSPENDED),
                secondWaitsForFirst(lou, camille, nina, camille, Target.PERSON));

        assertEquals(1, audit(camille).size());
    }

    @Test
    void refusesWhenTheMandateIsRevokedDuringTheWait() throws Exception {
        var second = new HookedSource(database.runtime());
        try (var executor = Executors.newSingleThreadExecutor();
             var revoking = database.owner().getConnection();
             var statement = revoking.prepareStatement("UPDATE maintenance.platform_mandate "
                     + "SET revoked_at = CURRENT_TIMESTAMP WHERE principal_id = ?")) {
            revoking.setAutoCommit(false);
            statement.setObject(1, lou.person());
            statement.executeUpdate();
            var waiting = executor.submit(() -> suspend(second, lou, Target.PERSON, camille));
            assertTrue(waitsFor(database, second.opened.get(10, TimeUnit.SECONDS), revoking, waiting));
            revoking.commit();

            assertEquals(Outcome.REFUSED, waiting.get(10, TimeUnit.SECONDS));
        }

        assertEquals("ACTIVE", status(Target.PERSON, camille));
        assertTrue(audit(camille).getFirst().endsWith("REFUSED"));
    }

    /** Without a fixed lock order, PostgreSQL would end some of these attempts with a deadlock error. */
    @Test
    void neverDeadlocksWhenBothStartTogether() throws Exception {
        try (var executor = Executors.newFixedThreadPool(2)) {
            for (int round = 0; round < 20; round++) {
                addPeople();
                var start = new CyclicBarrier(2);
                var first = lou;
                var second = nina;
                var one = executor.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return suspend(first, Target.PERSON, second);
                });
                var two = executor.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return suspend(second, Target.PERSON, first);
                });

                assertEquals(Set.of(Outcome.SUSPENDED, Outcome.REFUSED),
                        Set.copyOf(List.of(one.get(20, TimeUnit.SECONDS), two.get(20, TimeUnit.SECONDS))));
            }
        }
    }

    // Helpers ------------------------------------------------------------------------

    /** The first caller stops just before the commit until the second one waits for its locks. */
    private List<Outcome> secondWaitsForFirst(Account firstCaller, Account firstTarget, Account secondCaller,
                                              Account secondTarget, Target target) throws Exception {
        var reachedCommit = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var firstSource = new HookedSource(database.runtime()) {
            @Override
            void beforeCommit() throws Exception {
                reachedCommit.countDown();
                assertTrue(release.await(20, TimeUnit.SECONDS), "released in time");
            }
        };
        var secondSource = new HookedSource(database.runtime());
        try (var executor = Executors.newFixedThreadPool(2)) {
            try {
                var first = executor.submit(() -> suspend(firstSource, firstCaller, target, firstTarget));
                assertTrue(reachedCommit.await(10, TimeUnit.SECONDS), "the first session should reach its commit");
                var second = executor.submit(() -> suspend(secondSource, secondCaller, target, secondTarget));
                assertTrue(waitsFor(database, secondSource.opened.get(10, TimeUnit.SECONDS),
                        firstSource.opened.get(), second), "the second session should wait");
                release.countDown();
                return List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
            } finally {
                release.countDown();
            }
        }
    }

    /** Runs test code at chosen moments on a real connection of the application login. */
    private static class HookedSource extends DelegatingDataSource {
        final CompletableFuture<Connection> opened = new CompletableFuture<>();

        private HookedSource(DataSource source) {
            super(source);
        }

        void beforeCommit() throws Exception {
        }

        String sql(String original) {
            return original;
        }

        @Override
        public Connection getConnection() throws SQLException {
            var connection = super.getConnection();
            opened.complete(connection);
            return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[] {Connection.class}, (proxy, method, arguments) -> {
                        if (method.getName().equals("commit")) {
                            beforeCommit();
                        }
                        if (method.getName().equals("prepareStatement")) {
                            arguments[0] = sql((String) arguments[0]);
                        }
                        try {
                            return method.invoke(connection, arguments);
                        } catch (InvocationTargetException failure) {
                            throw failure.getCause();
                        }
                    });
        }
    }

    private DataSource refusingAuditRecords() {
        return new HookedSource(database.runtime()) {
            @Override
            String sql(String original) {
                return original.contains("audit_record") ? original.replace("'PLATFORM'", "'UNKNOWN'") : original;
            }
        };
    }

    private static AccountSuspension service(DataSource source) {
        return new AccountSuspension(source);
    }

    private Outcome suspend(Account caller, Target target, Account account) {
        return suspend(database.runtime(), caller, target, account);
    }

    private static Outcome suspend(DataSource source, Account caller, Target target, Account account) {
        return service(source).suspend(ISSUER, caller.subject(), target, account.target(target),
                Reason.SUSPECTED_COMPROMISE);
    }

    private Account login(UUID person) throws SQLException {
        var subject = "login-" + UUID.randomUUID();
        return new Account(person, database.insert("identity_binding",
                row("principal_id", person, "status", "ACTIVE", "issuer", ISSUER, "subject", subject)), subject);
    }

    private static String table(Target target) {
        return target == Target.PERSON ? "maintenance.principal" : "maintenance.identity_binding";
    }

    private String status(Target target, Account account) throws SQLException {
        return database.query("SELECT status FROM " + table(target) + " WHERE id = ?", account.target(target))
                .getFirst();
    }

    /** Every audit record about this person. Only the bootstrap login can read them. */
    private List<String> audit(Account affected) throws SQLException {
        try (var connection = database.bootstrapConnection()) {
            return MaintenancePostgres.query(connection, """
                    SELECT concat_ws(' ', actor_principal_id, action, target_id, scope, reason_code, outcome)
                    FROM maintenance_audit.audit_record WHERE affected_principal_id = ?
                    ORDER BY recorded_at""", affected.person());
        }
    }

    /** Gives Camille everything needed to read one ordinary request, without an update. */
    private String readableRequest(UUID customer) throws SQLException {
        var membership = rows.membership(camille.person(), customer);
        var site = rows.site(customer);
        var installation = rows.installation(customer, site);
        var request = rows.request(customer, site, installation);
        rows.contact(customer, request, membership);
        database.insert("site_grant", row("customer_id", customer, "membership_id", membership,
                "site_id", site, "valid_from", JANUARY));
        database.insert("machine_grant", row("customer_id", customer, "membership_id", membership,
                "site_id", site, "installation_id", installation, "valid_from", JANUARY));
        database.insert("request_classification", row("customer_id", customer, "service_request_id", request,
                "revision_number", 1, "classification", "ORDINARY", "changed_by_principal_id", nina.person(),
                "changed_at", JANUARY, "reason", "Synthetic reason"));
        return database.query("SELECT public_reference FROM maintenance.service_request WHERE id = ?", request)
                .getFirst();
    }

    private CustomerStatus read(Account reader, UUID customer, String reference) {
        return new CustomerStatusLookup(database.runtime()).find(ISSUER, reader.subject(), customer, reference);
    }
}
