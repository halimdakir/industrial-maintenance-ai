# Identity threats and acceptance scenarios

**Proposed verification plan.** These synthetic scenarios describe expected results for the French pilot. No implementation or test results are implied. Use the [sign-in and API contract](authentication.md), [grant matrix](../requirements/authorization-matrix.md) and [transaction proposal](tenant-data.md) as the test oracles.

## Threats and controls

| Boundary and asset | Threat | Control and remaining exposure |
|---|---|---|
| Browser, Keycloak and Java | Sign-in substitution, token replay or account takeover | Bind each sign-in attempt, validate API credentials and review replacement identities. PKCE does not protect an already stolen bearer token. |
| Customer to Java | Customer switching, reference guessing or pooled permissions | Check one current context and conceal missing and denied cases. Compare timing as well as payloads. |
| Administrators and provider staff | Self-grants, stale assignments or inherited privileges | Check current mandate, independent approval and assignment end. Linked identities and alternate roles must not evade checks. |
| Support and communication | Impersonation, incorrect recipient, stale correction or duplicate notification | Verify independently and check each disclosure. Previously delivered content can remain outside platform control. |
| Java to storage | Cross-tenant links, stale snapshots, partial writes | Constrain links and coordinate changes. Verify both commit orders against the approved snapshot rule. |
| Tools, partner systems and logs | A service acts beyond its caller's authority or reveals confidential data | Keep identities separate, minimize responses and redact telemetry. Future delegated calls require independent verification at Java. |

## Repeatable setup

Use a fresh synthetic fixture per row. Freeze the clock at 2026-12-17 10:00 UTC. Use a configured test issuer, API audience, read scope and credentials valid from 09:55 to 10:05. Generate credentials at test time. Never store them in reports.

- A owns site A1, installation A1-M and request DI-1042. B owns site B1, installation B1-M and DI-2042. DI-9999 is absent. Both cases start ordinary.
- Camille belongs to A and B. In A, Camille is the verified requester with both site and machine access. In B, Camille has membership only. Alex has the same customer role and equipment grants in A but no request relationship. Lou is a delegated administrator in A only.
- Revision 1 for DI-1042 is addressed only to Camille at 09:58. Its public status is « Intervention planifiée ». Add separate synthetic markers for internal notes, private contacts, costs and B's data. No eligible reply may contain them.
- Give Camille (in A and B), Alex and Lou (in A) active bindings, current memberships, the API read scope and operation permission for status lookup. Lou has no case relationship. Lou's administration mandate is separate. Remove only the specified permission in negative variants.
- Assign an intake agent and a support lead with withdrawal authority to A. Give a separate customer maintenance manager a current mandate to approve restricted grants in A. Record initial effective periods and audit history. Default to Camille acting for A. Set dependency counters to zero before each action.

### Additional fixtures

- **D1 only.** Create A's second ordinary request DI-1043 at A1-M with a verified requester link for Alex, who has no DI-1042 link. In B create another DI-1042 at B1-M with its own verified requester, valid relationship and distinct public marker. Keep all relationship IDs distinct. The duplicate public reference exists only in D1.
- **D3 only.** Use an authorized work order for A's DI-1042. Visit one already has a committed report R1 by technician one. Save its contents and author for comparison. Visit two has no report and an active assignment to technician one. Both technicians have report submission permission and clearance. Technician two has no assignment until the authorized dispatcher replaces technician one.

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
| I8 | With RFC 9207 enabled, test a matching issuer, then omit, duplicate or change `iss` on success and error callbacks. Test the dedicated callback of an issuer configured without support, both with and without `iss`. | Only valid success callbacks proceed to exchange. Reject missing required, duplicate, unexpected or mismatched values before exchange. Never trust an unverified error. |
| I9 | Drop a suspension event. Reconcile against a disabled account, replay the event and deliver an older enable event. Separately exceed the configured freshness limit with reconciliation unavailable. | A confirmed suspension gives 403 even with a valid token. Replays cannot restore access. Unverifiable stale state gives 503 without a case query. |
| A1 | Read DI-1042 with AI, ERP and suppliers offline. | 200 with revision 1 public fields only. Zero external business calls. |
| A2 | As Camille read DI-1042 in B and DI-2042 in A. As Alex and Lou read DI-1042 in A. Repeat each with only the operation permission removed, retaining valid credentials. | With permission each result matches DI-9999 (404). Without permission each gives 403 and zero case queries. No automatic context switch. |
| A3 | Restrict DI-1042. Camille applies for access and attempts approval through a second linked account with an approval role. Then use the independent approver. | Conceal before approval, reject self-approval without changing access, permit the currently eligible reader after independent approval. |
| A4 | Lou tries to add an employee to B. End Camille's A membership, then re-enroll Camille in A. | Deny the cross-customer change. B remains intact. No old grants, designation or recipient status return in A. |
| A5 | Start each variant with a restricted case and an approved grant for Camille. Remove site access, remove machine access or expire the case grant. Reuse an otherwise valid token. | Each loss independently conceals the request. Record the correct internal cause. |
| A6 | Send an unsigned customer header and a service credential without a delegated reader. Repeat with a proposed tool argument naming customer B. | Neither can establish customer authority. No case disclosure. Reuse this check at the future tool boundary. |
| A7 | In a fresh customer with no administrator, present a nomination without independent verification. Repeat with distinct verified parties and an agreement-backed mandate. | No activation on the first attempt. Record verification and activate only the delegated customer scope on the second. |
| A8 | Give Lou emergency removal authority for A only. Attempt to revoke Camille's B membership, then revoke Camille's A site grant. Repeat the A change with audit persistence failing. | Reject and log the B attempt. Successful removal commits with audit and blocks the next read. Audit failure rolls back the change and triggers escalation. |
| P1 | Designate Alex after revision 1. Publish revision 2 to Alex. Correct it with revision 3 addressed to Alex and then withdraw revision 3. | Authorized empty response, revision 2, revision 3, then empty again. Preserve all history. No earlier content resurfaces. |
| P2 | After a failed delivery revoke Camille's machine access, retry, then restore machine access. Read before and after a new revision explicitly addressed to Camille. | No retry dispatch. While revoked, conceal the case. After restoration show no eligible publication until the new revision, then only that revision. |
| P3 | Submit a call and email without an account claiming DI-1042. Link the reports after investigation. | Preserve two reports and recording agent identities. Reveal nothing before independent verification and authorization. Linking confers no rights. |
| P4 | Confirm Camille can see revision 1 at 10:00. Advance to 10:01 UTC and publish an ordinary revision 2 (« Intervention terminée ») to Camille. Confirm it replaces revision 1 in the response. Record delivery. Reject an ordinary agent's withdrawal, then have the assigned support lead withdraw revision 2 without a correction. | With unchanged case access, return 200 and « Aucun point de situation publié pour le moment. » Neither status reappears. Preserve both revisions, delivery and withdrawal evidence. Record corrective follow-up. |
| D1 | Attach B's DI-1042 relationship to A's DI-1042 revision 1. In a separate transaction attach A's DI-1043 relationship to that same revision. | Reject each invalid recipient link without partial writes. The first violates customer integrity and the second request integrity. A's DI-1042 still returns only its original update. |
| D2 | Interrupt policy storage and then publication retrieval separately. | 503 without stale data or a fixture response. No failed read is reported as an empty result. |
| D3 | Pause technician one's visit-two submission before the assignment lock. In a second session commit reassignment to technician two. Resume the first session and recheck under lock. | Reject technician one's stale submission. R1 and its author remain unchanged. No visit-two report or partial effects. Technician two retains the assignment. |
| D4 | Race a membership end against grant activation on the same parent. Repeat in reverse order. | Neither order leaves active dependent access after departure. No partial approval. |

