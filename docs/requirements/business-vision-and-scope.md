# Industrial Maintenance AI | Business vision and scope

**Version 1.0 · Approved project baseline · 2026-12-13**

A French maintenance provider needs to track packaging machinery breakdowns from the first customer report through every visit and follow-up. At any point, staff should be able to answer three questions. What happened to this machine? Who owns the next action? What information did the customer receive?

This fictional discovery case defines the approved operating model, pilot scope and business rules for the project. Planning estimates are assumptions. Business outcomes remain unmeasured. Section 8 lists the open questions and their decision owners.

## 1. Operating model

One provider services several brands of packaging equipment for independent industrial customers. Each customer is a tenant with one or more factories. The provider handles breakdown repairs, preventive maintenance, retrofits and spare parts. French is the primary user language. Technical documents may also be in English or German.

Planning assumptions include 45 provider staff, 80 customer companies, 150 factories and 2,500 installed machines. Pilot sizing still requires estimates of peak concurrent users, weekly requests and visits, regional coverage, seasonal peaks and out-of-hours commitments.

**Existing systems.** The provider has an enterprise resource planning system (ERP) and no dedicated maintenance management system (GMAO). Maintenance staff coordinate requests and visits by phone, email, spreadsheets and shared folders. The ERP holds the commercial and inventory records. Confirm its supported interfaces, identifiers, permissions and data freshness before connecting it. The ERP vendor remains open.

**Sponsorship and acceptance.** The managing director sponsors the project. The service manager accepts the operational workflow. A customer maintenance manager validates customer visibility and completion reporting.

## 2. Operating decisions

| ID | Approved operating decision |
|---|---|
| D1 | One provider uses an existing ERP and has no dedicated GMAO. |
| D2 | Limit ordinary customer updates to the verified requester and designated customer contacts with current site and equipment access. Restricted cases require an additional explicit case grant. Factory membership alone confers no right to view a case. |
| D3 | The platform owns service requests, work orders, visits, reports and the customer communication history. The ERP retains the parts catalogue, supplier records, local inventory, purchasing and accounting. |
| D4 | Dispatchers may check availability in advance. Confirming an assignment requires a work order with applicable coverage or commercial authorization and any required technical clearance. |
| D5 | Every published customer update requires a traceable record. Track delivery attempts and acceptance separately. |
| D6 | Manual intake and ordinary status lookup must work without AI. Evaluate assisted intake separately on French cases. |
| D7 | Test a read-only ERP stock query and two simulated supplier integrations early. Defer customer-facing quotation and purchasing workflows beyond the breakdown pilot. |

## 3. First delivery and scope

Each step has an independently demonstrable outcome.

| Step | Capability | Evidence for acceptance |
|---|---|---|
| 1 | Authenticated status lookup in French, using synthetic requests | An authorized customer sees the published status, last update and next customer-facing action, if known. Missing and inaccessible references give the same customer response. A conventional interface works without AI. |
| 2 | Manual phone and email intake | Support records the original reporter, the agent who entered the report, intake channel, time and information still missing. A repeat contact can be linked without losing its history. |
| 3 | Qualification and assignment | Staff confirm the installed machine and coverage. The dispatcher can explain which decision permitted assignment. A former assignee loses assignment-based access. |
| 4 | Visit reporting and follow-up | One request spans two visits. After visit one, the open request shows who will follow up and what they will do. |
| 5 | Publication and closure | Staff can reconstruct what was shared, with whom and when. A failed notification and a disputed outcome each trigger a follow-up rather than automatic closure. |

**First ERP demonstration.** An authorized coordinator checks a verified part reference for an assigned job. Show the ERP item reference, location, quantity, unit and time of observation. Distinguish available stock from physical stock. If the mapping is ambiguous, ask for clarification. If the ERP is unavailable or the result is stale, show that availability is unconfirmed. Keep maintenance intake and status lookup operational. This demonstration cannot reserve stock, submit an order or modify the ERP.

