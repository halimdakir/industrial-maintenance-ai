# Native OIDC authorization client

This standalone Java 25 desktop tool authenticates a synthetic user with
[local Keycloak](../../infra/keycloak/README.md). It exchanges an authorization
code, validates the ID token and prints a redacted summary. Only the two
explicit API checks below send an access token to the enterprise API.

## Build and run

From the repository root, with the local realm provisioned and JDK 25 selected,
run these PowerShell commands. The wrapper belongs to the enterprise API. The
client has its own POM and runs independently of the Spring application.

```powershell
$wrapper = '.\services\enterprise-api\mvnw.cmd'
$module = 'tools/oidc-native-client'
$flags = @('-f', "$module/pom.xml", '-B', '-ntp', '-C',
    "-Dmaven.repo.local=$PWD/.cache/enterprise-api/repository")
& $wrapper @flags clean verify
if ($LASTEXITCODE) { throw 'Build failed' }
java -jar "$module/target/oidc-native-client.jar"
```

Use a local synthetic account to sign in through the system browser. Use a private
workstation and a browser profile without history synchronization. An existing
Keycloak session can complete authorization without a password prompt. Return
to the terminal after the callback. Press Enter to cancel. Closing the browser
alone does not notify the client. The callback expires after three minutes.

The process exits with status 1 if authentication fails, times out, is cancelled
or requires an unavailable browser. The browser confirms callback receipt.
Check the terminal for the separate
ID-token validation result. With a fresh browser session, sign in as `camille`
using the protected local fixture described in the Keycloak setup. Expect the
read scope in the grant and the access-token observation. Repeat in a separate
session as `intake-agent` to see both read flags change to false. Both accounts
should authenticate and show an observed API audience. Neither should show
selected profile fields. Never copy credentials into commands or diagnostics.

The local HTTP exception applies only to this loopback development setup.
Never share address bars, browser traces, debug output or debugger values.
The browser necessarily processes the authorization URL and callback query.
The response requests no storage or referrer and replaces the current history
entry where scripts are enabled. This cannot clear prior browser or OS records.
Exiting this tool leaves the browser's Keycloak session in place.

## Optional API check

Use only a trusted workstation. Local HTTP cannot authenticate the service
listening on a port. Confirm that your own enterprise API started on
`127.0.0.1:18081` under the `resource-server` profile before running these
commands. Stop if that port is occupied by another process.

```powershell
java -jar tools/oidc-native-client/target/oidc-native-client.jar --check-api
java -jar tools/oidc-native-client/target/oidc-native-client.jar --check-api-without-scope
```

Both modes request fresh login. After ID-token validation the client makes
a single GET to `/internal/status-read-check` with the access token in the
Authorization header. It uses no proxy and follows no redirects. It prints
the status code and discards the response body. Default sign-in and session
mode never send credentials to this endpoint.

| Synthetic identity | Option | Expected HTTP |
|---|---|---|
| `camille` | `--check-api` | 204 |
| `camille` | `--check-api-without-scope` | 403 |
| `intake-agent` | `--check-api` | 403 |

Compare both the granted scope and the status with the table. The process
checks consistency with the grant. It cannot determine which account you
intended to use. The probe returns no customer data and makes no decision
about access to any specific request.

## Interactive session

