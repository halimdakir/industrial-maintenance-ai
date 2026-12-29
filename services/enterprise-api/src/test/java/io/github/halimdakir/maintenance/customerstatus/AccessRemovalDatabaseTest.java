package io.github.halimdakir.maintenance.customerstatus;

import static io.github.halimdakir.maintenance.accessremoval.AccessRemoval.Target.MACHINE_GRANT;
import static io.github.halimdakir.maintenance.accessremoval.AccessRemoval.Target.SITE_GRANT;
import static io.github.halimdakir.maintenance.customerstatus.Refusals.waitsFor;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.FEBRUARY;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.JANUARY;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.row;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.halimdakir.maintenance.accessremoval.AccessRemoval;
import io.github.halimdakir.maintenance.accessremoval.AccessRemoval.Outcome;
import io.github.halimdakir.maintenance.accessremoval.AccessRemoval.Target;
import io.github.halimdakir.maintenance.accountsuspension.AccountSuspension.Reason;
import java.sql.SQLException;
import java.time.OffsetDateTime;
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
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * Runs as the application login. Lou and Nina may remove access at ATLAS.
 * Camille has access to machines 1 and 2 in Lyon and machine 3 in Paris, and received one update about each.
 */
class AccessRemovalDatabaseTest {

    private static final String ISSUER = "https://issuer.example/realm";

    private MaintenancePostgres database;
    private SyntheticRows rows;
    private UUID atlas;
    private Account lou;
    private Account nina;
    private Account camille;
    private UUID camilleAtAtlas;
    private UUID alexAtAtlas;
    private UUID lyon;
    private UUID lyonGrant;
    private UUID parisGrant;
    private Machine machine1;
    private Machine machine2;
    private Machine machine3;

    private record Account(UUID person, String subject) {
    }

    /** One machine with one request. Camille and Alex both received its first update. */
    private record Machine(UUID installation, UUID grant, UUID request, UUID publication, UUID toCamille,
                           UUID toAlex) {
    }

    @BeforeEach
    void addPeopleAndUpdates() throws Exception {
        database = MaintenancePostgres.shared();
        rows = new SyntheticRows(database);
        atlas = rows.customer("ATLAS");
        lou = login(rows.customerMandateHolder(atlas));
        nina = login(rows.customerMandateHolder(atlas));
        camille = login(rows.person());
        camilleAtAtlas = rows.membership(camille.person(), atlas);
        alexAtAtlas = rows.membership(rows.person(), atlas);
        lyon = rows.site(atlas);
        var paris = rows.site(atlas);
        lyonGrant = siteGrant(atlas, camilleAtAtlas, lyon, JANUARY);
        parisGrant = siteGrant(atlas, camilleAtAtlas, paris, JANUARY);
        machine1 = machine(atlas, camilleAtAtlas, alexAtAtlas, lyon);
        machine2 = machine(atlas, camilleAtAtlas, alexAtAtlas, lyon);
        machine3 = machine(atlas, camilleAtAtlas, alexAtAtlas, paris);
    }

    // Removing access ---------------------------------------------------------------

    @ParameterizedTest
    @EnumSource(Target.class)
    void revokesTheGrantsWithTheirAuditRecords(Target target) throws Exception {
        assertEquals(Outcome.REVOKED, remove(lou, target, grant(target)));

        boolean site = target == SITE_GRANT;
        assertEquals(site, isRevoked(SITE_GRANT, lyonGrant));
        assertTrue(isRevoked(MACHINE_GRANT, machine1.grant()));
        assertEquals(site, isRevoked(MACHINE_GRANT, machine2.grant()));
        assertEquals(false, isRevoked(SITE_GRANT, parisGrant));
        assertEquals(false, isRevoked(MACHINE_GRANT, machine3.grant()));
        var expected = site
                ? Set.of(record(lou, SITE_GRANT, lyonGrant, "COMPLETED"),
                        record(lou, MACHINE_GRANT, machine1.grant(), "COMPLETED"),
                        record(lou, MACHINE_GRANT, machine2.grant(), "COMPLETED"))
                : Set.of(record(lou, MACHINE_GRANT, machine1.grant(), "COMPLETED"));
        assertEquals(expected, Set.copyOf(audit(camille)));
        assertEquals(expected.size(), audit(camille).size());
    }

