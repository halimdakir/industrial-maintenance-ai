package io.github.halimdakir.maintenance.customerstatus;

import static io.github.halimdakir.maintenance.customerstatus.Refusals.waitsFor;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.FEBRUARY;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.JANUARY;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.MARCH;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.row;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.transaction.CannotCreateTransactionException;

/**
 * Camille is a contact on one ordinary ATLAS request and meets every access condition. Nadia writes the
 * updates. Each test adds the updates it needs.
 */
class CustomerStatusLookupDatabaseTest {

    private static final CustomerStatus NO_ACCESS = new CustomerStatus.NoAccess();
    private static final CustomerStatus NO_UPDATE = new CustomerStatus.NoUpdate();
    private static final String ISSUER = "https://issuer.example/realm";
    private static final String REFERENCE = "DI-1042";
    /** Any number. The test holds this advisory lock to pause a query. */
    private static final long PAUSE = 1042;

    private MaintenancePostgres database;
    private SyntheticRows rows;
    private UUID nadia;
    private UUID camille;
    private String subject;
    private UUID atlas;
    private Readable atAtlas;

    /** One request and everything its reader needs to see it. */
    private record Readable(UUID customer, UUID membership, UUID installation, UUID siteGrant, UUID machineGrant,
                            UUID request, UUID contactLink) {
    }

    @BeforeEach
    void giveCamilleAccess() throws Exception {
        database = MaintenancePostgres.shared();
        rows = new SyntheticRows(database);
        nadia = rows.person();
        camille = rows.person();
        subject = "camille-" + UUID.randomUUID();
        database.insert("identity_binding",
                row("principal_id", camille, "status", "ACTIVE", "issuer", ISSUER, "subject", subject));
        atlas = rows.customer("ATLAS");
        atAtlas = readable(atlas);
    }

    // Access ----------------------------------------------------------------------

    @Test
    void showsTheUpdateAddressedToTheReader() throws Exception {
        var publication = publish(1, null);
        database.execute("UPDATE maintenance.publication SET next_customer_action = ? WHERE id = ?",
                "Keep the machine stopped", publication);
        address(publication, atAtlas.contactLink());

        assertEquals(new CustomerStatus.Update("Synthetic status 1", JANUARY, "Keep the machine stopped"), find());
    }

    @ParameterizedTest
    @ValueSource(strings = {"person suspended", "login suspended", "membership ended", "contact link ended",
            "membership revoked", "contact link revoked", "site access ended", "machine access ended",
            "site access revoked", "machine access revoked", "machine moved away", "request unclassified",
            "request restricted"})
    void hidesTheRequestWhenOneConditionIsMissing(String change) throws Exception {
        address(publish(1, null), atAtlas.contactLink());
        assertNotEquals(NO_ACCESS, find(), "readable before the change");

        switch (change) {
            case "person suspended" -> database.execute(
                    "UPDATE maintenance.principal SET status = 'SUSPENDED', suspended_by_principal_id = ? WHERE id = ?",
                    rows.mandateHolder(), camille);
            case "login suspended" -> database.execute(
                    "UPDATE maintenance.identity_binding SET status = 'SUSPENDED', suspended_by_principal_id = ? "
                            + "WHERE principal_id = ?", rows.mandateHolder(), camille);
            case "membership ended" -> setPeriod("membership", atAtlas.membership(), JANUARY, MARCH);
            case "contact link ended" -> setPeriod("request_relationship", atAtlas.contactLink(), JANUARY, MARCH);
            case "site access ended" -> setPeriod("site_grant", atAtlas.siteGrant(), JANUARY, MARCH);
            case "machine access ended" -> setPeriod("machine_grant", atAtlas.machineGrant(), JANUARY, MARCH);
            case "membership revoked" -> revoke("membership", atAtlas.membership());
            case "contact link revoked" -> revoke("request_relationship", atAtlas.contactLink());
            case "site access revoked" -> revoke("site_grant", atAtlas.siteGrant());
            case "machine access revoked" -> revoke("machine_grant", atAtlas.machineGrant());
            case "machine moved away" -> setPeriod("installation", atAtlas.installation(), JANUARY, MARCH);
            case "request unclassified" -> database.execute(
                    "DELETE FROM maintenance.request_classification WHERE service_request_id = ?", atAtlas.request());
            default -> classify(atAtlas, 2, "RESTRICTED");
        }

        assertEquals(NO_ACCESS, find());
    }

