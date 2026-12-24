# Identity and customer tenancy

[ADR-0004](../decisions/0004-identity-and-tenancy.md) records the approved pilot rules. The model below describes the planned French maintenance workflow. The [implemented English lookup](../architecture.md#current-ticket-read-path) uses a fixed synthetic caller.

## Operating context

A **principal** is the application's reference for a verified identity. Java resolves it from the trusted issuer and subject. Each verified pair maps to at most one principal. Account linking across issuers remains open.

A **tenant** is the customer organization that owns the service request. The equipment's legal owner can differ from its operator. Neither an asset label nor a legal ownership record identifies the caller's authority.

For each operation Java establishes **who is acting, for which customer, in what capacity and on which resource**. The selected customer must match the record's owner. An absent, ambiguous or stale context confers no access. Switching customers requires fresh verification. Never search other memberships for a more permissive result.

| Capacity | Evidence of authority | Limit |
|---|---|---|
| Unverified reporter | May supply an intake report to support | Cannot learn whether a request exists. |
| Customer employee | Current membership in the selected customer and the [D2 relationships](../requirements/authorization-matrix.md#customer-access) | A colleague at the same machine has no automatic case access. |
| Customer administrator | Explicit delegation for that customer and administrative action | Cannot administer another customer or read cases by virtue of the delegation. |
| Provider employee | Explicit assignment covering the customer, responsibility and relevant site or work | A dispatcher and technician can act on the same job for different purposes. Subcontractor scope must also expire. |
| Platform operator or partner client | Technical or integration permissions | Neither supplies a customer membership or a staff assignment. |

The assigned support agent records their own identity even when the reporter has no account. Verifying a caller does not by itself link them to the request.

Customer maintenance management nominates contacts and coordinates restricted classification with the provider service manager. Support verifies contacts. Customer communication records intended recipients separately from actual delivery. Classification and approval of an individual's restricted grant are separate decisions. The [proposed grant owners and lifecycle](../requirements/authorization-matrix.md#grant-ownership-and-lifecycle) need business confirmation.

## Conceptual relationships

Each membership and assignment belongs to one principal and one customer. A request relationship identifies a verified requester or designated contact for that request. The proposed recipient link connects a published revision to that relationship so a later designation cannot silently inherit its history.

```mermaid
erDiagram
    VERIFIED_IDENTITY }o--o| PRINCIPAL : identifies
    PRINCIPAL ||--o{ MEMBERSHIP : holds
    CUSTOMER ||--o{ MEMBERSHIP : admits
    PRINCIPAL ||--o{ PROVIDER_ASSIGNMENT : receives
    CUSTOMER ||--o{ PROVIDER_ASSIGNMENT : scopes
    CUSTOMER ||--o{ SERVICE_REQUEST : owns
    MEMBERSHIP ||--o{ REQUEST_RELATIONSHIP : supports
    SERVICE_REQUEST ||--o{ REQUEST_RELATIONSHIP : identifies
    SERVICE_REQUEST ||--o{ PUBLICATION : records
    PUBLICATION ||--|{ RECIPIENT : addresses
    REQUEST_RELATIONSHIP ||--o{ RECIPIENT : identifies
```

This is a conceptual view. Both ends of a request relationship must belong to the same customer. Each recipient must refer to the same request as the publication. Site, installed machine and restricted case permissions are additional checks. Their absence from the diagram never implies access.

## Publication visibility

First establish current case access. Missing and inaccessible references share the same response, for example « Demande indisponible. » Only an authorized reader may learn that they have no eligible publication.

For an authorized reader, select the latest eligible revision addressed to them. Show only the published status, publication time and next customer-facing action if known. With no eligible revision, use the [French workflow wording](../requirements/breakdown-workflow.md#customer-status-lookup) « Aucun point de situation publié pour le moment. » This also covers a new contact whose colleagues received previous updates. A failed dependency cannot establish an empty result.

### Corrections and changes in access

**Approved restoration rule.** After actual revocation, require new eligibility for a new revision. Restoring a grant cannot reopen an earlier recipient link. See [ADR-0004](../decisions/0004-identity-and-tenancy.md#business-persistence).

**Other lifecycle details proposed for review.** Keep a history of each publication, recipient relationship, author, decision, time, correction and delivery attempt. Evaluate the latest eligible revision in publication order for that recipient. Never infer eligibility from delivery, a current email address or membership alone.

| Change | Effect on visibility |
|---|---|
| New publication | Check current access for each intended recipient. Record the exact designation or requester link in force. A later designation requires a newly addressed revision. |
| Correction | Authorized support publishes a linked revision with a freshly checked recipient list. Mark the incorrect revision superseded for everyone, including omitted recipients. Never send or display it again. |
| Withdrawal | Only the assigned support lead with withdrawal authority may withdraw a revision. Record the actor, reason, affected recipients and time. Suppress further display and pending delivery on commit. Preserve original evidence. |
| Loss of permission | Block current reads and retries. End eligibility tied to revoked relationships or lost prerequisite grants. Adding a restriction alone blocks disclosure pending an explicit grant without cancelling an otherwise current recipient link. Preserve original recipients and attempts. |
| Restored access | Restoring a revoked grant permits a fresh case check only. Return the authorized no-publication message until support explicitly addresses a new revision to the restored reader after checking current access. Never reopen an old recipient link or resume its retries. |

A correction or withdrawal must not cause an older status to reappear as current. If the reader's last eligible status was invalidated, show the authorized no-publication message until a replacement is addressed to them. A separate update for another recipient alone does not supersede theirs. A completed delivery cannot be recalled. Escalate corrective communication to the support lead.

The support lead identifies delivered or potentially delivered copies, assigns corrective follow-up and records the outcome for each recipient. Recheck identity, access and eligibility before sending a replacement through a verified channel. Escalate unresolved contact or suspected disclosure without revealing content to a former recipient.

Backup withdrawal authority, notification deadlines and the effect of a temporary suspension without revocation still need agreement. Withhold disputed content pending review.

## Pilot examples

These examples illustrate the policy. They have not been executed.

| Change | Expected result |
|---|---|
| A person belongs to customers A and B. While acting for B they supply A's request reference. | Conceal A's request even if the person could read it after switching to A. |
| A designated contact joins after revision 1. Revision 2 names them as a recipient. | With current case access, show the no-publication message before revision 2 and only revision 2 afterward. |
| A restricted grant beneficiary also holds an approval role. | Reject self-approval. A different authorized approver is required. |
| A recipient loses machine access. The revocation commits before the next read. | Conceal the request despite the valid token and previous delivery. Preserve the delivery history. |
| A technician is replaced before the second visit. | The previous assignment gives no further access. The first intervention report keeps its original author. |
