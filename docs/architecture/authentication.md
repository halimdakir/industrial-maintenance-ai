# Customer sign-in and API authentication

**Partially implemented.** [ADR-0004](../decisions/0004-identity-and-tenancy.md) selects one Keycloak realm per environment, a public test client and a Spring Security resource server with its own API audience. The [native client](../../tools/oidc-native-client/README.md) implements sign-in, ID-token validation, refresh rotation and browser logout against [local Keycloak](../../infra/keycloak/README.md).

The [local API probe](../../services/enterprise-api/README.md) validates an RS256 access token for `enterprise-api`, checks the Keycloak payload type `Bearer` and authorized party `maintenance-native-client`, and maps the verified issuer and subject. It requires the exact `maintenance.status.read` scope. The 30-second clock tolerance applies to issue, expiry and optional not-before times. Resolving the current business principal and checking resource grants remain planned. The [English fixture](../architecture.md#current-ticket-read-path) stays isolated.

## Sign-in flow

Use OpenID Connect for sign-in and OAuth 2.0 Authorization Code with S256 PKCE for API access. Register the exact login callback and pin the logout endpoint. The public development client disables post-logout redirects. Keep separate registrations per application. The public client holds no client secret. The browser only visits configured destinations.

```mermaid
sequenceDiagram
    participant C as Test client
    participant B as Browser
    participant K as Keycloak
    participant J as Java API
    C->>C: Create state, nonce and verifier
    C->>B: Start login with S256 challenge
    B->>K: Authorize with openid, state, nonce and challenge
    K->>B: Request sign-in when required
    B->>K: Complete authentication
    K-->>B: Redirect with code, state and iss when supported
    B->>C: Deliver callback
    C->>C: Check state and enforce iss policy
    C->>K: Exchange code with verifier, client ID and redirect URI
    K->>K: Check client, callback, code and verifier
    K-->>C: ID token and API access token
    C->>C: Validate ID token and nonce
    C->>J: Present API access token
    J->>J: Validate access token and check operation scope
    J-->>C: Empty success or safe failure
```

1. Bind fresh random state, nonce and verifier to one sign-in attempt. Send the challenge derived from the verifier using S256. Keep the verifier local until exchange. Request only the required scopes.
2. Check the exact callback, state and [authorization response issuer](#authorization-response-issuer) before exchanging a code. Consume the attempt once. Exchange only at the configured token endpoint. Reject expired or reused codes and wrong verifiers. No protected read follows a failed exchange.
3. Validate the ID token with an OIDC library, including signature, issuer, client audience, expiry and nonce. Use only the access token for the API. Never forward a refresh token to Java or put tokens in URLs, prompts or logs.
4. Keep test credentials in memory. If refresh is enabled, use rotation and discard replaced credentials. On failed renewal clear local state and require sign-in. On logout clear local state and end the Keycloak session. A previously issued access token needs a separate invalidation policy.

A browser client simplifies the initial trace but exposes its tokens to injected scripts. A backend for frontend could hold tokens server-side at the cost of session management and CSRF controls. Review that choice before delivering a browser application.

### Authorization response issuer

Bind the expected issuer, its support for [RFC 9207](https://www.rfc-editor.org/rfc/rfc9207.html#section-2.4) and the configured token endpoint to each sign-in attempt. Use the `issuer` from trusted metadata or a statically configured issuer when metadata is unavailable by design. Never select an issuer or endpoint from the callback.

- When `authorization_response_iss_parameter_supported` is true or support is configured, require exactly one `iss` on success and error responses. Form-decode it once and compare it as an exact string with the expected issuer. Reject missing, duplicate or mismatched values before exchange. Do not attribute an unverified error to Keycloak.
- For an explicitly configured issuer without support, the pilot proposes a dedicated callback bound to that issuer, with the same state and PKCE checks. Reject any unexpected `iss` parameter. Never infer lack of support from a missing response parameter or failed discovery.

The client still validates the ID token issuer after exchange. Java separately validates the access token issuer. Verify the selected realm's metadata and actual callbacks before enabling the flow.

## Identity changes

**Proposed safeguards.** Separate the external account binding from the [business principal and membership](identity-and-tenancy.md#operating-context). Keycloak manages authentication. Java owns current binding eligibility and business entitlements. Record actor, time, reason and affected binding for each change. Keep changes to trusted issuer configuration under administrative review. Retain historical authorship.

| Event | Required handling under this proposal |
|---|---|
| Federation or identity provider change | Check whether the trusted issuer and subject changed. If unchanged, verify continuity before switching the upstream link. Otherwise suspend the old binding and verify the replacement. Never match by email, name or customer domain. |
| Link or replace an account | Require proof of both identities or an independently approved recovery process if the old one is unavailable. Check for an existing binding to another principal. Block conflicts for review. Retire a replaced binding and its sessions. Review entitlements before enabling the new binding. |
| Suspension or suspected compromise | Block the affected binding in Java and end the provider session. Suspend the entire principal when the risk spans accounts. Require review before reactivation and reject pre-suspension credentials. |
| Deactivation | Retire the binding and end sessions. Close the principal's active access if the person leaves the platform. Preserve identifiers for audit and prevent reassignment to a different person. |
| Employee leaves one customer | End that membership and dependent grants. Leave independently valid memberships in other customers intact. Review any provider assignments separately. |
| Employee returns | Verify identity again. Create a new membership period. Require new grants, designations and publication eligibility. A reused login restores no historical permissions. |

### Suspension propagation

**Proposed pilot policy.** On an authorized local suspension, commit a Java access block and audit record first. Request Keycloak session termination and track its outcome separately. For a Keycloak-originated suspension, accept authenticated change notifications tied to the trusted issuer and subject. Apply changes idempotently. Reject stale updates and reconcile uncertain ordering against the authoritative account state.

Reconcile periodically, after interruptions and on detected gaps. Alert on missed events or conflicting state. A known block stays in force until independent review, even if a later sync reports an enabled account. Require fresh credentials after reactivation. If the last verified state exceeds the permitted age and cannot be refreshed, return 503 for affected protected operations. A confirmed suspension with otherwise valid credentials yields 403.

A provider-only change can remain unseen until propagation. Agree the maximum delay, freshness limit, reconciliation interval, recovery evidence and escalation owner before rollout. Committed Java revocations apply to subsequent reads.

## French status API

**Proposed contract.** Keep this read separate from the English fixture. Accept only the configured bearer access-token profile. Never use an ID token, a client-supplied identity header or a service credential as the reader's identity. Run the following checks in order. A valid signature alone is insufficient.

1. Spring Security uses a fixed trusted issuer, configured signing key source and explicit algorithm allowlist. Reject invalid signatures, issuer or API audience, missing subject or expiry, expired tokens and premature validity. Define a bounded clock tolerance. Require the agreed access-token discriminator and intended client where applicable. A token containing only the login client's audience fails.
2. Resolve a current, enabled identity binding and principal. A valid token with no enrolled principal or a suspended account conveys no operation permission. Enforce the API read scope before any case lookup. Repeat the binding check in the resource decision to catch a concurrent suspension. Recheck business relationships in Java even when the scope is present.
3. Apply the [operating context](identity-and-tenancy.md#operating-context) and case checks. Only then evaluate publication eligibility. A missing reference and a denied reference use the same public status, body shape, message and cache policy. Do not expose a denial reason through response headers.

| Outcome | HTTP | Observable behavior |
|---|---|---|
| Missing or invalid credentials | 401 | Bearer challenge. No business read. |
| Authenticated but not entitled to use the operation | 403 | Generic refusal. No case query or downstream call. |
| Unknown or inaccessible request, including wrong customer or missing grant | 404 | « Demande indisponible. » No distinction between missing and denied. |
| Authorized with no eligible publication | 200 | « Aucun point de situation publié pour le moment. » No revision data or indication of other recipients. |
| Authorized with eligible publication | 200 | French status, publication time and next customer-facing action if known. No internal report, contact details or costs. |
| Required authority or publication dependency temporarily unavailable | 503 | Generic temporary failure. No cached customer data, fixture fallback or guessed empty result. |

**Key rotation and outages.** Select keys only from the trusted issuer's JWKS. Ignore token-supplied key URLs. Use bounded key caching and one time-limited, coalesced refresh for an unknown key ID, with refresh rate limits. A successful authoritative refresh with no matching key means 401. If required keys cannot be obtained, return 503. A trusted cached key within its allowed lifetime can still verify a token during an outage unless invalidated. Test new and retired keys and emergency cache invalidation. Set key freshness, overlap, clock tolerance and outage budgets before rollout.

**Observability.** Send `Cache-Control: no-store` on all status responses. Keep an opaque request ID, stage, internal reason, elapsed time and outcome in restricted telemetry. Do not record bearer credentials, raw claims, request text, reference values or publication bodies. Keep attributable business audit records separately. Check concealment under repeated requests for systematic timing differences. A storage failure must never masquerade as an ordinary denial.
