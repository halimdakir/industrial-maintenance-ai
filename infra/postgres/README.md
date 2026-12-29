# Local business PostgreSQL

Run from the repository root with Docker Compose and Linux containers. This development service has its own network and named volume. It has no connection to Keycloak storage. The existing API profiles do not require it.

## First start

1. Confirm `git check-ignore -v -- .cache/business-postgres/bootstrap-password` matches the root cache exclusion. Stop if it does not.
2. Create a private directory at `.cache/business-postgres`. Restrict access to your Windows account before writing a secret. Preserve any existing file. For a new installation, use a password manager to generate a random password with at least 32 bytes of entropy. Save it as a single line of UTF-8 without a BOM in `bootstrap-password`. Never pass the value on the command line.
3. Confirm the local Docker engine is trusted and port 15432 is free. Check for an existing project before first use. Do not adopt an unfamiliar volume.

```powershell
$compose = 'infra/postgres/compose.yaml'
docker compose -f $compose config --quiet
docker compose -f $compose ps -a
docker compose -f $compose pull postgres
if ($LASTEXITCODE) { throw 'PostgreSQL pull failed' }
if ([Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners().Port -contains 15432) {
    throw 'Port 15432 is already in use'
}
docker compose -f $compose up -d --wait --wait-timeout 90 --pull never --no-recreate postgres
docker compose -f $compose port postgres 5432
docker compose -f $compose ps
```

Expect only `127.0.0.1:15432`. The readiness probe checks whether PostgreSQL accepts connections. Verify authenticated access separately before relying on database permissions.

