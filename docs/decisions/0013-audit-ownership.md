# ADR-0013 — Audit record ownership

- **Date:** 2026-12-27
- **Status:** Accepted by the project owner for the pilot

## Context and problem

Suspensions and revocations must leave a record of who did what, when and why. [ADR-0004](0004-identity-and-tenancy.md#database-authority) requires a decision on who owns these records before they are implemented.

`maintenance_owner` owns every business table, and the migration login can activate that role. If it also owned the audit table, anyone with the migration login could rewrite the history.

## Requirements and constraints

- A change and its audit record commit together. If the record cannot be written, the change rolls back.
- The application can add records. It cannot read, change or delete them.
- A refused attempt is recorded too, as [scenario A8](../architecture/security-scenarios.md#checks) requires.
- Records contain no tokens, contact details or publication text.

## Options considered

| Option | Advantage | Weakness |
|---|---|---|
| `maintenance_owner` owns the audit table | One owner, and Flyway manages everything | The migration login can change or delete history. |
| Separate audit owner in the same database | The migration login cannot touch history. A change and its record still share one transaction. | Audit table changes need a separate bootstrap step. |
| Separate audit system | Database administrators cannot rewrite history alone | A change and its record no longer share one transaction. It adds another service to operate. |

## Decision

Use a separate owner in the same database.

- `maintenance_audit_owner` owns a separate `maintenance_audit` schema and its table. It cannot log in, and no other role is a member of it.
- Bootstrap creates the role, schema and table with a reviewed script in `infra/postgres`. Flyway does not manage them.
- `maintenance_runtime` may only insert, and only into the columns it must supply. The database sets the recording time, and the application cannot choose it.
- `maintenance_owner` and `maintenance_migration` have no access to the audit schema.

Each record names the acting person, the affected person, the action, its target, the scope, the reason, the time and the outcome, as the [authorization matrix](../requirements/authorization-matrix.md#proposed-pilot-safeguards) requires for emergency revocation. The scope is either one customer, which the record names, or the whole platform. Nobody can complete an action on their own access. Record such an attempt as refused.

Records store internal IDs without foreign keys, so the audit schema does not depend on business tables. An attempt on a target that does not exist has no affected person. It belongs in the application log, not in this table.

The reason is one of these codes. Free text could contain contact details or publication text. There is no code for other reasons, because it would explain nothing.

| Reason | Use |
|---|---|
| `LEFT_ORGANIZATION` | The person left the customer or the provider. |
| `ROLE_CHANGED` | Their work no longer needs this access. |
| `GRANTED_IN_ERROR` | The access should not have been given. |
| `EQUIPMENT_TRANSFERRED` | The site or machine moved to another operator. |
| `REVIEW_OVERDUE` | The access was not reviewed in time. |
| `SUSPECTED_COMPROMISE` | Someone else may be using the login. |
| `ACCESS_MISUSED` | The person misused their own access. |

Reactivation is not implemented. Its actions and reasons need a later script.

A completed change writes its record in the same transaction. A refused attempt changes nothing and writes its record in its own transaction. The attempt stays refused even if that record fails, and the failure is reported.

## Security and operational implications

This protects history from the migration login and from later changes by the application. It does not protect against everything:

- The bootstrap superuser, or anyone who controls the database host or its storage, can still change records.
- A compromised application can add false records, or use its write permissions without adding one.
- The migration login can still change business data without leaving an audit record.
- Without foreign keys, the database cannot detect an ID that does not exist.

If the audit table is unavailable, suspensions and revocations fail. Report this as an error, because the access is still active.

## Consequences and trade-offs

Deployments need one more bootstrap step, which must run before the application writes audit records. Existing development databases need it too. Audit table changes, including a new action or reason, require a new reviewed script instead of a Flyway migration.

No role can read the records yet except bootstrap. Add a read-only role when someone needs to review them.

Retention is still [a business decision](../requirements/authorization-matrix.md#decisions-still-needed). Nothing deletes audit records until it is made.

## Verification

On a disposable database, check that:

- the application can add a complete record and cannot set its recording time
- the application cannot read, change, delete or truncate records
- the migration login cannot access the records, even as `maintenance_owner`, and cannot activate the audit owner
- a record without an affected person, a scope or a listed reason is refused
- a failed audit insert rolls back the business change in the same transaction
- the bootstrap script can run again without changing existing records

## When to reconsider

Before a shared deployment, or if records must be protected from database administrators. Consider sending a copy to a separate system at that point.
