package io.github.halimdakir.maintenance.customerstatus;

import static io.github.halimdakir.maintenance.customerstatus.Refusals.CHECK;
import static io.github.halimdakir.maintenance.customerstatus.Refusals.DUPLICATE;
import static io.github.halimdakir.maintenance.customerstatus.Refusals.MISSING_PARENT;
import static io.github.halimdakir.maintenance.customerstatus.Refusals.assertRefused;
import static io.github.halimdakir.maintenance.customerstatus.Refusals.assertSecondInsertRefused;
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

/** Camille is a contact on two ATLAS requests and one BOREAL request. Nadia writes the updates. */
class PublicationDatabaseTest {

    private MaintenancePostgres database;
    private SyntheticRows rows;
    private UUID atlas;
    private UUID nadia;
    private UUID request;
    private UUID otherRequest;
    private UUID camilleOnRequest;
    private UUID camilleOnOtherRequest;
    private UUID camilleOnBorealRequest;

    @BeforeEach
    void addRequestsAndContacts() throws Exception {
        database = MaintenancePostgres.shared();
        rows = new SyntheticRows(database);
        atlas = rows.customer("ATLAS");
        var boreal = rows.customer("BOREAL");
        nadia = rows.person();
        request = rows.request(atlas);
        otherRequest = rows.request(atlas);
        var borealRequest = rows.request(boreal);
        var camille = rows.person();
        var camilleAtAtlas = rows.membership(camille, atlas);
        camilleOnRequest = rows.contact(atlas, request, camilleAtAtlas);
        camilleOnOtherRequest = rows.contact(atlas, otherRequest, camilleAtAtlas);
        camilleOnBorealRequest = rows.contact(boreal, borealRequest, rows.membership(camille, boreal));
    }

    // Revisions and corrections ---------------------------------------------------

    @Test
    void refusesTheSameRevisionTwice() throws Exception {
        database.insert("publication", revision(1));

        assertRefused(DUPLICATE, "publication_revision_uq", () -> database.insert("publication", revision(1)));
    }

    @Test
    void refusesTheSameRevisionFromTwoSessions() throws Exception {
        assertSecondInsertRefused(database, "publication", revision(1), revision(1),
                DUPLICATE, "publication_revision_uq");
    }

    /** Revision 1 exists on the other request and revision 3 on this one. */
    @ParameterizedTest(name = "revision {0} replacing {1}")
    @CsvSource({
            "4,2,23503,publication_supersedes_fk",
            "4,1,23503,publication_supersedes_fk",
            "4,4,23514,publication_supersedes_earlier",
            "2,3,23514,publication_supersedes_earlier"})
    void refusesAWrongCorrection(int number, int replaced, String state, String constraint) throws Exception {
        database.insert("publication", with(revision(1), "service_request_id", otherRequest));
        database.insert("publication", revision(3));

        assertRefused(state, constraint, () -> database.insert("publication",
                with(revision(number), "supersedes_revision_number", replaced)));
    }

    // Recipients ------------------------------------------------------------------

    @Test
    void refusesAContactOfAnotherRequest() throws Exception {
        var publication = database.insert("publication", revision(1));

        assertRefused(MISSING_PARENT, "publication_recipient_relationship_fk", () -> database.insert(
                "publication_recipient",
                with(recipient(publication), "request_relationship_id", camilleOnOtherRequest)));
    }

    @Test
    void refusesAContactOfAnotherCustomer() throws Exception {
        var publication = database.insert("publication", revision(1));

        assertRefused(MISSING_PARENT, "publication_recipient_relationship_fk", () -> database.insert(
                "publication_recipient",
                with(recipient(publication), "request_relationship_id", camilleOnBorealRequest)));
    }

    @Test
    void refusesARevisionOfAnotherRequest() throws Exception {
        var publication = database.insert("publication", with(revision(1), "service_request_id", otherRequest));

        assertRefused(MISSING_PARENT, "publication_recipient_publication_fk",
                () -> database.insert("publication_recipient", recipient(publication)));
    }

    @Test
    void refusesTheSameRecipientTwice() throws Exception {
        var publication = database.insert("publication", revision(1));
        database.insert("publication_recipient", recipient(publication));

        assertRefused(DUPLICATE, "publication_recipient_once_uq",
                () -> database.insert("publication_recipient", recipient(publication)));
    }

