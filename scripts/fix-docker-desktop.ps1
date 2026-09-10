<#
.SYNOPSIS
    Recover Docker Desktop when it refuses to start with a socket rename error.

.DESCRIPTION
    Docker Desktop 4.89 on this host fails at startup with:

        starting services: initializing Secrets Engine: listening on
        unix://.../docker-secrets-engine/engine.sock: rename ... engine.sock
        engine.sock.stale: The file cannot be accessed by the system

    The same failure also appears for the Ingest server under
    %LOCALAPPDATA%\Docker\run. The cause is an orphaned AF_UNIX socket file left
    behind by a previous run: Windows leaves it as a reparse point that cannot be
    opened, renamed or deleted in place, and Docker's startup tries to rename it
    aside before binding. It then quits, and the Linux engine never starts — so
    `docker ps` reports the named pipe missing while Docker Desktop appears to be
    running.

    Moving the whole directory works where deleting the file does not, because
    the directory rename does not require opening the broken entry.

    This does NOT touch docker_data.vhdx, so images, containers and volumes —
    including jarvis_pgdata — survive. Never use "Reset to factory defaults" for
    this: that destroys the database.

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\fix-docker-desktop.ps1
#>

[CmdletBinding()]
param(
    # Wait this long for the engine to answer before giving up.
    [int]$TimeoutSeconds = 300
)

$ErrorActionPreference = "Stop"

function Write-Step($message) { Write-Host "==> $message" }

Write-Step "Stopping Docker Desktop"
Get-Process -Name "*docker*" -ErrorAction SilentlyContinue |
    Stop-Process -Force -ErrorAction SilentlyContinue
Start-Sleep -Seconds 8
$left = (Get-Process -Name "*docker*" -ErrorAction SilentlyContinue | Measure-Object).Count
if ($left -gt 0) { Write-Warning "$left Docker process(es) still running; continuing anyway." }

$stamp = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
$targets = @(
    (Join-Path $env:LOCALAPPDATA "docker-secrets-engine"),
    (Join-Path $env:LOCALAPPDATA "DockerSandboxes"),
    (Join-Path $env:LOCALAPPDATA "Docker\run")
)

foreach ($target in $targets) {
    if (-not (Test-Path -LiteralPath $target)) { continue }
    $aside = "$target.stale.$stamp"
    try {
        # Rename the directory, not the sockets inside it. The sockets cannot be
        # opened at all, so anything that touches them individually fails.
        Move-Item -LiteralPath $target -Destination $aside -Force -ErrorAction Stop
        Write-Step "Moved aside: $target"
    } catch {
        Write-Warning "Could not move $target — $($_.Exception.Message)"
    }
}

# Docker recreates `run`, but creating it now keeps the layout obvious if
# someone looks while Docker is still starting.
New-Item -ItemType Directory -Force -Path (Join-Path $env:LOCALAPPDATA "Docker\run") | Out-Null

$exe = Join-Path $env:LOCALAPPDATA "Programs\DockerDesktop\Docker Desktop.exe"
if (-not (Test-Path -LiteralPath $exe)) { throw "Docker Desktop not found at $exe" }

Write-Step "Starting Docker Desktop"
Start-Process -FilePath $exe

Write-Step "Waiting for the engine (up to ${TimeoutSeconds}s)"
$deadline = (Get-Date).AddSeconds($TimeoutSeconds)
$ready = $false
while ((Get-Date) -lt $deadline) {
    # Success is the engine listing containers, not the GUI appearing: Docker
    # Desktop shows as running for a long time before the daemon is usable, and
    # for this bug it shows as running when the daemon never starts at all.
    & docker ps --format "{{.Names}}" > $null 2>&1
    if ($LASTEXITCODE -eq 0) { $ready = $true; break }
    Start-Sleep -Seconds 5
}

if (-not $ready) {
    Write-Error @"
The engine did not come up. Check the reason before retrying:

  Get-Content "`$env:LOCALAPPDATA\Docker\log\host\com.docker.backend.exe.log" -Tail 40 |
      Select-String 'error|fail|cannot'

Do NOT use "Reset to factory defaults" — it deletes docker_data.vhdx, and the
Jarvis database lives in a volume inside it.
"@
    exit 1
}

Write-Step "Engine is up"
& docker ps --format "  {{.Names}}  {{.Status}}"

Write-Host ""
Write-Step "If the Jarvis containers are not listed, bring them back with:"
Write-Host "    ./scripts/deploy-dell.sh"
