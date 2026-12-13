# ADR-0001 — Maintenance scope and system boundaries

- **Date:** 2026-12-13
- **Status:** Accepted for the pilot scope and ownership boundaries
- **Basis:** The project owner approved [Business vision and scope, Version 1.0](../requirements/business-vision-and-scope.md), including [the delivery constraints](../requirements/business-vision-and-scope.md#8-delivery-constraints-and-remaining-discovery).

## Context

The fictional provider has an ERP and no dedicated maintenance system. A breakdown can span several visits. Staff must be able to trace who authorized work, what remains open and what the customer received. Intake and status lookup must work without AI.

## Decision

Keep requests, work orders and visits together in the modular Java application. Java enforces business permissions, transactions and approvals. Customer communication and supplier integration own their respective records and expose explicit interfaces.

Keycloak manages identity. Python orchestrates AI tasks within authorized scope. The ERP owns the catalogue, local stock, purchasing and finance. Suppliers own their offers and external availability. The pilot reads simulated commercial data without placing orders.

Keep the English synthetic ticket lookup and its evaluation evidence intact. Give the French maintenance lookup a separate contract and evaluation set.

## Rationale and trade-offs

Keeping related operations together lets Java recheck assignment and record a visit within one transaction. Splitting them across services would require coordination when a dispatcher reassigns work during submission. A single deployment also couples release schedules. Reconsider separate deployment if communication or supplier traffic needs independent scaling or failure isolation.

Reusing the synthetic ticket contract would save an endpoint but retain a fixed caller and a status-only response. The maintenance lookup needs authenticated access and a published customer update. Keeping both contracts incurs additional regression coverage.

## Verification and limits

Verify that an authorized reader receives only the published update and that a missing reference and a denied reference look identical. Check manual intake and status lookup during AI, ERP and supplier outages. Run the existing English regressions independently.

The decision leaves the realm design, storage schema, API details and deployment mechanisms open. It records planned boundaries without claiming that the industrial workflow is implemented.
