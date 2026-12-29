package io.github.halimdakir.maintenance.accessremoval;

import io.github.halimdakir.maintenance.accountsuspension.AccountSuspension.Reason;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Permanently removes a person's access at one customer. The removal, its effects and its audit records are
 * saved together.
 */
public final class AccessRemoval {

    public enum Target {
        /** Also revokes the person's grants, request links and mandates at the customer. */
        MEMBERSHIP("maintenance.membership"),
        /** Also revokes the person's machine grants at the site. */
        SITE_GRANT("maintenance.site_grant"),
        MACHINE_GRANT("maintenance.machine_grant"),
        /** Also revokes the restricted grants given through the link. */
        REQUEST_LINK("maintenance.request_relationship"),
        RESTRICTED_GRANT("maintenance.restricted_grant");

        private final String table;

        Target(String table) {
            this.table = table;
        }
    }

    public enum Outcome {
        REVOKED,
        /** Nothing changed. The first person who revoked it stays recorded. */
        ALREADY_REVOKED,
        /** The caller may not do this, or the access does not exist. The answer does not reveal which. */
        REFUSED
    }

    private static final Logger LOG = LoggerFactory.getLogger(AccessRemoval.class);
    private static final String ACTIVE = "ACTIVE";
    private static final int TIMEOUT_SECONDS = 10;

    // Which rows of a table are revoked together. The customer is always checked too.
    private static final String OF_THE_PERSON = """
            membership_id IN (SELECT id FROM maintenance.membership
                WHERE customer_id = :customer AND principal_id = :person)""";
    private static final String SAME_SITE = "membership_id = :membership AND site_id = :site";
    private static final String SAME_MACHINE = SAME_SITE + " AND installation_id = :installation";
    /** A person can be both requester and contact. Those are two separate links. */
    private static final String SAME_LINK = """
            (membership_id, service_request_id, kind) = (
                SELECT membership_id, service_request_id, kind FROM maintenance.request_relationship
                WHERE id = :link)""";

    private record Login(UUID id, UUID person) {
    }

    /** The access to remove. The site, installation and link are null when the target has none. */
    private record Grant(UUID id, UUID customer, UUID person, UUID membership, UUID site, UUID installation,
                         UUID link) {
    }

    /** One audit record is written for each. */
    private record Revoked(String action, UUID id) {
    }

    /** The caller or the grant is null when unknown. */
    private record Decision(Outcome outcome, UUID caller, Grant grant) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate newTransaction;

    public AccessRemoval(DataSource dataSource) {
        jdbc = JdbcClient.create(dataSource);
        var manager = new JdbcTransactionManager(dataSource);
        // Without this, resetting the connection after some commit failures would save the changes after all.
        manager.setRollbackOnCommitFailure(true);
        newTransaction = new TransactionTemplate(manager);
        newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        // Each statement must see what was committed while an earlier one waited for a lock.
        newTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        newTransaction.setTimeout(TIMEOUT_SECONDS);
    }

    /**
     * Issuer and subject must come from a verified token and name the login the caller used.
     *
     * <p>Later periods of the same access are revoked too. Expired access stays as it is, unless it was requested.
     * Access that is already revoked, and updates that already ended, keep their original time.
     *
     * <p>A database failure is thrown as a Spring exception and never returned as an outcome. If the connection
     * is lost during the commit, the caller cannot know whether it was saved. Trying again is safe:
     * access that is already revoked does not change.
     */
    public Outcome remove(String issuer, String subject, Target target, UUID grantId, Reason reason) {
        Objects.requireNonNull(target);
        Objects.requireNonNull(grantId);
        Objects.requireNonNull(reason);

        var decision = newTransaction.execute(transaction -> decide(issuer, subject, target, grantId, reason));
        if (decision.outcome() == Outcome.REFUSED) {
            reportRefusal(decision, target, reason);
        }
        return decision.outcome();
    }

