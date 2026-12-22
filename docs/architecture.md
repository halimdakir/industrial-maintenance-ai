# Industrial Maintenance AI | Architecture

**Updated:** 2026-12-22

The [approved pilot](requirements/business-vision-and-scope.md) covers breakdowns for independent industrial customers. The current software demonstrates classification and read-only lookup on synthetic English IT tickets.

The [product overview](../README.md) includes setup, usage and the target architecture. This document describes the trust boundaries and outstanding design choices. Use the [ADR template](decisions/0000-template.md) to record new decisions.

## Status and authority

| Category | Current position |
|---|---|
| Accepted project requirements and boundaries | [ADR-0001](decisions/0001-maintenance-boundaries.md) records maintenance scope and ownership. Keycloak manages identity. Java authorizes operations and enforces approvals. Python orchestrates AI tasks within authorized scope. |
| Approved pilot design | [ADR-0004](decisions/0004-identity-and-tenancy.md) defines identity and tenant boundaries. The [conceptual model](architecture/identity-and-tenancy.md) describes memberships, assignments and publication recipients. |
| Proposed architecture | Deployment topology, delegated credentials, physical database design, workflow framework and browser session handling remain open. |
| Accepted ticket workflow ADRs | [Offline classification](decisions/0002-offline-ticket-classification.md) · [Read-only ticket lookup](decisions/0003-read-only-ticket-lookup.md) · [Classification CLI and local inference](decisions/0009-classification-cli-and-local-inference.md) · [Python service package layout](decisions/0010-python-service-package-layout.md) · [Java ticket API](decisions/0011-enterprise-ticket-api.md) |
| Implemented functionality | Python classifies tickets and orchestrates a single read-only lookup for a fixed synthetic caller. A separate [Spring Security profile](../services/enterprise-api/README.md) verifies Keycloak access tokens and checks one operation scope. It has no access to the ticket fixture. |

### French identity and access design

