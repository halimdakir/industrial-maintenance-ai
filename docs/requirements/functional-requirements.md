# Industrial Maintenance AI | Breakdown pilot functional requirements

**Draft 0.2 · For review**

These requirements translate the [approved pilot scope](business-vision-and-scope.md#3-first-delivery-and-scope) into observable outcomes. The scenarios use synthetic data from the [two-visit breakdown workflow](breakdown-workflow.md). They describe expected behavior for the planned French service. The existing English ticket lookup and its evaluation results remain separate.

## Functional requirements and business rules

The identifiers below link each requirement to its acceptance scenarios. The [operating decisions](business-vision-and-scope.md#2-operating-decisions) and [exception rules](business-vision-and-scope.md#6-example-and-exception-rules) govern the pilot.

| ID | Required behavior |
|---|---|
| FR-01 | Let an authenticated customer look up a request in French without AI. Show the published status, publication time and next customer-facing action if known. |
| FR-02 | Java checks the reader’s current customer membership, relationship to the request, site and machine access and any required case grant before each disclosure. Return the same customer response for missing and inaccessible references. |
| FR-03 | Let support record phone and email reports without AI or a reporter account. Keep the verified requester relationship separate. Preserve the reporter, recording agent, channel, receipt time, site, machine description, impact and missing details. |
| FR-04 | Keep uncertain machine matches pending. Let support link repeat contacts to a request while retaining each original report and the support lead’s confirmation of duplicate links. |
| FR-05 | Allow availability checks before authorization. Require a work order with manager-approved scope, applicable coverage or commercial authorization, and any required technical clearance before confirming an assignment. Retain the contract revision and decision used. |
| FR-06 | End assignment-based access on reassignment. Require an explicit, time-limited scope for subcontractors. |
| FR-07 | Record each intervention separately with its machine, author, timestamps, findings, work and outcome. Keep outstanding actions and their owners visible to responsible staff across visits. |
| FR-08 | Let an authorized coordinator check a verified ERP item for an assigned job. Distinguish physical and available stock. Keep the query read-only and report uncertainty when availability cannot be established. |
| FR-09 | Preserve each published update’s content, author, recipients, revision and publication time. Link corrections to the original. Record each recipient’s delivery attempts, channel, time, outcome and any response. |
| FR-10 | Allow the service manager to close a request as resolved only after technical resolution, completion of open actions, final publication, successful notification and any required explicit acceptance. Keep disputes open for review. Record the reason for closure or reopening. |

## Acceptance scenarios

Use request **DI-1042** for the bagging machine on line 3. Run each scenario independently. For a denied operation, verify that no protected data was disclosed and no unauthorized business change occurred. Any observed unauthorized disclosure blocks pilot acceptance.

### French status lookup

| Scenario | Given | When | Then |
|---|---|---|---|
| AC-01 · FR-01 | The verified requester has current access. Support published an update at 14:30 Paris time on 10 December 2026. A later internal note suggests a visit date. | The requester looks up DI-1042 with AI unavailable. | Show the French update, its publication time and the promised scheduling follow-up. Omit the tentative date, internal notes, private contacts and supplier costs. |
| AC-02 · FR-02 | A signed-in reader belongs to another customer, or is a same-site colleague with machine access but no relationship to the request. | Each reader looks up DI-1042 and a missing reference. | Both lookups give the same unavailable response for each reader. |
| AC-03 · FR-02 | A previously eligible recipient remains a designated contact with current site and equipment access after the case becomes restricted. | The contact looks up the case before and after receiving an explicit case grant, then again after losing machine access. | Only the middle lookup returns the published update. |

### Intake and qualification

| Scenario | Given | When | Then |
|---|---|---|---|
| AC-04 · FR-03, FR-04 | AI is unavailable. An unverified caller reports « l’ensacheuse de la ligne 3 ». Two machines match. | Support records the call and asks for the asset label. | Save the intake details with machine identity pending. Neither attach the report to a guessed machine nor confirm that DI-1042 exists. |
| AC-05 · FR-04 | A call and an email describe the same incident. Support confirms the machine and the support lead confirms the duplicate. | Support links both contacts to DI-1042. | Staff can reconstruct each original contact, including its reporter, channel, receipt time and recording agent, under one request. |

### Authorization and assignment

| Scenario | Given | When | Then |
|---|---|---|---|
| AC-06 · FR-05 | The manager approved the scope. The work is outside coverage and needs technical clearance. | The dispatcher checks availability and tries to assign with either approval missing, then with both approvals present. | Availability is visible throughout. Only the last attempt confirms the assignment. Staff can identify the contract revision and authorizing decisions. |
| AC-07 · FR-05 | The applicable contract changed after visit one and its effect on coverage is unclear. | The dispatcher tries to commit to visit two. | Refer the change to the contract administrator before a new commitment. Preserve the decision used for visit one. |
| AC-08 · FR-06 | A technician’s only access came from an assignment that has since been transferred. The technician remains signed in. | The former assignee reads the job or submits a report. | Deny both operations. Preserve authorship of the first visit report. Repeat with a subcontractor whose scope has expired. |

### Visits and parts

| Scenario | Given | When | Then |
|---|---|---|---|
| AC-09 · FR-07 | Visit one identifies a required part. Both visits fall within the same authorized scope. | The technician submits the first report, then a second report after the return visit. | After visit one, DI-1042 stays open with procurement checking the part, dispatch rescheduling and support updating the customer. After visit two, both reports remain separately readable by authorized staff. |
| AC-10 · FR-08 | The simulated ERP reports 8 physical units and 3 available units for item P-17 at depot A at 09:00 Paris time. | The authorized coordinator checks the verified item for the job. | Show both quantities with their meanings, unit, reference, location and observation time. No reservation, order or stock change occurs. |
| AC-11 · FR-08 | The part maps to two possible ERP items. | The coordinator checks availability. | Ask for clarification and leave availability unconfirmed. Do not select either item automatically. |
| AC-12 · FR-01, FR-03, FR-08 | The ERP is unavailable or the observation is marked stale. | The coordinator checks stock while support records a report and a customer checks published status. | Availability remains unconfirmed. Intake and status lookup still work. |

### Publication and closure

| Scenario | Given | When | Then |
|---|---|---|---|
| AC-13 · FR-09 | Support has published an incorrect visit date. | Support publishes a correction. | Staff can reconstruct both revisions, their recipients and times. The correction links to the earlier revision. |
| AC-14 · FR-02, FR-09 | Email delivery fails. The support lead arranges a callback through a registered channel. | Support verifies the recipient and rechecks access. | If access remains valid, record the callback outcome separately from the failed email. If access was revoked, withhold the update. |
| AC-15 · FR-10 | Start from the eligible case in AC-17. Change one condition per run. | The manager tries to close with an outstanding action, failed notification, unknown delivery or missing required acceptance. | Each attempt leaves the request open. Neither a delivery receipt nor silence supplies acceptance. |
| AC-16 · FR-10 | The customer disputes the reported resolution. | The manager reviews the outcome. | Keep the case open for follow-up. If the customer declines further work, record that decision separately from resolution. |
| AC-17 · FR-10 | The fault is resolved, all actions are complete, the final update was successfully delivered and the customer explicitly accepted the work. | The service manager closes DI-1042 as resolved and records the reason. | The request is closed. Staff can trace the decision to the manager, reason, reports, final update, notification and acceptance. |

## Decisions that affect acceptance

The scenarios assume known case restrictions, acceptance obligations and stock freshness where relevant. The [open business questions](business-vision-and-scope.md#8-delivery-constraints-and-remaining-discovery) still govern how to determine them. The [authorization matrix](authorization-matrix.md#decisions-still-needed) proposes grant administration and provider scope for review.

The [authorized no-publication response](breakdown-workflow.md#customer-status-lookup) also covers a newly designated contact with no eligible revision. The timing of request creation and the rules for additional work remain [workflow decisions](breakdown-workflow.md#decisions-still-needed). The two-visit example assumes one work order covers both visits.
