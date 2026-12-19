# Local Keycloak

Use Docker Compose with Linux containers from the repository root. Keep the built-in
`master` realm for administration. The [development realm](industrial-maintenance-dev-realm.json)
defines a public OIDC client for native sign-in. No application users are included.

HTTP on `127.0.0.1:18080` is for synthetic development only. Other local processes
can reach it. Keep the project bridge dedicated to Keycloak and leave the management
port unpublished. Shared deployments require HTTPS with certificate validation,
production mode, managed secrets and dedicated identity storage.

## First use

On a fresh checkout, confirm that Git ignores `.cache/keycloak-dev/bootstrap.conf`
with `git check-ignore -v -- .cache/keycloak-dev/bootstrap.conf`. Stop if it does
not. If the file exists, preserve it.

Create the file under a private directory with access restricted to your account.
Use a password manager to generate a unique local username and a random password
(32 random bytes encoded as hex). Save as UTF-8 without a BOM, one `key=value`
per line using the keys `bootstrap-admin-username` and `bootstrap-admin-password`.
Keep values out of the terminal, logs and Git.

Compose mounts this plaintext file read-only at `/run/secrets/bootstrap.conf`.
Host administrators and Docker operators can still access it. Keycloak uses
these settings when creating the master realm. Editing the file does not reset
the existing administrator. Keep the file available while Compose references it.

The [bootstrap administrator](https://www.keycloak.org/server/bootstrap-admin-recovery)
is temporary. Before retiring it, establish a named administrator with only
the necessary privileges, configure MFA and verify access and recovery in a
separate session. Then remove the temporary account manually, retire the
bootstrap mount and command option together, and securely dispose of the
local credentials. Stopping Keycloak does not retire the account.

## Realm imports

Compose mounts the JSON read-only under `/opt/keycloak/data/import` and passes
`--import-realm` to Keycloak. Use `up` when applying the new Compose configuration.
A previously created container retains its old command and mounts on `start`.

[Startup import](https://www.keycloak.org/server/importExport) creates missing
realms and skips existing ones. Restarting with edited JSON will leave an
existing realm unchanged. Review and apply later changes explicitly through
the administration console or a controlled migration. Test fresh imports on
isolated storage. Never delete a populated volume to apply configuration.
Keep realm exports, credentials and generated keys out of Git.

## Start and verify

Run in PowerShell with Docker Desktop pointed at its local Linux engine.
Pull once per approved image digest. The tag identifies the release and the
digest selects the exact image index.

```powershell
$dc = @('-p', 'industrial-maintenance-ai-keycloak-dev', '-f', 'infra/keycloak/compose.yaml')
docker compose @dc config --quiet
if ($LASTEXITCODE) { throw 'Invalid Compose configuration' }
docker compose @dc pull keycloak
```

With the pinned image already present, skip the pull. Before starting a stopped
service, check the port and let Docker enforce the binding at startup.

```powershell
function Confirm-KeycloakPortFree {
    $listeners = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
    if ($listeners.Port -contains 18080) { throw 'Port 18080 is occupied' }
}
Confirm-KeycloakPortFree
docker compose @dc up --pull never --no-build -d --wait --wait-timeout 180 keycloak
if ($LASTEXITCODE) { throw 'Keycloak did not become ready' }
docker compose @dc ps
$issuer = 'http://127.0.0.1:18080/realms/industrial-maintenance-dev'
$metadata = curl.exe -q -fsS --noproxy '*' --max-time 10 "$issuer/.well-known/openid-configuration" | ConvertFrom-Json
if ($LASTEXITCODE -or $metadata.issuer -cne $issuer) { throw 'Unexpected discovery response' }
$metadata.issuer
```

Expect `healthy`, a single host mapping `127.0.0.1:18080->8080/tcp` and the
application issuer above. The health check requests `/health/ready` inside the
container on port 9000. Discovery also tests the published HTTP endpoint.

## Verify the native client

Run the [authorization check](CheckAuthorization.java) with JDK 25 from the
repository root while Keycloak is healthy.

```powershell
java infra/keycloak/CheckAuthorization.java
if ($LASTEXITCODE) { throw 'Authorization check failed' }
```

The check reserves two OS-assigned ports on IPv4 loopback. Keycloak accepts
`http://127.0.0.1:<port>/oauth2/callback` for the portless registration
`http://127.0.0.1/oauth2/callback` under [RFC 8252](https://www.rfc-editor.org/rfc/rfc8252.html#section-7.3).
It needs no wildcard. Invalid redirects must fail locally without a redirect.
Missing or unsupported PKCE must return an error to the valid callback.

The probe uses fixed synthetic parameters, never follows redirects and stops
at the login form. Real sign-in requires fresh state, nonce and verifier for
each attempt. Token exchange and token validation are outside this check.

To inspect the stored settings, open the [local console](http://127.0.0.1:18080/admin/)
and select **industrial-maintenance-dev → Clients → maintenance-native-client**.
Under **Settings**, check the exact redirect, client authentication off and
only Standard flow enabled. Check **PKCE method** is **S256**. Under **Client
scopes**, open the dedicated scope and inspect the `enterprise-api-audience`
mapper. It targets access tokens only. The API must still validate tokens and
authorize each business request.

## Stop and resume

```powershell
docker compose @dc stop -t 30 keycloak
docker compose @dc ps -a
docker volume inspect --format '{{.Name}}' industrial-maintenance-ai-keycloak-dev_data
Confirm-KeycloakPortFree
docker compose @dc start --wait --wait-timeout 180 keycloak
docker compose @dc ps
docker compose @dc stop -t 30 keycloak
```

The `dev-file` H2 database lives in the named volume mounted at
`/opt/keycloak/data`. Stop retains the container, network and volume.
Removing the volume destroys the local identity state. Keep it separate
from the application's business database.