    private Decision decide(String issuer, String subject, Target target, UUID grantId, Reason reason) {
        // The application cannot change who owns a login or some access, so both can be read before locking.
        var used = findLogin(issuer, subject);
        var found = findGrant(target, grantId);
        if (used.isEmpty() || found.isEmpty()) {
            return new Decision(Outcome.REFUSED, used.map(Login::person).orElse(null), found.orElse(null));
        }
        var caller = used.get().person();
        var grant = found.get();

        // The same order as a suspension: people in ID order, then the login. Two callers never deadlock.
        // Locking the affected person also makes two removals of their access run one after the other.
        var people = lockPeople(caller, grant.person());
        var loginStatus = lockLogin(used.get().id());

        // Checked after the locks, because the caller may have been suspended during the wait.
        boolean allowed = !caller.equals(grant.person())
                && ACTIVE.equals(people.get(caller))
                && ACTIVE.equals(loginStatus)
                && holdsMandate(caller, grant.customer());
        if (!allowed) {
            return new Decision(Outcome.REFUSED, caller, grant);
        }
        if (isRevoked(target, grantId)) {
            return new Decision(Outcome.ALREADY_REVOKED, caller, grant);
        }

        var revoked = revokeWithDependents(target, grant, caller);
        if (revoked.stream().noneMatch(one -> one.id().equals(grantId))) {
            throw new IllegalStateException("Expected the requested access to be revoked");
        }
        revoked.forEach(one -> addAuditRecord(caller, grant, one.action(), one.id(), reason, "COMPLETED"));
        return new Decision(Outcome.REVOKED, caller, grant);
    }

    /** Revokes the access and everything that depends on it, and ends the updates that needed it. */
    private List<Revoked> revokeWithDependents(Target target, Grant grant, UUID caller) {
        var revoked = new ArrayList<Revoked>();
        switch (target) {
            case MEMBERSHIP -> {
                var mandatesBefore = mandatePeriods(grant);
                revoked.addAll(revoke(Target.MEMBERSHIP, "principal_id = :person", grant, caller));
                // The database has now revoked the mandates. Those whose period changed are the ones that ended.
                var mandatesAfter = mandatePeriods(grant);
                mandatesBefore.forEach((id, period) -> {
                    if (!period.equals(mandatesAfter.get(id))) {
                        revoked.add(new Revoked("REVOKE_CUSTOMER_MANDATE", id));
                    }
                });
                revoked.addAll(revoke(Target.SITE_GRANT, OF_THE_PERSON, grant, caller));
                revoked.addAll(revoke(Target.MACHINE_GRANT, OF_THE_PERSON, grant, caller));
                revoked.addAll(revoke(Target.REQUEST_LINK, OF_THE_PERSON, grant, caller));
                revoked.addAll(revoke(Target.RESTRICTED_GRANT, "request_relationship_id IN ("
                        + "SELECT id FROM maintenance.request_relationship WHERE " + OF_THE_PERSON + ")",
                        grant, caller));
                endEveryUpdate(grant);
            }
            case SITE_GRANT -> {
                revoked.addAll(revoke(Target.SITE_GRANT, SAME_SITE, grant, caller));
                revoked.addAll(revoke(Target.MACHINE_GRANT, SAME_SITE, grant, caller));
                endEligibility(target, grant);
            }
            case MACHINE_GRANT -> {
                revoked.addAll(revoke(Target.MACHINE_GRANT, SAME_MACHINE, grant, caller));
                endEligibility(target, grant);
            }
            case REQUEST_LINK -> {
                var links = revoke(Target.REQUEST_LINK, SAME_LINK, grant, caller);
                revoked.addAll(links);
                for (var link : links) {
                    revoked.addAll(revokeRestrictedGrants(link.id(), grant, caller));
                    endUpdatesSentThrough(link.id(), grant);
                }
            }
            case RESTRICTED_GRANT -> {
                revoked.addAll(revokeRestrictedGrants(grant.link(), grant, caller));
                endUpdatesSentThrough(grant.link(), grant);
            }
        }
        return revoked;
    }

    /**
     * After a membership is revoked: ends every update sent to this person at this customer, whatever the
     * request or link. Updates sent to other people, or to this person at another customer, stay.
     */
    private void endEveryUpdate(Grant grant) {
        jdbc.sql("""
                        UPDATE maintenance.publication_recipient
                        SET eligibility_ended_at = clock_timestamp()
                        WHERE customer_id = :customer AND eligibility_ended_at IS NULL
                          AND request_relationship_id IN (
                              SELECT id FROM maintenance.request_relationship
                              WHERE customer_id = :customer AND %s)""".formatted(OF_THE_PERSON))
                .param("customer", grant.customer()).param("person", grant.person()).update();
    }

