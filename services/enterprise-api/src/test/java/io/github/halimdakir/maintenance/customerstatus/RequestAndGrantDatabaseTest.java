package io.github.halimdakir.maintenance.customerstatus;

import static io.github.halimdakir.maintenance.customerstatus.Refusals.CHECK;
import static io.github.halimdakir.maintenance.customerstatus.Refusals.DUPLICATE;
import static io.github.halimdakir.maintenance.customerstatus.Refusals.MISSING_PARENT;
import static io.github.halimdakir.maintenance.customerstatus.Refusals.OVERLAP;
import static io.github.halimdakir.maintenance.customerstatus.Refusals.assertRefused;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.APRIL;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.FEBRUARY;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.JANUARY;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.MARCH;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.row;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.with;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Camille works for ATLAS and BOREAL. Camille and Alex are contacts on one ATLAS request. */
class RequestAndGrantDatabaseTest {

    private MaintenancePostgres database;
    private SyntheticRows rows;
    private UUID atlas;
    private UUID lyon;
    private UUID paris;
    private UUID atLyon;
    private UUID boreal;
    private UUID lille;
    private UUID atLille;
    private UUID camille;
    private UUID nadia;
    private UUID camilleAtAtlas;
    private UUID camilleAtBoreal;
    private UUID request;
    private UUID camilleOnRequest;
    private UUID alexOnRequest;

    @BeforeEach
    void addPeopleAndRequest() throws Exception {
        database = MaintenancePostgres.shared();
        rows = new SyntheticRows(database);
        atlas = rows.customer("ATLAS");
        lyon = rows.site(atlas);
        paris = rows.site(atlas);
        atLyon = rows.installation(atlas, lyon);
        boreal = rows.customer("BOREAL");
        lille = rows.site(boreal);
        atLille = rows.installation(boreal, lille);
        camille = rows.person();
        nadia = rows.person();
        camilleAtAtlas = rows.membership(camille, atlas);
        camilleAtBoreal = rows.membership(camille, boreal);
        request = rows.request(atlas, lyon, atLyon);
        camilleOnRequest = rows.contact(atlas, request, camilleAtAtlas);
        alexOnRequest = rows.contact(atlas, request, rows.membership(rows.person(), atlas));
    }

    // Requests and relationships --------------------------------------------------

    @Test
    void acceptsTheSameReferenceAtTwoCustomers() throws Exception {
        database.insert("service_request", serviceRequest(atlas, lyon, atLyon));
        database.insert("service_request", serviceRequest(boreal, lille, atLille));

        assertEquals(List.of("1"), database.query("""
                SELECT count(*) FROM maintenance.service_request
                WHERE customer_id = ? AND public_reference = 'DI-1042'""", boreal));
    }

