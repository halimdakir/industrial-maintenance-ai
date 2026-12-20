# Windows PowerShell 5.1. Run from the repository root.
param([switch]$Check, [switch]$UpgradeLifecycle, [switch]$Disposable)
if ($Check -and $UpgradeLifecycle) { throw 'Select one operation.' }
$ErrorActionPreference = 'Stop'
$root = (Get-Location).ProviderPath
if ($root -ne (Split-Path (Split-Path $PSScriptRoot)) -or
    $root -ne (git rev-parse --show-toplevel).Replace('/', '\')) { throw 'Run from the repository root.' }

function Resolve-LocalPath([string]$relative) {
    $path = $root
    foreach ($part in $relative.Split('/')) {
        $path = Join-Path $path $part
        if ((Test-Path -LiteralPath $path) -and
            ((Get-Item -LiteralPath $path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw 'Unexpected link in local provisioning path.'
        }
    }
    $path
}

$source = Resolve-LocalPath 'infra/keycloak/ProvisionIdentities.java'
$instance = if ($Disposable) { 'keycloak-verify' } else { 'keycloak-dev' }
$port = if ($Disposable) { 18081 } else { 18080 }
$directory = Resolve-LocalPath ".cache/$instance/fixtures"
$bootstrap = Resolve-LocalPath ".cache/$instance/bootstrap.conf"
if (!(Test-Path -LiteralPath $bootstrap -PathType Leaf)) { throw 'Missing bootstrap configuration.' }
git check-ignore -q -- .cache/$instance/bootstrap.conf
if ($LASTEXITCODE) { throw 'Bootstrap configuration must be ignored.' }
git check-ignore -q -- .cache/$instance/fixtures/camille.json
if ($LASTEXITCODE -or (git ls-files -- .cache/$instance)) { throw 'Unsafe credential tracking.' }

# Do not send the bootstrap credential to an unrelated localhost listener.
$container = "industrial-maintenance-ai-$instance-keycloak-1"
$binding = docker port $container 8080/tcp
if ($LASTEXITCODE -or @($binding).Count -ne 1 -or $binding -ne "127.0.0.1:$port") {
    throw 'Check the local Keycloak service and loopback binding.'
}
$state = docker inspect --format '{{.State.Health.Status}} {{.Image}}' $container
$image = docker image inspect --format '{{.Id}}' 'quay.io/keycloak/keycloak@sha256:d4b6ba7b426d96b94d4b47d631d6eaa435c86a4857785491522aec92c51bc222'
if ($LASTEXITCODE -or $state -ne "healthy $image") { throw 'Expected the healthy pinned Keycloak image.' }

# Reuse the local Maven cache. Never resolve dependencies during provisioning.
$jars = [ordered]@{
    'tools/jackson/core/jackson-core/3.1.8/jackson-core-3.1.8.jar' = '762CAA009970E8C35527FCC2CFBDE50AFED0D6A195EE4A7FAC22D80FEA72C471'
    'tools/jackson/core/jackson-databind/3.1.8/jackson-databind-3.1.8.jar' = '2E7583C96F3EAF11591A727C75278B25A0F1227D29A7C5E8306F252F441BFB58'
    'com/fasterxml/jackson/core/jackson-annotations/2.21/jackson-annotations-2.21.jar' = '53CA085F4A150F703F49E1AABD935BD03B43E1EA3D55D135438292AF22CEF56B'
}
$classpath = foreach ($jar in $jars.Keys) {
    $path = Resolve-LocalPath ".cache/enterprise-api/repository/$jar"
    if ((Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash -ne $jars[$jar]) {
        throw 'Unexpected Jackson artifact.'
    }
    $path
}

# Create a protected directory before writing any password files.
$owner = [Security.Principal.WindowsIdentity]::GetCurrent().User
if (!(Test-Path -LiteralPath $directory)) {
    if ($Check -or $UpgradeLifecycle) { throw 'Missing fixture directory.' }
    $acl = [Security.AccessControl.DirectorySecurity]::new()
    $acl.SetAccessRuleProtection($true, $false)
    $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new(
        $owner, 'FullControl', 'ContainerInherit, ObjectInherit', 'None', 'Allow'))
    [void][IO.Directory]::CreateDirectory($directory, $acl)
}
foreach ($path in @($directory, $bootstrap)) {
    $acl = Get-Acl -LiteralPath $path
    $rules = $acl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier])
    if (!$acl.AreAccessRulesProtected -or $rules.Count -ne 1 -or
        $rules[0].IdentityReference -ne $owner -or $rules[0].AccessControlType -ne 'Allow') {
        throw 'Require a private ACL for bootstrap credentials and fixture storage.'
    }
}
foreach ($file in Get-ChildItem -LiteralPath $directory -Force) {
    if ($file.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'Unexpected fixture link.' }
    $rules = (Get-Acl -LiteralPath $file.FullName).GetAccessRules(
        $true, $true, [Security.Principal.SecurityIdentifier])
    if ($rules.Count -ne 1 -or $rules[0].IdentityReference -ne $owner) { throw 'Unsafe fixture ACL.' }
}
$mode = if ($Check) { 'check' } elseif ($UpgradeLifecycle) { 'upgrade' } else { 'apply' }
$profile = if ($Disposable) { 'true' } else { 'false' }
java "-Dmaintenance.disposable=$profile" --class-path ($classpath -join ';') $source $mode
if ($LASTEXITCODE) { throw 'Identity provisioning check failed.' }
