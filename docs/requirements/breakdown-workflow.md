# Industrial Maintenance AI | Breakdown workflow

**Draft 0.2 · For review**

This draft follows one breakdown from the first report to closure. It uses the [domain glossary](domain-glossary.md) and applies the [approved operating decisions](business-vision-and-scope.md#2-operating-decisions). The diagrams propose names for business stages. The workflow is planned.

## Customer status lookup

The first demonstration starts with an existing synthetic request. A customer signs in through Keycloak and enters the request reference. Java checks the customer organization and current access on every lookup. The verified requester or a designated contact needs site and equipment access. A restricted case also requires an explicit case grant.

For an authorized reader, show the latest update published for that reader, its publication time and the next customer-facing action if known. Keep internal notes, private contact details and supplier costs out of the response. The lookup works without AI or a live stock query.

> **Demande DI-1042 · Mise à jour le 10 décembre 2026 à 14 h 30 (heure de Paris)**
>
> La première intervention est terminée. Nous attendons une pièce. Nous vous communiquerons la date de la prochaine visite dès qu’elle sera confirmée.

For both a missing reference and a request the reader cannot access, use the same response, for example « Demande indisponible. » For an authorized reader with no eligible publication, use « Aucun point de situation publié pour le moment. »

## Telephone and email intake

A person can report a breakdown by telephone or email without an account. Retain the reporter's claimed identity and channel separately from the authenticated support employee recording the report. Record receipt time, missing facts and any verification outcome. An unverified report can remain unlinked to a customer, machine or existing request.

Neither a familiar sender address, caller ID nor a correct reference proves identity. Acknowledge receipt without confirming a case, giving a status or quoting earlier correspondence. Verify the person through a trusted channel such as a callback to a previously registered contact. Record a verified requester relationship separately when established. Before disclosure, check the [current customer permissions](authorization-matrix.md#customer-access) and the [recipient's eligible revision](../architecture/identity-and-tenancy.md#publication-visibility). Linking a duplicate report gives no new access.

## Handling a breakdown

| Use case | Responsible person and outcome | Exception or handoff |
|---|---|---|
| Record a phone call or email | Support records the reporter, agent, channel, receipt time, site, machine description, impact and missing details. | An unverified caller can file a report. Verify identity through the portal or a registered callback channel and check case access before disclosing anything about an existing request. |
| Identify the incident | Support checks the installed machine and reported symptoms, then opens a request or links a repeat contact. | If two machines match « l’ensacheuse de la ligne 3 », ask for the asset label. Keep the report pending while uncertain. The support lead confirms duplicate links and preserves both submissions. |
| Authorize work | The service manager approves the scope. Record the exact contract revision and coverage decision on the work order. Obtain commercial authorization for uncovered work and any required technical clearance. | Refer expired, amended or conflicting terms to the contract administrator before a new commitment. Preserve the earlier decision. |
| Assign a visit | The dispatcher can check availability early and confirms the assignment only after all required decisions are in place. | Reassignment ends the previous technician’s assignment-based access. A subcontractor needs an explicit, time-limited scope. |
| Report an intervention | The assigned technician records the machine, author, times, findings, work performed, outcome and remaining actions. | If a part is needed, procurement checks availability, the dispatcher owns rescheduling and support keeps the customer informed. |
| Review the outcome | The service manager checks open actions and the final customer communication before recording a closure decision and reason. | A dispute keeps the request open for review. Record a refusal of further work separately from technical resolution. |

## Service request lifecycle

In this proposed sequence, a report can remain pending before a request exists. For every open request, identify the next action and its owner, including during waits for parts or a customer response.

```mermaid
flowchart TD
    Open["Open request"] -->|"Fault resolved"| Review["Closure review"]
    Review -->|"More work needed"| Open
    Review -->|"Customer disputes outcome"| Dispute["Open for dispute review"]
    Dispute -->|"Further work agreed"| Open
    Dispute -->|"Dispute settled"| Review
    Review -->|"All closure conditions met"| Closed["Closed as resolved"]
    Closed -->|"Service manager records reopening reason"| Open
```

Only the service manager can close a request as resolved. Confirm technical resolution, no outstanding actions, publication of the final update, successful notification of that update and explicit acceptance where required. Missing evidence keeps the request open. Silence cannot establish acceptance.

## Work order and repeat visits

In the bagging machine example, one work order covers both visits. Scheduling a visit creates a plan. The intervention report records what actually happened.

```mermaid
flowchart TD
    Check["Check scope, coverage and clearance"] -->|"Authorized"| Assign["Dispatcher confirms assignment"]
    Check -->|"Decision missing or scope changed"| Hold["Refer for review"]
    Hold -->|"Decision recorded"| Check
    Assign --> Visit["Technician performs and reports intervention"]
    Visit -->|"Part needed"| Wait["Procurement checks availability"]
    Wait -->|"Part ready for the visit"| Check
    Visit -->|"Fault resolved"| Review["Service manager reviews request"]
```

After visit one, the maintenance engineer checks compatibility. An authorized coordinator checks the verified ERP item for the assigned job and records the location, unit, physical and available quantities and observation time. An ambiguous match needs clarification. Stale or missing data leaves availability unconfirmed. A supplier offer cannot establish local availability. The lookup neither reserves nor orders a part.

Before visit two, the dispatcher rechecks authorization for the remaining work. If the scope has changed, the service manager reviews it before reassignment. The first report and the time spent waiting for the part remain in the history.

## Customer update and delivery

Support can publish an update while work is still in progress. For each revision, retain the author, content, publication time and intended recipients. Track each attempt by recipient, channel, time and outcome. Check current access before each disclosure.

```mermaid
flowchart TD
    Published["Published revision"] --> Check{"Still authorized and eligible?"}
    Check -->|Yes| Attempt["Delivery attempt"]
    Check -->|No| Stop["Withhold delivery"]
    Attempt -->|"Confirmed"| Delivered["Successful notification"]
    Attempt -->|"Failed"| FollowUp["Support lead owns follow-up"]
    Attempt -->|"Unknown"| Unknown["Delivery unconfirmed"]
    FollowUp -->|"Another verified channel"| Check
    Published -->|"Correction needed"| Correction["Publish a linked revision"]
    Correction --> Check
```

Apply the [proposed correction and withdrawal rules](../architecture/identity-and-tenancy.md#corrections-and-changes-in-access) to pending deliveries. Keep the original revision and all attempts. A failed message followed by a successful callback leaves two records. An unknown outcome cannot count as success. Record any response from the customer maintenance manager separately, including acceptance or a dispute.

## Decisions still needed

- **Support lead and maintenance engineer** — Should support issue a request reference before identifying the machine? When does a second fault or another affected machine need its own request?
- **Service manager and contract administrator** — When does additional work need a new work order instead of a revised authorization?
- **Service manager and customer maintenance manager** — Which recipients must receive the final update, and when is explicit acceptance required?
- **Support lead and customer representative** — Who may cover an absent support lead, how quickly must corrective follow-up occur and how should support investigate unknown delivery outcomes?

The [remaining discovery questions](business-vision-and-scope.md#8-delivery-constraints-and-remaining-discovery) cover deadlines, declined work, reopening conditions and ERP freshness.