The [official PostgreSQL image](https://hub.docker.com/_/postgres) initializes the `maintenance` database and bootstrap superuser on an empty volume. The password file is a local plaintext mount accessible to trusted Docker operators. Changing it does not rotate credentials on an initialized database. Use the bootstrap account only for provisioning. Application and migration access require separate roles. No business tables or application credentials are created here.

## Provisioning and verification

The image runs [01-bootstrap.sql](01-bootstrap.sql) inside a transaction on first initialization only. An existing volume skips initialization, even after an earlier script failure. Stop on a failed check and investigate before connecting applications. Never assume a restart applied changes to this file.

| Role | Access |
|---|---|
| `maintenance_bootstrap` | Cluster superuser for provisioning and controlled recovery. Keep out of Java and Flyway. |
| `maintenance_owner` | Owns the business schema. Cannot log in. |
| `maintenance_migration` | Connects to the business database. Must explicitly run `SET ROLE maintenance_owner` on each migration connection before Flyway creates history or application objects. |
| `maintenance_runtime` | Connects and resolves names in the business schema. No role memberships, DDL or default table grants. |
| `maintenance_audit_owner` | Owns the audit schema. Cannot log in and has no members. Created by the audit script, not on first start. |

Migration and runtime logins start without passwords. They cannot authenticate with SCRAM until credentials are provisioned separately. Never reuse the bootstrap secret. No application role can connect to the default administration databases through the initial public grants.

On the dedicated local cluster, use the bootstrap login to run the [rollback-only checks](verify-roles.sql) from PowerShell. The shell reads the mounted password inside the container.

```powershell
Get-Content -Raw -LiteralPath infra/postgres/verify-roles.sql |
    docker compose -f infra/postgres/compose.yaml exec -T postgres sh -ec 'export PGPASSWORD=$(cat /run/secrets/bootstrap-password); exec psql -X -w -h 127.0.0.1 -U maintenance_bootstrap -d maintenance -v ON_ERROR_STOP=1'
if ($LASTEXITCODE) { throw 'PostgreSQL role checks failed' }
```

The checks simulate the two login identities inside the bootstrap session and test effective privileges on disposable objects. They do not authenticate the two logins. Repeat after a restart. Confirm the same volume and cluster identity before relying on persistence.

## Before the first business migration

The membership exclusion constraint combines UUID equality with time range overlap. PostgreSQL needs `btree_gist` for the UUID comparisons. Only bootstrap can install it under the local role policy. Run [extension provisioning](provision-extensions.sql) on both new and existing development volumes after the role checks. It is safe to repeat and stops on unexpected ownership, placement or non-superuser write access to the extension schema.

```powershell
Get-Content -Raw -LiteralPath infra/postgres/provision-extensions.sql |
    docker compose -f infra/postgres/compose.yaml exec -T postgres sh -ec 'export PGPASSWORD=$(cat /run/secrets/bootstrap-password); exec psql -X -w -h 127.0.0.1 -U maintenance_bootstrap -d maintenance -v ON_ERROR_STOP=1'
if ($LASTEXITCODE) { throw 'PostgreSQL extension provisioning failed' }
```

Keep the extension in `maintenance_extensions` so the business schema remains empty for Flyway. Never grant `CREATE` on the database to the owner or migration login to install an extension.

## Audit storage

Run [audit provisioning](provision-audit.sql) as bootstrap on both new and existing clusters, before the application writes audit records. It is safe to repeat and stops on unexpected ownership, access or table structure. Each run also updates the list of allowed actions. It does not detect or update an older list of reasons. See [ADR-0013](../../docs/decisions/0013-audit-ownership.md) for why Flyway does not manage it.

```powershell
Get-Content -Raw -LiteralPath infra/postgres/provision-audit.sql |
    docker compose -f infra/postgres/compose.yaml exec -T postgres sh -ec 'export PGPASSWORD=$(cat /run/secrets/bootstrap-password); exec psql -X -w -h 127.0.0.1 -U maintenance_bootstrap -d maintenance -v ON_ERROR_STOP=1'
if ($LASTEXITCODE) { throw 'PostgreSQL audit provisioning failed' }
```

## Local login setup and inspection

On a fresh cluster only, generate separate 32-byte random passwords as lowercase hex. Keep them in the same private directory as the bootstrap file, under `migration-password` and `runtime-password`. Never overwrite files for a provisioned cluster. These two files are not mounted into PostgreSQL.

Open an interactive bootstrap session on the verified local container. Run `\password maintenance_migration` and `\password maintenance_runtime` at the psql prompt, supplying the corresponding secrets only at the hidden prompts. Exit with `\q`. This step changes credentials. Skip it when inspecting an existing installation.

```powershell
docker compose -f infra/postgres/compose.yaml exec postgres sh -ec 'export PGPASSWORD=$(cat /run/secrets/bootstrap-password); exec psql -X -w -h 127.0.0.1 -U maintenance_bootstrap -d maintenance'
```

For read-only inspection after provisioning, run the complete pipeline below on the trusted workstation. Never run its password-reading line separately. Confirm the service and loopback mapping first.

```powershell
$compose = 'infra/postgres/compose.yaml'
docker compose -f $compose ps
Get-Content -Raw -LiteralPath .cache/business-postgres/runtime-password |
    docker compose -f $compose exec -T postgres sh -ec 'export PGPASSWORD=$(tr -d ''\r\n''); exec psql -X -w -h 127.0.0.1 -U maintenance_runtime -d maintenance -c ''\conninfo'' -c ''\du'' -c ''\dn+'' -c ''\dt maintenance.*'''
```

Expect a runtime connection to `maintenance`, schema ownership by `maintenance_owner` and no business tables before migrations. Keep Docker access restricted. A local Docker administrator can access mounted secrets and process environments.

## Lifecycle

```powershell
docker compose -f infra/postgres/compose.yaml stop postgres
docker compose -f infra/postgres/compose.yaml start postgres
docker compose -f infra/postgres/compose.yaml ps
```

PostgreSQL 18 stores its version-specific data beneath `/var/lib/postgresql`. Keep the volume mounted at this parent directory. Stopping the service preserves it. A volume is not a backup. Never reset it to fix a migration or authentication failure.

Loopback limits network exposure but other local processes can connect. SCRAM authenticates passwords. Shared deployments require a separate design for TLS, secrets, backups and recovery.