    /**
     * After a link or restricted grant is revoked: ends the updates sent through that link only. If the person
     * is both requester and contact, updates sent through the other link stay.
     */
    private void endUpdatesSentThrough(UUID link, Grant grant) {
        jdbc.sql("""
                        UPDATE maintenance.publication_recipient
                        SET eligibility_ended_at = clock_timestamp()
                        WHERE customer_id = :customer AND eligibility_ended_at IS NULL
                          AND request_relationship_id = :link""")
                .param("customer", grant.customer()).param("link", link).update();
    }

    /**
     * After a site or machine grant is revoked: ends every update sent to this person that needed the access.
     *
     * <p>Revoked site access ends their updates about any machine at that site. Revoked machine access ends only
     * their updates about that machine. Updates sent to other people stay, even about the same request.
     * An update that ended earlier keeps its original time.
     */
    private void endEligibility(Target target, Grant grant) {
        var sameMachine = grant.installation() == null ? "" : " AND s.installation_id = :installation";
        jdbc.sql("""
                        UPDATE maintenance.publication_recipient r
                        SET eligibility_ended_at = clock_timestamp()
                        WHERE customer_id = :customer AND eligibility_ended_at IS NULL
                        AND EXISTS (SELECT 1 FROM maintenance.request_relationship l
                        WHERE l.customer_id = r.customer_id
                        AND l.id = r.request_relationship_id
                        AND l.membership_id = :membership)
                        AND EXISTS (SELECT 1 FROM maintenance.service_request s
                        WHERE s.customer_id = r.customer_id
                        AND s.id = r.service_request_id
                        AND s.site_id = :site%s)
                        """.formatted(sameMachine))
                .param("customer", grant.customer()).param("membership", grant.membership())
                .param("site", grant.site()).param("installation", grant.installation()).update();
    }

    private Optional<Login> findLogin(String issuer, String subject) {
        return jdbc.sql("""
                        SELECT id, principal_id FROM maintenance.identity_binding
                        WHERE issuer = :issuer AND subject = :subject""")
                .param("issuer", issuer).param("subject", subject)
                .query((row, number) -> new Login(row.getObject(1, UUID.class), row.getObject(2, UUID.class)))
                .optional();
    }

    private Optional<Grant> findGrant(Target target, UUID id) {
        // The site, the installation and the link, then where to find them.
        var source = switch (target) {
            case MEMBERSHIP -> "NULL::uuid, NULL::uuid, NULL::uuid FROM maintenance.membership m WHERE m.id = :id";
            case SITE_GRANT -> "g.site_id, NULL::uuid, NULL::uuid FROM maintenance.site_grant g"
                    + " JOIN maintenance.membership m ON m.customer_id = g.customer_id AND m.id = g.membership_id"
                    + " WHERE g.id = :id";
            case MACHINE_GRANT -> "g.site_id, g.installation_id, NULL::uuid FROM maintenance.machine_grant g"
                    + " JOIN maintenance.membership m ON m.customer_id = g.customer_id AND m.id = g.membership_id"
                    + " WHERE g.id = :id";
            case REQUEST_LINK -> "NULL::uuid, NULL::uuid, l.id FROM maintenance.request_relationship l"
                    + " JOIN maintenance.membership m ON m.customer_id = l.customer_id AND m.id = l.membership_id"
                    + " WHERE l.id = :id";
            case RESTRICTED_GRANT -> "NULL::uuid, NULL::uuid, l.id FROM maintenance.restricted_grant g"
                    + " JOIN maintenance.request_relationship l"
                    + " ON l.customer_id = g.customer_id AND l.id = g.request_relationship_id"
                    + " JOIN maintenance.membership m ON m.customer_id = l.customer_id AND m.id = l.membership_id"
                    + " WHERE g.id = :id";
        };
        return jdbc.sql("SELECT m.customer_id, m.principal_id, m.id, " + source)
                .param("id", id)
                .query((row, number) -> new Grant(id, row.getObject(1, UUID.class), row.getObject(2, UUID.class),
                        row.getObject(3, UUID.class), row.getObject(4, UUID.class), row.getObject(5, UUID.class),
                        row.getObject(6, UUID.class)))
                .optional();
    }

    /** Waits for competing changes, then returns the current status of each person. */
    private Map<UUID, String> lockPeople(UUID caller, UUID affected) {
        var statuses = new HashMap<UUID, String>();
        jdbc.sql("""
                        SELECT id, status FROM maintenance.principal
                        WHERE id IN (:ids) ORDER BY id FOR NO KEY UPDATE""")
                .param("ids", Stream.of(caller, affected).distinct().toList())
                .query(row -> {
                    statuses.put(row.getObject(1, UUID.class), row.getString(2));
                });
        return statuses;
    }

