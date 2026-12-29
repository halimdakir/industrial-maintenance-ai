package io.github.halimdakir.maintenance.customerstatus;

import static io.github.halimdakir.maintenance.customerstatus.Refusals.CHECK;
import static io.github.halimdakir.maintenance.customerstatus.Refusals.assertRefused;
import static io.github.halimdakir.maintenance.customerstatus.Refusals.assertRule;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.FEBRUARY;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.JANUARY;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.row;
import static io.github.halimdakir.maintenance.customerstatus.TwoSessions.refusal;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Lou and Nina may remove access at ATLAS. Camille has every kind of access there. */
class RevocationAuthorityDatabaseTest {

    private static final String MANDATE_RULE = "revocation_requires_mandate";
    private static final String REVOKE_MANDATE = "UPDATE maintenance.customer_mandate "
            + "SET revoked_at = CURRENT_TIMESTAMP WHERE principal_id = ?";

    private MaintenancePostgres database;
    private SyntheticRows rows;
    private UUID atlas;
    private UUID lou;
    private UUID nina;
    private UUID camille;
    /** One row of Camille's for each table. */
    private Map<String, UUID> access;

    @BeforeEach
    void addPeopleAndGrants() throws Exception {
        database = MaintenancePostgres.shared();
        rows = new SyntheticRows(database);
        atlas = rows.customer("ATLAS");
        lou = rows.customerMandateHolder(atlas);
        nina = rows.customerMandateHolder(atlas);
        camille = rows.person();
        var membership = rows.membership(camille, atlas);
        var site = rows.site(atlas);
        var installation = rows.installation(atlas, site);
        var request = rows.request(atlas, site, installation);
        var link = rows.contact(atlas, request, membership);
        access = Map.of(
                "membership", membership,
                "site_grant", database.insert("site_grant", row("customer_id", atlas,
                        "membership_id", membership, "site_id", site, "valid_from", JANUARY)),
                "machine_grant", database.insert("machine_grant", row("customer_id", atlas,
                        "membership_id", membership, "site_id", site, "installation_id", installation,
                        "valid_from", JANUARY)),
                "request_relationship", link,
                "restricted_grant", database.insert("restricted_grant",
                        rows.restrictedGrant(atlas, request, link, JANUARY)));
    }

    static List<String> tables() {
        return List.of("membership", "site_grant", "machine_grant", "request_relationship", "restricted_grant");
    }

    // One session --------------------------------------------------------------------

    @ParameterizedTest
    @MethodSource("tables")
    void recordsWhoRevoked(String table) throws Exception {
        assertEquals(1, revoke(table, lou));

        assertEquals(List.of(lou.toString()), revokedBy(table));
    }

