# Enterprise API development profiles

Use Java 25 and the checked-in Maven Wrapper. From the repository root in PowerShell:

```powershell
$api = 'services/enterprise-api'
& "$api/mvnw.cmd" -f "$api/pom.xml" -B -ntp -C "-Dmaven.repo.local=$PWD/.cache/enterprise-api/repository" -DfailIfNoTests=true clean verify
if ($LASTEXITCODE) { throw 'Enterprise API verification failed' }
java -jar "$api/target/enterprise-api-0.1.0.jar" --spring.profiles.active=resource-server
```

Without a profile the application starts without an HTTP listener. Enable exactly one profile explicitly. Both require IPv4 loopback.

| Profile | Purpose |
|---|---|
| `synthetic` | [English ticket fixture](openapi/ticket-lookup.yaml) with a fixed caller for MCP regression tests |
| `resource-server` | Local bearer-token check at `GET http://127.0.0.1:18081/internal/status-read-check` |

The probe reads no business records. Its result cannot establish customer membership or access to a service request. No database or AI service is required.

## Verification

The default Maven tests use isolated keys and a local test issuer. For an interactive run, start [Keycloak](../../infra/keycloak/README.md) with its synthetic identities provisioned, start the API and confirm the expected process owns port 18081. Run the [native client checks](../../tools/oidc-native-client/README.md#optional-api-check) in another terminal. Never paste a token into a command or log. Stop the API with Ctrl+C.

The development issuer is `http://127.0.0.1:18080/realms/industrial-maintenance-dev`. Only its configured signing key endpoint is trusted. HTTP is for this isolated workstation exercise only. A deployment requires authenticated HTTPS.

| Expected HTTP | Meaning |
|---|---|
| 204 | Valid API access token with the requested read scope |
| 401 | Missing or invalid credentials, including an unknown key after successful refresh |
| 403 | Valid credentials without the required operation permission |
| 503 | Required verification keys unavailable |

The local cache keeps trusted signing keys for up to five minutes. A valid cached key can still verify a token during a Keycloak outage. Refreshes are rate limited and each fetch has a two-second deadline and a 64 KiB limit. Restart the API to clear the process cache after an emergency key change. Logout does not immediately invalidate an outstanding signed access token.

The [planned French status read](../../docs/architecture/authentication.md#french-status-api) requires separate checks of current business permissions.
