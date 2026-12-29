# Tenant data and transaction boundaries

**Approved direction.** [ADR-0004](../decisions/0004-identity-and-tenancy.md) places business authorization in Java with shared-schema PostgreSQL and versioned migrations. The [French status read](authentication.md#french-status-api) follows the approved concurrency rules below. The [versioned migrations](../../services/enterprise-api/src/main/resources/db/migration) define identities, memberships, machine placement, service requests, access grants, classification history, publications, recipients, withdrawal and the end of recipient eligibility. The status lookup is implemented and tested, but no API endpoint uses it yet. Intake reports, provider assignments, delivery attempts and additional indexes are still proposals.

## Logical model

Approved relationships for the customer read, defined by the migrations. The diagrams omit audit and approval records. Customer keys scope both sides of each tenant relationship, including references between recipients, revisions and request relationships. The application login can read only the columns the status lookup, suspension and access removal need. It can change only the status of a login or person, who suspended it, when a membership, request link or grant was revoked and by whom, and when a recipient's eligibility ended. These grants limit columns, not rows, so keeping customers apart depends on the query.

To suspend a login or a person, a named person needs a current platform mandate. The database checks this and allows only the change from `ACTIVE` to `SUSPENDED`. The application saves the suspension and its audit record in one transaction. The database itself does not require that record. No API endpoint uses this yet.

A revoked membership, request link or grant never becomes valid again, and the database sets the time. The person who revokes it must be active and hold a current mandate for that customer. Nobody can revoke their own access. The database checks this, but not who ends a recipient's eligibility, and it does not require an audit record. The application revokes the access and everything that depends on it, ends the affected updates and adds one audit record for each revoked item, all in one transaction. Revoking a membership also revokes the person's grants and request links at that customer, and the database revokes their mandates there. Revoking a site grant also revokes the person's machine grants there. Revoking a request link also revokes the restricted grants given through it. Current and future periods are included, and nothing changes at another customer. The status lookup refuses revoked access. No API endpoint uses this yet.

```mermaid
erDiagram
    PRINCIPAL ||--o{ IDENTITY_BINDING : authenticates
    PRINCIPAL ||--o{ MEMBERSHIP : holds
    CUSTOMER ||--o{ MEMBERSHIP : admits
    CUSTOMER ||--o{ SITE : operates
    SITE ||--o{ INSTALLATION : hosts
    MACHINE ||--o{ INSTALLATION : occupies
    MEMBERSHIP ||--o{ SITE_GRANT : receives
    SITE ||--o{ SITE_GRANT : scopes
    MEMBERSHIP ||--o{ MACHINE_GRANT : receives
    INSTALLATION ||--o{ MACHINE_GRANT : scopes
```

Check physical placement periods across **all** customers for the same machine. Adjacent periods may share a boundary. A transfer preserves the former placement and cannot carry its grants to the next installation. No overlap exception is currently approved.

```mermaid
erDiagram
    INSTALLATION ||--o{ SERVICE_REQUEST : concerns
    MEMBERSHIP ||--o{ REQUEST_RELATIONSHIP : holds
    SERVICE_REQUEST ||--o{ REQUEST_RELATIONSHIP : identifies
    SERVICE_REQUEST ||--o{ REQUEST_CLASSIFICATION : records
    REQUEST_RELATIONSHIP ||--o{ RESTRICTED_GRANT : qualifies
    PRINCIPAL ||--o{ RESTRICTED_GRANT : approves
    SERVICE_REQUEST ||--o{ PUBLICATION : has
    PUBLICATION ||--o{ RECIPIENT : addresses
    REQUEST_RELATIONSHIP ||--o{ RECIPIENT : identifies
```

The [approved persistence decisions](../decisions/0004-identity-and-tenancy.md#business-persistence) do not settle onboarding evidence, classification criteria, emergency delegates, review deadlines or retention periods. Keep those [business decisions](../requirements/authorization-matrix.md#decisions-still-needed) open.

## Relationships to enforce

Use stable internal IDs. Make customer identifiers mandatory on tenant records. Reference tenant-owned parents by a unique pair of customer and local ID, including when a local ID is globally unique. A reference supplied by the caller selects a candidate within the verified customer only.

| Record | Integrity rule |
|---|---|
| Principal and identity binding | Unique trusted issuer and subject pair, with at most one principal. Preserve retired bindings and historical authorship. Principals span customers. |
| Membership | One period belongs to one customer and principal. Disallow overlapping active periods for the same pair. Rejoining creates a distinct ID. |
| Site and installation | A site belongs to its operating customer. Reference the installation by customer, site and installation ID. Preserve historical placement on transfer. Never derive scope from legal ownership. |
| Intake report | Keep the assigned recording employee, reporter claims and verification evidence separate. Unresolved reports remain in a restricted provider intake queue, outside tenant searches. On resolution validate the assignment and attach only to a request in the established customer. |
| Service request | Unique public reference within its customer. Require a known site and installation that agree. Unclear reports stay in intake. Two customers may use the same reference. |
| Classification | Keep each decision as a numbered revision with its author, time and reason. The highest revision is current. Withhold an unclassified request. |
| Relationship and grants | Bind each requester or contact to a membership period and request in the same customer. Constrain site and installation grants to their customer and target. A restricted grant uses one approval and matches its request, beneficiary and exact dates. The approver differs from the applicant. A recorded revocation cannot be changed. |
| Provider assignment | Reference the provider principal and customer. Bind any narrower site, job or work order through that customer. Require an expiry for subcontractors. |
| Publication and recipient | Unique revision number per customer and request. Reference both revision and relationship through the same customer and request. Corrections can only supersede an earlier revision of that request. A withdrawal records its author, time and reason. A recorded withdrawal or end of eligibility cannot be changed. A delivery attempt references a specific recipient and revision. |

Use foreign keys for structural links and checks for valid intervals. Reject duplicate recipient links and conflicting effective periods at the database boundary. Keep history on closure instead of cascading deletion. Java must validate changing permissions, purpose, approval authority and separation of duties within the transaction. A structurally valid link conveys no current authority.

## Read and revocation ordering

**Approved for ordinary customer status reads.** Evaluate each status lookup in a fresh read-only transaction against the primary. Use one statement at Read Committed for the current identity binding, membership, grants, case, recipient and publication projection. Use the statement snapshot as the decision point. Resolve the operation scope before touching case data. Return only the permitted fields. Hide a request once its machine is no longer at that installation. Never reuse a previous allow result, an old transaction snapshot or a lagging replica. Include the current binding check in the statement so a suspension since the operation check blocks the read.

| Order | Expected outcome |
|---|---|
| Revocation commits before the statement takes its snapshot | The new state applies, even if the request arrived earlier and its JWT is valid. |
| The snapshot precedes the revocation commit | The in-flight read may complete from the earlier state. Every later read takes a fresh snapshot. |
| Revocation rolls back | The original permissions remain subject to all other checks. |
| The policy query fails or times out | Fail temporarily without data. Do not infer a missing case or an empty publication. |

Only ordinary status reads may finish using a pre-revocation snapshot. Each retry requires a fresh decision. Revisit this trade-off if the business requires a stricter cutoff for in-flight reads.

## Changes and side effects

Sensitive writes, approvals and permission changes require stronger coordination. Lock the relevant authority and resource records in a consistent order, recheck current permissions and expected versions after waiting, and commit the change with its audit record. Never rely on an earlier status snapshot to authorize a write.

- **Revoke or reassign.** In one Java transaction lock the affected membership or assignment and dependent scope in a consistent order, recheck the actor, end affected grants and recipient eligibility, and append the audit decision. Avoid closing unrelated memberships. Grant creation must coordinate on the same parent and recheck after waiting.
- **Restrict a case.** A new classification adds a condition to every read. An otherwise current recipient may qualify again with a new case grant. Actual revocation of the recipient relationship or its required grants ends historical eligibility under the [approved restoration rule](identity-and-tenancy.md#corrections-and-changes-in-access).
- **Publish or correct.** Coordinate on the request and affected authority records. Validate the author, recipients and expected revision. For withdrawal verify the mandate of the assigned support lead and invalidate the affected recipient projections without falling back to an older revision. Commit the new revision, recipient list, supersession or withdrawal and audit record together. Roll back the entire change on a conflict. An obsolete draft must not overwrite a newer decision.
- **Submit a report.** Recheck the assignment under the same coordination used for reassignment. If replacement commits first, refuse the former technician's submission without a partial write. Preserve earlier reports.
- **Notify.** Perform network delivery outside database transactions. Recheck access and revision at dispatch and retry. Record each attempt separately. A timeout leaves the delivery outcome unknown. A revocation racing an external send remains a risk.

## Persistence verification

Start with indexes supporting customer and reference, current membership by customer and principal, scoped grant lookup, and recipient revisions in publication order. Compare query plans with realistic tenant sizes before adding more. Test empty creation, upgrade with existing history, repeat startup, persistence across restart and failed migration recovery on a disposable database. Use a separate migration role. Verify recovery from a known-good backup or a reviewed corrective migration.

Reject cross-customer links, cross-request recipients and overlapping grants under concurrent inserts. Use two independent sessions and explicit barriers to exercise both commit orders. Consider row-level security as additional isolation after validating pooled connection context and reset behavior. Shared tables still require tenant-aware queries.