    /** The rule applies to the owner role too. */
    @ParameterizedTest
    @ValueSource(strings = {"no mandate", "platform mandate only", "mandate for another customer",
            "mandate not started", "mandate ended", "mandate revoked", "suspended", "nobody named"})
    void refusesAPersonWhoMayNotRevoke(String problem) throws Exception {
        var actor = switch (problem) {
            case "nobody named" -> null;
            case "platform mandate only" -> rows.mandateHolder();
            case "mandate for another customer" -> rows.customerMandateHolder(rows.customer("BOREAL"));
            case "suspended" -> {
                suspend(nina);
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

        for (var table : tables()) {
            assertRefused(CHECK, MANDATE_RULE, () -> revoke(table, actor));
            try (var owner = database.owner().getConnection()) {
                assertRefused(CHECK, MANDATE_RULE, () -> revoke(owner, table, actor));
            }
            assertEquals(List.of(), revokedBy(table));
        }
    }

    @ParameterizedTest
    @MethodSource("tables")
    void refusesRevokingOnesOwnAccess(String table) throws Exception {
        mandate(camille, JANUARY, null, null);

        assertRefused(CHECK, "revocation_not_own_access", () -> revoke(table, camille));

        assertEquals(List.of(), revokedBy(table));
    }

    @ParameterizedTest
    @MethodSource("tables")
    void refusesANameWithoutARevocation(String table) throws Exception {
        try (var connection = database.runtime().getConnection()) {
            assertRefused(CHECK, table + "_revoked_by_time", () -> update(connection,
                    "UPDATE maintenance." + table + " SET revoked_by_principal_id = ? WHERE id = ?",
                    lou, grant(table)));
        }
    }

    @ParameterizedTest
    @MethodSource("tables")
    void refusesASnapshotThatCouldMissARevokedMandate(String table) throws Exception {
        try (var connection = database.runtime().getConnection()) {
            connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);

            assertRefused(CHECK, "revocation_requires_read_committed", () -> revoke(connection, table, lou));
        }
    }

    /** Lou has no mandate at BOREAL, so a change that reaches it fails completely. */
    @Test
    void changesNothingWhenARevocationReachesAnotherCustomer() throws Exception {
        rows.membership(camille, rows.customer("BOREAL"));

        try (var connection = database.runtime().getConnection()) {
            assertRefused(CHECK, MANDATE_RULE, () -> update(connection, "UPDATE maintenance.membership "
                    + "SET revoked_at = CURRENT_TIMESTAMP, revoked_by_principal_id = ? WHERE principal_id = ?",
                    lou, camille));
        }

        assertEquals(List.of("2"), database.query("""
                SELECT count(*) FROM maintenance.membership
                WHERE principal_id = ? AND revoked_at IS NULL""", camille));
    }

    // A mandate ends with the membership ------------------------------------------------

    @Test
    void revokesCurrentAndFutureMandatesWithTheMembership() throws Exception {
        var alex = rows.person();
        var membership = rows.membership(alex, atlas);
        var boreal = rows.customer("BOREAL");
        var tomorrow = OffsetDateTime.now().plusDays(1).withNano(0);
        mandate(alex, JANUARY, FEBRUARY, null);
        mandate(alex, FEBRUARY, tomorrow, null);
        mandate(alex, tomorrow, null, null);
        database.insert("customer_mandate", row("customer_id", boreal, "principal_id", alex,
                "approved_by_principal_id", rows.person(), "valid_from", JANUARY));

        assertEquals(1, revokeMembership(membership, lou));

        var mandates = """
                SELECT concat_ws(' ', coalesce(revoked_by_principal_id::text, 'nobody'),
                    revoked_at BETWEEN clock_timestamp() - interval '1 minute' AND clock_timestamp(),
                    active_period @> clock_timestamp())
                FROM maintenance.customer_mandate WHERE principal_id = ? AND customer_id = ? ORDER BY valid_from""";
        assertEquals(List.of("nobody f", lou + " t f", lou + " t f"), database.query(mandates, alex, atlas),
                "expired, current, future");
        assertEquals(List.of("nobody t"), database.query(mandates, alex, boreal));
    }

    /** The audit records need the ID of each mandate that ended. An expired one did not end now. */
    @Test
    void letsTheApplicationFindTheMandatesThatEnded() throws Exception {
        var alex = rows.person();
        var membership = rows.membership(alex, atlas);
        var tomorrow = OffsetDateTime.now().plusDays(1).withNano(0);
        mandate(alex, JANUARY, FEBRUARY, null);
        var current = mandate(alex, FEBRUARY, tomorrow, null);
        var future = mandate(alex, tomorrow, null, null);
        var mandates = """
                SELECT id || ' ' || active_period FROM maintenance.customer_mandate
                WHERE principal_id = ? AND customer_id = ?""";

        try (var connection = database.runtime().getConnection()) {
            connection.setAutoCommit(false);
            var before = MaintenancePostgres.query(connection, mandates, alex, atlas);
            revokeMembership(connection, membership, lou);
            var after = MaintenancePostgres.query(connection, mandates, alex, atlas);
            connection.commit();

            var ended = before.stream().filter(mandate -> !after.contains(mandate))
                    .map(mandate -> UUID.fromString(mandate.split(" ")[0])).collect(Collectors.toSet());
            assertEquals(Set.of(current, future), ended);
        }
    }

    @Test
    void refusesAHolderWhoseMembershipWasRevoked() throws Exception {
        revokeMembership(rows.membership(nina, atlas), lou);

        for (var table : tables()) {
            assertRefused(CHECK, MANDATE_RULE, () -> revoke(table, nina));
        }
    }

    /** Lou stands for a provider service manager: a mandate at ATLAS, but no membership there. */
    @Test
    void allowsAHolderWhoNeverHadAMembership() throws Exception {
        assertEquals(List.of("0"), database.query(
                "SELECT count(*) FROM maintenance.membership WHERE principal_id = ?", lou));
        revokeMembership(rows.membership(nina, atlas), lou);

        for (var table : tables()) {
            assertEquals(1, revoke(table, lou), table);
        }
    }

    @Test
    void keepsTheMandateWhenTheMembershipRevocationIsRolledBack() throws Exception {
        var membership = rows.membership(nina, atlas);
        try (var connection = database.runtime().getConnection()) {
            connection.setAutoCommit(false);
            assertEquals(1, revokeMembership(connection, membership, lou));
            connection.rollback();
        }

        assertEquals(1, revoke("site_grant", nina));
    }

    // Two sessions at the same time ----------------------------------------------------

    @Test
    void keepsTheFirstOfTwoRevocations() throws Exception {
        try (var sessions = new TwoSessions(database, database.runtime().getConnection(),
                database.runtime().getConnection())) {
            revoke(sessions.first, "site_grant", lou);
            var waiting = sessions.startSecond(() -> revoke(sessions.second, "site_grant", nina));
            sessions.first.commit();

            assertEquals(0, waiting.get(10, TimeUnit.SECONDS), "already revoked");
        }

        assertEquals(List.of(lou.toString()), revokedBy("site_grant"));
    }

    @Test
    void refusesARevocationThatWaitedForTheMandateToBeRevoked() throws Exception {
        try (var sessions = new TwoSessions(database, database.owner().getConnection(),
                database.runtime().getConnection())) {
            update(sessions.first, REVOKE_MANDATE, lou);
            var waiting = sessions.startSecond(() -> revoke(sessions.second, "site_grant", lou));
            sessions.first.commit();

            assertRule(CHECK, MANDATE_RULE, refusal(waiting));
        }

        assertEquals(List.of(), revokedBy("site_grant"));
    }

    @Test
    void finishesARevocationBeforeTheMandateIsRevoked() throws Exception {
        try (var sessions = new TwoSessions(database, database.runtime().getConnection(),
                database.owner().getConnection())) {
            revoke(sessions.first, "site_grant", lou);
            var waiting = sessions.startSecond(() -> update(sessions.second, REVOKE_MANDATE, lou));
            sessions.first.commit();

            assertEquals(1, waiting.get(10, TimeUnit.SECONDS));
        }

        assertEquals(List.of(lou.toString()), revokedBy("site_grant"));
        assertRefused(CHECK, MANDATE_RULE, () -> revoke("machine_grant", lou));
    }

    @Test
    void refusesARevocationThatWaitedForASuspension() throws Exception {
        var platformHolder = rows.mandateHolder();
        try (var sessions = new TwoSessions(database, database.runtime().getConnection(),
                database.runtime().getConnection())) {
            suspend(sessions.first, lou, platformHolder);
            var waiting = sessions.startSecond(() -> revoke(sessions.second, "site_grant", lou));
            sessions.first.commit();

            assertRule(CHECK, MANDATE_RULE, refusal(waiting));
        }

        assertEquals(List.of(), revokedBy("site_grant"));
    }

    @Test
    void refusesAHolderWhoWaitedForTheirMembershipToBeRevoked() throws Exception {
        var membership = rows.membership(nina, atlas);
        try (var sessions = new TwoSessions(database, database.runtime().getConnection(),
                database.runtime().getConnection())) {
            revokeMembership(sessions.first, membership, lou);
            var waiting = sessions.startSecond(() -> revoke(sessions.second, "site_grant", nina));
            sessions.first.commit();

            assertRule(CHECK, MANDATE_RULE, refusal(waiting));
        }

        assertEquals(List.of(), revokedBy("site_grant"));
    }

    @Test
    void finishesARevocationBeforeTheHoldersMembershipIsRevoked() throws Exception {
        var membership = rows.membership(nina, atlas);
        try (var sessions = new TwoSessions(database, database.runtime().getConnection(),
                database.runtime().getConnection())) {
            revoke(sessions.first, "site_grant", nina);
            var waiting = sessions.startSecond(() -> revokeMembership(sessions.second, membership, lou));
            sessions.first.commit();

            assertEquals(1, waiting.get(10, TimeUnit.SECONDS));
        }

        assertEquals(List.of(nina.toString()), revokedBy("site_grant"));
        assertRefused(CHECK, MANDATE_RULE, () -> revoke("machine_grant", nina));
    }

    // Helpers ------------------------------------------------------------------------

    private int revokeMembership(UUID membership, UUID actor) throws SQLException {
        try (var connection = database.runtime().getConnection()) {
            return revokeMembership(connection, membership, actor);
        }
    }

    private static int revokeMembership(Connection connection, UUID membership, UUID actor) throws SQLException {
        return update(connection, "UPDATE maintenance.membership SET revoked_at = CURRENT_TIMESTAMP, "
                + "revoked_by_principal_id = ? WHERE id = ?", actor, membership);
    }

    private UUID grant(String table) {
        return access.get(table);
    }

    /** Empty while the grant is not revoked. */
    private List<String> revokedBy(String table) throws SQLException {
        return database.query("SELECT revoked_by_principal_id FROM maintenance." + table
                + " WHERE id = ? AND revoked_at IS NOT NULL", grant(table));
    }

    private int revoke(String table, UUID actor) throws SQLException {
        try (var connection = database.runtime().getConnection()) {
            return revoke(connection, table, actor);
        }
    }

    /** Zero when the grant is already revoked. */
    private int revoke(Connection connection, String table, UUID actor) throws SQLException {
        return update(connection, "UPDATE maintenance." + table + " SET revoked_at = CURRENT_TIMESTAMP, "
                + "revoked_by_principal_id = ? WHERE id = ? AND revoked_at IS NULL", actor, grant(table));
    }

    private void suspend(UUID person) throws SQLException {
        try (var connection = database.runtime().getConnection()) {
            suspend(connection, person, rows.mandateHolder());
        }
    }

    private static void suspend(Connection connection, UUID person, UUID actor) throws SQLException {
        update(connection, "UPDATE maintenance.principal SET status = 'SUSPENDED', suspended_by_principal_id = ? "
                + "WHERE id = ?", actor, person);
    }

    private UUID mandate(UUID person, OffsetDateTime from, OffsetDateTime until, OffsetDateTime revoked)
            throws SQLException {
        return database.insert("customer_mandate", row("customer_id", atlas, "principal_id", person,
                "approved_by_principal_id", rows.person(), "valid_from", from, "valid_until", until,
                "revoked_at", revoked));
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
