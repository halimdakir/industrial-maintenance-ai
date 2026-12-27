package io.github.halimdakir.maintenance.customerstatus;

import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.JANUARY;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.row;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.SQLException;
import java.util.List;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;

class MigrationDatabaseTest {

    private static final List<String> TABLES = List.of("customer", "identity_binding", "installation", "machine",
            "machine_grant", "membership", "principal", "publication", "publication_recipient",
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

            assertEquals(6, database.flyway(MaintenancePostgres.LATEST).migrate().migrationsExecuted);
            assertEquals(0, database.flyway(MaintenancePostgres.LATEST).migrate().migrationsExecuted);

            assertEquals(TABLES, tables(database));
            assertEquals(List.of("1:true", "2:true", "3:true", "4:true", "5:true", "6:true"), history(database));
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

            database.flyway("6").migrate();

            assertEquals(List.of(publication.toString()), database.query(
                    "SELECT id FROM maintenance.publication WHERE withdrawn_at IS NULL"));
            assertEquals(List.of(recipient.toString()), database.query(
                    "SELECT id FROM maintenance.publication_recipient WHERE eligibility_ended_at IS NULL"));
            assertEquals(List.of(membership.toString()), database.query("SELECT id FROM maintenance.membership"));
        }
    }

    @Test
    void givesOwnershipToTheOwnerAndNoAccessToTheRuntime() throws Exception {
        var database = MaintenancePostgres.shared();

        assertEquals(TABLES, tables(database));
        assertEquals(List.of(), database.query("""
                SELECT relname FROM pg_class
                WHERE relnamespace = 'maintenance'::regnamespace AND relkind = 'r'
                  AND (relowner <> 'maintenance_owner'::regrole
                    OR has_table_privilege('maintenance_runtime', oid, 'DELETE,TRUNCATE,TRIGGER,MAINTAIN')
                    OR has_any_column_privilege('maintenance_runtime', oid, 'SELECT,INSERT,UPDATE,REFERENCES'))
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
