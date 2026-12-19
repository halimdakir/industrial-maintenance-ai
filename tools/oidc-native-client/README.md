# Native OIDC authorization client

This standalone Java 25 desktop tool checks the authorization response from
[local Keycloak](../../infra/keycloak/README.md). It stops before token exchange.
Receiving a code does not establish an authenticated identity or permission to
read a maintenance request.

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

On success the terminal prints `Authorization code received. Stopped before token exchange.`
The browser confirms receipt without displaying the code. A second run creates a
fresh attempt even if Keycloak reuses its session.

The local HTTP exception applies only to this loopback development setup.
Never share address bars, browser traces, debug output or debugger values.
The browser necessarily processes the authorization URL and callback query.
The response requests no storage or referrer and replaces the current history
entry where scripts are enabled. This cannot clear prior browser or OS records.
Exiting this tool leaves the browser's Keycloak session in place.

## Checks

The default build exercises discovery, S256, state, nonce, issuer checks and
real loopback HTTP listeners with synthetic responses. For the opt-in check,
start the local service and use the same wrapper variables.

```powershell
& $wrapper @flags '-Dtest=KeycloakProbe' test
if ($LASTEXITCODE) { throw 'Keycloak check failed' }
```

The probe requests the login page, then asks Keycloak for a response without
interaction or browser cookies. It checks the resulting `login_required`
redirect against the reserved callback before delivering it locally. It never
submits a password or follows an arbitrary redirect.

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
- A successful response leaves the code, verifier, nonce, callback and trusted
  endpoints together in memory only. This tool discards them without calling
  the token endpoint. ID-token validation, user authentication and business
  authorization are outside its scope.