## Hybrid revocation checks

These future checks use the [proposed pilot targets](authentication.md#revocation-targets). Start two Java instances sharing PostgreSQL. Give Camille two independent sessions S1 and S2, each initially able to read A's DI-1042 on both instances. In these checks only, designate Alex as a contact before 09:58 and include him among revision 1's original recipients. Confirm his read succeeds before changing Camille's access. Start at the fixture time with verified active state. Advance a controlled clock for each variant. Keep credentials otherwise valid. Isolate suspension from session termination when testing 403. For timing tests, confirm both instances can read before each change and probe both at the stated deadlines.

| ID | Action | Expected evidence |
|---|---|---|
| R1 | Commit a local suspension while Keycloak is unavailable. Repeat the read on both instances. Separately revoke only the request relationship. | From the first post-commit snapshot, suspension yields 403 before case lookup. Relationship loss alone yields concealed 404. No stale disclosure. Verify the audit and pending termination separately. |
| R2 | After reviewed reactivation, try an earlier access token and a newly issued token tied to the old authentication. Test missing proof and authentication exactly at the cutoff. Then authenticate again strictly after the cutoff with current grants. | Reject all stale or ambiguous credentials. Only the fresh sign-in succeeds. No automatic grant restoration. |
| R3 | End S1 in Keycloak. Trace Keycloak's POST of the signed logout token to the client's registered Java receiver. Replay delivery, restart one instance and retry both sessions. Repeat from a fresh fixture with a subject-only event. Deliver it after a new sign-in. | Both instances deny S1 with 401 within 5 seconds of logout. S2 survives a session-only event. Subject-only logout covers both affected sessions. One durable effect per event. Other readers and later sign-ins still work. |
| R4 | Vary signature, issuer, recipient, time, event, nonce and session binding independently. Swap access and logout tokens. Interrupt the revocation commit and retry delivery. | Invalid inputs cannot change state or authorize a read. No success acknowledgement on failed commit. A valid retry commits once. |
| R5 | Time a normal provider suspension. Then drop each type of notification separately just after confirmation. Run reconciliation at 30 seconds. Repeat with reconciliation unavailable at 60 seconds. | Normal suspension blocks both instances within 5 seconds. Successful reconciliation enforces 403 for suspension or 401 for session logout. Unconfirmed state at 60 seconds yields 503 with no case query. Known blocks remain effective. |
| R6 | Make the local revocation store unavailable immediately after a successful read. Keep signing keys cached. Restore storage with a committed block. | Both instances return 503 immediately during the failure. Neither uses the previous allow decision. The next read honors the block. |

Record provider action, receipt, commit and first denial times per instance. Fail any read that starts its snapshot at or after the applicable deadline and still discloses data using a revoked right. Test earlier snapshots separately below. Verify timing against live Keycloak separately from the controlled clock. Never store raw events or credentials.

## Revocation experiment

Use the A1 fixture, two PostgreSQL sessions and explicit synchronization points. Avoid timing sleeps.

1. In session W revoke site access and pause before commit. Commit W, then start reader R with the same JWT. Expect 404.
2. Reset. Let R take its statement snapshot and pause before returning the projection. Commit W, then release R. Under the [approved rule](tenant-data.md#read-and-revocation-ordering), R may finish with the earlier authorized revision. A fresh request must return 404.
3. Reset. Roll back W before R begins. Expect revision 1. Repeat with a failed dependent write and confirm no partial revocation was committed.

Any unauthorized disclosure, unauthorized write or secret in diagnostic output blocks acceptance. Verify the audit trail without printing tokens or protected payloads. Preserve the independent English regression suite. Add these checks to CI as each capability becomes executable.