    @ParameterizedTest
    @EnumSource(Target.class)
    void revokesFutureGrantsForTheSamePlace(Target target) throws Exception {
        var tomorrow = OffsetDateTime.now().plusDays(1);
        endAt(SITE_GRANT, lyonGrant, tomorrow);
        endAt(MACHINE_GRANT, machine1.grant(), tomorrow);
        var futureSite = siteGrant(atlas, camilleAtAtlas, lyon, tomorrow);
        var futureMachine = machineGrant(atlas, camilleAtAtlas, lyon, machine1.installation(), tomorrow);

        remove(lou, target, grant(target));

        assertEquals(target == SITE_GRANT, isRevoked(SITE_GRANT, futureSite));
        assertTrue(isRevoked(MACHINE_GRANT, futureMachine));
    }

    @ParameterizedTest
    @EnumSource(Target.class)
    void changesNothingWhenAlreadyRevoked(Target target) throws Exception {
        remove(lou, target, grant(target));
        var records = audit(camille);

        assertEquals(Outcome.ALREADY_REVOKED, remove(nina, target, grant(target)));

        assertEquals(records, audit(camille));
        assertEquals(List.of(lou.person().toString()), database.query("SELECT revoked_by_principal_id FROM "
                + table(target) + " WHERE id = ?", grant(target)));
    }

    // Updates that lose their eligibility ---------------------------------------------

    @ParameterizedTest
    @EnumSource(Target.class)
    void endsOnlyTheUpdatesThatNeededTheGrant(Target target) throws Exception {
        remove(lou, target, grant(target));

        assertEquals(false, isEligible(machine1.toCamille()), "machine 1 in Lyon");
        assertEquals(target == MACHINE_GRANT, isEligible(machine2.toCamille()), "machine 2 in Lyon");
        assertTrue(isEligible(machine3.toCamille()), "machine 3 in Paris");
        for (var machine : List.of(machine1, machine2, machine3)) {
            assertTrue(isEligible(machine.toAlex()), "Alex keeps every update");
        }
    }

    @Test
    void endsAnUpdateSentToThePersonInTwoRoles() throws Exception {
        var asRequester = database.insert("request_relationship", row("customer_id", atlas,
                "service_request_id", machine1.request(), "membership_id", camilleAtAtlas,
                "kind", "REQUESTER", "valid_from", JANUARY));
        var second = recipient(atlas, machine1.request(), machine1.publication(), asRequester);

        remove(lou, MACHINE_GRANT, machine1.grant());

        assertEquals(false, isEligible(machine1.toCamille()), "as contact");
        assertEquals(false, isEligible(second), "as requester");
    }

    @Test
    void keepsTheTimeOfAnEarlierEnding() throws Exception {
        database.execute("UPDATE maintenance.publication_recipient SET eligibility_ended_at = ? WHERE id = ?",
                FEBRUARY, machine1.toCamille());
        var earlier = endedAt(machine1.toCamille());

        remove(lou, SITE_GRANT, lyonGrant);

        assertEquals(earlier, endedAt(machine1.toCamille()));
        assertEquals(false, isEligible(machine2.toCamille()));
    }

    @Test
    void keepsAccessAndUpdatesAtAnotherCustomer() throws Exception {
        var boreal = rows.customer("BOREAL");
        var membership = rows.membership(camille.person(), boreal);
        var lille = rows.site(boreal);
        var siteGrant = siteGrant(boreal, membership, lille, JANUARY);
        var machine = machine(boreal, membership, rows.membership(rows.person(), boreal), lille);

        remove(lou, SITE_GRANT, lyonGrant);

        assertEquals(false, isRevoked(SITE_GRANT, siteGrant));
        assertEquals(false, isRevoked(MACHINE_GRANT, machine.grant()));
        assertTrue(isEligible(machine.toCamille()));
    }

    @ParameterizedTest
    @EnumSource(Target.class)
    void neverBringsAnOldUpdateBackWithANewGrant(Target target) throws Exception {
        assertInstanceOf(CustomerStatus.Update.class, read(machine1), "readable before");

        remove(lou, target, grant(target));
        assertEquals(new CustomerStatus.NoAccess(), read(machine1));

        if (target == SITE_GRANT) {
            database.execute("""
                    INSERT INTO maintenance.site_grant (id, customer_id, membership_id, site_id, valid_from)
                    SELECT gen_random_uuid(), customer_id, membership_id, site_id, clock_timestamp()
                    FROM maintenance.site_grant WHERE id = ?""", lyonGrant);
        }
        database.execute("""
                INSERT INTO maintenance.machine_grant
                    (id, customer_id, membership_id, site_id, installation_id, valid_from)
                SELECT gen_random_uuid(), customer_id, membership_id, site_id, installation_id, clock_timestamp()
                FROM maintenance.machine_grant WHERE id = ?""", machine1.grant());

        assertEquals(new CustomerStatus.NoUpdate(), read(machine1));
    }

