# Industrial Maintenance AI | Breakdown authorization matrix

**Draft 0.2 · For review**

This draft applies the [approved operating decisions](business-vision-and-scope.md#2-operating-decisions) to the [breakdown workflow](breakdown-workflow.md). It describes planned business permissions. The [approved pilot policies](../decisions/0004-identity-and-tenancy.md) constrain the proposed staff limits and grant owners below.

## Who decides access

Keycloak authenticates users. Java checks the requested action against the caller’s current authority and the customer that owns the record. A request reference, a tenant supplied by the caller or an AI tool proposal cannot establish access. Python and MCP cannot grant permissions.

**Proposed default.** Deny an operation if Java cannot establish the required permission or resource scope. Apply the same checks to direct lookups, search results and linked records. Permission to see a request summary does not give access to its intervention reports or communication history.

## Customer access

Under [D2](business-vision-and-scope.md#2-operating-decisions), a customer can read an update only when **all** of these conditions hold.

1. The reader has a verified identity and current membership in the customer organization that owns the request.
2. The reader is the verified requester **or** a designated contact for this request.
3. The reader has current access to both the site and the installed machine.
4. If the case is restricted, the reader also has an explicit grant for that case.

Show only the latest eligible update published for that reader, the publication time and the next customer-facing action if known. Keep internal notes, private contact details and supplier costs private. Return the same response for missing and inaccessible requests. Recheck recipient access before sending or retrying a notification.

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
| Support lead | Confirm duplicate links, follow up failed notifications and oversee withdrawals and corrections | Check both records belong to the same customer before linking. Preserve the original reports and delivery attempts. |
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

## Customer lookup decision

**Approved business checks, proposed HTTP mapping.** The diagram starts after authentication and operation permission checks. Apply the [failure contract](../architecture/authentication.md#french-status-api) at every dependency boundary. A failed check due to an outage stops the read with 503. Only known outcomes follow the arrows.

```mermaid
flowchart TD
    Start["Authenticated customer with read scope"] --> Tenant{"Current membership and request in selected customer?"}
    Tenant -->|No| Hide["404 · Unavailable"]
    Tenant -->|Yes| Contact{"Verified requester or designated contact?"}
    Contact -->|No| Hide
    Contact -->|Yes| Site{"Current site and machine access?"}
    Site -->|No| Hide
    Site -->|Yes| Restricted{"Restricted case?"}
    Restricted -->|Yes| Grant{"Current approved case grant?"}
    Grant -->|No| Hide
    Grant -->|Yes| Eligible{"Eligible publication for this recipient?"}
    Restricted -->|No| Eligible
    Eligible -->|No| Empty["200 · No eligible update"]
    Eligible -->|Yes| Show["200 · Latest eligible update"]
```

## Grant ownership and lifecycle

**Approved constraints.** Membership administration stays within delegated customer boundaries. Provider access requires explicit assignment. Customer maintenance management and the provider service manager coordinate classification. A restricted grant requires an authorized customer maintenance manager independent of both applicant and beneficiary, including across linked accounts. [ADR-0004](../decisions/0004-identity-and-tenancy.md#business-persistence) confirms this approver role. The [mandates to suspend or remove access](#mandates-to-suspend-or-remove-access) are approved for the pilot. Other mandates and review deadlines remain open.

**Proposed ownership.** The approving authority below also reviews and requests removal within its own scope. Removing access requires a mandate. The initiator can request early removal. A beneficiary cannot approve their own access. Applying this last restriction beyond restricted grants is a proposed safeguard.

| Authority being granted | Requested or evidenced by | Approval and review owner | Scope ends on |
|---|---|---|---|
| Delegated customer administration | Verified customer representative | Customer maintenance manager under recorded delegation | Delegation expiry or withdrawal |
| Customer membership | Customer manager | Delegated customer administrator | Departure or expiry |
| Site access | Customer supervisor | Delegated administrator for that site | Transfer or loss of membership |
| Installed machine access | Site supervisor | Customer maintenance manager for that site | Machine transfer or loss of site access |
| Verified requester link | Assigned support agent records identity evidence | Support lead verifies the link | Invalidated link or membership end |
| Designated contact | Customer maintenance manager nominates | Authorized customer delegate checks nomination and identity | Replacement or membership end |
| Restricted case grant | Requester or sponsor identifies need | Authorized customer maintenance manager independent of both applicant and beneficiary | Case-specific expiry, loss of prerequisite or classification change |
| Provider customer or site assignment | Support lead or operational lead | Service manager | End of cover, reassignment or expiry |
| Job assignment | Dispatcher checks work authorization and clearances | Authorized dispatcher within service manager's approved scope | Replacement, completion or expiry. Subcontractors require an end time. |

1. **Request.** Identify beneficiary, customer, specific resource, operation, reason, start, end and requester. A pending request gives no access. Record an explicit review date for open-ended authority. Record classification separately. Hold disclosure if classification cannot be established.
2. **Decide.** Java checks the approver's current mandate and separation of duties against the person, including linked accounts. Record approval or rejection against the exact request version. A material change requires fresh approval.
3. **Activate.** Java rechecks prerequisites and authority at activation. Use an inclusive start and exclusive end. Prevent duplicate active grants for the same scope. A denied, expired or revoked grant cannot authorize a read, and neither can a suspended login or person.
4. **Review and end.** Review on role, site, employment, classification or assignment changes and at a recorded review date. Revoke overdue access. Enforce expiry on each read even if cleanup has not run. Record who changed what, when and why. End dependent rights together. Preserve unrelated grants and earlier authorship.
5. **Restore.** Issue new decisions for ended grants. A revoked grant never returns. Only a login or a person can be suspended temporarily. Require a review by someone other than the person who suspended it before reactivation. Rejoining never reactivates an old membership. Re-evaluate [publication visibility](../architecture/identity-and-tenancy.md#publication-visibility) before any disclosure or retry.

### Mandates to suspend or remove access

**Approved by the project owner on 2026-12-27.** Each mandate names one person. Nobody approves their own mandate or acts on their own access. A mandate never allows creating, extending or restoring access.

| Mandate | Holder | Named by | Allows |
|---|---|---|---|
| Platform | Provider manager | Managing director | Suspend a login or a person across all customers |
| Customer | Customer administrator or provider service manager | Customer maintenance manager | Permanently remove access at that customer only |

- Keep at least three platform mandate holders. Having fewer never blocks a suspension.
- A platform mandate does not allow removing access at a customer. That requires a mandate for the customer.
- Revoking site access also revokes that person's machine access at the site. Current and future grants end together.
- Revoking a membership also revokes that person's current and future mandates at that customer. Mandates at other customers stay.
- The database cannot check a holder's job or the role of the person who named them. Verify both before recording a mandate.

### Proposed pilot safeguards

- **First administrator.** A customer representative named in the signed service agreement nominates the administrator. An assigned provider service manager verifies the representative's mandate through a previously established channel independent of the nomination. Verify the nominee's identity separately. Require the customer maintenance manager's documented approval under the agreement before activation. Record the evidence reference, customer, delegation limits and decision. Keep the nominee, nominator and verifier distinct. The nominee cannot approve the delegation. Neither an email domain nor platform administration is sufficient.
- **Restricted cases.** A separate authorized customer maintenance manager must approve the exact beneficiary, case, operation and validity period. Check that the approver is neither the person applying nor the beneficiary, including across linked accounts. Classification alone grants nothing. If no independent approver is available, keep the request pending and withhold access.
- **Emergency revocation.** A customer mandate holder may immediately remove access at that customer. Commit the removal, dependent invalidations and mandatory audit record together. Record actor, affected principal, customer, scope, reason, time and outcome. Log denied attempts separately. If the transaction fails, report failure and escalate for containment. Notify the affected authority owner and require independent follow-up review. Restoration follows the ordinary approval process.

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
| Which onboarding evidence and fallback verification channels are acceptable? | Customer representative and provider service manager |
| Who reviews each use of a mandate and sets the review deadline and audit retention? | Customer maintenance manager and service manager |
| Who confirms the proposed grant owners, temporary delegates and review deadlines? | Customer maintenance manager and service manager |
| Which cases are restricted, and what additional checks apply to provider staff? | Customer maintenance manager and service manager |
| Which customer, site or team assignments cover shared support queues and temporary cover? | Support lead and service manager |
| Who may accept or dispute work for a customer, and how is delegation verified? | Customer maintenance manager and service manager |
| Which staff can query each ERP location for an assigned job? | ERP administrator and procurement lead |