    @ParameterizedTest
    @ValueSource(strings = {"unknown reference", "unknown login", "another issuer", "another customer", "SQL text"})
    void givesTheSameAnswerWhenNothingMatches(String mismatch) throws Exception {
        address(publish(1, null), atAtlas.contactLink());
        var boreal = rows.customer("BOREAL");
        rows.membership(camille, boreal);

        assertEquals(NO_ACCESS, switch (mismatch) {
            case "unknown reference" -> lookup().find(ISSUER, subject, atlas, "DI-9999");
            case "unknown login" -> lookup().find(ISSUER, "unknown", atlas, REFERENCE);
            case "another issuer" -> lookup().find("https://other.example/realm", subject, atlas, REFERENCE);
            case "another customer" -> lookup().find(ISSUER, subject, boreal, REFERENCE);
            default -> lookup().find(ISSUER, subject, atlas, "' OR true --");
        });
    }

    @Test
    void hidesTheRequestFromAColleagueWithTheSameSiteAndMachine() throws Exception {
        var alex = rows.person();
        var alexSubject = "alex-" + UUID.randomUUID();
        database.insert("identity_binding",
                row("principal_id", alex, "status", "ACTIVE", "issuer", ISSUER, "subject", alexSubject));
        var membership = rows.membership(alex, atlas);
        var site = UUID.fromString(database.query(
                "SELECT site_id FROM maintenance.service_request WHERE id = ?", atAtlas.request()).getFirst());
        grantSite(atlas, membership, site);
        grantMachine(atlas, membership, site, atAtlas.installation());

        assertEquals(NO_ACCESS, lookup().find(ISSUER, alexSubject, atlas, REFERENCE));
    }

    @Test
    void readsOnlyTheSelectedCustomersRequest() throws Exception {
        address(publish(1, null), atAtlas.contactLink());
        var boreal = rows.customer("BOREAL");
        var atBoreal = readable(boreal);
        address(atBoreal, publish(atBoreal, 7, null), atBoreal.contactLink());

        assertEquals(update(1), find());
        assertEquals(update(7), lookup().find(ISSUER, subject, boreal, REFERENCE));
    }

    // Restricted requests ---------------------------------------------------------

    @Test
    void showsARestrictedRequestToAReaderWithAGrant() throws Exception {
        address(publish(1, null), atAtlas.contactLink());
        classify(atAtlas, 2, "RESTRICTED");
        grantRestrictedAccess(OffsetDateTime.now().plusDays(1));

        assertEquals(update(1), find());
    }

    @ParameterizedTest
    @ValueSource(strings = {"expired", "revoked"})
    void hidesARestrictedRequestOnceTheGrantEnds(String ending) throws Exception {
        classify(atAtlas, 2, "RESTRICTED");
        var grant = grantRestrictedAccess(ending.equals("expired") ? MARCH : OffsetDateTime.now().plusDays(1));
        if (ending.equals("revoked")) {
            revoke("restricted_grant", grant);
        }

        assertEquals(NO_ACCESS, find());
    }

    @Test
    void appliesTheLatestClassification() throws Exception {
        classify(atAtlas, 2, "RESTRICTED");
        classify(atAtlas, 3, "ORDINARY");

        assertEquals(NO_UPDATE, find());
    }

    // Exact period boundaries -----------------------------------------------------

    /** Sets the period after the read transaction started, when its exact time is known. */
    @ParameterizedTest
    @ValueSource(strings = {"membership", "request_relationship", "site_grant", "machine_grant", "installation"})
    void includesTheStartAndExcludesTheEnd(String table) {
        var id = switch (table) {
            case "membership" -> atAtlas.membership();
            case "request_relationship" -> atAtlas.contactLink();
            case "site_grant" -> atAtlas.siteGrant();
            case "machine_grant" -> atAtlas.machineGrant();
            default -> atAtlas.installation();
        };
        var microsecond = Duration.ofNanos(1_000);

        assertEquals(NO_UPDATE, findAfter(now -> setPeriod(table, id, now, null)), "starts now");
        assertEquals(NO_ACCESS, findAfter(now -> setPeriod(table, id, now.plus(microsecond), null)),
                "starts 1 microsecond later");
        assertEquals(NO_ACCESS, findAfter(now -> setPeriod(table, id, JANUARY, now)), "ends now");
        assertEquals(NO_UPDATE, findAfter(now -> setPeriod(table, id, JANUARY, now.plus(microsecond))),
                "ends 1 microsecond later");
    }

    // A revocation during a read ----------------------------------------------------

    static List<String> revocableAccess() {
        return List.of("membership", "request_relationship", "site_grant", "machine_grant", "restricted_grant");
    }

