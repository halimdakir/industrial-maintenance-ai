# Industrial Maintenance AI | Pilot quality requirements and supplier integration

**Draft 0.1 · For review**

The [approved scope](business-vision-and-scope.md#3-first-delivery-and-scope) includes a read-only ERP lookup and two simulated supplier contracts. Manual intake and French status lookup must remain available without AI or a working ERP. The controls, supplier examples and checks below are proposals for the pilot. No production service levels or partner agreements have been established.

## Quality requirements

| ID | Required behavior | Evidence for acceptance |
|---|---|---|
| NFR-01 | Java checks the caller’s current authority for the customer, job, operation and relevant stock location or supplier before sending a query. | Denied requests disclose no protected data and make zero calls to the denied source. Repeat after access is revoked. |
| NFR-02 | Keep intake and status lookup independent of stock and supplier queries. | With the ERP and both suppliers unavailable, complete the [intake and status checks](functional-requirements.md#acceptance-scenarios) without waiting for any external stock query. |
| NFR-03 | Bound the total comparison time, response size and concurrent calls. Stop local work on cancellation or deadline expiry. | A stalled source cannot extend the overall deadline. Reject oversized responses, verify peak concurrency stays within the limit and check that late replies cannot change the result. |
| NFR-04 | Enforce per-caller entitlements and request limits separately from each supplier’s quota. | At the caller limit, reject further comparisons before contacting suppliers. A second eligible caller with remaining capacity can still query an available supplier. |
| NFR-05 | Preserve the source, item, original quantity, unit, packaging and observation time for each usable result. | Trace every conversion back to a verified mapping. Missing, stale or invalid evidence never becomes a confirmed quantity, including zero. |
| NFR-06 | Preserve the business history when a decision conflicts with a concurrent update. | If reassignment commits first, a report submitted under the former assignment is rejected. Earlier reports remain intact and no partial report is saved. |
| NFR-07 | Make failures diagnosable without exposing customer or commercial data in operational logs. | Inspect success and failure records for a request identifier, source, duration and outcome. Check that credentials, signatures, raw payloads, contact details and prices are absent. |
| NFR-08 | Supplier B verifies the integration client and rejects altered, expired or replayed requests. | Only a fresh request with a valid signature and unused nonce can return data. |

## Read-only supplier comparison

After visit one, procurement needs **six units** of verified ERP item **P-17**. The [ERP example](functional-requirements.md#visits-and-parts) shows eight physical units at depot A, of which three are available. Procurement needs to know whether a supplier could cover the three-unit shortfall. No stock has been reserved.

| Simulated source | Response at the time of the check | Interpretation |
|---|---|---|
| Supplier A | Item A-17, 5 individual units available | Five units reported. The supplier could cover three units. |
| Supplier B | Item B-42, 2 sealed packs available, 4 units per pack | Eight units reported. The smallest whole pack covers four units. Preserve the pack constraint. |

Java adapters validate each response against its supplier contract and the verified item mapping. Show each source separately with its observation time. Do not add supplier quantities to ERP stock or promise a visit date from availability alone. A missing pack size or an ambiguous reference requires clarification.

Only send the commercial fields needed for the query to a configured supplier endpoint. Keep customer names, request references, work orders and technician notes inside the maintenance platform. The comparison cannot change inventory, reserve parts, place an order or issue a customer quotation.

## Caller and partner controls

The [authorization matrix](authorization-matrix.md#provider-access) leaves the exact staff grants open. For the simulation, give one caller access to A only and another access to both A and B. Java derives these entitlements from trusted records. A shared supplier credential cannot expand either caller’s access.

For supplier B, exercise HMAC request signing in the Java adapter and verification in the simulated supplier. Use a standard signing profile over HTTPS and synthetic credentials. The partner checks the signed request, timestamp and single-use nonce before returning data. The signature authenticates the integration client. Java still decides whether the employee may initiate the query.

For the first comparison, send at most one read per permitted supplier with no automatic retries. Apply a single overall deadline and cap each call by the time remaining. Count each outbound attempt against the appropriate supplier budget. Caller cancellation stops local work but cannot establish whether a supplier already processed the request.

## Failure and recovery checks

| Scenario | Condition | Expected outcome |
|---|---|---|
| SC-01 · NFR-01 | A caller entitled only to A requests both suppliers. | Reject the out-of-scope request before dispatch. A separate request for A succeeds. |
| SC-02 · NFR-07, NFR-08 | Test a valid signed request. In separate runs alter the item after signing, use an expired signed timestamp or replay an accepted request. | Only the valid request returns supplier data. Record each rejection without logging signing material. |
| SC-03 · NFR-03, NFR-05 | A replies in time and B times out. | Return A’s result as a partial comparison. Mark B unconfirmed. Ignore any late reply. |
| SC-04 · NFR-04 | A returns a rate limit and a retry time. B remains available. | Preserve B’s result. Respect A’s retry time for the affected quota. Do not retry within this comparison. |
| SC-05 · NFR-05 | B omits the pack size, returns a different item or supplies stale data. | Withhold B’s converted quantity and explain the uncertainty. A valid, fresh report of zero units remains distinguishable from an unknown quantity. |
| SC-06 · NFR-03 | The caller cancels while both suppliers are pending. | Stop waiting, release local capacity and start no further calls. A later authorized comparison can run. |
| SC-07 · NFR-02, NFR-05 | Both suppliers fail while the ERP remains available. | Show the time-stamped ERP observation separately. External availability remains unknown. With the ERP also down, intake and status lookup still work. |
| SC-08 · NFR-04 | Two callers may query A. The first exhausts their own allowance while A still has capacity. | Reject the first caller’s next query without contacting A. Allow the second caller’s query within their own allowance. |
| SC-09 · NFR-06 | A technician starts a report. Reassignment commits before submission. | Reject submission under the old assignment. Verify that no part of the new report was saved and earlier reports are unchanged. |

## Targets to agree before rollout

Use synthetic runs to record request counts, concurrency, median and 95th percentile latency, timeouts, cancellations and partial results per operation. Report failed requests separately so a fast rejection cannot improve the reported success latency. Compare ordinary intake and lookup under normal conditions and during supplier outages.

| Decision | Evidence needed | Proposed owners |
|---|---|---|
| Response targets, availability and recovery objectives | Peak traffic, service hours, site connectivity, tolerable downtime and acceptable data loss | Service manager and platform administrator |
| Query deadlines, size limits, concurrency and quotas | Measured latency and payload sizes, partner limits and impact on other callers | Platform administrator and procurement lead |
| Mapping, units and maximum observation age | ERP definitions, packaging rules and supplier update frequency | ERP administrator and procurement lead |
| Signing and replay rules | Agreed signing profile, covered fields, clock tolerance, nonce retention and key rotation procedure | Integration owner and supplier |
| Record retention and access | Required business history, support needs and deletion obligations for each record type | Service manager and platform administrator |

The [remaining discovery questions](business-vision-and-scope.md#8-delivery-constraints-and-remaining-discovery) also cover exceptional work, disputes and field connectivity. The simulations provide no evidence of real supplier capacity or contractual service levels.
