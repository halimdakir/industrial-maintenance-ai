# Industrial Maintenance AI

Industrial Maintenance AI is a platform under development for a French provider that services packaging machinery. The [planned pilot](docs/requirements/business-vision-and-scope.md) follows breakdowns from the first report through repeat visits, customer updates and closure.

The first planned maintenance feature is authenticated status lookup in French. The examples below exercise a separate English IT ticket workflow with synthetic data for AtlasCo and BorealWorks. It remains available for regression checks.

## What works today

- **Local sign-in.** The [Java native client](tools/oidc-native-client/README.md) authenticates synthetic users with [Keycloak](infra/keycloak/README.md), validates ID tokens and exercises refresh rotation and logout.
- **Classification.** The Python CLI and library return a validated category, priority and summary. The CLI defaults to a fixed simulation. Local inference through Ollama is optional.
- **Read-only lookup.** A model proposes a ticket ID or skips the lookup. Python checks the full question and the proposed ID before invoking `lookup_ticket` through Model Context Protocol (MCP). The Java API checks access and supplies the status.

For example, `What is the status of ticket T-1042?` can return `Ticket T-1042 is OPEN.` The workflow also accepts `Report the status of T-1042.` A proposal to read the ticket in response to `Close ticket T-1042.` is rejected before dispatch. [Supported question formats](docs/decisions/0003-read-only-ticket-lookup.md#execution-boundary)

The [Java API](services/enterprise-api/README.md) has two mutually exclusive loopback profiles. The English ticket workflow uses a fixed caller under `synthetic`. The `resource-server` profile checks a Keycloak access token and the status-read scope without reading a maintenance request.

## Getting started

Run the examples from the repository root in PowerShell. The Python locks target CPython 3.11 on Windows x64. To prepare a new checkout for all offline checks, create a service-local virtual environment and install the two optional locks. Both include the development dependencies. The Java-backed MCP adapter uses the HTTPX package from the Ollama lock.

```powershell
py -3.11 -m venv services/ai-service/.venv
.\services\ai-service\.venv\Scripts\python.exe -m pip install --require-hashes -r services/ai-service/requirements-mcp.lock -r services/ai-service/requirements-ollama.lock
```

For simulated classification alone, install just [requirements-dev.lock](services/ai-service/requirements-dev.lock).

### Classify a ticket

```powershell
Push-Location services/ai-service/src
'A key broke on the synthetic test keyboard.' | ..\.venv\Scripts\python.exe -E -s -B -m industrial_maintenance_ai
Pop-Location
```

The CLI reads one ticket through end-of-input. It writes the provider notice to standard error and the classification to standard output. The simulated provider always returns this fixture for accepted input.

```json
{"category":"OTHER","priority":"LOW","summary":"Simulated classification fixture."}
```

For local inference, `--provider ollama` uses the pinned model on `127.0.0.1:11434` with a 35-second classification deadline. [CLI options and model requirements](docs/decisions/0009-classification-cli-and-local-inference.md) · [CPU benchmark](tests/evaluation/ollama-cpu-baseline.md)

### Use the Python library

With the service package on the Python import path, inject a provider and a company policy. This example supplies a scripted reply for the broken key.

```python
import asyncio

from industrial_maintenance_ai.classification.ticket_classifier import TicketClassifier
from industrial_maintenance_ai.providers.fake_provider import FakeProvider

provider = FakeProvider('{"category":"HARDWARE","priority":"LOW","summary":"Broken key."}')
classifier = TicketClassifier(provider, company_policy="Use LOW for a single broken key.")
result = asyncio.run(classifier.classify("A key broke on the synthetic test keyboard."))
print(result.category, result.priority, result.summary)  # HARDWARE LOW Broken key.
```

### Verify ticket lookup offline

The Python suite and replay use synthetic data. The replay runs seven archived model replies through the current workflow. It requires no model runtime. [Replay results and limitations](tests/evaluation/ticket-lookup-replay.md)

```powershell
.\services\ai-service\.venv\Scripts\python.exe -I -B -m pytest -c services/ai-service/pyproject.toml services/ai-service/tests tests/evaluation/test_ticket_lookup_replay.py -q -rs -p no:cacheprovider --capture=sys
```

To exercise the full read path, build the executable JAR with the Maven Wrapper and set `JAVA_HOME` to the Java 25 JDK. The check starts and stops its own Java fixture and MCP children. It uses a deterministic provider. [Java build instructions](docs/decisions/0011-enterprise-ticket-api.md#verification) · [Cross-process check](tests/e2e/model_selected_ticket_read.py)

```powershell
.\services\ai-service\.venv\Scripts\python.exe -I -B -u tests/e2e/model_selected_ticket_read.py
```

## Target architecture

The diagram includes planned services and integrations. The [architecture document](docs/architecture.md) describes the current implementation and the proposed trust boundaries.

```mermaid
flowchart TD
    USER["Customers and maintenance staff"] --> UI["Maintenance portal<br/>React · TypeScript"]
    UI <-->|"OIDC login / SSO"| KC["Identity & Access Management<br/>Keycloak · OAuth 2.0 · OIDC · MFA"]
    UI -->|"Authenticated API requests"| API
    API -.->|"Trusted issuer / JWKS"| KC

    subgraph BACKEND["Enterprise application services"]
        API["Maintenance API<br/>Java · Spring Boot · Spring Security<br/>Business authorization · Approvals · Audit"]
        AI["AI Orchestration Service<br/>Python · FastAPI<br/>LLM integration · Agents · Memory"]
        API <-->|"Authenticated service calls / scoped delegation"| AI
        MCP["MCP Tool Adapter<br/>Typed tools · Validated execution"]
        AI -->|"MCP tool calls"| MCP
        MCP -->|"Authorized business API calls"| API
        RAG["Knowledge Retrieval<br/>Ingestion · Embeddings · Hybrid RAG<br/>Tenant and document access filtering"]
        AI <--> RAG
    end

    API <-->|"Requests, visits and approvals"| DB[("PostgreSQL<br/>Business storage")]
    API -->|"Read local stock"| ERP["ERP"]
    API -->|"Read external availability"| SUP["Suppliers"]
    AI <-->|"Scoped memory / workflow checkpoints"| STATE[("AI state storage<br/>PostgreSQL")]
    RAG <-->|"Authorized retrieval"| VECTOR[("Knowledge index<br/>PostgreSQL · pgvector")]
    AI <-->|"Bounded inference / structured outputs"| LLM["LLM Provider<br/>Ollama · hosted alternatives"]
    RAG -.-> GRAPH["Optional graph retrieval<br/>Neo4j · GraphRAG"]

    OPS["Infrastructure & Operations<br/>Docker · CI/CD · OpenTelemetry<br/>Prometheus · Grafana"]
    OPS -.-> API
    OPS -.-> AI
    OPS -.-> KC

    classDef identity fill:#e8f4ec,stroke:#39845a,color:#173d27
    classDef backend fill:#e8f0fa,stroke:#4978ac,color:#193955
    classDef ai fill:#f1eafa,stroke:#9270c4,color:#382353
    classDef storage fill:#f7f0e2,stroke:#aa874b,color:#493719
    classDef optional fill:#f3f4f6,stroke:#8b919a,color:#374151,stroke-dasharray:5 4
    class KC identity
    class API,MCP backend
    class AI,RAG,LLM ai
    class DB,STATE,VECTOR storage
    class GRAPH optional
```

## Implementation roadmap

| Milestone | Target deliverable |
| --- | --- |
| French status lookup | A signed-in customer sees the published update for an authorized request without needing AI. |
| Breakdown handling | Support records reports, staff coordinate authorized visits, and the service manager checks follow-up and notification before closure. |
| Parts availability | Compare a simulated ERP stock observation with two supplier responses while preserving units and uncertainty. |
| Assisted intake | Compare reviewed French drafts with manual entry for accuracy and handling time. |
| Later capabilities | Evaluate access-controlled manual search and approval-based workflows against simpler alternatives. |

## Project documentation

- [Business vision and scope](docs/requirements/business-vision-and-scope.md) is the approved baseline. The next two entries group the six supporting drafts for review.
- [Domain glossary](docs/requirements/domain-glossary.md) · [Breakdown workflow](docs/requirements/breakdown-workflow.md) · [Authorization matrix](docs/requirements/authorization-matrix.md)
- [Functional requirements](docs/requirements/functional-requirements.md) · [Quality and supplier requirements](docs/requirements/non-functional-requirements.md) · [AI use cases and evaluation](docs/requirements/ai-use-cases-and-evaluation.md)
- [Identity and tenancy](docs/architecture.md#french-identity-and-access-design) · [Implemented MCP ticket lookup](docs/architecture.md#current-ticket-read-path)
- [Architecture decision records](docs/decisions/) explain the contracts, implementation choices and trade-offs.
- [Historical ticket lookup evaluation](tests/evaluation/ticket-lookup-v1.md#live-model-workflow-evaluation) records the original model replies, access outcomes and timings.
