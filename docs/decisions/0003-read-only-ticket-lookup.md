# ADR-0003 — Read-only synthetic ticket lookup

**Status** — Accepted and implemented. The original in-process decision dates to 2026-12-06. The optional stdio adapter was accepted on 2026-12-07. The Java-backed workflow retains the same read-only tool contract.

## Contract

`lookup_ticket` accepts a single `ticket_id`, formatted as `T-` followed by four ASCII digits. A successful read returns only `ticket_id` and `status`. The synthetic statuses are `OPEN`, `IN_PROGRESS` and `CLOSED`. Both models reject extra fields.

The parser accepts one JSON object. A lookup proposal uses `{"decision":"lookup_ticket","arguments":{"ticket_id":"T-1042"}}`. A decision to skip the lookup uses `{"decision":"no_tool"}`. The application defaults to a 1,024-byte UTF-8 reply limit and rejects duplicate keys, including duplicates inside arguments.

## Execution boundary

The workflow takes an asynchronous provider and an asynchronous reader. This keeps MCP optional and lets tests exercise the same validation with scripted replies. Each question allows one provider call and at most one read. Neither operation retries. A valid `no_tool` decision ends the workflow immediately.

For a lookup, Python matches the entire trimmed question against one of two forms and compares the captured ID with the proposal.

- `What is the status of ticket T-1042?`
- `Report the status of T-1042.`

Both forms allow the word `ticket` and an optional final `?` or `.`. English words ignore ASCII case. Spaces or tabs separate words. The ticket ID requires an uppercase `T`.

A check for a single distinct ID allowed a status read for `Close ticket T-1042.` in the historical evaluation. Matching the entire question rejects that request, extra instructions, negation and multiple IDs before dispatch. It also rejects legitimate paraphrases outside the two forms. This syntax check limits the requests the workflow accepts. Java makes the access decision independently.

The workflow revalidates the returned ticket and checks its ID against the proposal. It formats the status or unavailable answer directly, so the model never receives the lookup result.

## Local model evaluation

The Ollama adapter defaults to the classification schema. For lookup, trusted application code supplies `ticket_lookup_decision_schema()`. The workflow parses generated JSON text. The separate native tool-calling experiment sent tool definitions and inspected the provider's tool-call field. [Selection experiment](../../tests/evaluation/ticket-lookup-v1.md#local-model-tool-selection)

The [historical live report](../../tests/evaluation/ticket-lookup-v1.md#live-model-workflow-evaluation) describes the earlier ID check. The [offline replay](../../tests/evaluation/ticket-lookup-replay.md) evaluates the current workflow against the same seven replies.

## Local MCP adapter

The optional `mcp` extra pins the official Python SDK to `mcp==2.3.0`. Stdio lets the client start one fixed local child and check the tool contract without adding a network listener for MCP. The development lock includes the SDK's HTTPX2 dependency. The Java HTTP client uses the separate HTTPX distribution in the Ollama lock. [MCP lock](../../services/ai-service/requirements-mcp.lock) · [HTTPX lock](../../services/ai-service/requirements-ollama.lock) · [SDK release](https://github.com/modelcontextprotocol/python-sdk/releases/tag/v2.3.0)

**Discovery.** The client uses the SDK's automatic discovery and checks the negotiated revision because the SDK supports older handshakes. It requires `2026-07-28`, the tools capability and a complete, single-page listing containing only `lookup_ticket`. Both advertised schemas must match the local contracts. [Protocol revision](https://modelcontextprotocol.io/specification/2026-07-28) · [SDK negotiation](https://github.com/modelcontextprotocol/python-sdk/blob/v2.3.0/docs/protocol-versions.md)

**Transport.** Stdio carries one UTF-8 JSON-RPC message per line. The server reserves stdout for protocol traffic and caps request frames at 16 KiB and response frames at 32 KiB. Malformed JSON or UTF-8 produces `-32700`, an invalid envelope or oversized request produces `-32600`, and an oversized response produces `-32603`. The client separately caps the complete SDK-decoded result at 1 KiB by default. [Stdio transport](https://modelcontextprotocol.io/specification/2026-07-28/basic/transports/stdio)

**Results.** Unknown tools produce a JSON-RPC error. Invalid arguments and rejected results produce fixed tool errors. A missing or inaccessible ticket returns a successful `{"ticket":null}`. The client validates structured results, checks the requested ID and requires any accompanying text to match the serialized response. [Tool results and errors](https://modelcontextprotocol.io/specification/2026-07-28/server/tools)

## Model-selected lookup backed by Java

Direct HTTP would use fewer processes. MCP keeps tool discovery, schema checks and dispatch in the path used by the assistant. The client passes a trusted `--java-port` at child startup. The model supplies only the ticket ID. Without a configured Java port, the standalone fixture binds a synthetic tenant and permitted IDs at startup and looks up tickets by tenant and ID.

In Java mode, only the documented HTTP `404` body with code `TICKET_UNAVAILABLE` maps to a null ticket. A backend failure never switches the reader to the in-memory fixture. Java owns the caller scope for its explicit loopback profile. Authentication and delegated user identity remain planned. [Java API contract](0011-enterprise-ticket-api.md#trust-boundary-and-expected-responses)

### Deadlines and cancellation

| Boundary | Deadline | Scope |
| --- | --- | --- |
| Provider | 5 seconds by default | One model call. The archived live lookup run configured 120 seconds per call. |
| MCP with the in-memory fixture | 5 seconds by default | Child startup, discovery, call and result processing. |
| MCP with Java | 10 seconds by default | Allows time for startup and discovery around the HTTP exchange. |
| Java HTTP client | 5 seconds by default | One loopback GET and its response. |

The server reports a backend timeout with `isError: true`, structured code `TICKET_LOOKUP_TIMEOUT` and the fixed message `Ticket lookup timed out.` The client checks the result size and exact error payload before recognizing it. The MCP event records `backend_timeout` when this reply arrives within its budget and `timeout` when its own deadline expires. Both map to `lookup_timeout` in the workflow. Other tool failures keep the generic lookup error.

Caller cancellation propagates as `CancelledError`. The client keeps the pipes open while the SDK sends cancellation for the pending request, then closes the transport and reaps the child. Cleanup can extend beyond the request deadline.

The [cross-process check](../../tests/e2e/model_selected_ticket_read.py) uses the executable Java service for access checks and verifies failure after shutdown. For cancellation and timeout it uses a loopback HTTP stub that receives the GET and holds the response open. This makes the point of interruption observable and checks HTTP connection closure and MCP child exit.
