# Native OIDC authorization client

This standalone Java 25 desktop tool authenticates a synthetic user with
[local Keycloak](../../infra/keycloak/README.md). It exchanges one authorization
code, validates the ID token and prints a redacted summary. It never calls the
maintenance API.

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
or requires an unavailable browser. The browser confirms callback receipt. Check the terminal for the separate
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
synthetic invalid code produces an explicit grant rejection.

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
  in memory for this run. The tool neither renews tokens nor ends the SSO session.

## Trust and key rotation

Each sign-in fetches the issuer's public keys once. Require a single compatible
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