    /** The read transaction started before the revocation, but its query started after the commit. */
    @ParameterizedTest
    @MethodSource("revocableAccess")
    void refusesAccessRevokedBeforeTheQueryStarted(String table) throws Exception {
        var access = accessThrough(table);
        assertEquals(NO_UPDATE, find(), "readable before the revocation");

        assertEquals(NO_ACCESS, findAfter(now -> revoke(table, access)));
    }

    /** The query already has its snapshot and is paused while the revocation commits. */
    @ParameterizedTest
    @MethodSource("revocableAccess")
    void finishesAReadWhoseQueryStartedBeforeTheRevocation(String table) throws Exception {
        address(publish(1, null), atAtlas.contactLink());
        var access = accessThrough(table);
        var paused = new HookedSource(database.runtime()) {
            @Override
            String sql(String original) {
                return original + " WHERE (SELECT pg_advisory_xact_lock_shared(" + PAUSE + ") IS NOT NULL)";
            }
        };

        try (var executor = Executors.newSingleThreadExecutor();
             var pause = database.owner().getConnection()) {
            MaintenancePostgres.query(pause, "SELECT pg_advisory_lock(?)", PAUSE);
            var reading = executor.submit(
                    () -> new CustomerStatusLookup(paused).find(ISSUER, subject, atlas, REFERENCE));
            var reader = paused.opened.get(10, TimeUnit.SECONDS);
            assertTrue(waitsFor(database, reader, pause, reading), "the query should be paused");

            revoke(table, access);
            MaintenancePostgres.query(pause, "SELECT pg_advisory_unlock(?)", PAUSE);

            assertEquals(update(1), reading.get(10, TimeUnit.SECONDS));
        }

        assertEquals(NO_ACCESS, find(), "the next read");
    }

    // Failures --------------------------------------------------------------------

    @Test
    void reportsAFailedQueryAsAnError() {
        // This login may not read the tables before it activates the owner role.
        var lookup = new CustomerStatusLookup(database.migrationLogin());

        assertThrows(DataAccessException.class, () -> lookup.find(ISSUER, subject, atlas, REFERENCE));
    }

    @Test
    void reportsAFailedConnectionAsAnError() {
        var lookup = new CustomerStatusLookup(new DelegatingDataSource(database.runtime()) {
            @Override
            public Connection getConnection() throws SQLException {
                throw new SQLException("Synthetic connection failure", "08001");
            }
        });

        assertThrows(CannotCreateTransactionException.class,
                () -> lookup.find(ISSUER, subject, atlas, REFERENCE));
    }

    // The reader's current update -------------------------------------------------

    @Test
    void showsOnlyTheLatestUpdate() throws Exception {
        address(publish(1, null), atAtlas.contactLink());
        address(publish(2, null), atAtlas.contactLink());

        assertEquals(update(2), find());
    }

    @Test
    void showsNothingToAContactWhoWasNotAddressed() throws Exception {
        address(publish(1, null), alexLink());

        assertEquals(NO_UPDATE, find());
    }

    @Test
    void keepsTheUpdateWhenALaterOneIsForSomeoneElse() throws Exception {
        address(publish(1, null), atAtlas.contactLink());
        address(publish(2, null), alexLink());

        assertEquals(update(1), find());
    }

    @Test
    void showsACorrectionAddressedToTheReader() throws Exception {
        address(publish(1, null), atAtlas.contactLink());
        address(publish(2, 1), atAtlas.contactLink());

        assertEquals(update(2), find());
    }

    /** Revision 1 must not come back when revision 2 is replaced for everyone. */
    @Test
    void showsNothingAfterACorrectionThatOmitsTheReader() throws Exception {
        address(publish(1, null), atAtlas.contactLink());
        address(publish(2, null), atAtlas.contactLink());
        address(publish(3, 2), alexLink());

        assertEquals(NO_UPDATE, find());
    }

    @Test
    void showsNothingWhenTheLatestUpdateIsWithdrawn() throws Exception {
        address(publish(1, null), atAtlas.contactLink());
        var latest = publish(2, null);
        address(latest, atAtlas.contactLink());

        withdraw(latest);

        assertEquals(NO_UPDATE, find());
    }

    @Test
    void showsNothingWhenACorrectionIsWithdrawn() throws Exception {
        address(publish(1, null), atAtlas.contactLink());
        var correction = publish(2, 1);
        address(correction, atAtlas.contactLink());

        withdraw(correction);

        assertEquals(NO_UPDATE, find());
    }