    // Refusing ---------------------------------------------------------------------

    @ParameterizedTest
    @CsvSource({"no mandate, SITE_GRANT", "no mandate, MACHINE_GRANT", "platform mandate only, SITE_GRANT",
            "mandate for another customer, SITE_GRANT", "mandate revoked, SITE_GRANT",
            "person suspended, SITE_GRANT", "login suspended, SITE_GRANT"})
    void recordsARefusedAttempt(String problem, Target target) throws Exception {
        var caller = switch (problem) {
            case "no mandate" -> login(rows.person());
            case "platform mandate only" -> login(rows.mandateHolder());
            case "mandate for another customer" -> login(rows.customerMandateHolder(rows.customer("BOREAL")));
            default -> nina;
        };
        switch (problem) {
            case "mandate revoked" -> database.execute(
                    "UPDATE maintenance.customer_mandate SET revoked_at = CURRENT_TIMESTAMP WHERE principal_id = ?",
                    nina.person());
            case "person suspended" -> database.execute("UPDATE maintenance.principal "
                    + "SET status = 'SUSPENDED', suspended_by_principal_id = ? WHERE id = ?",
                    rows.mandateHolder(), nina.person());
            case "login suspended" -> database.execute("UPDATE maintenance.identity_binding "
                    + "SET status = 'SUSPENDED', suspended_by_principal_id = ? WHERE subject = ?",
                    rows.mandateHolder(), nina.subject());
            default -> { }
        }

        assertEquals(Outcome.REFUSED, remove(caller, target, grant(target)));

        assertNothingRemoved();
        assertEquals(List.of(record(caller, target, grant(target), "REFUSED")), audit(camille));
    }

    @ParameterizedTest
    @EnumSource(Target.class)
    void refusesRemovingOnesOwnAccess(Target target) throws Exception {
        database.insert("customer_mandate", row("customer_id", atlas, "principal_id", camille.person(),
                "approved_by_principal_id", rows.person(), "valid_from", JANUARY));

        assertEquals(Outcome.REFUSED, remove(camille, target, grant(target)));

        assertNothingRemoved();
        assertEquals(List.of(record(camille, target, grant(target), "REFUSED")), audit(camille));
    }

    @Test
    void refusesAnUnknownLogin() throws Exception {
        assertEquals(Outcome.REFUSED, remove(new Account(null, "unknown-" + UUID.randomUUID()),
                SITE_GRANT, lyonGrant));

        assertNothingRemoved();
        assertEquals(List.of(), audit(camille));
    }

    /** The answer must not reveal whether a grant exists at another customer. */
    @ParameterizedTest
    @EnumSource(Target.class)
    void answersTheSameForAnUnknownGrant(Target target) {
        assertEquals(Outcome.REFUSED, remove(lou, target, UUID.randomUUID()));
        assertEquals(Outcome.REFUSED, remove(camille, target, UUID.randomUUID()));
    }

    // Failures ---------------------------------------------------------------------

    /** PostgreSQL really refuses the audit record here, after the access was revoked. */
    @ParameterizedTest
    @EnumSource(Target.class)
    void savesNothingWhenTheAuditRecordFails(Target target) throws Exception {
        assertThrows(DataIntegrityViolationException.class,
                () -> remove(refusingAuditRecords(), lou, target, grant(target)));

        assertNothingRemoved();
        assertEquals(List.of(), audit(camille));
    }

    @Test
    void savesNothingWhenEligibilityCannotBeEnded() throws Exception {
        var failing = new HookedSource(database.runtime()) {
            @Override
            String sql(String original) {
                return original.replace("publication_recipient", "missing_table");
            }
        };

        assertThrows(DataAccessException.class, () -> remove(failing, lou, SITE_GRANT, lyonGrant));

        assertNothingRemoved();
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

        assertThrows(NestedRuntimeException.class, () -> remove(failing, lou, SITE_GRANT, lyonGrant));

        assertNothingRemoved();
        assertEquals(List.of(), audit(camille));
        assertEquals(Outcome.REVOKED, remove(lou, SITE_GRANT, lyonGrant), "trying again works");
    }

    @Test
    void reportsARefusalThatCouldNotBeRecorded() throws Exception {
        var stranger = login(rows.person());

        assertThrows(DataIntegrityViolationException.class,
                () -> remove(refusingAuditRecords(), stranger, SITE_GRANT, lyonGrant));

        assertNothingRemoved();
        assertEquals(List.of(), audit(camille));
    }

