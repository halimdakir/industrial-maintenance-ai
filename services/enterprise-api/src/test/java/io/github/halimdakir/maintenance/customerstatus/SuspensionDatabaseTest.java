package io.github.halimdakir.maintenance.customerstatus;

import static io.github.halimdakir.maintenance.customerstatus.Refusals.CHECK;
import static io.github.halimdakir.maintenance.customerstatus.Refusals.OVERLAP;
import static io.github.halimdakir.maintenance.customerstatus.Refusals.assertRefused;
import static io.github.halimdakir.maintenance.customerstatus.Refusals.assertRule;
import static io.github.halimdakir.maintenance.customerstatus.Refusals.waitsFor;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.APRIL;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.FEBRUARY;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.JANUARY;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.MARCH;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.row;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.with;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.util.PSQLException;

/** Lou and Nina hold the platform mandate. Camille has one login and no mandate. */
class SuspensionDatabaseTest {

    private static final String MANDATE_RULE = "suspension_requires_mandate";
    private static final String REVOKE = "UPDATE maintenance.platform_mandate SET revoked_at = CURRENT_TIMESTAMP "
            + "WHERE principal_id = ?";

    private MaintenancePostgres database;
    private SyntheticRows rows;
    private UUID director;
    private UUID lou;
    private UUID nina;
    private UUID camille;
    private UUID camilleLogin;

    @BeforeEach
    void addPeople() throws Exception {
        database = MaintenancePostgres.shared();
        rows = new SyntheticRows(database);
        director = rows.person();
        lou = rows.mandateHolder();
        nina = rows.mandateHolder();
        camille = database.insert("principal", row("status", "ACTIVE", "status_changed_at", JANUARY));
        camilleLogin = login(camille);
    }

    // Suspending, as the application -----------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"principal", "identity_binding"})
    void suspendsAndRecordsWhoAndWhen(String table) throws Exception {
        var target = table.equals("principal") ? camille : camilleLogin;

        assertEquals(1, suspend(table, target, lou));

        assertEquals(List.of("SUSPENDED " + lou + " true"), database.query("""
                SELECT concat_ws(' ', status, suspended_by_principal_id,
                    (status_changed_at BETWEEN clock_timestamp() - interval '1 minute' AND clock_timestamp())::text)
                FROM maintenance.%s WHERE id = ?""".formatted(table), target));
    }

    @ParameterizedTest
    @ValueSource(strings = {"no mandate", "mandate not started", "mandate ended", "mandate revoked",
            "suspended", "nobody named"})
    void refusesAPersonWhoMayNotSuspend(String problem) throws Exception {
        var actor = switch (problem) {
            case "nobody named" -> null;
            case "suspended" -> {
                suspend("principal", nina, lou);
                yield nina;
            }
            default -> rows.person();
        };
        switch (problem) {
            case "mandate not started" -> mandate(actor, OffsetDateTime.now().plusDays(1), null, null);
            case "mandate ended" -> mandate(actor, JANUARY, FEBRUARY, null);
            case "mandate revoked" -> mandate(actor, JANUARY, null, FEBRUARY);
            default -> { }
        }

        assertRefused(CHECK, MANDATE_RULE, () -> suspend("principal", camille, actor));
        assertRefused(CHECK, MANDATE_RULE, () -> suspend("identity_binding", camilleLogin, actor));

        assertEquals("ACTIVE", status("principal", camille));
        assertEquals("ACTIVE", status("identity_binding", camilleLogin));
    }

    @Test
    void refusesSuspendingOneself() throws Exception {
        var louLogin = login(lou);

        assertRefused(CHECK, "principal_suspended_by_other", () -> suspend("principal", lou, lou));
        assertRefused(CHECK, "identity_binding_suspended_by_other", () -> suspend("identity_binding", louLogin, lou));
    }

    @Test
    void keepsTheFirstSuspender() throws Exception {
        suspend("principal", camille, lou);

        assertEquals(0, suspend("principal", camille, nina), "already suspended");
        assertRefused(CHECK, "principal_only_suspended", () -> asApplication(
                "UPDATE maintenance.principal SET suspended_by_principal_id = ? WHERE id = ?", nina, camille));

        assertEquals(List.of(lou.toString()), database.query(
                "SELECT suspended_by_principal_id FROM maintenance.principal WHERE id = ?", camille));
    }

