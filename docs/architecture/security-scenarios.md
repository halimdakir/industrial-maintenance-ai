# Identity threats and acceptance scenarios

**Proposed verification plan.** These synthetic scenarios describe expected results for the French pilot. No implementation or test results are implied. Use the [sign-in and API contract](authentication.md), [grant matrix](../requirements/authorization-matrix.md) and [transaction proposal](tenant-data.md) as the test oracles.

## Threats and controls

| Boundary and asset | Threat | Control and remaining exposure |
|---|---|---|
| Browser, Keycloak and Java | Sign-in substitution, token replay or account takeover | Bind each sign-in attempt, validate API credentials and review replacement identities. PKCE does not protect an already stolen bearer token. |
| Customer to Java | Customer switching, reference guessing or pooled permissions | Check one current context and conceal missing and denied cases. Compare timing as well as payloads. |
| Administrators and provider staff | Self-grants, stale assignments or inherited privileges | Check current mandate, independent approval and assignment end. Linked identities and alternate roles must not evade checks. |
| Support and communication | Impersonation, incorrect recipient, stale correction or duplicate notification | Verify independently and check each disclosure. Previously delivered content can remain outside platform control. |
| Java to storage | Cross-tenant links, stale snapshots, partial writes | Constrain links and coordinate changes. Review the allowed window for an in-flight read. |
| Tools, partner systems and logs | A service acts beyond its caller's authority or reveals confidential data | Keep identities separate, minimize responses and redact telemetry. Future delegated calls require independent verification at Java. |

## Repeatable setup

Use a fresh synthetic fixture per row. Freeze the clock at 2026-12-17 10:00 UTC. Use a configured test issuer, API audience, read scope and credentials valid from 09:55 to 10:05. Generate credentials at test time. Never store them in reports.

- A owns site A1, installation A1-M and request DI-1042. B owns site B1, installation B1-M and DI-2042. DI-9999 is absent. Both cases start ordinary.
- Camille belongs to A and B. In A, Camille is the verified requester with both site and machine access. In B, Camille has membership only. Alex has the same customer role and equipment grants in A but no request relationship. Lou is a delegated administrator in A only.
- Revision 1 for DI-1042 is addressed only to Camille at 09:58. Its public status is « Intervention planifiée ». Add separate synthetic markers for internal notes, private contacts, costs and B's data. No eligible reply may contain them.
- Use one assigned support agent, an independent grant approver and two technicians. Give the support agent intake authority and assign technician one to the first visit. Record the initial effective periods and audit history. Default to Camille acting for A. Set dependency counters to zero before each action.

## Checks

Keep unrelated preconditions fixed. Reset between variants. Capture status, response fields, redacted reason, protected calls and committed changes. For concealed results compare with DI-9999 under the same caller and context. Ignore opaque request IDs when comparing.

| ID | Action | Expected evidence |
|---|---|---|
| I1 | In separate sign-ins change state, nonce, redirect URI or verifier. Retry a used code and an expired code. | Reject at the appropriate callback, exchange or token validation stage. Zero protected reads. |
| I2 | Omit the token, change signature, issuer or audience, present an ID token, or move time outside validity beyond configured skew. | 401 and no business read for each. |
| I3 | Rotate the signing key. Exercise valid cached key, newly published key, absent key after successful refresh and unavailable required keys. | Valid keys pass authentication, known absence gives 401, unavailable verification gives 503. Check refresh bounds. |
| I4 | Use a valid token without read scope, then an enrolled but suspended principal with valid credentials. | 403, no case query. Logout and an invalid credential are separate cases. |
| I5 | Change an upstream identity to a new subject with Camille's email. Attempt to bind an identity already used by Alex. | Neither obtains Camille's grants. Require continuity review. Replaced credentials cannot use the old binding. |
| I6 | Suspend and reactivate Camille after review. Replay the pre-suspension token. Retire the binding and try the same login again. | Deny both stale attempts. Keep original authorship and require a verified active binding and fresh credentials for any future access. |
| I7 | Where renewal is enabled, refresh, reuse the replaced refresh token and end the session. | Reject renewal with replaced credentials. Clear client state. Measure any remaining access-token validity separately from logout. |
| A1 | Read DI-1042 with AI, ERP and suppliers offline. | 200 with revision 1 public fields only. Zero external business calls. |
| A2 | Switch to B and supply DI-1042. Then act for A and supply DI-2042. Repeat as Alex and Lou in A against DI-1042. | Each response matches the missing reference. No implicit customer switch, role override or disclosure. |
| A3 | Restrict DI-1042. Give Camille an approval role and attempt self-approval. Then have the independent approver grant access. | Conceal before approval, reject self-approval without mutation, permit the currently eligible reader after independent approval. |
| A4 | Lou tries to add an employee to B. End Camille's A membership, then re-enroll Camille in A. | Deny the cross-customer change. B remains intact. No old grants, designation or recipient status return in A. |
| A5 | Start each variant with a restricted case and an approved grant for Camille. Remove site access, remove machine access or expire the case grant. Reuse an otherwise valid token. | Each loss independently conceals the request. Record the correct internal cause. |
| A6 | Send an unsigned customer header and a service credential without a delegated reader. Repeat with a proposed tool argument naming customer B. | Neither can establish customer authority. No case disclosure. Reuse this check at the future tool boundary. |
| P1 | Designate Alex after revision 1. Publish revision 2 to Alex. Correct it with revision 3 addressed to Alex and then withdraw revision 3. | Authorized empty response, revision 2, revision 3, then empty again. Preserve all history. No earlier content resurfaces. |
| P2 | After a failed delivery revoke Camille's machine access, retry, then restore machine access without republication. | No retry dispatch. While revoked, conceal the case. After restoration show no eligible publication under the proposed policy. |
| P3 | Submit a call and email without an account claiming DI-1042. Link the reports after investigation. | Preserve two reports and recording agent identities. Reveal nothing before independent verification and authorization. Linking confers no rights. |
| D1 | Attempt a recipient link across customers and then across two requests in A. Reuse DI-1042 in B with a distinct marker. | Reject both bad links without partial writes. The A lookup still returns only A's update. |
| D2 | Interrupt policy storage and then publication retrieval separately. | 503 without stale data or a fixture response. No failed read is reported as an empty result. |
| D3 | Pause a former technician's submission before assignment validation. Commit replacement in another session, then resume. | Deny the stale submission, keep the first report and commit no second report. |
| D4 | Race a membership end against grant activation on the same parent. Repeat in reverse order. | Neither order leaves active dependent access after departure. No partial approval. |

## Revocation experiment

Use the A1 fixture, two PostgreSQL sessions and explicit synchronization points. Avoid timing sleeps.

1. In session W revoke site access and pause before commit. Commit W, then start reader R with the same JWT. Expect 404.
2. Reset. Let R take its statement snapshot and pause before returning the projection. Commit W, then release R. Under the proposed overlap rule R may return the earlier authorized revision. A fresh request must return 404.
3. Reset. Roll back W before R begins. Expect revision 1. Repeat with a failed dependent write and confirm no partial revocation was committed.

Any unauthorized disclosure, unauthorized write or secret in diagnostic output blocks acceptance. Verify the audit trail without printing tokens or protected payloads. Preserve the independent English regression suite. Add these checks to CI as each capability becomes executable.
