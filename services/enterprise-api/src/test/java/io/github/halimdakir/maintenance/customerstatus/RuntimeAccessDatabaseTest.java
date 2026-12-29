package io.github.halimdakir.maintenance.customerstatus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.util.PSQLException;

/** The status lookup and suspension tests show that this access is enough. These tests show that there is nothing more. */
class RuntimeAccessDatabaseTest {

    @Test
    void readsOnlyTheColumnsItNeeds() throws Exception {
        assertEquals(List.of(
                "customer_mandate: active_period, customer_id, id, principal_id",
                "identity_binding: id, issuer, principal_id, status, subject",
                "installation: customer_id, id, site_id, valid_from, valid_until",
                "machine_grant: customer_id, id, installation_id, membership_id, revoked_at, site_id, valid_from, "
                        + "valid_until",
                "membership: customer_id, id, principal_id, revoked_at, valid_from, valid_until",
                "platform_mandate: active_period, principal_id",
                "principal: id, status",
                "publication: customer_id, id, next_customer_action, public_status, published_at, revision_number, "
                        + "service_request_id, supersedes_revision_number, withdrawn_at",
                "publication_recipient: customer_id, eligibility_ended_at, publication_id, request_relationship_id, "
                        + "service_request_id",
                "request_classification: classification, customer_id, revision_number, service_request_id",
                "request_relationship: customer_id, id, kind, membership_id, revoked_at, service_request_id, "
                        + "valid_from, valid_until",
                "restricted_grant: active_period, customer_id, id, request_relationship_id, revoked_at, "
                        + "service_request_id",
                "service_request: customer_id, id, installation_id, public_reference, site_id",
                "site_grant: customer_id, id, membership_id, revoked_at, site_id, valid_from, valid_until"),
                MaintenancePostgres.shared().query("""
                        SELECT c.relname || ': ' || string_agg(a.attname::text, ', ' ORDER BY a.attname)
                        FROM pg_class c
                        JOIN pg_attribute a ON a.attrelid = c.oid AND a.attnum > 0 AND NOT a.attisdropped
                        WHERE c.relnamespace = 'maintenance'::regnamespace AND c.relkind = 'r'
                          AND has_column_privilege('maintenance_runtime', c.oid, a.attnum, 'SELECT')
                        GROUP BY c.relname
                        ORDER BY c.relname"""));
    }

    @Test
    void suspendsAccountsAndEndsAccessOnly() throws Exception {
        assertEquals(List.of("identity_binding: status, suspended_by_principal_id",
                "machine_grant: revoked_at, revoked_by_principal_id",
                "membership: revoked_at, revoked_by_principal_id",
                "principal: status, suspended_by_principal_id",
                "publication_recipient: eligibility_ended_at",
                "request_relationship: revoked_at, revoked_by_principal_id",
                "restricted_grant: revoked_at, revoked_by_principal_id",
                "site_grant: revoked_at, revoked_by_principal_id"), MaintenancePostgres.shared().query("""
                        SELECT c.relname || ': ' || string_agg(a.attname::text, ', ' ORDER BY a.attname)
                        FROM pg_class c
                        JOIN pg_attribute a ON a.attrelid = c.oid AND a.attnum > 0 AND NOT a.attisdropped
                        WHERE c.relnamespace = 'maintenance'::regnamespace AND c.relkind = 'r'
                          AND has_column_privilege('maintenance_runtime', c.oid, a.attnum, 'UPDATE')
                        GROUP BY c.relname
                        ORDER BY c.relname"""));
    }

    /** Includes the migration history table. */
    @Test
    void addsNothingRemovesNothingAndSharesNothing() throws Exception {
        assertEquals(List.of(), MaintenancePostgres.shared().query("""
                SELECT relname FROM pg_class
                WHERE relnamespace = 'maintenance'::regnamespace AND relkind = 'r'
                  AND (has_table_privilege('maintenance_runtime', oid, 'DELETE,TRUNCATE,TRIGGER,MAINTAIN')
                    OR has_any_column_privilege('maintenance_runtime', oid,
                        'INSERT,REFERENCES,SELECT WITH GRANT OPTION,UPDATE WITH GRANT OPTION'))
                ORDER BY relname"""));
    }

    /** It runs with the owner's rights. Executing it would allow revoking any mandate through another trigger. */
    @Test
    void cannotUseTheFunctionThatRevokesMandates() throws Exception {
        assertEquals(List.of("false"), MaintenancePostgres.shared().query("""
                SELECT has_function_privilege('maintenance_runtime',
                    'maintenance.revoke_mandates_with_membership()', 'EXECUTE')::text"""));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT withdrawal_reason FROM maintenance.publication",
            "SELECT revoked_by_principal_id FROM maintenance.request_relationship",
            "SELECT id FROM maintenance.customer",
            "SELECT version FROM maintenance.flyway_schema_history",
            "INSERT INTO maintenance.principal DEFAULT VALUES",
            "INSERT INTO maintenance.platform_mandate DEFAULT VALUES",
            "UPDATE maintenance.platform_mandate SET revoked_at = NULL WHERE false",
            "INSERT INTO maintenance.customer_mandate DEFAULT VALUES",
            "UPDATE maintenance.customer_mandate SET revoked_at = NULL WHERE false",
            "INSERT INTO maintenance.site_grant DEFAULT VALUES",
            "UPDATE maintenance.site_grant SET valid_until = NULL WHERE false",
            "UPDATE maintenance.machine_grant SET valid_until = NULL WHERE false",
            "UPDATE maintenance.membership SET valid_until = NULL WHERE false",
            "UPDATE maintenance.request_relationship SET valid_until = NULL WHERE false",
            "UPDATE maintenance.restricted_grant SET valid_until = NULL WHERE false",
            "UPDATE maintenance.principal SET status_changed_at = NULL WHERE false",
            "UPDATE maintenance.identity_binding SET principal_id = NULL WHERE false",
            "UPDATE maintenance.publication SET withdrawn_at = NULL WHERE false",
            "DELETE FROM maintenance.publication_recipient WHERE false",
            "SET ROLE maintenance_owner"})
    void refusesEverythingElse(String sql) throws Exception {
        try (var connection = MaintenancePostgres.shared().runtime().getConnection();
             var statement = connection.createStatement()) {
            var failure = assertThrows(PSQLException.class, () -> statement.execute(sql));

            assertEquals("42501", failure.getSQLState(), failure.getMessage());
        }
    }
}