The [identity model](architecture/identity-and-tenancy.md) and [ADR-0004](decisions/0004-identity-and-tenancy.md) define the approved boundaries. Ordinary status reads use the approved [statement snapshot](architecture/tenant-data.md#read-and-revocation-ordering). Sensitive writes, approvals and permission changes require stronger transactional coordination. The linked specifications also identify proposals awaiting review. The authenticated maintenance workflow has not been implemented.

| Review question | Specification |
|---|---|
| How does a user sign in and how does the API fail safely? | [OIDC and PKCE sequence](architecture/authentication.md#sign-in-flow) · [Account lifecycle](architecture/authentication.md#identity-changes) · [API outcomes](architecture/authentication.md#french-status-api) |
| Whose request and which update may a user see? | [Relationship model](architecture/identity-and-tenancy.md#conceptual-relationships) · [Decision diagram](requirements/authorization-matrix.md#customer-lookup-decision) · [Grant owners](requirements/authorization-matrix.md#grant-ownership-and-lifecycle) · [Publication lifecycle](architecture/identity-and-tenancy.md#corrections-and-changes-in-access) |
| What happens when access changes during a read? | [Data integrity and transaction ordering](architecture/tenant-data.md) · [Threats and reproducible scenarios](architecture/security-scenarios.md) |

Start with isolated local sign-in, then validate the API token boundary. Introduce migrations, persistence and tenant checks together before exposing the French read. Keep the existing English checks independent throughout.

### Current ticket read path

**Implemented for English regression cases.** Trusted startup configuration selects the backend. This diagram shows Java mode with a fixed caller. A model proposes a lookup in JSON. Python controls execution.

```mermaid
sequenceDiagram
    participant P as Python workflow
    participant M as Model provider
    participant C as MCP client
    participant S as MCP server
    participant J as Loopback Java API
    P->>M: Submit question
    M-->>P: JSON proposal
    P->>P: Validate decision, full question and matching ID
    opt Valid lookup proposal
        P->>C: Request ticket by ID
        C->>S: Initialize and discover tools over stdio
        S-->>C: Tool name and schemas
        C->>C: Verify protocol and expected tool contract
        C->>S: Call lookup_ticket
        S->>J: One GET with ticket ID
        J->>J: Check fixture tenant and permitted IDs
        J-->>S: Ticket or unavailable
        S-->>C: Structured result
        C-->>P: Validated result
        P->>P: Check returned ID and status before answering
    end
```

A missing or denied ticket gives the same unavailable response. Java failure ends the lookup without fallback. The workflow and MCP client each record an opaque request ID, elapsed time, attempt counts and an outcome.

The in-memory reader supports isolated tests. The [cross-process check](../tests/e2e/model_selected_ticket_read.py) exercises the Java-backed route, and the [offline replay](../tests/evaluation/ticket-lookup-replay.md) isolates the effect of the question check on archived replies.

## Product scope and engineering requirements

Each customer organization is a tenant. A provider employee may serve several customers. Java must check current authority over the target record on every operation. Tenant isolation extends to documents, citations, conversation memory, workflow state and caches.

Backend requirements include clear Java API contracts, transactions, concurrency, migrations, resilience, performance and diagnosable failures. Identity capabilities target OAuth/OIDC, SAML, federation and MFA, with Keycloak Authenticator/Event Listener/User Storage SPIs where integration requirements justify extensions. AI integration, structured outputs, MCP, RAG, bounded agents, memory, evaluation and AI security are central capabilities. Distributed eventing, clustering and cloud deployment remain conditional on operational requirements.

### Maintenance pilot

Start with a separate French read contract for existing synthetic service requests. Keep the [English ticket API](decisions/0011-enterprise-ticket-api.md) isolated on loopback. A failed authentication or maintenance lookup must never fall back to its fixture caller.

| Responsibility | Operational boundary |
|---|---|
| Maintenance | Keep requests, work orders, assignments and visits in the modular Java application. A proposed transaction checks the current assignment when saving a report so a concurrent reassignment cannot silently bypass access checks. |
| Customer communication | Own published revisions, recipients, delivery attempts and responses. Expose the permitted update for lookup and the relevant delivery evidence for closure. A successful delivery alone cannot establish acceptance. |
| Parts and suppliers | Java adapters query approved sources outside the maintenance write transaction. Keep ERP stock and supplier observations separate. A failed source leaves its availability unconfirmed. |
| AI assistance | Evaluate a reviewed intake draft separately. The manual path can proceed without a model, retrieval or a tool call. |

These are logical boundaries within the pilot. Communication and supplier integration can expose in-process interfaces. Consider extracting a service if independent scaling or reliability requirements justify the additional failure modes.

### Migration and rollback

The [product identity migration](decisions/0012-product-identity.md) preserves the English contracts, tests and [evaluation evidence](../tests/evaluation/ticket-lookup-replay.md). Verify the French contract with separate cases. If testing reveals unauthorized access, withdraw the new route and retain the existing manual process with identity and access checks. Disable a failing integration independently, preserve recorded observations and never present stale stock as current. Reconcile any records entered during an interruption before resuming writes.

## Proposed logical design

The portal calls Java directly for ordinary status lookup. The AI and tool paths below apply only to separately enabled capabilities.

```mermaid
flowchart LR
    Client["Maintenance portal"] -->|"sign-in"| KC["Keycloak"]
    Client -->|"authenticated request"| Java["Java enterprise-api"]
    Java -->|"issuer and signing-key validation"| KC
    Java -->|"authenticated, scoped user context"| AI["Python ai-service"]
    AI -->|"authorized context only"| Model["Stub / approved model provider"]
    AI -->|"tenant and document ACL checks"| Retrieval[("Retrieval and checkpoint storage")]
    AI -->|"validated tool proposal"| MCP["MCP adapter"]
    MCP -->|"scoped call with fresh access check"| Java
    Java -->|"requests, visits and communications"| Business[("Business storage")]
    Java -->|"read local stock"| ERP["ERP"]
    Java -->|"read external availability"| Suppliers["Suppliers"]
```

Java's public entry points and business tool endpoints can belong to one application. MCP is an adapter boundary; it does not automatically need a separate deployable gateway. PostgreSQL may host separate local databases/schemas, but shared infrastructure does not imply shared credentials or unrestricted table access.

| Component | Responsibility | Must not do |
|---|---|---|
| Keycloak | Authentication, token issuance and identity lifecycle; advanced extensions and federation in their milestones | Replace business resource/operation authorization |
| Java enterprise-api | Maintenance operations, tenant and resource permissions, partner access, approvals, durable actions, idempotency and business audit events | Trust a prompt, UI state or Python checkpoint as approval |
| Python ai-service | Provider adapter, structured parsing, retrieval, bounded orchestration, evaluation and workflow checkpoints | Invent entitlements, grant permissions or bypass Java for business writes |
| MCP adapter | Discover and expose allowlisted, typed capabilities backed by protected APIs | Treat tool annotations as access controls or use a universal privileged credential |
| Retrieval/storage | Store provenance, chunks, embeddings and ACL metadata; enforce trusted access constraints before model use | Expose snippets or citations before checking access |
| React/TypeScript client, later | Present chat, citations, tool outcomes and exact action proposals; collect explicit confirmation | Hold provider secrets or become the only authorization/approval check |

The exact propagation of Java-owned policy into retrieval remains a decision. Python must enforce verified constraints, fail closed when context cannot be validated, and never independently widen access.

## Trust boundaries and controls to implement

| Crossing | Required control and verification |
|---|---|
| Client to Java | Authenticate the caller; validate token signature, issuer, audience, expiry and relevant scopes/roles; resolve trusted tenant membership and resource permissions. Choose SPA/PKCE versus BFF/session design before browser implementation, including XSS/CSRF implications. |
| Java to Keycloak | Pin an approved issuer and client/audience contract; define key rotation, availability and session/revocation behavior. Do not accept arbitrary issuer/JWKS URLs from requests. |
| Java to ERP and suppliers | Check the employee’s entitlement before dispatch. Limit destinations, fields, response sizes and call duration. The [supplier simulation](requirements/non-functional-requirements.md#caller-and-partner-controls) proposes client signing and separate caller and partner quotas. |
| Java to Python | Authenticate the workload and bind a verifiable subject, tenant, permissions/context lifetime and request correlation. Plain user/tenant headers or service identity alone are insufficient delegation. |
| AI/MCP to Java tools | Validate allowlisted tool names and schemas, authenticate and authorize each operation, bound output/time/cost, and recheck current permissions at execution. |
| Retrieval to tenant data | Apply tenant and document ACL constraints before content reaches a provider; enforce access to source/citation endpoints and handle permission changes and deletion. |
| AI to provider | Send only the minimum authorized synthetic content; never user access/refresh tokens or application credentials as prompt content. Define provider data handling and approve live calls and spending explicitly. |
| Workflow to approval/action | Keep Java's approval and action state authoritative; enforce identity/action binding, expiry, replay prevention, idempotency and safe crash recovery. |
| Services to storage/telemetry | Use restricted roles, explicit data/migration ownership and bounded retention. Redact logs, traces and audit payloads; do not expose credentials or document bodies. |

Initial provider and tool prototypes use deterministic stubs and synthetic fixtures in isolated development environments. Development endpoints remain restricted to that context. Before shared/exposed use, require the relevant authentication and authorization boundaries, with no development bypass carried forward.

## Proposed read and write flows

**French status lookup.** Java validates the signed-in customer’s organization, relationship to the request, site and machine access, and any required case grant. Return only the latest eligible status, publication time and known next customer-facing action, or the authorized no-publication message. Missing and inaccessible references give the same response. The [access scenarios](requirements/authorization-matrix.md#access-checks-for-the-pilot) cover revocation and isolation.

**Optional AI assistance.** Java checks access before invoking Python with authenticated, scoped context. Python validates the response and enforces retrieval constraints. Java authorizes any business tool lookup again. Citations must refer to retrieved, authorized sources. Abstain when evidence is insufficient. Compare direct API use with MCP for a shared read before adding new tools.

The following sequence applies to a future agent-requested write with explicit human approval.

1. Python produces a proposal with a bounded, validated action and arguments.
2. Java validates the proposed business operation and stores its authoritative proposal/approval state.
3. The client presents the exact action for explicit confirmation. Confirmation is authenticated and bound to the approver, tenant, normalized action, expiry and relevant resource version.
4. At execution, Java rechecks current authorization, approval validity and action identity. A changed action or stale approval cannot silently authorize a new operation.
5. Java durably records the action outcome and idempotency result, with approval consumption and the business write in one transaction where feasible. Audit durability must be designed with the same failure cases.
6. Python records the workflow outcome using the Java result. After a timeout or crash, reconcile through the idempotency contract before retrying. Cancellation does not roll back an already committed action.

Approval schema, transaction boundaries, reapproval rules, compensation and any outbox are proposed mechanisms pending ADRs. Model text, tool results and Python checkpoints cannot create an authorized approval record by themselves.

## Data ownership, lifecycle and ingestion

Under the approved design, Java owns business data, permissions, approvals and business audit. Keycloak owns identity records. Tenant business data will share a PostgreSQL schema. Proposed service boundaries give Python responsibility for retrieval indexes and checkpoints, with separate database roles and migration ownership. Document permission propagation remains open.

Retain source identifiers, checksums, document versions and chunk provenance. Validate file types and sizes, bound extraction time, reject unsupported inputs and prevent documents from causing unrestricted external fetches. Treat extracted content and tool results as untrusted even when the source is authorized.

Specify update, deletion and permission-revocation propagation across documents, chunks, embeddings, citations, memory, checkpoints and caches. Cache keys and state access must reflect tenant, subject/permissions and relevant versions. Define backup/restore and retention expectations when storage is introduced.

Start with synthetic fixtures and PostgreSQL/pgvector as the roadmap's storage direction, adding full-text retrieval for comparison. Row-level security, schema separation and graph storage are decisions to evaluate, not protections already implemented.

## Evaluation, security and observability from the first milestone

| Stage | Evidence to introduce |
|---|---|
| Provider integration | Deterministic fixtures; input, malformed-response, no-key, timeout and provider-failure checks; redaction check; request ID, elapsed time, error category and available usage/cost counters |
| First tools / MCP | Versioned selection/argument cases; unknown tool, invalid schema, unauthorized request and poisoned-result tests; tool-call outcomes and correlation |
| Java/IAM integration | JUnit/integration checks for missing/invalid/expired tokens, wrong issuer/audience, scope/ACL failures and cross-tenant substitution; end-to-end request traces |
| Retrieval | Labeled source questions, recall/relevance, groundedness, citation and abstention evaluation; injection, cross-tenant and document-ACL denial; update/delete/revocation tests |
| Agents, approvals and memory | Bounded steps/budgets, forged/expired/replayed approvals, changed permissions, ambiguous failures, restart recovery, duplicate-write prevention and memory isolation/deletion |
| Operational readiness | Baseline latency/cost, capacity and failure tests, OpenTelemetry across services, CI/security scans, dashboards, runbooks and deployment evidence |

Use pytest/JUnit and curated synthetic fixtures as their modules appear. Version evaluation cases, expected behavior, model/prompt/tool/dataset settings and limitations. Keep deterministic tests separate from explicitly approved live evaluations. Choose quality/performance thresholds after baselines; any unauthorized read/write observed in regression is a failure. Test success does not prove universal isolation.

Threat modeling begins with each new boundary. Security regression testing, evaluation and observability are continuous requirements. Introduce CI when repeatable tests exist and expand coverage as components are integrated.

## Alternatives and unresolved decisions

The selected split pairs Java/Spring business APIs and transactions with Python model integration and retrieval orchestration. It adds interservice contracts, authentication and tracing requirements while keeping business authority in Java. An all-Java implementation would reduce runtime and interservice complexity; an all-Python implementation could also consolidate deployment but would replace the selected Java/Spring business layer. Neither alternative removes the need to separate business authorization from AI orchestration. Changes require an architectural decision supported by technical and operational evidence.

The following topics remain open. The local classification deadline is documented in [ADR-0009](decisions/0009-classification-cli-and-local-inference.md).

| ADR topic | Decision to resolve and meaningful alternative |
|---|---|
| French maintenance contract | Review the [HTTP outcomes](architecture/authentication.md#french-status-api) before defining the OpenAPI payload and error contract. |
| 0002 — Provider adapter | Choose data handling rules and operational budgets for any hosted provider. Compare a direct adapter with a framework integration. |
| [Identity and tenancy](decisions/0004-identity-and-tenancy.md) | Confirm grant owners, emergency mandates, identity reconciliation deadlines and corrective notification time limits. Select scoped delegation and browser session mechanisms. |
| 0005 — RAG data model | PostgreSQL/pgvector/full-text versus separate vector storage; schema/role ownership, migrations, ACL propagation and row-level security |
| 0006 — Agent orchestration | Persisted bounded state machine versus LangGraph; authoritative approval schema, checkpoints, replay, recovery and retention |
| 0007 — Graph adoption | Relational joins/hybrid retrieval versus Neo4j/GraphRAG on a labeled relationship question set; keep/reject based on evidence |
| 0008 — Operations | Compose and CI first; workload, latency, cost and availability targets; criteria and authorization for Kubernetes/cloud, backups and eventing |

## Implementation milestones and repository structure

The Python service groups classification, concrete model providers and read-only ticket tools under `services/ai-service/src/industrial_maintenance_ai/`. Shared contracts and the CLI entry point live at the package root. Other application and infrastructure directories are introduced with their first implementation artifacts.

| Timing | Paths and purpose |
|---|---|
| Documentation foundation | `README.md`, `.gitignore`, `docs/architecture.md` and `docs/decisions/` |
| Provider integration | `services/ai-service/`, including its own tests and dependency definition |
| Evaluation fixtures and baselines | `data/synthetic/`, `tests/evaluation/`; keep curated cases/baselines trackable |
| Java integration | `services/enterprise-api/` and cross-process checks in `tests/e2e/` |
| Local IAM and infrastructure | `keycloak/realm-config/`, `infra/compose/` |
| Repeatable automated checks | `.github/workflows/` |
| Advanced IAM / client milestones | `keycloak/providers/`, `frontend/` |
| Justified later operational work | `infra/kubernetes/` and a cloud infrastructure path when selected |

Module tests stay with their modules; shared evaluation and end-to-end tests justify root test directories. Store generated local models, indexes, uploads, conversations and raw evaluation runs in ignored `data/local/`, `.cache/` or `artifacts/local/` when those capabilities are introduced.

Avoid separate gateway, approval, graph, cache or broker services without a demonstrated boundary or operational need. LangGraph, Spring AI, Redis, Kafka, Neo4j, Kubernetes and cloud deployment require defined requirements, comparison with simpler alternatives and measurable verification criteria. Adoption must not imply functionality or operational guarantees that have not been implemented and verified.