    @Test
    void keepsTheLatestUpdateWhenAnEarlierOneIsWithdrawn() throws Exception {
        var earlier = publish(1, null);
        address(earlier, atAtlas.contactLink());
        address(publish(2, null), atAtlas.contactLink());

        withdraw(earlier);

        assertEquals(update(2), find());
    }

    @Test
    void showsNothingWhenEligibilityForTheLatestUpdateEnded() throws Exception {
        address(publish(1, null), atAtlas.contactLink());

        endEligibility(address(publish(2, null), atAtlas.contactLink()));

        assertEquals(NO_UPDATE, find());
    }

    @Test
    void showsANewUpdateAfterEligibilityForAnEarlierOneEnded() throws Exception {
        endEligibility(address(publish(1, null), atAtlas.contactLink()));

        address(publish(2, null), atAtlas.contactLink());

        assertEquals(update(2), find());
    }

    // One reader with two links ---------------------------------------------------

    /** The latest update went to the ended contact link. The older one must not come back. */
    @ParameterizedTest
    @ValueSource(strings = {"ended", "revoked"})
    void showsNothingWhenTheLatestUpdateWentToAnEndedLink(String ending) throws Exception {
        address(publish(1, null), requesterLink());
        address(publish(2, null), atAtlas.contactLink());

        if (ending.equals("revoked")) {
            revoke("request_relationship", atAtlas.contactLink());
        } else {
            setPeriod("request_relationship", atAtlas.contactLink(), JANUARY, MARCH);
        }

        assertEquals(NO_UPDATE, find());
    }

    @Test
    void showsAnUpdateThatIsStillReadableThroughTheOtherLink() throws Exception {
        var publication = publish(1, null);
        endEligibility(address(publication, atAtlas.contactLink()));
        address(publication, requesterLink());

        assertEquals(update(1), find());
    }

    /** One link is current but its eligibility ended. The other is still eligible but no longer current. */
    @Test
    void neverCombinesTwoLinksIntoOnePermission() throws Exception {
        var publication = publish(1, null);
        var requesterLink = requesterLink();
        endEligibility(address(publication, atAtlas.contactLink()));
        address(publication, requesterLink);
        setPeriod("request_relationship", requesterLink, JANUARY, MARCH);

        assertEquals(NO_UPDATE, find());
    }

    // Lookup ----------------------------------------------------------------------

    private CustomerStatusLookup lookup() {
        return new CustomerStatusLookup(database.runtime());
    }

    private CustomerStatus find() {
        return lookup().find(ISSUER, subject, atlas, REFERENCE);
    }

    private interface TimedChange {
        void apply(OffsetDateTime transactionTime) throws SQLException;
    }

