# ADR-0012 — Industrial Maintenance AI package identity

- **Date:** 2026-12-14
- **Status:** Accepted

## Decision

The project owner approved a single product identity across the Python distribution, Java API and MCP server. The English synthetic ticket workflow remains a separate regression fixture under the [maintenance boundaries](0001-maintenance-boundaries.md).

| Surface | Identifier |
|---|---|
| Python distribution | `industrial-maintenance-ai` |
| Imports, CLI module and logger prefix | `industrial_maintenance_ai` |
| Maven group and Java base package | `io.github.halimdakir.maintenance` |
| Maven artifact | `enterprise-api` |
| MCP server and tool | `industrial-maintenance-ticket-lookup` and `lookup_ticket` |

Consumers must update imports, subprocess launch arguments, logger filters and server identification. Compatibility aliases would leave two package identities to maintain. The HTTP route, OpenAPI operation, schemas, tool arguments and authorization rules stay unchanged.

## Artifact provenance

The [historical Java build](0011-enterprise-ticket-api.md#verification) and the [evaluation snapshot](../../tests/evaluation/ticket-lookup-live-2026-12-12.json) retain the original JAR digest. The new class paths and Maven metadata change the executable. Two clean builds with the same toolchain produced SHA-256 `459e791a8122c06e79745029d30b643eda14a53347b960d87e78e1e3de94059e`.

The table records SHA-256 values for the original files at revision `b382493022c9` and their LF-encoded copies immediately after migration. Only package references changed. The evaluation report has three updated source links. The original model responses and observed outcomes are unchanged.

| File | Original | Migrated |
|---|---|---|
| [Classification](0002-offline-ticket-classification.md) | `7edaed2bd4ed889acc37dcd966850db147690a863ef9cbf3efb2f28a891dc2a8` | `ecb491be8fe3f2f4910428ebe172408695824cc074bd6aa049d70769aef67322` |
| [Python layout](0010-python-service-package-layout.md) | `01bc44882479359f60ae4dfbd68933c99eb04747ac6a607904d4c74c63d55d57` | `763a6c25a10db905ef890ffb0074b6d9f8ed6e8ac96758f6678569f08d44f607` |
| [Ticket lookup evaluation](../../tests/evaluation/ticket-lookup-v1.md) | `f29ae4f84ab92b9fbe50c9011e59f8ddb8bcd2290209ba8965ba0a0837e630c8` | `f6668af4cc50a5240200ef035760294f506617c4c90cf7d9fa152bab737f0593` |