    @Test
    void refusesTheSameReferenceTwiceAtOneCustomer() throws Exception {
        database.insert("service_request", serviceRequest(atlas, lyon, atLyon));

        assertRefused(DUPLICATE, "service_request_reference_uq",
                () -> database.insert("service_request", serviceRequest(atlas, lyon, atLyon)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"another customer's site and installation", "another customer's installation",
            "another site of the same customer"})
    void refusesAnInstallationThatDoesNotMatch(String mismatch) {
        var site = switch (mismatch) {
            case "another customer's site and installation" -> lille;
            case "another customer's installation" -> lyon;
            default -> paris;
        };
        var installation = mismatch.startsWith("another customer") ? atLille : atLyon;

        assertRefused(MISSING_PARENT, "service_request_installation_fk",
                () -> database.insert("service_request", serviceRequest(atlas, site, installation)));
    }

    // PostgreSQL stores unquoted constraint names in lower case.
    @Test
    void refusesAMembershipAtAnotherCustomer() {
        assertRefused(MISSING_PARENT, "request_relationship_membership_fk",
                () -> rows.contact(atlas, request, camilleAtBoreal));
    }

    @Test
    void refusesARequestOfAnotherCustomer() {
        assertRefused(MISSING_PARENT, "request_relationship_request_fk",
                () -> rows.contact(boreal, request, camilleAtBoreal));
    }

    @Test
    void refusesTheSameContactTwiceDuringOnePeriod() {
        assertRefused(OVERLAP, "request_relationship_no_overlap",
                () -> rows.contact(atlas, request, camilleAtAtlas));
    }

    // Site and machine grants -----------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"site_grant", "machine_grant"})
    void refusesAGrantForAnotherCustomersMembership(String table) {
        assertRefused(MISSING_PARENT, table + "_membership_fk",
                () -> database.insert(table, with(accessGrant(table), "membership_id", camilleAtBoreal)));
    }

    @ParameterizedTest
    @CsvSource({"site_grant,site_grant_site_fk", "machine_grant,machine_grant_installation_fk"})
    void refusesAGrantForAnotherCustomersSiteOrMachine(String table, String constraint) {
        var grant = with(accessGrant(table), "site_id", lille);

        assertRefused(MISSING_PARENT, constraint, () -> database.insert(table,
                table.equals("machine_grant") ? with(grant, "installation_id", atLille) : grant));
    }

    @ParameterizedTest
    @ValueSource(strings = {"site_grant", "machine_grant"})
    void refusesTheSameGrantTwiceDuringOnePeriod(String table) throws Exception {
        database.insert(table, accessGrant(table));

        assertRefused(OVERLAP, table + "_no_overlap",
                () -> database.insert(table, with(accessGrant(table), "valid_from", FEBRUARY)));
    }

    // Classification --------------------------------------------------------------

    @Test
    void refusesTheSameClassificationRevisionTwice() throws Exception {
        database.insert("request_classification", classification("RESTRICTED"));

        assertRefused(DUPLICATE, "request_classification_revision_uq",
                () -> database.insert("request_classification", classification("ORDINARY")));
    }

    @Test
    void refusesAClassificationWithoutAReason() {
        assertRefused(CHECK, "request_classification_reason_not_blank", () -> database.insert(
                "request_classification", with(classification("RESTRICTED"), "reason", "\t")));
    }

    // Restricted access -----------------------------------------------------------

    @Test
    void refusesAnApproverWhoIsTheApplicant() {
        assertRefused(CHECK, "restricted_grant_approval_independent", () -> database.insert(
                "restricted_grant_approval", with(approval(JANUARY, MARCH), "approver_principal_id", camille)));
    }

    @Test
    void refusesAnApprovalGivenForSomeoneElse() throws Exception {
        var grant = restrictedGrant(JANUARY, MARCH);

        assertRefused(MISSING_PARENT, "restricted_grant_approval_fk", () -> database.insert(
                "restricted_grant", with(grant, "request_relationship_id", alexOnRequest)));
    }

    @Test
    void refusesAnApprovalGivenForAnotherRequest() throws Exception {
        var otherRequest = rows.request(atlas, lyon, atLyon);
        var otherContact = rows.contact(atlas, otherRequest, camilleAtAtlas);
        var grant = with(restrictedGrant(JANUARY, MARCH), "service_request_id", otherRequest);

        assertRefused(MISSING_PARENT, "restricted_grant_approval_fk", () -> database.insert(
                "restricted_grant", with(grant, "request_relationship_id", otherContact)));
    }

    @ParameterizedTest(name = "{0} moved by {1} microsecond")
    @CsvSource({"valid_from,-1", "valid_from,1", "valid_until,-1", "valid_until,1"})
    void refusesDatesThatDifferFromTheApproval(String column, long microseconds) throws Exception {
        var grant = restrictedGrant(JANUARY, MARCH);
        var moved = ((OffsetDateTime) grant.get(column)).plusNanos(microseconds * 1_000);

        assertRefused(MISSING_PARENT, "restricted_grant_approval_fk",
                () -> database.insert("restricted_grant", with(grant, column, moved)));
    }

    /** The first grant never became active, so only the approval rule can refuse the second. */
    @Test
    void refusesUsingOneApprovalTwice() throws Exception {
        var grant = restrictedGrant(JANUARY, MARCH);
        database.insert("restricted_grant", with(grant, "revoked_at", JANUARY));

        assertRefused(DUPLICATE, "restricted_grant_approval_once_uq",
                () -> database.insert("restricted_grant", grant));
    }

    // Revocation ------------------------------------------------------------------
    // Rows are added already revoked, because the database sets the time of a later revocation itself.

    @Test
    void endsAccessAtTheRevocation() throws Exception {
        var grant = database.insert("restricted_grant",
                with(restrictedGrant(JANUARY, MARCH), "revoked_at", FEBRUARY));

        assertEquals("true", access(grant, JANUARY));
        assertEquals("true", access(grant, FEBRUARY.minusNanos(1_000)));
        assertEquals("false", access(grant, FEBRUARY));
    }

    @Test
    void givesNoAccessWhenRevokedBeforeTheStart() throws Exception {
        var grant = database.insert("restricted_grant",
                with(restrictedGrant(FEBRUARY, MARCH), "revoked_at", JANUARY));

        assertEquals(List.of("true"), database.query(
                "SELECT isempty(active_period)::text FROM maintenance.restricted_grant WHERE id = ?", grant));
    }

    @ParameterizedTest(name = "revocation {0}")
    @ValueSource(strings = {"cleared", "moved later", "moved earlier"})
    void refusesChangingARevocation(String change) throws Exception {
        var grant = database.insert("restricted_grant",
                with(restrictedGrant(JANUARY, MARCH), "revoked_at", FEBRUARY));
        var newValue = switch (change) {
            case "cleared" -> null;
            case "moved later" -> MARCH;
            default -> JANUARY;
        };

        assertRefused(CHECK, "restricted_grant_stays_revoked", () -> revoke(grant, newValue));
    }

    @Test
    void acceptsANewGrantOnlyFromTheRevocation() throws Exception {
        database.insert("restricted_grant", with(restrictedGrant(JANUARY, MARCH), "revoked_at", FEBRUARY));
        var tooEarly = restrictedGrant(FEBRUARY.minusNanos(1_000), APRIL);

        assertRefused(OVERLAP, "restricted_grant_no_overlap", () -> database.insert("restricted_grant", tooEarly));

        var next = database.insert("restricted_grant", restrictedGrant(FEBRUARY, APRIL));
        assertEquals("true", access(next, FEBRUARY));
    }

    // Valid rows ------------------------------------------------------------------

    private static Map<String, Object> serviceRequest(UUID customer, UUID site, UUID installation) {
        return row("customer_id", customer, "public_reference", "DI-1042",
                "site_id", site, "installation_id", installation);
    }

    private Map<String, Object> accessGrant(String table) {
        var grant = row("customer_id", atlas, "membership_id", camilleAtAtlas, "site_id", lyon,
                "valid_from", JANUARY);
        return table.equals("machine_grant") ? with(grant, "installation_id", atLyon) : grant;
    }

    private Map<String, Object> classification(String value) {
        return row("customer_id", atlas, "service_request_id", request, "revision_number", 1,
                "classification", value, "changed_by_principal_id", nadia, "changed_at", JANUARY,
                "reason", "Synthetic reason");
    }

    /** Camille applies and Nadia approves. */
    private Map<String, Object> approval(OffsetDateTime from, OffsetDateTime until) {
        return row("customer_id", atlas, "service_request_id", request,
                "request_relationship_id", camilleOnRequest, "applicant_principal_id", camille,
                "approver_principal_id", nadia, "approved_at", JANUARY,
                "approved_from", from, "approved_until", until);
    }

    /** Adds an approval and returns a grant that matches it. */
    private Map<String, Object> restrictedGrant(OffsetDateTime from, OffsetDateTime until) throws SQLException {
        return row("customer_id", atlas, "service_request_id", request,
                "request_relationship_id", camilleOnRequest,
                "approval_id", database.insert("restricted_grant_approval", approval(from, until)),
                "valid_from", from, "valid_until", until);
    }

    private void revoke(UUID grant, OffsetDateTime at) throws SQLException {
        database.execute("UPDATE maintenance.restricted_grant SET revoked_at = ? WHERE id = ?", at, grant);
    }

    private String access(UUID grant, OffsetDateTime at) throws SQLException {
        return database.query("""
                SELECT (active_period @> ?::timestamptz)::text
                FROM maintenance.restricted_grant WHERE id = ?""", at, grant).getFirst();
    }
}