    /** Commits a change in another session between the start of the read transaction and its query. */
    private CustomerStatus findAfter(TimedChange change) {
        DataSource changesFirst = new DelegatingDataSource(database.runtime()) {
            @Override
            public Connection getConnection() throws SQLException {
                var connection = super.getConnection();
                return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
                        new Class<?>[] {Connection.class}, (proxy, method, arguments) -> {
                            if (method.getName().equals("prepareStatement")) {
                                change.apply(transactionTime(connection));
                            }
                            try {
                                return method.invoke(connection, arguments);
                            } catch (InvocationTargetException failure) {
                                throw failure.getCause();
                            }
                        });
            }
        };
        return new CustomerStatusLookup(changesFirst).find(ISSUER, subject, atlas, REFERENCE);
    }

    private static OffsetDateTime transactionTime(Connection connection) throws SQLException {
        try (var statement = connection.createStatement();
             var result = statement.executeQuery("SELECT CURRENT_TIMESTAMP")) {
            result.next();
            return result.getObject(1, OffsetDateTime.class);
        }
    }

    private static CustomerStatus update(int number) {
        return new CustomerStatus.Update("Synthetic status " + number, JANUARY, null);
    }

    // Rows ------------------------------------------------------------------------

    /** Gives Camille everything needed to read a new ordinary request at this customer. */
    private Readable readable(UUID customer) throws SQLException {
        var membership = rows.membership(camille, customer);
        var site = rows.site(customer);
        var installation = rows.installation(customer, site);
        var request = database.insert("service_request", row("customer_id", customer,
                "public_reference", REFERENCE, "site_id", site, "installation_id", installation));
        var readable = new Readable(customer, membership, installation, grantSite(customer, membership, site),
                grantMachine(customer, membership, site, installation), request,
                rows.contact(customer, request, membership));
        classify(readable, 1, "ORDINARY");
        return readable;
    }

    private UUID grantSite(UUID customer, UUID membership, UUID site) throws SQLException {
        return database.insert("site_grant", row("customer_id", customer, "membership_id", membership,
                "site_id", site, "valid_from", JANUARY));
    }

    private UUID grantMachine(UUID customer, UUID membership, UUID site, UUID installation) throws SQLException {
        return database.insert("machine_grant", row("customer_id", customer, "membership_id", membership,
                "site_id", site, "installation_id", installation, "valid_from", JANUARY));
    }

    /** The row in this table that Camille's access depends on. A restricted grant also needs a restricted request. */
    private UUID accessThrough(String table) throws SQLException {
        return switch (table) {
            case "membership" -> atAtlas.membership();
            case "request_relationship" -> atAtlas.contactLink();
            case "site_grant" -> atAtlas.siteGrant();
            case "machine_grant" -> atAtlas.machineGrant();
            case "restricted_grant" -> {
                classify(atAtlas, 2, "RESTRICTED");
                yield grantRestrictedAccess(OffsetDateTime.now().plusDays(1));
            }
            default -> throw new IllegalArgumentException(table);
        };
    }

    private void classify(Readable on, int number, String classification) throws SQLException {
        database.insert("request_classification", row("customer_id", on.customer(),
                "service_request_id", on.request(), "revision_number", number, "classification", classification,
                "changed_by_principal_id", nadia, "changed_at", JANUARY, "reason", "Synthetic reason"));
    }

    /** Camille applies and Nadia approves, from January. */
    private UUID grantRestrictedAccess(OffsetDateTime until) throws SQLException {
        // PostgreSQL stores microseconds, and the grant must match its approval exactly.
        var end = until.withNano(0);
        var approval = database.insert("restricted_grant_approval", row("customer_id", atlas,
                "service_request_id", atAtlas.request(), "request_relationship_id", atAtlas.contactLink(),
                "applicant_principal_id", camille, "approver_principal_id", nadia, "approved_at", JANUARY,
                "approved_from", JANUARY, "approved_until", end));
        return database.insert("restricted_grant", row("customer_id", atlas,
                "service_request_id", atAtlas.request(), "request_relationship_id", atAtlas.contactLink(),
                "approval_id", approval, "valid_from", JANUARY, "valid_until", end));
    }

    /** Camille is also the requester of the same request. */
    private UUID requesterLink() throws SQLException {
        return database.insert("request_relationship", row("customer_id", atlas,
                "service_request_id", atAtlas.request(), "membership_id", atAtlas.membership(),
                "kind", "REQUESTER", "valid_from", JANUARY));
    }

    private UUID alexLink() throws SQLException {
        return rows.contact(atlas, atAtlas.request(), rows.membership(rows.person(), atlas));
    }

    private UUID publish(int number, Integer replaced) throws SQLException {
        return publish(atAtlas, number, replaced);
    }

    private UUID publish(Readable on, int number, Integer replaced) throws SQLException {
        return database.insert("publication", row("customer_id", on.customer(), "service_request_id", on.request(),
                "revision_number", number, "supersedes_revision_number", replaced, "author_principal_id", nadia,
                "published_at", JANUARY, "public_status", "Synthetic status " + number));
    }

    private UUID address(UUID publication, UUID link) throws SQLException {
        return address(atAtlas, publication, link);
    }

    private UUID address(Readable on, UUID publication, UUID link) throws SQLException {
        return database.insert("publication_recipient", row("customer_id", on.customer(),
                "service_request_id", on.request(), "publication_id", publication, "request_relationship_id", link));
    }

    private void withdraw(UUID publication) throws SQLException {
        database.execute("""
                UPDATE maintenance.publication
                SET withdrawn_at = ?, withdrawn_by_principal_id = ?, withdrawal_reason = ? WHERE id = ?""",
                FEBRUARY, nadia, "Synthetic reason", publication);
    }

    private void endEligibility(UUID recipient) throws SQLException {
        database.execute("UPDATE maintenance.publication_recipient SET eligibility_ended_at = ? WHERE id = ?",
                FEBRUARY, recipient);
    }

    private void revoke(String table, UUID grant) throws SQLException {
        database.execute("UPDATE maintenance." + table
                + " SET revoked_at = CURRENT_TIMESTAMP, revoked_by_principal_id = ? WHERE id = ?",
                rows.customerMandateHolder(atlas), grant);
    }

    private void setPeriod(String table, UUID id, OffsetDateTime from, OffsetDateTime until) throws SQLException {
        database.execute("UPDATE maintenance." + table + " SET valid_from = ?, valid_until = ? WHERE id = ?",
                from, until, id);
    }
}
