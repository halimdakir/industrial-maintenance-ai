package io.github.halimdakir.maintenance.customerstatus;

import static io.github.halimdakir.maintenance.customerstatus.Refusals.CHECK;
import static io.github.halimdakir.maintenance.customerstatus.Refusals.assertRefused;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.JANUARY;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.row;
import static io.github.halimdakir.maintenance.customerstatus.SyntheticRows.with;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.util.PSQLException;

/** Lou ends Camille's access to one ATLAS site. */
class AuditRecordDatabaseTest {

    private final UUID lou = UUID.randomUUID();
    private final UUID camille = UUID.randomUUID();
    private final UUID siteGrant = UUID.randomUUID();
    private final UUID atlas = UUID.randomUUID();

    private MaintenancePostgres database;

    @BeforeEach
    void useSharedDatabase() throws Exception {
        database = MaintenancePostgres.shared();
    }

    // What a record contains ------------------------------------------------------

    @Test
    void storesTheCompleteRecordWithTheDatabaseTime() throws Exception {
        var id = add(revocation());

        assertEquals(List.of(String.join(" ", lou.toString(), camille.toString(), "REVOKE_SITE_GRANT",
                siteGrant.toString(), "CUSTOMER", atlas.toString(), "ROLE_CHANGED", "COMPLETED", "true")), inspect("""
                SELECT concat_ws(' ', actor_principal_id, affected_principal_id, action, target_id, scope,
                    customer_id, reason_code, outcome,
                    (recorded_at BETWEEN clock_timestamp() - interval '1 minute' AND clock_timestamp())::text)
                FROM maintenance_audit.audit_record WHERE id = ?""", id));
    }

    @Test
    void acceptsEveryListedActionAndReason() {
        for (var action : List.of("REVOKE_MEMBERSHIP", "REVOKE_SITE_GRANT", "REVOKE_MACHINE_GRANT",
                "REVOKE_RESTRICTED_GRANT", "REVOKE_REQUEST_LINK", "REVOKE_CUSTOMER_MANDATE")) {
            assertDoesNotThrow(() -> add(with(revocation(), "action", action)), action);
        }
        for (var action : List.of("SUSPEND_LOGIN", "SUSPEND_PERSON")) {
            assertDoesNotThrow(() -> add(with(suspension(), "action", action)), action);
        }
        for (var reason : List.of("LEFT_ORGANIZATION", "ROLE_CHANGED", "GRANTED_IN_ERROR", "EQUIPMENT_TRANSFERRED",
                "REVIEW_OVERDUE", "SUSPECTED_COMPROMISE", "ACCESS_MISUSED")) {
            assertDoesNotThrow(() -> add(with(revocation(), "reason_code", reason)), reason);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"actor_principal_id", "affected_principal_id", "action", "target_id", "scope",
            "reason_code", "outcome"})
    void refusesARecordWithAMissingValue(String column) {
        assertState("23502", () -> add(with(revocation(), column, null)));
    }

    @ParameterizedTest
    @CsvSource({
            "action,DELETE_PERSON,audit_record_action_scope",
            "action,SUSPEND_LOGIN,audit_record_action_scope",
            "scope,PLATFORM,audit_record_action_scope",
            "customer_id,,audit_record_customer_scope",
            "reason_code,Called Camille at home,audit_record_reason_known",
            "outcome,MAYBE,audit_record_outcome_known"})
    void refusesAnInvalidRevocation(String column, String value, String constraint) {
        assertRefused(CHECK, constraint, () -> add(with(revocation(), column, value)));
    }

    @Test
    void refusesACustomerOnAPlatformAction() {
        assertRefused(CHECK, "audit_record_customer_scope", () -> add(with(suspension(), "customer_id", atlas)));
    }

    @Test
    void refusesASuspendedPersonWhoIsNotTheAffectedPerson() {
        assertRefused(CHECK, "audit_record_person_target",
                () -> add(with(suspension(), "target_id", UUID.randomUUID())));
    }

    @Test
    void recordsAnActionOnOnesOwnAccessOnlyAsRefused() throws Exception {
        var ownAccess = with(revocation(), "affected_principal_id", lou);

        assertRefused(CHECK, "audit_record_not_own_access", () -> add(ownAccess));

        var id = add(with(ownAccess, "outcome", "REFUSED"));
        assertEquals(List.of("REFUSED"),
                inspect("SELECT outcome FROM maintenance_audit.audit_record WHERE id = ?", id));
    }

