package io.github.halimdakir.maintenance.customerstatus;

import static io.github.halimdakir.maintenance.accessremoval.AccessRemoval.Target.MACHINE_GRANT;
import static io.github.halimdakir.maintenance.accessremoval.AccessRemoval.Target.MEMBERSHIP;
import static io.github.halimdakir.maintenance.accessremoval.AccessRemoval.Target.REQUEST_LINK;
import static io.github.halimdakir.maintenance.accessremoval.AccessRemoval.Target.RESTRICTED_GRANT;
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
import java.util.stream.Stream;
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
 * Camille also has a restricted grant for the request about machine 1.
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
    private UUID restrictedGrant;

    private record Account(UUID person, String subject) {
    }

    /** One machine with one request. Camille and Alex both received its first update. */
    private record Machine(UUID installation, UUID grant, UUID request, UUID publication, UUID link,
                           UUID toCamille, UUID toAlex) {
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
        restrictedGrant = restrictedGrant(atlas, machine1.request(), machine1.link());
    }

    // Removing access ---------------------------------------------------------------

    @ParameterizedTest
    @EnumSource(value = Target.class, names = {"SITE_GRANT", "MACHINE_GRANT"})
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
    @EnumSource(value = Target.class, names = {"SITE_GRANT", "MACHINE_GRANT"})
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
    @EnumSource(value = Target.class, names = {"SITE_GRANT", "MACHINE_GRANT"})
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

    @ParameterizedTest
    @EnumSource(Target.class)
    void keepsAccessAndUpdatesAtAnotherCustomer(Target target) throws Exception {
        var boreal = rows.customer("BOREAL");
        var membership = rows.membership(camille.person(), boreal);
        var lille = rows.site(boreal);
        var siteGrant = siteGrant(boreal, membership, lille, JANUARY);
        var machine = machine(boreal, membership, rows.membership(rows.person(), boreal), lille);
        var restricted = restrictedGrant(boreal, machine.request(), machine.link());
        var mandate = mandate(boreal, camille, JANUARY, null);

        remove(lou, target, grant(target));

        assertEquals(false, isRevoked(MEMBERSHIP, membership));
        assertEquals(false, isRevoked(REQUEST_LINK, machine.link()));
        assertEquals(false, isRevoked(RESTRICTED_GRANT, restricted));
        assertEquals(false, isMandateRevoked(mandate));
        assertEquals(false, isRevoked(SITE_GRANT, siteGrant));
        assertEquals(false, isRevoked(MACHINE_GRANT, machine.grant()));
        assertTrue(isEligible(machine.toCamille()));
    }

    @ParameterizedTest
    @EnumSource(value = Target.class, names = {"SITE_GRANT", "MACHINE_GRANT"})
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

    // Memberships, request links and restricted grants -----------------------------------

    @Test
    void endsEverythingAtTheCustomerWithTheMembership() throws Exception {
        var mandate = mandate(atlas, camille, JANUARY, null);

        assertEquals(Outcome.REVOKED, remove(lou, MEMBERSHIP, camilleAtAtlas));

        assertAudit(record(lou, MEMBERSHIP, camilleAtAtlas, "COMPLETED"),
                record(lou, "REVOKE_CUSTOMER_MANDATE", mandate, "COMPLETED"),
                record(lou, SITE_GRANT, lyonGrant, "COMPLETED"),
                record(lou, SITE_GRANT, parisGrant, "COMPLETED"),
                record(lou, MACHINE_GRANT, machine1.grant(), "COMPLETED"),
                record(lou, MACHINE_GRANT, machine2.grant(), "COMPLETED"),
                record(lou, MACHINE_GRANT, machine3.grant(), "COMPLETED"),
                record(lou, REQUEST_LINK, machine1.link(), "COMPLETED"),
                record(lou, REQUEST_LINK, machine2.link(), "COMPLETED"),
                record(lou, REQUEST_LINK, machine3.link(), "COMPLETED"),
                record(lou, RESTRICTED_GRANT, restrictedGrant, "COMPLETED"));
        for (var target : Target.values()) {
            assertTrue(isRevoked(target, grant(target)), target.name());
        }
        assertTrue(isMandateRevoked(mandate));
        for (var machine : List.of(machine1, machine2, machine3)) {
            assertEquals(false, isEligible(machine.toCamille()), "Camille loses every update");
            assertTrue(isEligible(machine.toAlex()), "Alex keeps every update");
            assertEquals(new CustomerStatus.NoAccess(), read(machine));
        }
        assertEquals(false, isRevoked(MEMBERSHIP, alexAtAtlas));
    }

    @Test
    void endsAccessThatStartsLaterWithTheMembership() throws Exception {
        var tomorrow = OffsetDateTime.now().plusDays(1).withNano(0);
        endAt(MEMBERSHIP, camilleAtAtlas, tomorrow);
        var membership = database.insert("membership", row("principal_id", camille.person(), "customer_id", atlas,
                "valid_from", tomorrow));
        var siteGrant = siteGrant(atlas, membership, lyon, tomorrow);
        var machineGrant = machineGrant(atlas, membership, lyon, machine1.installation(), tomorrow);
        var link = link(machine1, membership, "DESIGNATED_CONTACT", tomorrow);
        var restricted = database.insert("restricted_grant",
                rows.restrictedGrant(atlas, machine1.request(), link, tomorrow));
        var mandate = mandate(atlas, camille, tomorrow, null);

        remove(lou, MEMBERSHIP, camilleAtAtlas);

        assertTrue(isRevoked(MEMBERSHIP, membership));
        assertTrue(isRevoked(SITE_GRANT, siteGrant));
        assertTrue(isRevoked(MACHINE_GRANT, machineGrant));
        assertTrue(isRevoked(REQUEST_LINK, link));
        assertTrue(isRevoked(RESTRICTED_GRANT, restricted));
        assertTrue(isMandateRevoked(mandate));
        assertEquals(16, audit(camille).size(), "ten current rows and six later ones");
    }

    /** Nina removed Lyon first. Another site grant and a mandate expired in February. */
    @Test
    void leavesEarlierEndingsAloneWhenTheMembershipIsRemoved() throws Exception {
        remove(nina, SITE_GRANT, lyonGrant);
        var revokedAt = revokedAt(SITE_GRANT, lyonGrant);
        var endedAt = endedAt(machine1.toCamille());
        var expired = siteGrant(atlas, camilleAtAtlas, rows.site(atlas), JANUARY);
        endAt(SITE_GRANT, expired, FEBRUARY);
        var expiredMandate = mandate(atlas, camille, JANUARY, FEBRUARY);

        remove(lou, MEMBERSHIP, camilleAtAtlas);

        assertEquals(revokedAt, revokedAt(SITE_GRANT, lyonGrant));
        assertEquals(endedAt, endedAt(machine1.toCamille()));
        assertEquals(false, isRevoked(SITE_GRANT, expired));
        assertEquals(false, isMandateRevoked(expiredMandate));
        assertAudit(record(nina, SITE_GRANT, lyonGrant, "COMPLETED"),
                record(nina, MACHINE_GRANT, machine1.grant(), "COMPLETED"),
                record(nina, MACHINE_GRANT, machine2.grant(), "COMPLETED"),
                record(lou, MEMBERSHIP, camilleAtAtlas, "COMPLETED"),
                record(lou, SITE_GRANT, parisGrant, "COMPLETED"),
                record(lou, MACHINE_GRANT, machine3.grant(), "COMPLETED"),
                record(lou, REQUEST_LINK, machine1.link(), "COMPLETED"),
                record(lou, REQUEST_LINK, machine2.link(), "COMPLETED"),
                record(lou, REQUEST_LINK, machine3.link(), "COMPLETED"),
                record(lou, RESTRICTED_GRANT, restrictedGrant, "COMPLETED"));
    }

    /** Camille is also the requester of the request about machine 1. That is a separate link. */
    @ParameterizedTest
    @EnumSource(value = Target.class, names = {"REQUEST_LINK", "RESTRICTED_GRANT"})
    void endsOnlyWhatUsedTheLink(Target target) throws Exception {
        var asRequester = link(machine1, camilleAtAtlas, "REQUESTER", JANUARY);
        var otherGrant = restrictedGrant(atlas, machine1.request(), asRequester);
        var toRequester = recipient(atlas, machine1.request(), machine1.publication(), asRequester);

        assertEquals(Outcome.REVOKED, remove(lou, target, grant(target)));

        assertTrue(isRevoked(RESTRICTED_GRANT, restrictedGrant));
        assertEquals(target == REQUEST_LINK, isRevoked(REQUEST_LINK, machine1.link()));
        assertEquals(false, isEligible(machine1.toCamille()), "sent through the contact link");
        assertEquals(false, isRevoked(REQUEST_LINK, asRequester));
        assertEquals(false, isRevoked(RESTRICTED_GRANT, otherGrant));
        assertTrue(isEligible(toRequester), "sent through the requester link");
        assertInstanceOf(CustomerStatus.Update.class, read(machine1), "readable through the requester link");
        assertTrue(isEligible(machine2.toCamille()), "another request");
        assertTrue(isEligible(machine1.toAlex()), "Alex keeps the update");
        if (target == REQUEST_LINK) {
            assertAudit(record(lou, REQUEST_LINK, machine1.link(), "COMPLETED"),
                    record(lou, RESTRICTED_GRANT, restrictedGrant, "COMPLETED"));
        } else {
            assertAudit(record(lou, RESTRICTED_GRANT, restrictedGrant, "COMPLETED"));
        }
    }

    @Test
    void endsLaterLinksOfTheSameKindOnly() throws Exception {
        var tomorrow = OffsetDateTime.now().plusDays(1).withNano(0);
        endAt(REQUEST_LINK, machine1.link(), tomorrow);
        var laterContact = link(machine1, camilleAtAtlas, "DESIGNATED_CONTACT", tomorrow);
        var laterGrant = database.insert("restricted_grant",
                rows.restrictedGrant(atlas, machine1.request(), laterContact, tomorrow));
        var laterRequester = link(machine1, camilleAtAtlas, "REQUESTER", tomorrow);

        remove(lou, REQUEST_LINK, machine1.link());

        assertTrue(isRevoked(REQUEST_LINK, laterContact));
        assertTrue(isRevoked(RESTRICTED_GRANT, laterGrant));
        assertEquals(false, isRevoked(REQUEST_LINK, laterRequester));
        assertEquals(4, audit(camille).size(), "two links and two restricted grants");
    }

    @Test
    void endsALaterRestrictedGrantForTheSameLink() throws Exception {
        var end = OffsetDateTime.parse("2099-01-01T00:00Z");
        var later = database.insert("restricted_grant", rows.restrictedGrant(atlas, machine1.request(),
                machine1.link(), end, end.plusYears(1)));

        remove(lou, RESTRICTED_GRANT, restrictedGrant);

        assertTrue(isRevoked(RESTRICTED_GRANT, later));
        assertAudit(record(lou, RESTRICTED_GRANT, restrictedGrant, "COMPLETED"),
                record(lou, RESTRICTED_GRANT, later, "COMPLETED"));
    }

    /** The update was sent while the request was ordinary. After a new approval, only a new update is shown. */
    @Test
    void showsOnlyANewUpdateAfterANewApproval() throws Exception {
        database.insert("request_classification", row("customer_id", atlas,
                "service_request_id", machine1.request(), "revision_number", 2, "classification", "RESTRICTED",
                "changed_by_principal_id", nina.person(), "changed_at", JANUARY, "reason", "Synthetic reason"));
        assertInstanceOf(CustomerStatus.Update.class, read(machine1), "readable before");

        remove(lou, RESTRICTED_GRANT, restrictedGrant);
        assertEquals(new CustomerStatus.NoAccess(), read(machine1));

        // Starts at the database time, so it cannot overlap the grant that was just revoked.
        database.execute("""
                WITH approved AS (SELECT clock_timestamp() AS start_time),
                approval AS (
                    INSERT INTO maintenance.restricted_grant_approval (id, customer_id, service_request_id,
                        request_relationship_id, applicant_principal_id, approver_principal_id, approved_at,
                        approved_from, approved_until)
                    SELECT gen_random_uuid(), customer_id, service_request_id, request_relationship_id,
                        applicant_principal_id, approver_principal_id, start_time, start_time, approved_until
                    FROM maintenance.restricted_grant_approval, approved WHERE request_relationship_id = ?
                    RETURNING *)
                INSERT INTO maintenance.restricted_grant (id, customer_id, service_request_id,
                    request_relationship_id, approval_id, valid_from, valid_until)
                SELECT gen_random_uuid(), customer_id, service_request_id, request_relationship_id, id,
                    approved_from, approved_until
                FROM approval""", machine1.link());
        assertEquals(new CustomerStatus.NoUpdate(), read(machine1));

        var publication = database.insert("publication", row("customer_id", atlas,
                "service_request_id", machine1.request(), "revision_number", 2,
                "author_principal_id", nina.person(), "published_at", JANUARY, "public_status", "New status"));
        recipient(atlas, machine1.request(), publication, machine1.link());
        assertEquals(new CustomerStatus.Update("New status", JANUARY, null), read(machine1));
    }

    @Test
    void refusesAHolderWhoseMembershipWasRemoved() throws Exception {
        remove(lou, MEMBERSHIP, rows.membership(nina.person(), atlas));

        assertEquals(Outcome.REFUSED, remove(nina, SITE_GRANT, lyonGrant));

        assertNothingRemoved();
    }

    // Refusing ---------------------------------------------------------------------

    @ParameterizedTest
    @CsvSource({"no mandate, SITE_GRANT", "no mandate, MACHINE_GRANT", "no mandate, MEMBERSHIP",
            "no mandate, REQUEST_LINK", "no mandate, RESTRICTED_GRANT", "platform mandate only, SITE_GRANT",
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
        mandate(atlas, camille, JANUARY, null);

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

    @ParameterizedTest
    @EnumSource(Target.class)
    void savesNothingWhenEligibilityCannotBeEnded(Target target) throws Exception {
        var failing = new HookedSource(database.runtime()) {
            @Override
            String sql(String original) {
                return original.replace("publication_recipient", "missing_table");
            }
        };

        assertThrows(DataAccessException.class, () -> remove(failing, lou, target, grant(target)));

        assertNothingRemoved();
        assertEquals(List.of(), audit(camille));
    }

    @ParameterizedTest
    @EnumSource(Target.class)
    void savesNothingWhenOneStepOfAMembershipRemovalFails(Target step) throws Exception {
        mandate(atlas, camille, JANUARY, null);
        var failing = new HookedSource(database.runtime()) {
            @Override
            String sql(String original) {
                return original.replace("UPDATE " + table(step) + " SET", "UPDATE maintenance.missing_table SET");
            }
        };

        assertThrows(DataAccessException.class, () -> remove(failing, lou, MEMBERSHIP, camilleAtAtlas));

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
        assertEquals(List.of(Outcome.REVOKED, Outcome.ALREADY_REVOKED), removeTogether(
                source -> remove(source, lou, SITE_GRANT, lyonGrant),
                source -> remove(source, nina, SITE_GRANT, lyonGrant)));

        assertEquals(3, audit(camille).size(), "one site and two machines, recorded once");
    }

    @ParameterizedTest
    @EnumSource(Target.class)
    void changesNothingAfterAMembershipRemovalAtTheSameTime(Target second) throws Exception {
        assertEquals(List.of(Outcome.REVOKED, Outcome.ALREADY_REVOKED), removeTogether(
                source -> remove(source, lou, MEMBERSHIP, camilleAtAtlas),
                source -> remove(source, nina, second, grant(second))));

        assertEquals(10, audit(camille).size(), "every row once");
        assertTrue(audit(camille).stream().allMatch(entry -> entry.startsWith(lou.person().toString())));
    }

    @ParameterizedTest
    @EnumSource(value = Target.class, mode = EnumSource.Mode.EXCLUDE, names = "MEMBERSHIP")
    void removesTheRestWithTheMembershipAtTheSameTime(Target first) throws Exception {
        assertEquals(List.of(Outcome.REVOKED, Outcome.REVOKED), removeTogether(
                source -> remove(source, nina, first, grant(first)),
                source -> remove(source, lou, MEMBERSHIP, camilleAtAtlas)));

        assertEquals(10, audit(camille).size(), "every row once");
        assertTrue(audit(camille).contains(record(nina, first, grant(first), "COMPLETED")), "kept from Nina");
        assertTrue(audit(camille).contains(record(lou, MEMBERSHIP, camilleAtAtlas, "COMPLETED")));
    }

    private interface Removal {
        Outcome run(DataSource source);
    }

    /** Holds the first removal just before its commit until the second one waits for it. */
    private List<Outcome> removeTogether(Removal firstRemoval, Removal secondRemoval) throws Exception {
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
                var first = executor.submit(() -> firstRemoval.run(firstSource));
                assertTrue(reachedCommit.await(5, TimeUnit.SECONDS), "the first session should reach its commit");
                var second = executor.submit(() -> secondRemoval.run(secondSource));
                assertTrue(waitsFor(database, secondSource.opened.get(10, TimeUnit.SECONDS),
                        firstSource.opened.get(), second), "the second session should wait");
                release.countDown();

                return List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
            } finally {
                release.countDown();
            }
        }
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

    /** The first membership removal also ends the other person's mandate, so the second is refused. */
    @Test
    void letsOnlyOneOfTwoHoldersRemoveTheOther() throws Exception {
        try (var executor = Executors.newFixedThreadPool(2)) {
            for (int round = 0; round < 20; round++) {
                var one = login(rows.customerMandateHolder(atlas));
                var two = login(rows.customerMandateHolder(atlas));
                var oneAtAtlas = rows.membership(one.person(), atlas);
                var twoAtAtlas = rows.membership(two.person(), atlas);
                var start = new CyclicBarrier(2);
                var first = executor.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return remove(one, MEMBERSHIP, twoAtAtlas);
                });
                var second = executor.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return remove(two, MEMBERSHIP, oneAtAtlas);
                });

                assertEquals(Set.of(Outcome.REVOKED, Outcome.REFUSED),
                        Set.copyOf(List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS))));
            }
        }
    }

    // Helpers ------------------------------------------------------------------------

    private UUID grant(Target target) {
        return switch (target) {
            case MEMBERSHIP -> camilleAtAtlas;
            case SITE_GRANT -> lyonGrant;
            case MACHINE_GRANT -> machine1.grant();
            case REQUEST_LINK -> machine1.link();
            case RESTRICTED_GRANT -> restrictedGrant;
        };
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
        for (var target : Target.values()) {
            assertEquals(false, isRevoked(target, grant(target)), target.name());
        }
        assertEquals(false, isRevoked(MACHINE_GRANT, machine2.grant()));
        assertEquals(List.of(), database.query("""
                SELECT id FROM maintenance.customer_mandate
                WHERE principal_id = ? AND revoked_at IS NOT NULL""", camille.person()));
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

    private String revokedAt(Target target, UUID id) throws SQLException {
        return database.query("SELECT revoked_at FROM " + table(target) + " WHERE id = ?", id).getFirst();
    }

    private boolean isMandateRevoked(UUID mandate) throws SQLException {
        return database.query("SELECT (revoked_at IS NOT NULL)::text FROM maintenance.customer_mandate WHERE id = ?",
                mandate).equals(List.of("true"));
    }

    private static String table(Target target) {
        return "maintenance." + switch (target) {
            case MEMBERSHIP -> "membership";
            case SITE_GRANT -> "site_grant";
            case MACHINE_GRANT -> "machine_grant";
            case REQUEST_LINK -> "request_relationship";
            case RESTRICTED_GRANT -> "restricted_grant";
        };
    }

    private String record(Account caller, Target target, UUID grant, String outcome) {
        return record(caller, "REVOKE_" + target, grant, outcome);
    }

    private String record(Account caller, String action, UUID target, String outcome) {
        return String.join(" ", caller.person().toString(), action, target.toString(), "CUSTOMER",
                atlas.toString(), "ROLE_CHANGED", outcome);
    }

    /** Exactly these records about Camille, in any order. */
    private void assertAudit(String... expected) throws SQLException {
        assertEquals(Stream.of(expected).sorted().toList(), audit(camille).stream().sorted().toList());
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
        var link = rows.contact(customer, request, camilleMembership);
        return new Machine(installation, grant, request, publication, link,
                recipient(customer, request, publication, link),
                recipient(customer, request, publication, rows.contact(customer, request, alexMembership)));
    }

    private UUID mandate(UUID customer, Account holder, OffsetDateTime from, OffsetDateTime until)
            throws SQLException {
        return database.insert("customer_mandate", row("customer_id", customer, "principal_id", holder.person(),
                "approved_by_principal_id", rows.person(), "valid_from", from, "valid_until", until));
    }

    private UUID link(Machine machine, UUID membership, String kind, OffsetDateTime from) throws SQLException {
        return database.insert("request_relationship", row("customer_id", atlas,
                "service_request_id", machine.request(), "membership_id", membership, "kind", kind,
                "valid_from", from));
    }

    /** From January until 2099. */
    private UUID restrictedGrant(UUID customer, UUID request, UUID link) throws SQLException {
        return database.insert("restricted_grant", rows.restrictedGrant(customer, request, link, JANUARY));
    }

    private UUID recipient(UUID customer, UUID request, UUID publication, UUID link) throws SQLException {
        return database.insert("publication_recipient", row("customer_id", customer, "service_request_id", request,
                "publication_id", publication, "request_relationship_id", link));
    }
}