**Later releases.** Plan preventive visits, track configuration changes after retrofits, search applicable manuals, compare supplier offers and prepare quotations. Purchasing needs separate approval and recovery rules.

**Excluded from the pilot.** Full warehouse operations, payroll, accounting, autonomous purchasing, machine control, AI-generated repair procedures, sensor ingestion, predictive maintenance and offline synchronization. Check connectivity at pilot sites before assuming an online-only field rollout.

## 4. Responsibilities

One employee may hold several responsibilities. Each decision still needs an identifiable owner.

| Responsibility | Decision or duty |
|---|---|
| Customer employee | Report an incident, identify the installed machine and follow permitted updates. |
| Customer administrator | Maintain memberships and site access within delegated limits. Administration alone grants no case access. |
| Customer maintenance manager | Coordinate site access, nominate operational contacts and accept or dispute completed work. |
| Customer purchasing representative | Accept a specific quotation revision within delegated spending limits. |
| Support agent and support lead | The agent records and verifies contacts. The lead confirms duplicate links, monitors intake quality and owns failed customer communications. |
| Contract administrator | Validate the coverage summary against the applicable signed revision, including dates, amendments and exclusions. |
| Commercial lead and finance | The lead validates out-of-coverage terms. Finance reconciles billable work with the ERP. |
| Service manager | Authorize the defined operational scope, resolve exceptions and decide closure or reopening with a recorded reason. |
| Dispatcher | Check availability, schedule authorized work and coordinate repeat visits. |
| Field technician or subcontractor | Record work and outstanding actions under a current assignment. A subcontractor requires an explicit, time-limited scope. |
| Maintenance engineer | Validate technical applicability, configuration changes and replacement compatibility. |
| Equipment data steward | Reconcile duplicate assets and maintain installed equipment records. |
| Inventory staff and procurement lead | Inventory staff confirm local stock. The lead compares offers, monitors delays and obtains purchase authorization when required. |
| Supplier API client | Exchange only the commercial data allowed by the partner agreement. |
| ERP administrator | Confirm supported ERP interfaces, service permissions, item identifiers and field definitions. |
| Platform administrator | Operate the service. Technical privileges alone grant no routine customer-record access. |

## 5. Records and authority

| Record | Authority and boundary |
|---|---|
| Identity and access | Keycloak handles authentication. The Java application checks current memberships, resource assignments and business permissions. |
| Installed equipment | Record the legal owner and operating site separately. The steward maintains the digital record. An engineer validates configuration changes. Documentation access depends on applicable rights. |
| Contract | The signed agreement governs commercial terms. Retain the exact revision and coverage decision used for each work order. Escalate expiry, amendments or contradictions to the contract administrator before making a new commitment. Preserve earlier decisions. |
| Maintenance operations | A service request captures a customer need. A work order authorizes defined work. An intervention records an actual visit or service session. One job can require multiple visits. |
| Customer communications | The platform preserves the author, intended recipient, published content and revision, publication time, channel, delivery attempts, outcomes and any response. Publish a linked correction without overwriting the earlier record. |
| Parts, local inventory and purchasing | The ERP owns the catalogue, supplier accounts, warehouse stock, reservations and purchase orders. The maintenance platform links a job to the ERP reference and records the observed result and time. Only the ERP changes the stock balance. |
| External supplier data | Each supplier owns its offers, quotations and external availability. Java adapters map supplier references to verified ERP items and preserve quantities, packaging units and freshness. Supplier availability is separate from local stock. |
| Documentation | Manufacturer or approved provider sources govern the permitted revision. A search result or AI summary must reference its source. |
| Finance | The ERP owns invoices, payments and financial records. Quotation acceptance alone does not create a supplier order. |

At pilot cutover, import only the agreed factories and machines. The steward resolves duplicates and identifies who can update each record. Record the date when staff stop editing the prior maintenance spreadsheets. Keep stable references to ERP records and reconcile mismatches with the data steward.

## 6. Example and exception rules

