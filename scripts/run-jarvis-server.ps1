# Runs the Jarvis API on the host, the way the compose `server` service would
# in the container: migrate, then serve on the loopback. Tailscale Serve is what
# exposes it to the phone (`tailscale serve --bg 8000`), so nothing here listens
# on a real interface and no firewall rule is involved.
#
# This is the host-run fallback for a Dell whose Docker image cannot be built
# (an image build downloads ~120 MB through Docker's network path, which on a
# slow link takes hours). The compose stack remains the real deployment; when
# the image exists, stop this task and `docker compose up -d`.
#
# Installed as a logon task by install-jarvis-server.ps1; run by hand for a
# one-off:  powershell -File scripts\run-jarvis-server.ps1
$ErrorActionPreference = "Continue"

$repo = Split-Path -Parent $PSScriptRoot
$server = Join-Path $repo "server"
$logDir = Join-Path $server "logs"
New-Item -ItemType Directory -Force $logDir | Out-Null
$log = Join-Path $logDir "server.log"

# The task runs without the interactive shell's PATH additions.
$env:Path = [System.Environment]::GetEnvironmentVariable("Path", "Machine") + ";" +
    [System.Environment]::GetEnvironmentVariable("Path", "User")
# git is what /self/state reads its own history from (Phase 7B).
if (Test-Path "C:\Program Files\Git\cmd") { $env:Path += ";C:\Program Files\Git\cmd" }
$uv = (Get-Command uv -ErrorAction SilentlyContinue).Source
if (-not $uv) {
    $uv = Get-ChildItem "$env:LOCALAPPDATA\Microsoft\WinGet\Packages" -Recurse -Filter uv.exe -ErrorAction SilentlyContinue |
        Select-Object -First 1 -ExpandProperty FullName
}
if (-not $uv) { "$(Get-Date -Format s) uv not found" | Out-File -Append $log; exit 1 }

Set-Location $server
"$(Get-Date -Format s) starting (uv: $uv)" | Out-File -Append $log

# Keep the log from growing forever: roll it at ~20 MB.
if ((Get-Item $log).Length -gt 20MB) {
    Move-Item -Force $log (Join-Path $logDir "server.1.log")
}

& $uv run alembic upgrade head 2>&1 | Out-File -Append $log
& $uv run uvicorn app.main:app --host 127.0.0.1 --port 8000 --no-access-log 2>&1 | Out-File -Append $log
"$(Get-Date -Format s) server exited with $LASTEXITCODE" | Out-File -Append $log