    private String lockLogin(UUID login) {
        return jdbc.sql("SELECT status FROM maintenance.identity_binding WHERE id = :id FOR NO KEY UPDATE")
                .param("id", login).query(String.class).single();
    }

    private boolean holdsMandate(UUID person, UUID customer) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM maintenance.customer_mandate
                            WHERE principal_id = :person AND customer_id = :customer
                              AND active_period @> clock_timestamp())""")
                .param("person", person).param("customer", customer).query(Boolean.class).single();
    }

    private boolean isRevoked(Target target, UUID grantId) {
        return jdbc.sql("SELECT revoked_at IS NOT NULL FROM " + target.table + " WHERE id = :grant")
                .param("grant", grantId).query(Boolean.class).single();
    }

    /** The person's mandates at this customer, each with the period in which it applies. */
    private Map<UUID, String> mandatePeriods(Grant grant) {
        var periods = new HashMap<UUID, String>();
        jdbc.sql("""
                        SELECT id, active_period::text FROM maintenance.customer_mandate
                        WHERE principal_id = :person AND customer_id = :customer""")
                .param("person", grant.person()).param("customer", grant.customer())
                .query(row -> {
                    periods.put(row.getObject(1, UUID.class), row.getString(2));
                });
        return periods;
    }

    private List<Revoked> revokeRestrictedGrants(UUID link, Grant grant, UUID caller) {
        var throughLink = new Grant(grant.id(), grant.customer(), grant.person(), grant.membership(), grant.site(),
                grant.installation(), link);
        return revoke(Target.RESTRICTED_GRANT, "request_relationship_id = :link", throughLink, caller);
    }

    /**
     * Revokes the requested row, and the current and future ones in the same scope. Other expired rows stay as
     * they are. The database checks the caller again.
     */
    private List<Revoked> revoke(Target table, String scope, Grant grant, UUID caller) {
        // The application may not read valid_until here. Before a revocation the period ends at the same time.
        var end = table == Target.RESTRICTED_GRANT ? "upper(active_period)" : "valid_until";
        var parameters = new HashMap<String, Object>();
        parameters.put("caller", caller);
        parameters.put("requested", grant.id());
        parameters.put("customer", grant.customer());
        parameters.put("person", grant.person());
        parameters.put("membership", grant.membership());
        parameters.put("site", grant.site());
        parameters.put("installation", grant.installation());
        parameters.put("link", grant.link());
        return jdbc.sql("UPDATE " + table.table
                        + " SET revoked_at = clock_timestamp(), revoked_by_principal_id = :caller"
                        + " WHERE customer_id = :customer AND " + scope
                        + " AND revoked_at IS NULL"
                        + " AND (id = :requested OR " + end + " IS NULL OR " + end + " > clock_timestamp())"
                        + " RETURNING id")
                .params(parameters)
                .query((row, number) -> new Revoked("REVOKE_" + table, row.getObject(1, UUID.class)))
                .list();
    }

    private void addAuditRecord(UUID caller, Grant grant, String action, UUID targetId, Reason reason,
                                String outcome) {
        int added = jdbc.sql("""
                        INSERT INTO maintenance_audit.audit_record (id, actor_principal_id, affected_principal_id,
                            action, target_id, scope, customer_id, reason_code, outcome)
                        VALUES (:id, :actor, :affected, :action, :target, 'CUSTOMER', :customer, :reason,
                            :outcome)""")
                .param("id", UUID.randomUUID()).param("actor", caller).param("affected", grant.person())
                .param("action", action).param("target", targetId).param("customer", grant.customer())
                .param("reason", reason.name()).param("outcome", outcome).update();
        if (added != 1) {
            throw new IllegalStateException("Expected one audit record");
        }
    }

    /** The refusal is final. If its record cannot be saved, the exception reports that and nothing has changed. */
    private void reportRefusal(Decision decision, Target target, Reason reason) {
        if (decision.caller() == null || decision.grant() == null) {
            // The audit table needs both people. No login details here, because they identify a person.
            LOG.warn("Refused REVOKE_{} without an audit record: unknown {}", target,
                    decision.caller() == null ? "caller" : "access");
            return;
        }
        newTransaction.executeWithoutResult(transaction -> addAuditRecord(decision.caller(), decision.grant(),
                "REVOKE_" + target, decision.grant().id(), reason, "REFUSED"));
    }
}