> « L’ensacheuse de la ligne 3 est encore à l’arrêt. Quelqu’un est déjà passé hier. Est-ce qu’une autre visite est prévue ? »

1. **Register the call.** Support may record a new, unverified report without confirming any existing case. Use the signed-in customer portal or a callback through a previously registered contact channel to verify the caller. Check case access separately before disclosing information.
2. **Resolve ambiguity.** If the site has two machines matching the description, ask for the asset label. Keep the report pending if the machine remains uncertain. Support links repeat contacts to the same incident and retains the original records.
3. **Check the work order.** The first visit is complete. A part is outstanding. Procurement checks the ERP for local availability and, if needed, consults suppliers. The dispatcher owns rescheduling and support owns customer updates. No second date has been confirmed.
4. **Publish the verified update.** « La première intervention a eu lieu hier. Nous attendons une pièce. La date de la prochaine visite reste à confirmer. » Keep internal notes and supplier costs private.
5. **Track delivery.** If the message fails, record the failed attempt. Support follows up through another verified channel. A published update alone does not prove receipt. Successful delivery does not establish customer acceptance.
6. **Resolve and close.** After the next visit, the technician records the outcome. The service manager checks open actions. For the pilot, close as resolved only after publication, recorded successful notification and any required acceptance. A dispute keeps the case open for review. If the customer declines further work, record that decision separately from technical resolution. Silence alone does not constitute acceptance.

## 7. Business measures

Start with comparable sites, channels and contract classes. Use four weeks only if volume and case mix are representative. Extend the period or collect a prospective baseline when necessary. Report counts, missing data and observation periods. Agree improvement targets after collecting evidence.

| Question or objective | Measure | Reviewer |
|---|---|---|
| What happened? | Share of completed visits with machine ID, author, timestamps, outcome and follow-up recorded | Service manager |
| Who acts next? | Share of open requests with a responsible person or team and a specific next action at the daily review | Dispatcher |
| What did the customer receive? | Share of published updates with a complete communication record. Report confirmed delivery, failure and unknown outcome separately | Support lead |
| How long are parts delaying work? | Median hours per request awaiting parts, recorded separately from active work and customer-dependent waits | Procurement lead |
| Are repeat reports linked? | Support-lead-confirmed duplicates of the same incident per 100 new requests. Preserve concurrent submissions for review | Support lead |
| Is intake complete? | Share of first reports containing the required contact, site, machine and impact details, broken down by channel and request type | Support lead |
| How fast do we respond? | Median and 90th percentile from receipt to first substantive human reply. Report elapsed time and contract-hours time separately. Exclude automatic acknowledgements | Service manager |
| Are status calls falling? | Status-only contacts per 100 open case-days, grouped by contract class | Support lead |
| Did we close too early? | Share of closed requests with an unresolved action at closure or a reopening for the same unresolved fault. Count each case once and agree a common follow-up window | Service manager |
| Does assisted intake help? | On matched French cases compare field accuracy, wrong-machine associations, correction time and total handling time against manual intake | Support lead and technician representative |

**Release checks.** Test an unrelated tenant, a same-site colleague without a grant, a former assignee and an unverified caller. Check that internal notes, private contact details and supplier costs stay private. Any observed unauthorized disclosure blocks pilot acceptance.

## 8. Delivery constraints and remaining discovery

Preserve the existing English ticket lookup and historical evaluation evidence. Give the French demonstration a separate contract and evaluation set. Keep requests, work orders and visits together inside the modular Java application. Communication and supplier integration own their records and expose explicit interfaces. Separate deployment can be evaluated if scaling or reliability needs diverge. Python supports evaluated AI tasks. No business decision depends on an AI response.

The early integration exercise uses a simulated ERP endpoint and two synthetic supplier contracts to compare units, availability and partial failures. It does not create orders. Compare direct API use with MCP for a shared read operation before extending tool access.

