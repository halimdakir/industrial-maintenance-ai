# Isolated Keycloak installation check

Use Windows PowerShell 5.1 from the repository root with the pinned image
already present, JDK 25 on PATH and the [provisioning dependencies](README.md#provision-synthetic-identities)
available. This check uses a second Compose project. Keep the development
service on port 18080. Never point the native client at another issuer.

## Isolation

Reserve `industrial-maintenance-ai-keycloak-verify` for this check only.
Start with port 18081 free and no container, volume or network for that project.
If the directory `.cache/keycloak-verify` already exists, stop and investigate.
Check that Git ignores `.cache/keycloak-verify/bootstrap.conf`. Create a new
temporary admin file there following the [first-use ACL and format](README.md#first-use).
Use separate random credentials. Keep this file local and owner-only.

The following commands derive a temporary Compose configuration in memory.
Only the project name, port, public hostname and secret file path change.
Compose resolves relative paths against the original configuration directory.

```powershell
$project = 'industrial-maintenance-ai-keycloak-verify'
$label = "label=com.docker.compose.project=$project"
docker ps -a --filter $label
docker volume ls --filter $label
docker network ls --filter $label
$yaml = Get-Content -Raw -LiteralPath infra/keycloak/compose.yaml
$yaml = $yaml.Replace('18080','18081').Replace('keycloak-dev/bootstrap.conf','keycloak-verify/bootstrap.conf')
$yaml = $yaml.Replace('name: industrial-maintenance-ai-keycloak-dev',"name: $project")
function Invoke-DisposableCompose {
    $yaml | docker compose --project-directory "$PWD/infra/keycloak" -p $project -f - @args
    if ($LASTEXITCODE) { throw 'Disposable Compose command failed' }
}
Invoke-DisposableCompose config --quiet
```

Check the lists above are empty. If using the standalone Compose v2-compatible
executable, substitute `docker-compose` for `docker compose` inside the function.

## Provision and restart

```powershell
if ([Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners().Port -contains 18081) {
    throw 'Port 18081 in use'
}
Invoke-DisposableCompose up --pull never --no-build -d --wait --wait-timeout 180 keycloak
Invoke-DisposableCompose ps
```

Confirm a healthy service bound exclusively to `127.0.0.1:18081` and the
separate `industrial-maintenance-ai-keycloak-verify_data` volume. The
`-Disposable` switch selects only this instance and its own credential files.

```powershell
.\infra\keycloak\Provision-Identities.ps1 -Disposable
.\infra\keycloak\Provision-Identities.ps1 -Disposable
.\infra\keycloak\Provision-Identities.ps1 -Disposable -Check
Invoke-DisposableCompose stop -t 30 keycloak
Invoke-DisposableCompose start --wait --wait-timeout 180 keycloak
.\infra\keycloak\Provision-Identities.ps1 -Disposable -Check
```

Expect writes only on the first run. For a drift check, use a separate browser
profile at `http://127.0.0.1:18081/admin/`. In the disposable development realm,
disable the synthetic user Lou. The disposable check must fail on identity
continuity. Verify that it leaves the account disabled. Restore the account
manually and repeat the check. Never do this in the persistent development realm.

## Cleanup

Review the three filtered Docker lists again. Proceed only if the container,
network and volume all belong exclusively to this run. Verify the project name
and volume mount before removing disposable data. Keep the same PowerShell
session and configuration throughout.

```powershell
Invoke-DisposableCompose down --volumes --timeout 30
docker ps -a --filter $label
docker network ls --filter $label
docker volume ls --filter $label
```

Verify all three lists are empty and port 18081 is free. Remove only this
run's local verification credentials and empty directories. Confirm the
original development service and volume remain intact.
