package io.github.halimdakir.maintenance.customerstatus;

import static io.github.halimdakir.maintenance.customerstatus.Refusals.CHECK;
import static io.github.halimdakir.maintenance.customerstatus.Refusals.DUPLICATE;
import static io.github.halimdakir.maintenance.customerstatus.Refusals.MISSING_PARENT;
import static io.github.halimdakir.maintenance.customerstatus.Refusals.OVERLAP;
import static io.github.halimdakir.maintenance.customerstatus.Refusals.assertRefused;
import static io.github.halimdakir.maintenance.customerstatus.Refusals.assertSecondInsertRefused;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.APRIL;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.FEBRUARY;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.JANUARY;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.MARCH;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.row;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.with;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class IdentityAndPlacementDatabaseTest {

    private static final String MEMBERSHIP_OVERLAP = "membership_principal_id_customer_id_tstzrange_excl";
    private static final String PLACEMENT_OVERLAP = "installation_no_overlap";

    private MaintenancePostgres database;
    private SyntheticRows rows;
    private UUID camille;
    private UUID atlas;
    private UUID lyon;
    private UUID boreal;
    private UUID lille;
    private UUID machine;

    @BeforeEach
    void addPeopleAndSites() throws Exception {
        database = MaintenancePostgres.shared();
        rows = new SyntheticRows(database);
        camille = rows.person();
        atlas = rows.customer("ATLAS");
        lyon = rows.site(atlas);
        boreal = rows.customer("BOREAL");
        lille = rows.site(boreal);
        machine = rows.machine();
    }

    // Identities and memberships --------------------------------------------------

    @Test
    void neverGivesARetiredLoginToSomeoneElse() throws Exception {
        var subject = "subject-" + UUID.randomUUID();
        database.insert("identity_binding", with(login(camille, subject), "status", "RETIRED"));
        var alex = rows.person();

        assertRefused(DUPLICATE, "identity_binding_issuer_subject_key",
                () -> database.insert("identity_binding", login(alex, subject)));
    }

    @ParameterizedTest(name = "{0} is {2}")
    @CsvSource({
            "issuer,identity_binding_issuer_not_blank,empty", "issuer,identity_binding_issuer_not_blank,a tab",
            "subject,identity_binding_subject_not_blank,empty", "subject,identity_binding_subject_not_blank,a tab",
            "customer_code,customer_code_not_blank,empty", "customer_code,customer_code_not_blank,a tab"})
    void refusesBlankIdentifiers(String column, String constraint, String value) {
        var text = value.equals("empty") ? "" : "\t";

        assertRefused(CHECK, constraint, () -> {
            if (column.equals("customer_code")) {
                database.insert("customer", row(column, text));
            } else {
                database.insert("identity_binding", with(login(camille, "subject"), column, text));
            }
        });
    }

    @Test
    void refusesOverlappingMembershipsAtOneCustomer() throws Exception {
        database.insert("membership", membership(JANUARY, MARCH));

        assertRefused(OVERLAP, MEMBERSHIP_OVERLAP,
                () -> database.insert("membership", membership(FEBRUARY, null)));
    }

    @Test
    void acceptsAMembershipThatStartsWhenThePreviousOneEnds() throws Exception {
        database.insert("membership", membership(JANUARY, FEBRUARY));
        database.insert("membership", membership(FEBRUARY, null));

        assertEquals(List.of("2"), database.query(
                "SELECT count(*) FROM maintenance.membership WHERE principal_id = ?", camille));
    }

    @Test
    void refusesOverlappingMembershipsFromTwoSessions() throws Exception {
        assertSecondInsertRefused(database, "membership", membership(JANUARY, null), membership(FEBRUARY, null),
                OVERLAP, MEMBERSHIP_OVERLAP);
    }

    // Machine placement -----------------------------------------------------------

    @Test
    void refusesOneMachineAtTwoCustomersAtOnce() throws Exception {
        database.insert("installation", placement(atlas, lyon, JANUARY, MARCH));

        assertRefused(OVERLAP, PLACEMENT_OVERLAP,
                () -> database.insert("installation", placement(boreal, lille, FEBRUARY, APRIL)));
    }

    @Test
    void acceptsATransferAtTheSameInstantAndKeepsTheOldPlacement() throws Exception {
        database.insert("installation", placement(atlas, lyon, JANUARY, MARCH));
        database.insert("installation", placement(boreal, lille, MARCH, null));

        assertEquals(List.of("2"), database.query(
                "SELECT count(*) FROM maintenance.installation WHERE machine_id = ?", machine));
    }

    @Test
    void refusesOverlappingPlacementsFromTwoSessions() throws Exception {
        assertSecondInsertRefused(database, "installation", placement(atlas, lyon, JANUARY, null),
                placement(boreal, lille, JANUARY, null), OVERLAP, PLACEMENT_OVERLAP);
    }

    @Test
    void refusesAnotherCustomersSite() {
        assertRefused(MISSING_PARENT, "installation_site_fk",
                () -> database.insert("installation", placement(atlas, lille, JANUARY, null)));
    }

    // Valid rows ------------------------------------------------------------------

    private static Map<String, Object> login(UUID person, String subject) {
        return row("principal_id", person, "status", "ACTIVE",
                "issuer", "https://issuer.example/realm", "subject", subject);
    }

    private Map<String, Object> membership(OffsetDateTime from, OffsetDateTime until) {
        return row("principal_id", camille, "customer_id", atlas, "valid_from", from, "valid_until", until);
    }

    private Map<String, Object> placement(UUID customer, UUID site, OffsetDateTime from, OffsetDateTime until) {
        return row("customer_id", customer, "site_id", site, "machine_id", machine,
                "valid_from", from, "valid_until", until);
    }
}