    /** The rule applies to the owner role too, so the test uses both logins. */
    @ParameterizedTest
    @ValueSource(strings = {"principal", "identity_binding"})
    void refusesReactivationAndRetirement(String table) throws Exception {
        var target = table.equals("principal") ? camille : camilleLogin;
        var retire = "UPDATE maintenance." + table + " SET status = 'RETIRED' WHERE id = ?";
        var reactivate = "UPDATE maintenance." + table
                + " SET status = 'ACTIVE', suspended_by_principal_id = NULL WHERE id = ?";

        assertRefused(CHECK, table + "_only_suspended", () -> asApplication(retire, target));
        suspend(table, target, lou);
        assertRefused(CHECK, table + "_only_suspended", () -> asApplication(reactivate, target));
        assertRefused(CHECK, table + "_only_suspended", () -> database.execute(reactivate, target));

        assertEquals("SUSPENDED", status(table, target));
    }

    @Test
    void refusesASnapshotThatCouldMissARevokedMandate() throws Exception {
        try (var connection = database.runtime().getConnection()) {
            connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);

            assertRefused(CHECK, "suspension_requires_read_committed",
                    () -> suspend(connection, "principal", camille, lou));
        }
    }

    // A login stays with its person, even for the owner role ---------------------------

    @ParameterizedTest
    @ValueSource(strings = {"principal_id", "issuer", "subject"})
    void refusesMovingALogin(String column) throws Exception {
        Object other = column.equals("principal_id") ? lou : "another-" + UUID.randomUUID();

        assertRefused(CHECK, "identity_binding_never_moves", () -> database.execute(
                "UPDATE maintenance.identity_binding SET " + column + " = ? WHERE id = ?", other, camilleLogin));
    }

    @Test
    void refusesDeletingALogin() {
        assertRefused(CHECK, "identity_binding_never_deleted", () -> database.execute(
                "DELETE FROM maintenance.identity_binding WHERE id = ?", camilleLogin));
    }

    // The mandate -------------------------------------------------------------------

    @Test
    void refusesApprovingOnesOwnMandate() {
        assertRefused(CHECK, "platform_mandate_independent", () -> database.insert("platform_mandate",
                row("principal_id", camille, "approved_by_principal_id", camille, "valid_from", JANUARY)));
    }

    @Test
    void refusesAMandateThatEndsBeforeItStarts() {
        assertRefused(CHECK, "platform_mandate_period_check", () -> mandate(camille, FEBRUARY, JANUARY, null));
    }

    @Test
    void allowsOneMandateAtATime() throws Exception {
        mandate(camille, JANUARY, APRIL, MARCH);

        assertRefused(OVERLAP, "platform_mandate_no_overlap", () -> mandate(camille, FEBRUARY, null, null));
        assertDoesNotThrow(() -> mandate(camille, MARCH, null, null));
    }

    @ParameterizedTest
    @CsvSource({"principal_id", "approved_by_principal_id", "valid_from", "valid_until"})
    void refusesChangingAnApprovedMandate(String column) throws Exception {
        var mandate = mandate(camille, JANUARY, MARCH, null);
        Object value = column.startsWith("valid") ? FEBRUARY : lou;

        assertRefused(CHECK, "platform_mandate_only_revoked", () -> database.execute(
                "UPDATE maintenance.platform_mandate SET " + column + " = ? WHERE id = ?", value, mandate));
    }

    @Test
    void keepsARevocation() throws Exception {
        var mandate = mandate(camille, JANUARY, null, null);
        database.execute("UPDATE maintenance.platform_mandate SET revoked_at = ? WHERE id = ?", MARCH, mandate);

        for (var value : new OffsetDateTime[]{null, APRIL}) {
            assertRefused(CHECK, "platform_mandate_only_revoked", () -> database.execute(
                    "UPDATE maintenance.platform_mandate SET revoked_at = ? WHERE id = ?", value, mandate));
        }
    }

    // Two sessions at the same time ----------------------------------------------------

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void letsOnlyTheFirstOfTwoHoldersSuspendTheOther(boolean louFirst) throws Exception {
        var winner = louFirst ? lou : nina;
        var loser = louFirst ? nina : lou;

        try (var sessions = new TwoSessions(database.runtime().getConnection(), database.runtime().getConnection())) {
            suspend(sessions.first, "principal", loser, winner);
            var waiting = sessions.startSecond(() -> suspend(sessions.second, "principal", winner, loser));
            sessions.first.commit();

            assertRule(CHECK, MANDATE_RULE, refusal(waiting));
        }

        assertEquals("ACTIVE", status("principal", winner));
        assertEquals("SUSPENDED", status("principal", loser));
    }

    @Test
    void changesNothingWhenTwoHoldersSuspendTheSamePerson() throws Exception {
        try (var sessions = new TwoSessions(database.runtime().getConnection(), database.runtime().getConnection())) {
            suspend(sessions.first, "principal", camille, lou);
            var waiting = sessions.startSecond(() -> suspend(sessions.second, "principal", camille, nina));
            sessions.first.commit();

            assertEquals(0, waiting.get(10, TimeUnit.SECONDS), "already suspended");
        }

        assertEquals(List.of(lou.toString()), database.query(
                "SELECT suspended_by_principal_id FROM maintenance.principal WHERE id = ?", camille));
    }

    @Test
    void refusesASuspensionThatWaitedForTheMandateToBeRevoked() throws Exception {
        try (var sessions = new TwoSessions(database.owner().getConnection(), database.runtime().getConnection())) {
            update(sessions.first, REVOKE, lou);
            var waiting = sessions.startSecond(() -> suspend(sessions.second, "principal", camille, lou));
            sessions.first.commit();

            assertRule(CHECK, MANDATE_RULE, refusal(waiting));
        }

        assertEquals("ACTIVE", status("principal", camille));
    }

    @Test
    void finishesASuspensionBeforeTheMandateIsRevoked() throws Exception {
        try (var sessions = new TwoSessions(database.runtime().getConnection(), database.owner().getConnection())) {
            suspend(sessions.first, "principal", camille, lou);
            var waiting = sessions.startSecond(() -> update(sessions.second, REVOKE, lou));
            sessions.first.commit();

            assertEquals(1, waiting.get(10, TimeUnit.SECONDS));
        }

        assertEquals("SUSPENDED", status("principal", camille));
        assertRefused(CHECK, MANDATE_RULE, () -> suspend("principal", nina, lou));
    }

    // Helpers ------------------------------------------------------------------------

    /** The first session keeps its transaction open. The second must wait for it. */
    private final class TwoSessions implements AutoCloseable {
        private final ExecutorService executor = Executors.newSingleThreadExecutor();
        private final Connection first;
        private final Connection second;

        private TwoSessions(Connection first, Connection second) throws SQLException {
            this.first = first;
            this.second = second;
            first.setAutoCommit(false);
        }

        private Future<Integer> startSecond(Callable<Integer> action) throws Exception {
            var task = executor.submit(action);
            assertTrue(waitsFor(database, second, first, task), "the second session should wait");
            return task;
        }

        @Override
        public void close() throws SQLException {
            // Closing the first session releases its locks, so a waiting task can always end.
            try (executor; second; first) {
                // Closes in reverse order, also after a failed assertion.
            }
        }
    }

    private static PSQLException refusal(Future<?> task) {
        var failure = assertThrows(ExecutionException.class, () -> task.get(10, TimeUnit.SECONDS));
        return assertInstanceOf(PSQLException.class, failure.getCause());
    }

    private UUID login(UUID person) throws SQLException {
        return database.insert("identity_binding", row("principal_id", person, "status", "ACTIVE",
                "issuer", "https://issuer.example/realm", "subject", "login-" + UUID.randomUUID()));
    }

    private UUID mandate(UUID person, OffsetDateTime from, OffsetDateTime until, OffsetDateTime revoked)
            throws SQLException {
        var open = row("principal_id", person, "approved_by_principal_id", director, "valid_from", from);
        return database.insert("platform_mandate", with(with(open, "valid_until", until), "revoked_at", revoked));
    }

    private String status(String table, UUID id) throws SQLException {
        return database.query("SELECT status FROM maintenance." + table + " WHERE id = ?", id).getFirst();
    }

    private int suspend(String table, UUID target, UUID actor) throws SQLException {
        try (var connection = database.runtime().getConnection()) {
            return suspend(connection, table, target, actor);
        }
    }

    /** Zero when the account is no longer active. */
    private static int suspend(Connection connection, String table, UUID target, UUID actor) throws SQLException {
        return update(connection, "UPDATE maintenance." + table + " SET status = 'SUSPENDED', "
                + "suspended_by_principal_id = ? WHERE id = ? AND status = 'ACTIVE'", actor, target);
    }

    private void asApplication(String sql, UUID... values) throws SQLException {
        try (var connection = database.runtime().getConnection()) {
            update(connection, sql, values);
        }
    }

    private static int update(Connection connection, String sql, UUID... values) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                statement.setObject(i + 1, values[i]);
            }
            return statement.executeUpdate();
        }
    }
}
