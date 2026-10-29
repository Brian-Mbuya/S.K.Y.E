<#
.SYNOPSIS
  Keeps the Dell's half of Skye running without anyone: the containers up, the database backed up off the B: disk.

.DESCRIPTION
  2026-10-27 (device audit D23/D24, Brian: "i need a self sustaining ecosystem"). The P4 guardian dot-sources this file
  and calls Invoke-DellHeal every ten minutes; run on its own it checks once and prints what it found and did.

  - A Skye container that is not running (server, db, backup) is started; a server Docker calls unhealthy is restarted.
    Only these three, by name, and only when the Docker engine answers (Docker Desktop starts itself at sign-in).
  - Once a day the newest database dump and the app's signing key are copied to C:\SkyeBackup, a second disk, so one
    disk failing does not lose both the data and the key (the 10-26 reinstall lost the database and the key with it).
    The last seven dumps are kept there.
  Nothing else is touched.
#>

$script:SkyeContainers = @("docker-db-1", "docker-server-1", "docker-backup-1")
$script:SkyeDumps = "B:\Skye\jarvis\docker\backups\daily"
$script:SkyeKey = "B:\Skye\jarvis\.signing\release-key.jks"
$script:SkyeCopy = "C:\SkyeBackup"

function Invoke-DellHeal {
    $did = @()
    $docker = (Get-Command docker -ErrorAction SilentlyContinue).Source
    # Docker Desktop's own CLI when it is not on this shell's PATH (the guardian starts before the user's PATH is complete).
    if (-not $docker) { $docker = Join-Path $env:LOCALAPPDATA "Programs\DockerDesktop\resources\bin\docker.exe"; if (-not (Test-Path $docker)) { return @{ docker = "not installed"; did = $did } } }
    & $docker info --format "{{.ServerVersion}}" 2>$null | Out-Null
    if ($LASTEXITCODE -ne 0) {
        # 2026-10-28 and -29: after a restart Docker Desktop did not start at sign-in, and Skye's server stayed off for hours
        # (143 writes queued). The engine not answering is started here, then the next run (ten minutes on) heals the containers.
        $desktop = Join-Path $env:LOCALAPPDATA "Programs\DockerDesktop\Docker Desktop.exe"
        if (-not (Get-Process "Docker Desktop" -ErrorAction SilentlyContinue) -and (Test-Path $desktop)) {
            Start-Process $desktop
            $did += "started Docker Desktop"
        }
        return @{ docker = "engine not answering"; did = $did }
    }
    $states = @{}
    foreach ($line in (& $docker ps -a --format "{{.Names}}|{{.Status}}" 2>$null)) {
        $name, $status = $line.Split("|", 2)
        $states[$name] = $status
    }
    foreach ($c in $script:SkyeContainers) {
        $s = $states[$c]
        if ($null -eq $s) { continue }  # not created on this Dell: not ours to make
        if (-not $s.StartsWith("Up")) {
            & $docker start $c 2>$null | Out-Null
            $did += "started $c"
        } elseif ($c -eq "docker-server-1" -and $s -match "\(unhealthy\)") {
            & $docker restart $c 2>$null | Out-Null
            $did += "restarted $c (unhealthy)"
        }
    }
    $did += Copy-SkyeBackup
    $server = try { (Invoke-RestMethod "http://127.0.0.1:8000/healthz" -TimeoutSec 5).status } catch { "down" }
    return @{ docker = "up"; server = $server; did = ($did | Where-Object { $_ }) }
}

function Copy-SkyeBackup {
    $out = @()
    New-Item -ItemType Directory -Force -Path $script:SkyeCopy | Out-Null
    $newest = Get-ChildItem $script:SkyeDumps -Filter "jarvis-*.dump" -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if ($newest -and -not (Test-Path (Join-Path $script:SkyeCopy $newest.Name))) {
        Copy-Item $newest.FullName $script:SkyeCopy
        $out += "copied $($newest.Name) to $script:SkyeCopy"
        Get-ChildItem $script:SkyeCopy -Filter "jarvis-*.dump" | Sort-Object LastWriteTime -Descending | Select-Object -Skip 7 | Remove-Item -Force
    }
    $keyCopy = Join-Path $script:SkyeCopy "release-key.jks"
    if ((Test-Path $script:SkyeKey) -and -not (Test-Path $keyCopy)) {
        Copy-Item $script:SkyeKey $keyCopy
        $out += "copied the signing key to $script:SkyeCopy"
    }
    return $out
}

# Run on its own: one check, said.
if ($MyInvocation.InvocationName -ne ".") { Invoke-DellHeal | ConvertTo-Json -Depth 3 }