| Remaining question | Decision owner |
|---|---|
| Which ERP interfaces and permissions exist? How does the ERP define available stock, freshness and the mapping from manufacturer part numbers to commercial items? | ERP administrator and procurement lead |
| Which cases require additional restrictions or explicit customer acceptance? | Customer maintenance manager and service manager |
| Can an incident span several machines, and when does a new fault need a separate request? | Support lead and maintenance engineer |
| Which contract terms apply when coverage changes during a job? Who can authorize exceptional work? | Contract administrator and commercial lead |
| What are the retry, escalation and dispute deadlines? When can a declined case close or reopen? | Service manager and customer representative |
| Which factories need offline operation, and what demand peaks must the pilot support? | Dispatcher and field technician representative |

## Appendix | Target architecture

These diagrams show the proposed design. The current implementation covers Python classification, structured model proposals, a local MCP adapter and a Java API for synthetic read-only ticket lookup. The industrial workflow, authenticated users, ERP, supplier integrations and knowledge retrieval are planned. The diagram separates logical responsibilities from deployment choices.

### Business systems and access

```mermaid
flowchart TD
    Users["Customers and service staff"] --> UI["React and TypeScript portal"]
    UI <-->|"OIDC login with PKCE"| KC["Keycloak"]
    UI -->|"Authenticated requests"| J["Java and Spring Boot maintenance API"]
    J -.->|"Issuer and key metadata"| KC
    J --> DB[("PostgreSQL · Maintenance records, approvals and audit")]
    J --> E["ERP adapter"]
    E --> ERP["Existing ERP · Inventory, purchasing and finance"]
    J --> S["Supplier adapters"]
    S --> Partners["Supplier APIs · Offers and external availability"]
    J <-->|"Scoped delegation"| AI["Python and FastAPI assistant"]
    AI --> MCP["MCP tools"]
    MCP -->|"Recheck user and resource access"| J
```

Java applies business permissions to each operation. Keycloak handles sign-in. Keep ERP and supplier credentials inside the integration boundary. The assistant may request an authorized lookup. A human approval for a proposed action and the ERP's confirmation of execution are separate events.

### Knowledge, models and workflow state

```mermaid
flowchart TD
    Docs["Approved manuals and intervention reports"] --> Ingest["Ingestion, revision checks and embeddings"]
    Ingest --> Index[("Knowledge index · PostgreSQL and pgvector")]
    AI["Python AI orchestration"] --> R["Permission-filtered hybrid RAG"]
    R <-->|"Keyword and vector search"| Index
    R -.->|"Optional relationship search"| G["GraphRAG experiment · Neo4j candidate"]
    R --> Evidence["Applicable passages and citations"]
    Evidence --> AI
    AI <-->|"Structured outputs"| LLM["Ollama or approved model provider"]
    AI <--> State[("PostgreSQL · Scoped memory and workflow checkpoints")]
```

The three PostgreSQL stores represent separate responsibilities. They can initially share one instance with separate schemas and permissions. The knowledge index is derived from approved sources. Apply customer, document and equipment-revision constraints before evidence reaches the model. Cite the applicable source or abstain when evidence is insufficient.

**GraphRAG decision.** Test questions that span a machine, its retrofit history, replaced components and applicable manual revisions. Compare with SQL joins and hybrid RAG on the same permission-scoped questions. Adopt graph retrieval only if the improvement in correct, grounded answers warrants the additional latency and operational work. Human reviewers validate part compatibility.

**Workflow example.** A technician asks which manual applies after a retrofit and whether the referenced item is in stock. Retrieval finds the authorized document revision. Java resolves the approved ERP item and requests current stock for the permitted warehouse. The answer separates the manual citation from the time-stamped ERP observation. If stock cannot be verified, the documented evidence remains useful and availability stays unknown.

**Operations and evaluation.** Use Docker and CI for regression checks. Assess MCP reuse with a second client. Evaluate bounded agents, approvals and recovery before enabling writes. Plan OpenTelemetry, Prometheus and Grafana for operational evidence. Kubernetes and cloud deployment remain later milestones.
