# ADR-0004 — Identity and customer tenancy

- **Date:** 2026-12-17
- **Status:** Accepted for the pilot. [Local sign-in and operation scope checks](../architecture/authentication.md) are implemented. Business authorization and tenant persistence are pending.
- **Basis:** The project owner approved the identity architecture and pilot access policies under [ADR-0001](0001-maintenance-boundaries.md) and [operating decisions D2, D5 and D6](../requirements/business-vision-and-scope.md#2-operating-decisions).

## Context

A person may work for several customers. Provider staff also serve several factories. A customer administrator can maintain memberships without permission to see breakdowns. A contact may join after a sensitive update was published. A single role or organization claim cannot represent these differences.

## Decision

Use one Keycloak realm per environment, with separate client registrations and an explicit Java API audience. Start with a public test client using OpenID Connect and OAuth 2.0 Authorization Code with S256 PKCE. Spring Security validates the API access token. Java resolves the trusted issuer and subject to an application principal. Email addresses and display names can change and must never link accounts automatically.

Each customer organization is a tenant. Java verifies one [operating context](../architecture/identity-and-tenancy.md#operating-context) for each operation. It checks the principal, customer, capacity, action and target together. A caller can select a context but cannot establish it. Never combine rights across customers or between customer and provider responsibilities.

- Customer administrators manage memberships only within delegated scope. A customer read requires current membership, a verified requester or designated contact relationship, site access and installed machine access.
- Customer maintenance management and the provider service manager coordinate case classification. Restricted cases require an additional explicit grant from an authorized approver. A beneficiary cannot approve their own grant, even under another role.
- Provider staff require explicit assignments. Ending an assignment ends the rights derived from it. Preserve earlier authorship.
- A publication records its intended recipients. A new designation gives no automatic access to earlier revisions. Apply current authority again before every disclosure, including retries.

Java owns business permissions and transactions in a shared PostgreSQL schema with versioned migrations. A read begun after revocation commits must respect the change even with an unexpired token. Keep the French lookup independent of AI. Future Python and MCP calls require verified, scoped delegation and a fresh Java decision. A model proposal, workload identity or supplier signature cannot grant employee access.

### Business persistence

**Approved by the project owner on 2026-12-23.** Isolate [business PostgreSQL](../../infra/postgres/README.md) from Keycloak storage. Keep authorization in the Java application. Use Spring JDBC for explicit snapshot queries and Flyway for versioned migrations. Require tenant-scoped queries, composite constraints and negative isolation tests. Evaluate row-level security before a shared deployment. A foreign key cannot prevent an unscoped read.

Identify a physical machine independently of its customer-specific installation periods. A machine cannot have overlapping installations, even across customers. Any exception requires explicit business approval. Rejoining creates a new membership period. Require an independent authorized customer maintenance manager for restricted grants, distinct from the applicant and beneficiary across linked accounts. Restoring revoked access requires new recipient eligibility for a new revision. See the [logical model](../architecture/tenant-data.md#logical-model).

### Database authority

**Approved by the project owner on 2026-12-24.** Use the [four local database roles](../../infra/postgres/README.md#provisioning-and-verification). Separate bootstrap administration from migration and application logins. Keep schema ownership on a role without login. Require explicit owner activation on migration connections for consistent ownership. This reduces accidental privilege use. Compromised migration credentials can still exercise owner powers.

Grant runtime access per operation as tables are introduced. Limit status reads to required columns and reserve Flyway history for migration management. Grant identity or membership writes only for implemented enrollment and lifecycle operations. Do not grant physical deletion or unrestricted status changes. Column grants alone cannot restrict transition direction or customer rows.

Audit insertion by the application must not confer read, update, delete or truncate privileges. A compromised writer can still submit false events. Before implementing transactional auditing, evaluate independent ownership of the audit schema and objects, migration authority and resistance to history changes. Record the decision and residual administrator powers before proceeding.

### Hybrid revocation

**Accepted by the project owner on 2026-12-23. Enforcement is planned.** Retain short-lived access tokens, refresh rotation and local JWT verification with cached public keys. A signature attests to issuance. A fresh key download cannot establish whether a person is still employed or a session has ended.

Java must enforce committed account blocks and current permissions in business PostgreSQL. Reactivation requires independent review and fresh authentication. Ended sessions will be denied separately using verified Keycloak logout notifications and shared revocation records. Keep session, identity and customer grant changes distinct.

This avoids a remote introspection call on every read. It adds shared state and a delay for changes originating in Keycloak. Bound that delay with reconciliation and fail closed on stale evidence. See [propagation and session controls](../architecture/authentication.md#suspension-propagation) for the pilot targets and residual risks.

### Concurrent revocation

The project owner approved a [single statement snapshot](../architecture/tenant-data.md#read-and-revocation-ordering) for ordinary customer status reads. Evaluate authorization and the returned publication together. A revocation committed before the snapshot takes effect for that read. A read authorized before the commit may finish from its snapshot. This keeps ordinary reads from having to lock every grant until delivery.

Sensitive writes, approvals and permission changes must coordinate with competing changes in the same transaction. Recheck authority and resource state after acquiring the necessary locks. Commit the decision, effects and audit record together. An earlier read cannot authorize a later action.

## Rationale and trade-offs

A realm per customer would separate identity administration but complicate sign-in and account linking for people serving several customers. A shared realm places more responsibility on Java to enforce isolation. Reconsider separate realms if customers require independent identity administration or isolation.

Token-only grants reduce database reads but can outlive reassignment. Current checks add a dependency on business storage. Shared tables simplify migrations compared with a database per customer and require tenant-aware constraints and queries. Evaluate additional database isolation if contracts or testing warrant it.

## Verification and limits

Use the [pilot examples](../architecture/identity-and-tenancy.md#pilot-examples) to review the design. Later tests must distinguish invalid credentials, insufficient operation permissions, concealed resources and unavailable dependencies. If authority cannot be established, disclose nothing. Never substitute the English fixture caller.

The owner also confirmed that telephone and email reports do not require a reporter account. Preserve the recording employee, reporter and verified requester as distinct facts. Leaving and rejoining an organization must not restore historical grants automatically.

The [detailed design](../architecture.md#french-identity-and-access-design) proposes grant owners, account recovery, correction and withdrawal rules and HTTP responses. These details still need review. The final browser session design and delegation protocol remain open. The [authorization matrix](../requirements/authorization-matrix.md) remains a draft.