    // Two sessions at the same time ----------------------------------------------------

    /** A read during the removal still sees the earlier state. The next one does not. */
    @Test
    void blocksReadsFromTheCommitOn() throws Exception {
        var during = new CompletableFuture<CustomerStatus>();
        var source = new HookedSource(database.runtime()) {
            @Override
            void beforeCommit() {
                during.complete(read(machine1));
            }
        };

        remove(source, lou, SITE_GRANT, lyonGrant);

        assertInstanceOf(CustomerStatus.Update.class, during.get(1, TimeUnit.SECONDS));
        assertEquals(new CustomerStatus.NoAccess(), read(machine1));
    }

    @Test
    void keepsTheFirstOfTwoRemovals() throws Exception {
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
                var first = executor.submit(() -> remove(firstSource, lou, SITE_GRANT, lyonGrant));
                assertTrue(reachedCommit.await(5, TimeUnit.SECONDS), "the first session should reach its commit");
                var second = executor.submit(() -> remove(secondSource, nina, SITE_GRANT, lyonGrant));
                assertTrue(waitsFor(database, secondSource.opened.get(10, TimeUnit.SECONDS),
                        firstSource.opened.get(), second), "the second session should wait");
                release.countDown();

                assertEquals(Outcome.REVOKED, first.get(10, TimeUnit.SECONDS));
                assertEquals(Outcome.ALREADY_REVOKED, second.get(10, TimeUnit.SECONDS));
            } finally {
                release.countDown();
            }
        }
        assertEquals(3, audit(camille).size(), "one site and two machines, recorded once");
    }

    @Test
    void refusesWhenTheMandateIsRevokedDuringTheWait() throws Exception {
        var second = new HookedSource(database.runtime());
        try (var executor = Executors.newSingleThreadExecutor();
             var revoking = database.owner().getConnection();
             var statement = revoking.prepareStatement("UPDATE maintenance.customer_mandate "
                     + "SET revoked_at = CURRENT_TIMESTAMP WHERE principal_id = ?")) {
            revoking.setAutoCommit(false);
            statement.setObject(1, lou.person());
            statement.executeUpdate();
            var waiting = executor.submit(() -> remove(second, lou, SITE_GRANT, lyonGrant));
            assertTrue(waitsFor(database, second.opened.get(10, TimeUnit.SECONDS), revoking, waiting));
            revoking.commit();

            assertEquals(Outcome.REFUSED, waiting.get(10, TimeUnit.SECONDS));
        }

        assertNothingRemoved();
        assertEquals(List.of(record(lou, SITE_GRANT, lyonGrant, "REFUSED")), audit(camille));
    }

    /** Lou and Nina remove each other's access. Without a fixed lock order, some attempts would deadlock. */
    @Test
    void neverDeadlocksWhenBothStartTogether() throws Exception {
        var louAtAtlas = rows.membership(lou.person(), atlas);
        var ninaAtAtlas = rows.membership(nina.person(), atlas);
        try (var executor = Executors.newFixedThreadPool(2)) {
            for (int round = 0; round < 20; round++) {
                var site = rows.site(atlas);
                var louGrant = siteGrant(atlas, louAtAtlas, site, JANUARY);
                var ninaGrant = siteGrant(atlas, ninaAtAtlas, site, JANUARY);
                var start = new CyclicBarrier(2);
                var one = executor.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return remove(lou, SITE_GRANT, ninaGrant);
                });
                var two = executor.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return remove(nina, SITE_GRANT, louGrant);
                });

                assertEquals(Outcome.REVOKED, one.get(20, TimeUnit.SECONDS));
                assertEquals(Outcome.REVOKED, two.get(20, TimeUnit.SECONDS));
            }
        }
    }

    // Helpers ------------------------------------------------------------------------

    private UUID grant(Target target) {
        return target == SITE_GRANT ? lyonGrant : machine1.grant();
    }

    private Outcome remove(Account caller, Target target, UUID grant) {
        return remove(database.runtime(), caller, target, grant);
    }

    private static Outcome remove(DataSource source, Account caller, Target target, UUID grant) {
        return new AccessRemoval(source).remove(ISSUER, caller.subject(), target, grant, Reason.ROLE_CHANGED);
    }

    private DataSource refusingAuditRecords() {
        return new HookedSource(database.runtime()) {
            @Override
            String sql(String original) {
                return original.contains("audit_record") ? original.replace("'CUSTOMER'", "'UNKNOWN'") : original;
            }
        };
    }

    private void assertNothingRemoved() throws SQLException {
        assertEquals(false, isRevoked(SITE_GRANT, lyonGrant));
        assertEquals(false, isRevoked(MACHINE_GRANT, machine1.grant()));
        assertEquals(false, isRevoked(MACHINE_GRANT, machine2.grant()));
        assertTrue(isEligible(machine1.toCamille()));
        assertTrue(isEligible(machine2.toCamille()));
    }

    private boolean isRevoked(Target target, UUID grant) throws SQLException {
        return database.query("SELECT (revoked_at IS NOT NULL)::text FROM " + table(target) + " WHERE id = ?", grant)
                .equals(List.of("true"));
    }

    private boolean isEligible(UUID recipient) throws SQLException {
        return endedAt(recipient).equals("never");
    }

    private String endedAt(UUID recipient) throws SQLException {
        return database.query("""
                SELECT coalesce(eligibility_ended_at::text, 'never')
                FROM maintenance.publication_recipient WHERE id = ?""", recipient).getFirst();
    }

    private static String table(Target target) {
        return target == SITE_GRANT ? "maintenance.site_grant" : "maintenance.machine_grant";
    }

    private String record(Account caller, Target target, UUID grant, String outcome) {
        return String.join(" ", caller.person().toString(), "REVOKE_" + target, grant.toString(), "CUSTOMER",
                atlas.toString(), "ROLE_CHANGED", outcome);
    }

    /** Every audit record about this person. Only the bootstrap login can read them. */
    private List<String> audit(Account affected) throws SQLException {
        try (var connection = database.bootstrapConnection()) {
            return MaintenancePostgres.query(connection, """
                    SELECT concat_ws(' ', actor_principal_id, action, target_id, scope, customer_id, reason_code,
                        outcome)
                    FROM maintenance_audit.audit_record WHERE affected_principal_id = ?
                    ORDER BY recorded_at, id""", affected.person());
        }
    }

    private CustomerStatus read(Machine machine) {
        return new CustomerStatusLookup(database.runtime()).find(ISSUER, camille.subject(), atlas,
                "DI-" + machine.request());
    }

    private Account login(UUID person) throws SQLException {
        var subject = "login-" + UUID.randomUUID();
        database.insert("identity_binding",
                row("principal_id", person, "status", "ACTIVE", "issuer", ISSUER, "subject", subject));
        return new Account(person, subject);
    }

    private void endAt(Target target, UUID grant, OffsetDateTime end) throws SQLException {
        database.execute("UPDATE " + table(target) + " SET valid_until = ? WHERE id = ?", end, grant);
    }

    private UUID siteGrant(UUID customer, UUID membership, UUID site, OffsetDateTime from) throws SQLException {
        return database.insert("site_grant", row("customer_id", customer, "membership_id", membership,
                "site_id", site, "valid_from", from));
    }

    private UUID machineGrant(UUID customer, UUID membership, UUID site, UUID installation, OffsetDateTime from)
            throws SQLException {
        return database.insert("machine_grant", row("customer_id", customer, "membership_id", membership,
                "site_id", site, "installation_id", installation, "valid_from", from));
    }

    private Machine machine(UUID customer, UUID camilleMembership, UUID alexMembership, UUID site)
            throws SQLException {
        var installation = rows.installation(customer, site);
        var grant = machineGrant(customer, camilleMembership, site, installation, JANUARY);
        var request = rows.request(customer, site, installation);
        database.execute("UPDATE maintenance.service_request SET public_reference = ? WHERE id = ?",
                "DI-" + request, request);
        database.insert("request_classification", row("customer_id", customer, "service_request_id", request,
                "revision_number", 1, "classification", "ORDINARY", "changed_by_principal_id", nina.person(),
                "changed_at", JANUARY, "reason", "Synthetic reason"));
        var publication = database.insert("publication", row("customer_id", customer, "service_request_id", request,
                "revision_number", 1, "author_principal_id", nina.person(), "published_at", JANUARY,
                "public_status", "Synthetic status"));
        return new Machine(installation, grant, request, publication,
                recipient(customer, request, publication, rows.contact(customer, request, camilleMembership)),
                recipient(customer, request, publication, rows.contact(customer, request, alexMembership)));
    }

    private UUID recipient(UUID customer, UUID request, UUID publication, UUID link) throws SQLException {
        return database.insert("publication_recipient", row("customer_id", customer, "service_request_id", request,
                "publication_id", publication, "request_relationship_id", link));
    }
}
