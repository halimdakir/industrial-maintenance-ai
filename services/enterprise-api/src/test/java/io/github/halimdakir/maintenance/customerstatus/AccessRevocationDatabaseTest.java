package io.github.halimdakir.maintenance.customerstatus;

import static io.github.halimdakir.maintenance.customerstatus.Refusals.CHECK;
import static io.github.halimdakir.maintenance.customerstatus.Refusals.OVERLAP;
import static io.github.halimdakir.maintenance.customerstatus.Refusals.assertRefused;
import static io.github.halimdakir.maintenance.customerstatus.Refusals.waitsFor;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.APRIL;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.FEBRUARY;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.JANUARY;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.MARCH;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.row;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.with;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Camille has a membership and a request link at ATLAS. Nina may revoke access. Lou has no mandate at first. */
class AccessRevocationDatabaseTest {

    private MaintenancePostgres database;
    private SyntheticRows rows;
    private UUID atlas;
    private UUID membership;
    private UUID site;
    private UUID installation;
    private UUID request;
    private UUID link;
    private UUID newcomer;
    private UUID lou;
    private UUID nina;
    private UUID manager;

    @BeforeEach
    void addPeopleAndPlaces() throws Exception {
        database = MaintenancePostgres.shared();
        rows = new SyntheticRows(database);
        atlas = rows.customer("ATLAS");
        membership = rows.membership(rows.person(), atlas);
        site = rows.site(atlas);
        installation = rows.installation(atlas, site);
        request = rows.request(atlas, site, installation);
        link = rows.contact(atlas, request, membership);
        newcomer = rows.person();
        lou = rows.person();
        nina = rows.customerMandateHolder(atlas);
        manager = rows.person();
    }

    // Every kind of access -----------------------------------------------------------

    static List<String> tables() {
        return List.of("membership", "site_grant", "machine_grant", "request_relationship", "restricted_grant");
    }

    @ParameterizedTest
    @MethodSource("tables")
    void setsTheRevocationTimeItself(String table) throws Exception {
        var grant = database.insert(table, grant(table));

        assertEquals(1, asApplication(revokeGrant(table), JANUARY, nina, grant));

        assertEquals(List.of("true"), database.query("""
                SELECT (revoked_at BETWEEN clock_timestamp() - interval '1 minute' AND clock_timestamp()
                    AND upper(active_period) = revoked_at)::text
                FROM maintenance.%s WHERE id = ?""".formatted(table), grant));
    }

    /** The rule applies to the owner role too. */
    @ParameterizedTest
    @MethodSource("tables")
    void keepsARevocation(String table) throws Exception {
        var grant = database.insert(table, grant(table));
        asApplication(revokeGrant(table), MARCH, nina, grant);

        for (var value : new OffsetDateTime[] {null, APRIL}) {
            assertRefused(CHECK, table + "_stays_revoked",
                    () -> asApplication(revokeGrant(table), value, nina, grant));
            assertRefused(CHECK, table + "_stays_revoked",
                    () -> database.execute(revokeGrant(table), value, nina, grant));
        }
        assertRefused(CHECK, table + "_stays_revoked", () -> asApplication("UPDATE maintenance." + table
                + " SET revoked_by_principal_id = ? WHERE id = ?", rows.customerMandateHolder(atlas), grant));
    }

    @ParameterizedTest
    @MethodSource("tables")
    void allowsANewGrantOnlyAfterTheRevocation(String table) throws Exception {
        var grant = database.insert(table, grant(table));
        asApplication(revokeGrant(table), MARCH, nina, grant);

        assertRefused(OVERLAP, table + "_no_overlap", () -> database.insert(table, grant(table)));
        assertDoesNotThrow(() -> database.insert(table,
                grant(table, OffsetDateTime.now().plusMinutes(1))));
    }

    @ParameterizedTest
    @MethodSource("tables")
    void neverStartsAFutureGrantThatWasRevoked(String table) throws Exception {
        var future = database.insert(table, grant(table, OffsetDateTime.now().plusDays(1)));

        asApplication(revokeGrant(table), MARCH, nina, future);

        assertEquals(List.of("true"), database.query(
                "SELECT isempty(active_period)::text FROM maintenance." + table + " WHERE id = ?", future));
    }

    // Updates already sent -------------------------------------------------------------

    @Test
    void endsEligibilityOnceWithItsOwnTime() throws Exception {
        var publication = database.insert("publication", row("customer_id", atlas, "service_request_id", request,
                "revision_number", 1, "author_principal_id", manager, "published_at", JANUARY,
                "public_status", "Synthetic status"));
        var recipient = database.insert("publication_recipient", row("customer_id", atlas,
                "service_request_id", request, "publication_id", publication,
                "request_relationship_id", link));
        var end = "UPDATE maintenance.publication_recipient SET eligibility_ended_at = ? WHERE publication_id = ?";

        assertEquals(1, asApplication(end, JANUARY, publication));

        assertEquals(List.of("true"), database.query("""
                SELECT (eligibility_ended_at > clock_timestamp() - interval '1 minute')::text
                FROM maintenance.publication_recipient WHERE id = ?""", recipient));
        assertRefused(CHECK, "publication_recipient_stays_ended", () -> asApplication(end, null, publication));
    }

    // The mandate --------------------------------------------------------------------