Enable rotation as described in the [realm setup](../../infra/keycloak/README.md#provision-synthetic-identities).
The default run exits after authentication. To keep the credentials in memory
for an interactive session, run the following command from the repository root.

```powershell
java -jar tools/oidc-native-client/target/oidc-native-client.jar --session
```

- Enter `status` now and after the displayed lifetime. This checks a local
  deadline measured from request start. It cannot detect early revocation.
- Enter `renew` to replace the access and refresh credentials together. Try
  again to use the replacement. Renewal is explicit, never automatically
  retried. Missing rotation, an invalid grant, a timeout or failed validation
  ends the session. Restart with `--reauthenticate` to request `prompt=login`.
- Enter `local` to discard local credentials. A rerun may use browser SSO.
  Closing input or reaching the ten-minute command deadline also ends local use.
- Enter `logout` to clear local credentials and open the pinned Keycloak logout
  endpoint with only the client ID. Confirm in the same browser profile. Enter
  `check` to start a fresh, state- and issuer-bound `prompt=none` request.
  Only `login_required` confirms that this browser now requires sign-in.
  Any returned code is discarded. Cancellation leaves remote logout unconfirmed.

The [logout specification](https://openid.net/specs/openid-connect-rpinitiated-1_0.html#RPLogout)
limits HTTP return URLs to confidential clients. This public development client
uses no post-logout redirect or ID-token hint. Confirmation applies to the
current browser session. A different profile cannot establish the state of
the original one. Remote logout can invalidate online refresh credentials
while issued access tokens still have time remaining.

[Refresh responses](https://openid.net/specs/openid-connect-core-1_0.html#RefreshTokenResponse)
may omit the ID token. If present, verify it again and preserve the original
identity, authorized party, and any supplied authentication time and nonce.
Reject scope expansion. A single renewal can be in flight. Local close interrupts
it and prevents late results from restoring credentials. Clearing Java references
does not guarantee memory erasure.

## Sign-in evidence check

With local Keycloak running, check whether an access token can prove a new sign-in:

```powershell
java -cp tools/oidc-native-client/target/oidc-native-client.jar io.github.halimdakir.maintenance.tools.oidc.SignInEvidence
```

Use one synthetic account and one browser profile. The check asks for three password sign-ins and one logout. It prints fixed text without tokens or session IDs. `INCONCLUSIVE` is not evidence. It does not test a session ended by an administrator.

## Checks

The default build exercises discovery, S256, state, nonce, issuer checks and
real loopback HTTP listeners with synthetic responses. It also checks the token
request, transport deadlines, signing-key rotation and signed claims with
temporary RSA keys. For the opt-in check,
start the local service and use the same wrapper variables.

```powershell
& $wrapper @flags '-Dtest=KeycloakProbe' test
if ($LASTEXITCODE) { throw 'Keycloak check failed' }
```

The probe requests the login page, then asks Keycloak for a response without
interaction or browser cookies. It checks the resulting `login_required`
redirect against the reserved callback before delivering it locally. It never
submits a password or follows an arbitrary redirect. It also verifies that a
synthetic invalid code produces an explicit grant rejection and that Keycloak
rejects logout redirects even to the registered login callback.

## Security boundaries

- Discover only `http://127.0.0.1:18080/realms/industrial-maintenance-dev`.
  Pin the issuer and exact authorization, token and JWKS URLs. Reject redirects,
  incompatible metadata and a missing issuer-support flag.
- Use the public client `maintenance-native-client` and request only
  `openid maintenance.status.read`. Bind an OS-assigned port on IPv4 loopback
  with the exact path `/oauth2/callback` per [RFC 8252](https://www.rfc-editor.org/rfc/rfc8252.html#section-7.3).
- Generate a new state, nonce and [S256 challenge](https://www.rfc-editor.org/rfc/rfc7636.html#section-4)
  for each attempt. Keep the verifier local. Check state and the
  [response issuer](https://www.rfc-editor.org/rfc/rfc9207.html#section-2.4)
  on success and error. Ignore malformed callbacks while waiting for one valid
  response. Never print codes or reflect OAuth error descriptions.
- Close the listener before posting the code, original verifier, exact redirect
  URI, client ID and grant type to the pinned token endpoint. No client secret
  is used. Bound each HTTP response to 128 KiB and eight seconds. After a
  timeout or error start a fresh sign-in. The code may already be consumed.
- Require Keycloak's explicit Bearer lifetime and granted scopes, including
  `openid`. Accept the requested read scope only when returned. Keep credentials
  in memory for this run. Only session mode supports explicit renewal and browser logout.

## Trust and key rotation

Each ID-token check fetches the issuer's public keys once. Require a single compatible
RSA verification key with the indicated `kid`. Reject unknown or ambiguous IDs
and fail closed if retrieval fails. A new run sees rotated keys without a
persistent cache. Token headers cannot direct the client to another key source.

Nimbus verifies the RS256 signature and [OIDC ID token](https://openid.net/specs/openid-connect-core-1_0.html#IDTokenValidation).
Require the pinned issuer, a subject, the native client as sole audience, the
same authorized party if supplied, and the original nonce. Allow 30 seconds
of clock skew and limit ID-token age to five minutes plus that allowance.
Check expiry, issuance, applicable time bounds and the access-token hash when
present. Only then identify the user by issuer and subject.

The read grant comes from the token response. The separate access-token
observations decode selected fields without establishing their authority.
An opaque access token leaves those fields unavailable. A resource server
must independently validate its access token and enforce current business
permissions. A successful sign-in alone grants no request access.
