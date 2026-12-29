package io.github.halimdakir.maintenance.customerstatus;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.UUID;

/** Decides access and reads the update in one statement, so both come from the same snapshot. */
final class CustomerStatusLookup {

    private static final String SQL = """
            WITH reader_link AS (
                -- Every link between the reader and the request, including ended and revoked links.
                -- No row unless the reader has a current membership, site access and machine access.
                -- revoked_at must be empty everywhere. Comparing times is not enough, because this transaction
                -- may have started before a revocation that is already committed.
                SELECT rr.id AS relationship_id,
                       sr.customer_id,
                       sr.id AS service_request_id,
                       rr.revoked_at IS NULL
                           AND rr.valid_from <= CURRENT_TIMESTAMP
                           AND (rr.valid_until IS NULL OR rr.valid_until > CURRENT_TIMESTAMP)
                           AND (current_class.classification = 'ORDINARY' OR EXISTS (
                               SELECT 1 FROM maintenance.restricted_grant rg
                               WHERE rg.customer_id = rr.customer_id
                                 AND rg.service_request_id = rr.service_request_id
                                 AND rg.request_relationship_id = rr.id
                                 AND rg.revoked_at IS NULL
                                 AND rg.active_period @> CURRENT_TIMESTAMP)) AS usable
                FROM maintenance.identity_binding ib
                JOIN maintenance.principal p ON p.id = ib.principal_id
                JOIN maintenance.membership m ON m.principal_id = p.id
                JOIN maintenance.service_request sr ON sr.customer_id = m.customer_id
                JOIN maintenance.installation i
                    ON i.customer_id = sr.customer_id AND i.site_id = sr.site_id AND i.id = sr.installation_id
                JOIN maintenance.request_relationship rr
                    ON rr.customer_id = sr.customer_id AND rr.service_request_id = sr.id AND rr.membership_id = m.id
                -- An unclassified request has no row here, so nothing is disclosed.
                CROSS JOIN LATERAL (
                    SELECT rc.classification FROM maintenance.request_classification rc
                    WHERE rc.customer_id = sr.customer_id AND rc.service_request_id = sr.id
                    ORDER BY rc.revision_number DESC
                    LIMIT 1) current_class
                WHERE ib.issuer = :issuer
                  AND ib.subject = :subject
                  AND ib.status = 'ACTIVE'
                  AND p.status = 'ACTIVE'
                  AND m.customer_id = :customerId
                  AND m.revoked_at IS NULL
                  AND m.valid_from <= CURRENT_TIMESTAMP
                  AND (m.valid_until IS NULL OR m.valid_until > CURRENT_TIMESTAMP)
                  AND sr.public_reference = :publicReference
                  AND i.valid_from <= CURRENT_TIMESTAMP
                  AND (i.valid_until IS NULL OR i.valid_until > CURRENT_TIMESTAMP)
                  AND EXISTS (
                      SELECT 1 FROM maintenance.site_grant sg
                      WHERE sg.customer_id = m.customer_id AND sg.membership_id = m.id AND sg.site_id = sr.site_id
                        AND sg.revoked_at IS NULL
                        AND sg.valid_from <= CURRENT_TIMESTAMP
                        AND (sg.valid_until IS NULL OR sg.valid_until > CURRENT_TIMESTAMP))
                  AND EXISTS (
                      SELECT 1 FROM maintenance.machine_grant mg
                      WHERE mg.customer_id = m.customer_id AND mg.membership_id = m.id
                        AND mg.site_id = sr.site_id AND mg.installation_id = sr.installation_id
                        AND mg.revoked_at IS NULL
                        AND mg.valid_from <= CURRENT_TIMESTAMP
                        AND (mg.valid_until IS NULL OR mg.valid_until > CURRENT_TIMESTAMP))
            ),
            addressed AS (
                -- One row per revision and link it was addressed to, current or not.
                SELECT pub.id AS publication_id,
                       pub.customer_id,
                       pub.service_request_id,
                       pub.revision_number,
                       pub.withdrawn_at,
                       pr.eligibility_ended_at,
                       rl.usable AS link_usable
                FROM reader_link rl
                JOIN maintenance.publication_recipient pr
                    ON pr.customer_id = rl.customer_id
                    AND pr.service_request_id = rl.service_request_id
                    AND pr.request_relationship_id = rl.relationship_id
                JOIN maintenance.publication pub
                    ON pub.customer_id = pr.customer_id
                    AND pub.service_request_id = pr.service_request_id
                    AND pub.id = pr.publication_id
            ),
            reader_update AS (
                -- The last revision ever addressed to the reader, or no row if it is no longer valid.
                SELECT DISTINCT publication_id FROM addressed WHERE revision_number = (SELECT MAX (revision_number) FROM addressed)
                                                     AND link_usable AND eligibility_ended_at IS NULL AND withdrawn_at IS NULL
                                                     AND NOT EXISTS ( SELECT 1 FROM maintenance.publication newer
                                                                               WHERE newer.customer_id = addressed.customer_id AND newer.service_request_id = addressed.service_request_id
                                                                               AND newer.supersedes_revision_number = addressed.revision_number)
            )
            SELECT pub.public_status, pub.published_at, pub.next_customer_action
            FROM (SELECT DISTINCT customer_id, service_request_id FROM reader_link WHERE usable) readable
            LEFT JOIN (reader_update ru JOIN maintenance.publication pub ON pub.id = ru.publication_id)
                ON pub.customer_id = readable.customer_id AND pub.service_request_id = readable.service_request_id
            """;

    private final JdbcClient jdbc;
    private final TransactionTemplate freshRead;

    CustomerStatusLookup(DataSource dataSource) {
        jdbc = JdbcClient.create(dataSource);
        // Always a new transaction, so an older snapshot or time is never reused.
        freshRead = new TransactionTemplate(new JdbcTransactionManager(dataSource));
        freshRead.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        freshRead.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        freshRead.setReadOnly(true);
    }

    /**
     * Issuer and subject must come from a verified token. The customer and reference only select a candidate.
     *
     * <p>A database failure is thrown as a Spring exception. It never means "no access" or "no update".
     */
    CustomerStatus find(String issuer, String subject, UUID customerId, String publicReference) {
        return freshRead.execute(transaction -> jdbc.sql(SQL)
                .param("issuer", issuer)
                .param("subject", subject)
                .param("customerId", customerId)
                .param("publicReference", publicReference)
                .query(CustomerStatusLookup::toStatus)
                // More than one row is an error, not a choice.
                .optional()
                .orElseGet(CustomerStatus.NoAccess::new));
    }

    private static CustomerStatus toStatus(ResultSet row, int rowNumber) throws SQLException {
        var publicStatus = row.getString("public_status");
        if (publicStatus == null) {
            return new CustomerStatus.NoUpdate();
        }
        return new CustomerStatus.Update(publicStatus, row.getObject("published_at", OffsetDateTime.class),
                row.getString("next_customer_action"));
    }
}
