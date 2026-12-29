package io.github.halimdakir.maintenance.customerstatus;

import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.FEBRUARY;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.JANUARY;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.row;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.SQLException;
import java.util.List;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;

class MigrationDatabaseTest {

    private static final List<String> TABLES = List.of("customer", "customer_mandate", "identity_binding", "installation",
            "machine", "machine_grant", "membership", "platform_mandate", "principal", "publication", "publication_recipient",
            "request_classification", "request_relationship", "restricted_grant", "restricted_grant_approval",
            "service_request", "site", "site_grant");

    @Test
    void requiresTheOwnerRole() throws Exception {
        try (var database = MaintenancePostgres.start()) {
            var flyway = MaintenancePostgres.flyway(database.migrationLogin(), MaintenancePostgres.LATEST);

            var failure = assertThrows(FlywayException.class, flyway::migrate);

            assertEquals("42501", sqlState(failure), "permission denied");
            assertEquals(List.of(), tables(database));
        }
    }

    @Test
    void leavesNothingBehindWithoutTheExtension() throws Exception {
        try (var database = MaintenancePostgres.start()) {
            var flyway = database.flyway(MaintenancePostgres.LATEST);

            var failure = assertThrows(FlywayException.class, flyway::migrate);

            assertEquals("42704", sqlState(failure), "no GiST operator class for uuid");
            assertEquals(List.of(), tables(database));
        }
    }

    @Test
    void appliesEveryMigrationOnce() throws Exception {
        try (var database = MaintenancePostgres.start()) {
            database.provisionExtensions();

            assertEquals(13, database.flyway(MaintenancePostgres.LATEST).migrate().migrationsExecuted);
            assertEquals(0, database.flyway(MaintenancePostgres.LATEST).migrate().migrationsExecuted);

            assertEquals(TABLES, tables(database));
            assertEquals(List.of("1:true", "2:true", "3:true", "4:true", "5:true", "6:true",
                    "7:true", "8:true", "9:true", "10:true", "11:true", "12:true", "13:true"), history(database));
        }
    }

    /** Adds rows before each later migration that extends or refers to them. */
    @Test
    void keepsExistingRowsDuringAnUpgrade() throws Exception {
        try (var database = MaintenancePostgres.start()) {
            database.provisionExtensions();
            var rows = new SyntheticRows(database);

            database.flyway("1").migrate();
            var customer = rows.customer("ATLAS");
            var person = rows.person();
            var membership = rows.membership(person, customer);
            var suspended = database.insert("principal", row("status", "SUSPENDED"));

            database.flyway("3").migrate();
            var request = rows.request(customer);
            var contact = rows.contact(customer, request, membership);

            database.flyway("5").migrate();
            var publication = database.insert("publication", row("customer_id", customer,
                    "service_request_id", request, "revision_number", 1, "author_principal_id", person,
                    "published_at", JANUARY, "public_status", "Synthetic status"));
            var recipient = database.insert("publication_recipient", row("customer_id", customer,
                    "service_request_id", request, "publication_id", publication,
                    "request_relationship_id", contact));
            var siteGrant = database.insert("site_grant", row("customer_id", customer, "membership_id", membership,
                    "site_id", rows.site(customer), "valid_from", JANUARY));

            database.flyway("9").migrate();
            var revokedGrant = database.insert("site_grant", row("customer_id", customer,
                    "membership_id", membership, "site_id", rows.site(customer), "valid_from", JANUARY));
            database.execute("UPDATE maintenance.site_grant SET revoked_at = CURRENT_TIMESTAMP WHERE id = ?",
                    revokedGrant);

            database.flyway("10").migrate();
            var revokedRestricted = database.insert("restricted_grant",
                    rows.restrictedGrant(customer, request, contact, JANUARY));
            database.execute("UPDATE maintenance.restricted_grant SET revoked_at = ? WHERE id = ?",
                    FEBRUARY, revokedRestricted);

            database.flyway(MaintenancePostgres.LATEST).migrate();

            assertEquals(List.of(revokedRestricted.toString()), database.query("""
                    SELECT id FROM maintenance.restricted_grant
                    WHERE revoked_at = ? AND revoked_by_principal_id IS NULL""", FEBRUARY));
            assertEquals(List.of(contact.toString()), database.query("""
                    SELECT id FROM maintenance.request_relationship
                    WHERE revoked_at IS NULL AND active_period @> clock_timestamp()"""));

            assertEquals(List.of(revokedGrant.toString()), database.query("""
                    SELECT id FROM maintenance.site_grant
                    WHERE revoked_at IS NOT NULL AND revoked_by_principal_id IS NULL"""));
            assertEquals(List.of(publication.toString()), database.query(
                    "SELECT id FROM maintenance.publication WHERE withdrawn_at IS NULL"));
            assertEquals(List.of(recipient.toString()), database.query(
                    "SELECT id FROM maintenance.publication_recipient WHERE eligibility_ended_at IS NULL"));
            assertEquals(List.of(membership.toString()), database.query("""
                    SELECT id FROM maintenance.membership
                    WHERE revoked_at IS NULL AND active_period @> clock_timestamp()"""));
            assertEquals(List.of(siteGrant.toString()), database.query("""
                    SELECT id FROM maintenance.site_grant
                    WHERE revoked_at IS NULL AND active_period @> clock_timestamp()"""));
            assertEquals(List.of(suspended.toString()), database.query("""
                    SELECT id FROM maintenance.principal
                    WHERE status = 'SUSPENDED' AND suspended_by_principal_id IS NULL"""));
        }
    }

    @Test
    void givesEveryTableToTheOwner() throws Exception {
        var database = MaintenancePostgres.shared();

        assertEquals(TABLES, tables(database));
        assertEquals(List.of(), database.query("""
                SELECT relname FROM pg_class
                WHERE relnamespace = 'maintenance'::regnamespace AND relkind = 'r'
                  AND relowner <> 'maintenance_owner'::regrole
                ORDER BY relname"""));
    }

    /** Business tables, without Flyway's own history table. */
    private static List<String> tables(MaintenancePostgres database) throws SQLException {
        return database.query("""
                SELECT relname FROM pg_class
                WHERE relnamespace = 'maintenance'::regnamespace AND relkind = 'r'
                  AND relname <> 'flyway_schema_history'
                ORDER BY relname""");
    }

    private static List<String> history(MaintenancePostgres database) throws SQLException {
        return database.query("""
                SELECT version || ':' || success FROM maintenance.flyway_schema_history
                ORDER BY installed_rank""");
    }

    /** The first PostgreSQL error code in the chain of causes. */
    private static String sqlState(FlywayException failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql) {
                return sql.getSQLState();
            }
        }
        throw new AssertionError("No PostgreSQL error behind this failure", failure);
    }
}
