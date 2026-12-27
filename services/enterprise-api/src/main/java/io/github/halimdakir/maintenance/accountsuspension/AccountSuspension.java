package io.github.halimdakir.maintenance.accountsuspension;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

/** Suspends a login or a whole person. The suspension and its audit record are saved together. */
public final class AccountSuspension {

    public enum Target {
        LOGIN("SUSPEND_LOGIN"), PERSON("SUSPEND_PERSON");

        private final String action;

        Target(String action) {
            this.action = action;
        }
    }

    /** The codes that the audit table accepts. */
    public enum Reason {
        LEFT_ORGANIZATION, ROLE_CHANGED, GRANTED_IN_ERROR, EQUIPMENT_TRANSFERRED, REVIEW_OVERDUE,
        SUSPECTED_COMPROMISE, ACCESS_MISUSED
    }

    public enum Outcome {
        SUSPENDED,
        /** Nothing changed. The first suspender stays recorded. */
        ALREADY_SUSPENDED,
        ALREADY_RETIRED,
        /** The caller may not do this. The answer does not reveal whether the target exists. */
        REFUSED,
        /** Only for a caller who may suspend. */
        UNKNOWN_TARGET
    }

    private static final Logger LOG = LoggerFactory.getLogger(AccountSuspension.class);
    private static final String ACTIVE = "ACTIVE";
    private static final int TIMEOUT_SECONDS = 10;

    private static final String LOCK_PEOPLE = """
            SELECT id, status FROM maintenance.principal WHERE id IN (:ids) ORDER BY id FOR NO KEY UPDATE""";
    private static final String LOCK_LOGINS = """
            SELECT id, status FROM maintenance.identity_binding WHERE id IN (:ids) ORDER BY id FOR NO KEY UPDATE""";

    private record Login(UUID id, UUID person) {
    }

    /** The caller or the affected person is null when unknown. */
    private record Decision(Outcome outcome, UUID caller, UUID affected) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate newTransaction;

    public AccountSuspension(DataSource dataSource) {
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
     * <p>A database failure is thrown as a Spring exception and never returned as an outcome. If the connection
     * is lost during the commit, the caller cannot know whether it was saved. Trying again is safe: an account
     * that is already suspended does not change.
     */
    public Outcome suspend(String issuer, String subject, Target target, UUID targetId, Reason reason) {
        Objects.requireNonNull(target);
        Objects.requireNonNull(targetId);
        Objects.requireNonNull(reason);

        var decision = newTransaction.execute(transaction -> decide(issuer, subject, target, targetId, reason));
        if (decision.outcome() == Outcome.REFUSED) {
            reportRefusal(decision, target, targetId, reason);
        }
        return decision.outcome();
    }

    private Decision decide(String issuer, String subject, Target target, UUID targetId, Reason reason) {
        // A login never moves to another person, so its owner can be read before locking.
        var used = jdbc.sql("""
                        SELECT id, principal_id FROM maintenance.identity_binding
                        WHERE issuer = :issuer AND subject = :subject""")
                .param("issuer", issuer).param("subject", subject)
                .query((row, number) -> new Login(row.getObject(1, UUID.class), row.getObject(2, UUID.class)))
                .optional();
        if (used.isEmpty()) {
            return new Decision(Outcome.REFUSED, null, null);
        }
        var caller = used.get().person();
        var owner = target == Target.PERSON ? targetId : ownerOf(targetId).orElse(null);

        // People first, then logins, each in ID order. Two callers can wait for each other but never deadlock.
        var people = lock(LOCK_PEOPLE, caller, owner);
        var logins = lock(LOCK_LOGINS, used.get().id(), target == Target.LOGIN ? targetId : null);
        var affected = people.containsKey(owner) ? owner : null;

        // Checked after the locks, because the caller may have been suspended during the wait.
        boolean allowed = !caller.equals(affected)
                && ACTIVE.equals(people.get(caller))
                && ACTIVE.equals(logins.get(used.get().id()))
                && holdsMandate(caller);
        if (!allowed) {
            return new Decision(Outcome.REFUSED, caller, affected);
        }
        if (affected == null) {
            return new Decision(Outcome.UNKNOWN_TARGET, caller, null);
        }
        var status = (target == Target.PERSON ? people : logins).get(targetId);
        var outcome = switch (status) {
            case ACTIVE -> Outcome.SUSPENDED;
            case "SUSPENDED" -> Outcome.ALREADY_SUSPENDED;
            case "RETIRED" -> Outcome.ALREADY_RETIRED;
            default -> throw new IllegalStateException("Unexpected account status");
        };
        if (outcome == Outcome.SUSPENDED) {
            block(target, targetId, caller);
            addAuditRecord(caller, affected, target, targetId, reason, "COMPLETED");
        }
        return new Decision(outcome, caller, affected);
    }

    private Optional<UUID> ownerOf(UUID login) {
        return jdbc.sql("SELECT principal_id FROM maintenance.identity_binding WHERE id = :id")
                .param("id", login).query(UUID.class).optional();
    }

    /** Waits for competing changes, then returns the current status of each existing row. */
    private Map<UUID, String> lock(String sql, UUID first, UUID second) {
        var statuses = new HashMap<UUID, String>();
        jdbc.sql(sql).param("ids", Stream.of(first, second == null ? first : second).distinct().toList())
                .query(row -> {
                    statuses.put(row.getObject(1, UUID.class), row.getString(2));
                });
        return statuses;
    }

    private boolean holdsMandate(UUID person) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM maintenance.platform_mandate
                            WHERE principal_id = :person AND active_period @> clock_timestamp())""")
                .param("person", person).query(Boolean.class).single();
    }

    private void block(Target target, UUID targetId, UUID caller) {
        int changed = jdbc.sql("UPDATE maintenance."
                        + (target == Target.PERSON ? "principal" : "identity_binding")
                        + " SET status = 'SUSPENDED', suspended_by_principal_id = :caller"
                        + " WHERE id = :target AND status = 'ACTIVE'")
                .param("caller", caller).param("target", targetId).update();
        requireOneRow(changed);
    }

    private void addAuditRecord(UUID caller, UUID affected, Target target, UUID targetId, Reason reason,
                                String outcome) {
        int added = jdbc.sql("""
                        INSERT INTO maintenance_audit.audit_record (id, actor_principal_id, affected_principal_id,
                            action, target_id, scope, reason_code, outcome)
                        VALUES (:id, :actor, :affected, :action, :target, 'PLATFORM', :reason, :outcome)""")
                .param("id", UUID.randomUUID()).param("actor", caller).param("affected", affected)
                .param("action", target.action).param("target", targetId)
                .param("reason", reason.name()).param("outcome", outcome).update();
        requireOneRow(added);
    }

    private static void requireOneRow(int rows) {
        if (rows != 1) {
            throw new IllegalStateException("Expected one changed row");
        }
    }

    /** The refusal is final. If its record cannot be saved, the exception reports that and nothing has changed. */
    private void reportRefusal(Decision decision, Target target, UUID targetId, Reason reason) {
        if (decision.caller() == null || decision.affected() == null) {
            // The audit table needs both people. No login details here, because they identify a person.
            LOG.warn("Refused {} without an audit record: unknown {}", target.action,
                    decision.caller() == null ? "caller" : "target");
            return;
        }
        newTransaction.executeWithoutResult(transaction -> addAuditRecord(decision.caller(), decision.affected(),
                target, targetId, reason, "REFUSED"));
    }
}