    // Who may do what -------------------------------------------------------------

    @Test
    void letsTheApplicationSupplyEverythingExceptTheTime() throws Exception {
        assertEquals(List.of("action, actor_principal_id, affected_principal_id, customer_id, id, outcome, "
                + "reason_code, scope, target_id"), inspect("""
                SELECT string_agg(attname::text, ', ' ORDER BY attname) FROM pg_attribute
                WHERE attrelid = 'maintenance_audit.audit_record'::regclass AND attnum > 0
                  AND has_column_privilege('maintenance_runtime', attrelid, attnum, 'INSERT')"""));
        assertState("42501", () -> add(with(revocation(), "recorded_at", JANUARY)));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT id FROM maintenance_audit.audit_record",
            "UPDATE maintenance_audit.audit_record SET outcome = 'REFUSED' WHERE false",
            "DELETE FROM maintenance_audit.audit_record WHERE false",
            "TRUNCATE maintenance_audit.audit_record",
            "DROP TABLE maintenance_audit.audit_record",
            "SET ROLE maintenance_audit_owner"})
    void refusesTheApplicationEverythingElse(String sql) throws Exception {
        try (var connection = database.runtime().getConnection()) {
            assertState("42501", () -> run(connection, sql));
        }
    }

    /** Checks the migration login as it connects, and after it activates maintenance_owner. */
    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT id FROM maintenance_audit.audit_record",
            "INSERT INTO maintenance_audit.audit_record DEFAULT VALUES",
            "DELETE FROM maintenance_audit.audit_record WHERE false",
            "DROP TABLE maintenance_audit.audit_record",
            "CREATE TABLE maintenance_audit.probe (id integer)",
            "SET ROLE maintenance_audit_owner"})
    void refusesTheMigrationLoginEverything(String sql) throws Exception {
        for (var login : List.of(database.migrationLogin(), database.owner())) {
            try (var connection = login.getConnection()) {
                assertState("42501", () -> run(connection, sql));
            }
        }
    }

    @Test
    void givesTheAuditOwnerNoLoginAndNoMembers() throws Exception {
        assertEquals(List.of("false 0"), inspect("""
                SELECT rolcanlogin::text || ' ' || (SELECT count(*) FROM pg_auth_members WHERE r.oid IN (roleid, member))
                FROM pg_roles r WHERE rolname = 'maintenance_audit_owner'"""));
    }

    // One transaction -------------------------------------------------------------

    // The application has no business write access yet, so the bootstrap login makes both changes here.

    @Test
    void savesTheBusinessChangeWithItsAuditRecord() throws Exception {
        var customerCode = "ATLAS-" + UUID.randomUUID();
        try (var connection = database.bootstrapConnection()) {
            connection.setAutoCommit(false);
            MaintenancePostgres.insert(connection, "customer", row("customer_code", customerCode));
            add(connection, revocation());
            connection.commit();
        }

        assertEquals(List.of("1 1"), savedChanges(customerCode));
    }

    /**
     * After the refusal, commit() returns normally although PostgreSQL rolls back. A caller that ignores the
     * refusal gets no second error, so this test checks what was really saved.
     */
    @Test
    void rollsBackTheBusinessChangeWhenTheAuditRecordFails() throws Exception {
        var customerCode = "ATLAS-" + UUID.randomUUID();
        try (var connection = database.bootstrapConnection()) {
            connection.setAutoCommit(false);
            MaintenancePostgres.insert(connection, "customer", row("customer_code", customerCode));

            assertRefused(CHECK, "audit_record_reason_known",
                    () -> add(connection, with(revocation(), "reason_code", "UNKNOWN")));
            // 25P02: the whole transaction has failed and accepts nothing more.
            assertState("25P02", () -> run(connection, "SELECT 1"));
            connection.commit();
        }

        assertEquals(List.of("0 0"), savedChanges(customerCode));
    }

    /** How many business changes and audit records of this test another session can see. */
    private List<String> savedChanges(String customerCode) throws SQLException {
        return inspect("""
                SELECT (SELECT count(*) FROM maintenance.customer WHERE customer_code = ?) || ' '
                    || (SELECT count(*) FROM maintenance_audit.audit_record WHERE target_id = ?)""",
                customerCode, siteGrant);
    }

    // The bootstrap script --------------------------------------------------------

    @Test
    void keepsRecordsWhenTheScriptRunsAgain() throws Exception {
        var id = add(revocation());

        database.provisionAudit();

        assertEquals(List.of("COMPLETED"),
                inspect("SELECT outcome FROM maintenance_audit.audit_record WHERE id = ?", id));
        add(revocation());
    }

    /** The first version of the table did not accept a revoked mandate. */
    @Test
    void addsANewActionToAnExistingTable() throws Exception {
        var mandate = with(revocation(), "action", "REVOKE_CUSTOMER_MANDATE");
        try (var separate = MaintenancePostgres.start()) {
            separate.provisionAudit();
            try (var bootstrap = separate.bootstrapConnection();
                 var application = separate.runtime().getConnection()) {
                run(bootstrap, """
                        ALTER TABLE maintenance_audit.audit_record
                            DROP CONSTRAINT audit_record_action_scope,
                            ADD CONSTRAINT audit_record_action_scope CHECK (
                                (scope = 'CUSTOMER' AND action IN ('REVOKE_MEMBERSHIP', 'REVOKE_SITE_GRANT',
                                    'REVOKE_MACHINE_GRANT', 'REVOKE_RESTRICTED_GRANT', 'REVOKE_REQUEST_LINK'))
                                OR (scope = 'PLATFORM' AND action IN ('SUSPEND_LOGIN', 'SUSPEND_PERSON')))""");
                add(application, revocation());
                assertRefused(CHECK, "audit_record_action_scope", () -> add(application, mandate));

                separate.provisionAudit();
                add(application, mandate);

                assertEquals(List.of("REVOKE_CUSTOMER_MANDATE", "REVOKE_SITE_GRANT"), MaintenancePostgres.query(
                        bootstrap, "SELECT action FROM maintenance_audit.audit_record ORDER BY action"));
            }
        }
    }

    @Test
    void stopsWhenAnotherRoleCanBecomeTheAuditOwner() throws Exception {
        try (var separate = MaintenancePostgres.start()) {
            separate.provisionAudit();
            try (var connection = separate.bootstrapConnection()) {
                run(connection, "GRANT maintenance_audit_owner TO maintenance_migration");
            }

            var failure = assertThrows(IllegalStateException.class, separate::provisionAudit);

            assertTrue(failure.getMessage().contains("Unexpected audit owner attributes or membership"),
                    failure.getMessage());
        }
    }

    // Helpers ---------------------------------------------------------------------

    private Map<String, Object> revocation() {
        return row("actor_principal_id", lou, "affected_principal_id", camille, "action", "REVOKE_SITE_GRANT",
                "target_id", siteGrant, "scope", "CUSTOMER", "customer_id", atlas,
                "reason_code", "ROLE_CHANGED", "outcome", "COMPLETED");
    }

    private Map<String, Object> suspension() {
        return row("actor_principal_id", lou, "affected_principal_id", camille, "action", "SUSPEND_PERSON",
                "target_id", camille, "scope", "PLATFORM", "customer_id", null,
                "reason_code", "SUSPECTED_COMPROMISE", "outcome", "COMPLETED");
    }

    /** Adds one record as the application. */
    private UUID add(Map<String, Object> values) throws SQLException {
        try (var connection = database.runtime().getConnection()) {
            return add(connection, values);
        }
    }

    private static UUID add(Connection connection, Map<String, Object> values) throws SQLException {
        var id = UUID.randomUUID();
        var complete = with(values, "id", id);
        try (var statement = connection.prepareStatement("INSERT INTO maintenance_audit.audit_record ("
                + String.join(", ", complete.keySet()) + ") VALUES ("
                + String.join(", ", Collections.nCopies(complete.size(), "?")) + ")")) {
            int position = 1;
            for (var value : complete.values()) {
                statement.setObject(position++, value);
            }
            statement.executeUpdate();
        }
        return id;
    }

    private List<String> inspect(String sql, Object... values) throws SQLException {
        try (var connection = database.bootstrapConnection()) {
            return MaintenancePostgres.query(connection, sql, values);
        }
    }

    private static void run(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static void assertState(String state, Executable action) {
        var failure = assertThrows(PSQLException.class, action);
        assertEquals(state, failure.getSQLState(), failure.getMessage());
    }
}
