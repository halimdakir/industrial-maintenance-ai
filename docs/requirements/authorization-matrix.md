# Industrial Maintenance AI | Breakdown authorization matrix

**Draft 0.1 · For review**

This draft applies the [approved operating decisions](business-vision-and-scope.md#2-operating-decisions) to the [breakdown workflow](breakdown-workflow.md). It describes planned business permissions. The proposed limits on staff access still need review.

## Who decides access

Keycloak authenticates users. Java checks the requested action against the caller’s current authority and the customer that owns the record. A request reference, a tenant supplied by the caller or an AI tool proposal cannot establish access. Python and MCP cannot grant permissions.

**Proposed default.** Deny an operation if Java cannot establish the required permission or resource scope. Apply the same checks to direct lookups, search results and linked records. Permission to see a request summary does not give access to its intervention reports or communication history.

## Customer access

Under [D2](business-vision-and-scope.md#2-operating-decisions), a customer can read an update only when **all** of these conditions hold.

1. The reader has a verified identity and current membership in the customer organization that owns the request.
2. The reader is the verified requester **or** a designated contact for this request.
3. The reader has current access to both the site and the installed machine.
4. If the case is restricted, the reader also has an explicit grant for that case.

Show only the latest update published for that reader, the publication time and the next customer-facing action if known. Keep internal notes, private contact details and supplier costs private. Return the same response for missing and inaccessible requests. Recheck recipient access before sending or retrying a notification.

| Actor | Permitted action | Limit |
|---|---|---|
| Unverified reporter | Give support a new breakdown report | Support can record the report without revealing whether a request exists. |
| Verified requester or designated contact | Read a published update through the portal or verified support channel | Apply all four conditions above. An asset label or earlier notification proves no current entitlement. |
| Customer administrator | Maintain membership and site access within delegated limits | Administration alone grants no case access. |
| Customer maintenance manager | Nominate operational contacts and accept or dispute completed work | Apply the customer read rules before sharing details. Authority to respond on behalf of the customer requires a separate check. |

## Provider access

The [responsibilities](business-vision-and-scope.md#4-responsibilities) define who makes each decision. **Proposed scope** limits staff to the customers, sites or assigned jobs they serve and the information needed for each action. A person holding several responsibilities must qualify for each operation on the specific record.

| Responsibility | Action | Required scope or limit |
|---|---|---|
| Support agent | Record and qualify reports, verify contacts and publish updates | Work within the assigned customer or site. Verify identity and check recipient access separately before disclosure. |
| Support lead | Confirm duplicate links and follow up failed notifications | Check both records belong to the same customer before linking. Preserve the original reports and delivery attempts. |
| Equipment data steward | Reconcile installed machine records | Limit edits to managed equipment. Refer configuration changes to the maintenance engineer. |
| Contract administrator | Validate coverage | Record the applicable signed revision, amendments and exclusions. Escalate conflicting terms before a new commitment. |
| Commercial lead | Authorize terms for uncovered work | Limit the decision to the specified work. The service manager still authorizes operational scope. |
| Maintenance engineer | Validate technical applicability and part compatibility | Use the specific machine configuration and applicable documentation. |
| Service manager | Authorize work, resolve exceptions, close or reopen a request | Check the [closure conditions](breakdown-workflow.md#service-request-lifecycle) before closing as resolved. Record the reason for closure or reopening. |
| Dispatcher | Check availability, schedule and reassign work | Confirm assignment only for authorized scope with coverage or commercial authorization and any required technical clearance. |
| Technician or subcontractor | Read assigned job details and record the intervention and follow-up | Require a current assignment. Subcontractors also need an explicit, unexpired scope. Reassignment ends access derived from the previous assignment. |
| Authorized coordinator | Check ERP stock for an assigned job | Require a verified item and permitted location. The lookup cannot reserve stock or place orders. Who receives this permission remains open. |
| Platform administrator | Operate the service | Technical privileges alone grant no routine access to customer records. |

The ERP retains inventory and purchasing authority. Supplier clients may exchange only agreed commercial data. A partner credential grants no access to customer cases. Quotation acceptance and purchasing are outside this pilot.

## Access checks for the pilot

Use the same [two-visit request](breakdown-workflow.md#work-order-and-repeat-visits) for these checks. Change one condition at a time.

| Situation | Expected outcome |
|---|---|
| Verified requester meets all conditions for an ordinary request | Show the published customer update. Omit the technician’s internal report. |
| A colleague has the same site and machine access but no relationship to the request | Return the same response as for a missing reference. |
| A reader from another customer supplies the correct request reference | Return the same response as for a missing reference. |
| A designated contact meets the ordinary conditions but the case becomes restricted | Withhold the update until an explicit case grant exists. A grant alone cannot replace site or machine access. |
| A recipient loses site access between a failed email and a callback | Withhold the update on the callback. Preserve the failed attempt. |
| A technician is replaced before visit two | Deny further reads and reports based on the old assignment. Preserve authorship of the first report. |

## Decisions still needed

| Question | Proposed decision owners |
|---|---|
| Who approves, reviews and revokes contact designations, equipment access and restricted case grants? Can anyone approve their own access? | Customer maintenance manager and service manager |
| Which cases are restricted, and what additional checks apply to provider staff? | Customer maintenance manager and service manager |
| Which customer, site or team assignments cover shared support queues and temporary cover? | Support lead and service manager |
| Who may accept or dispute work for a customer, and how is delegation verified? | Customer maintenance manager and service manager |
| Which staff can query each ERP location for an assigned job? | ERP administrator and procurement lead |