    @Test
    void refusesApprovingOnesOwnMandate() {
        assertRefused(CHECK, "customer_mandate_independent", () -> database.insert("customer_mandate",
                with(mandate(), "approved_by_principal_id", lou)));
    }

    @Test
    void refusesAMandateThatEndsBeforeItStarts() {
        assertRefused(CHECK, "customer_mandate_period_check", () -> database.insert("customer_mandate",
                with(with(mandate(), "valid_from", FEBRUARY), "valid_until", JANUARY)));
    }

    @Test
    void allowsOneMandateAtATimeForEachCustomer() throws Exception {
        database.insert("customer_mandate", with(mandate(), "revoked_at", MARCH));

        assertRefused(OVERLAP, "customer_mandate_no_overlap", () -> database.insert("customer_mandate",
                with(mandate(), "valid_from", FEBRUARY)));
        assertDoesNotThrow(() -> database.insert("customer_mandate", with(mandate(), "valid_from", MARCH)));
        assertDoesNotThrow(() -> database.insert("customer_mandate",
                with(mandate(), "customer_id", rows.customer("BOREAL"))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"customer_id", "principal_id", "approved_by_principal_id", "valid_from", "valid_until"})
    void refusesChangingAnApprovedMandate(String column) throws Exception {
        var mandate = database.insert("customer_mandate", with(mandate(), "valid_until", MARCH));
        Object value = switch (column) {
            case "customer_id" -> rows.customer("BOREAL");
            case "principal_id", "approved_by_principal_id" -> rows.person();
            default -> FEBRUARY;
        };

        assertRefused(CHECK, "customer_mandate_only_revoked", () -> database.execute(
                "UPDATE maintenance.customer_mandate SET " + column + " = ? WHERE id = ?", value, mandate));
    }

    @Test
    void keepsARevokedMandate() throws Exception {
        var mandate = database.insert("customer_mandate", mandate());
        database.execute(revoke("customer_mandate"), MARCH, mandate);

        for (var value : new OffsetDateTime[] {null, APRIL}) {
            assertRefused(CHECK, "customer_mandate_only_revoked",
                    () -> database.execute(revoke("customer_mandate"), value, mandate));
        }
    }

    @Test
    void refusesDeletingAMandate() throws Exception {
        var mandate = database.insert("customer_mandate", mandate());

        assertRefused(CHECK, "customer_mandate_only_revoked", () -> database.execute(
                "DELETE FROM maintenance.customer_mandate WHERE id = ?", mandate));
    }

    /** The application locks the holder before it checks the mandate, so the mandate cannot end in between. */
    @Test
    void waitsWithRevokingAMandateThatIsInUse() throws Exception {
        var mandate = database.insert("customer_mandate", mandate());
        try (var executor = Executors.newSingleThreadExecutor();
             var revoking = database.owner().getConnection();
             var application = database.runtime().getConnection()) {
            application.setAutoCommit(false);
            assertEquals(List.of(lou.toString()), MaintenancePostgres.query(application,
                    "SELECT id FROM maintenance.principal WHERE id = ? FOR NO KEY UPDATE", lou));
            var waiting = executor.submit(() -> update(revoking, revoke("customer_mandate"), MARCH, mandate));

            assertTrue(waitsFor(database, revoking, application, waiting), "the revocation should wait");
            application.commit();

            assertEquals(1, waiting.get(10, TimeUnit.SECONDS));
        }
    }

    // Helpers ------------------------------------------------------------------------

    private Map<String, Object> grant(String table) throws SQLException {
        return grant(table, JANUARY);
    }

    /** A valid row that does not overlap the rows added before each test. */
    private Map<String, Object> grant(String table, OffsetDateTime start) throws SQLException {
        // PostgreSQL stores microseconds, and a restricted grant must match its approval exactly.
        var from = start.withNano(0);
        return switch (table) {
            case "membership" -> row("customer_id", atlas, "principal_id", newcomer, "valid_from", from);
            case "site_grant" -> row("customer_id", atlas, "membership_id", membership, "site_id", site,
                    "valid_from", from);
            case "machine_grant" -> row("customer_id", atlas, "membership_id", membership, "site_id", site,
                    "installation_id", installation, "valid_from", from);
            case "request_relationship" -> row("customer_id", atlas, "service_request_id", request,
                    "membership_id", membership, "kind", "REQUESTER", "valid_from", from);
            case "restricted_grant" -> rows.restrictedGrant(atlas, request, link, from);
            default -> throw new IllegalArgumentException(table);
        };
    }

    /** For Lou at ATLAS from January, with no end. */
    private Map<String, Object> mandate() {
        return row("customer_id", atlas, "principal_id", lou, "approved_by_principal_id", manager,
                "valid_from", JANUARY);
    }

    private static String revokeGrant(String table) {
        return "UPDATE maintenance." + table + " SET revoked_at = ?, revoked_by_principal_id = ? WHERE id = ?";
    }

    private static String revoke(String table) {
        return "UPDATE maintenance." + table + " SET revoked_at = ? WHERE id = ?";
    }

    private int asApplication(String sql, Object... values) throws SQLException {
        try (var connection = database.runtime().getConnection()) {
            return update(connection, sql, values);
        }
    }

    private static int update(Connection connection, String sql, Object... values) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                statement.setObject(i + 1, values[i]);
            }
            return statement.executeUpdate();
        }
    }
}