    // Withdrawal ------------------------------------------------------------------

    @Test
    void keepsTheTextOfAWithdrawnRevision() throws Exception {
        var publication = database.insert("publication", revision(1));

        withdraw(publication, FEBRUARY, nadia, "Wrong date");

        assertEquals(List.of("Synthetic status 1"), database.query(
                "SELECT public_status FROM maintenance.publication WHERE id = ? AND withdrawn_at IS NOT NULL",
                publication));
    }

    @ParameterizedTest(name = "without {0}")
    @ValueSource(strings = {"time", "person", "reason"})
    void refusesAnIncompleteWithdrawal(String missing) throws Exception {
        var publication = database.insert("publication", revision(1));

        assertRefused(CHECK, "publication_withdrawal_complete", () -> withdraw(publication,
                missing.equals("time") ? null : FEBRUARY,
                missing.equals("person") ? null : nadia,
                missing.equals("reason") ? null : "Wrong date"));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"cleared", "other time", "other person", "other reason"})
    void refusesChangingAWithdrawal(String change) throws Exception {
        var publication = database.insert("publication", revision(1));
        var someoneElse = rows.person();
        withdraw(publication, FEBRUARY, nadia, "Wrong date");

        assertRefused(CHECK, "publication_stays_withdrawn", () -> {
            switch (change) {
                case "cleared" -> withdraw(publication, null, null, null);
                case "other time" -> withdraw(publication, MARCH, nadia, "Wrong date");
                case "other person" -> withdraw(publication, FEBRUARY, someoneElse, "Wrong date");
                default -> withdraw(publication, FEBRUARY, nadia, "Another reason");
            }
        });
    }

    // Ended eligibility -----------------------------------------------------------

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"cleared", "moved later", "moved earlier"})
    void refusesChangingEndedEligibility(String change) throws Exception {
        var recipient = database.insert("publication_recipient",
                recipient(database.insert("publication", revision(1))));
        endEligibility(recipient, FEBRUARY);
        var newValue = switch (change) {
            case "cleared" -> null;
            case "moved later" -> MARCH;
            default -> JANUARY;
        };

        assertRefused(CHECK, "publication_recipient_stays_ended", () -> endEligibility(recipient, newValue));
    }

    @Test
    void refusesAddressingTheSameRevisionAgainAfterTheEnd() throws Exception {
        var publication = database.insert("publication", revision(1));
        endEligibility(database.insert("publication_recipient", recipient(publication)), FEBRUARY);

        assertRefused(DUPLICATE, "publication_recipient_once_uq",
                () -> database.insert("publication_recipient", recipient(publication)));
    }

    @Test
    void acceptsANewRevisionAfterTheEnd() throws Exception {
        endEligibility(database.insert("publication_recipient",
                recipient(database.insert("publication", revision(1)))), FEBRUARY);

        var next = database.insert("publication_recipient",
                recipient(database.insert("publication", revision(2))));

        assertEquals(List.of(next.toString()), database.query("""
                SELECT id FROM maintenance.publication_recipient
                WHERE request_relationship_id = ? AND eligibility_ended_at IS NULL""", camilleOnRequest));
    }

    // Valid rows ------------------------------------------------------------------

    private Map<String, Object> revision(int number) {
        return row("customer_id", atlas, "service_request_id", request, "revision_number", number,
                "author_principal_id", nadia, "published_at", JANUARY,
                "public_status", "Synthetic status " + number);
    }

    private Map<String, Object> recipient(UUID publication) {
        return row("customer_id", atlas, "service_request_id", request, "publication_id", publication,
                "request_relationship_id", camilleOnRequest);
    }

    private void withdraw(UUID publication, OffsetDateTime at, UUID by, String reason) throws SQLException {
        database.execute("""
                UPDATE maintenance.publication
                SET withdrawn_at = ?, withdrawn_by_principal_id = ?, withdrawal_reason = ? WHERE id = ?""",
                at, by, reason, publication);
    }

    private void endEligibility(UUID recipient, OffsetDateTime at) throws SQLException {
        database.execute(
                "UPDATE maintenance.publication_recipient SET eligibility_ended_at = ? WHERE id = ?", at, recipient);
    }
}
