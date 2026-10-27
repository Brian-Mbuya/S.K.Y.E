<#
.SYNOPSIS
  Keeps the Tesla P4 cool and Ollama serving on the OptiPlex SFF.

.DESCRIPTION
  Every 30 s: read temperature, power, utilisation, memory and throttle reasons;
  append them to B:\JarvisAI\p4\telemetry-YYYY-MM-DD.csv and write the latest to
  B:\JarvisAI\p4\status.json (the file Jarvis's diagnostics can read).

  When the card reaches -HotC (85 C) twice in a row it asks Ollama to unload every
  loaded model (keep_alive 0), so the card idles and cools; at -CriticalC (90 C) it
  also tries to lower the power limit (needs an elevated shell; skipped otherwise).

  Ollama down (2026-10-09): after a reboot the tray app sometimes never brings its server
  up ("timeout waiting for Ollama server to be ready", an empty server.log) and the P4 sits
  idle until someone restarts it by hand. When the API has not answered for -DownTicks
  checks in a row, the guardian restarts Ollama the way that works by hand: stop the tray
  app, the server and its runners, start the tray app again (it inherits OLLAMA_VULKAN,
  CUDA_VISIBLE_DEVICES, OLLAMA_MODELS and OLLAMA_KEEP_ALIVE from the user environment).
  It never stops any process but Ollama's own.

  Runs unelevated from the user's Startup folder ("Jarvis P4 guardian.lnk"); only the
  power-limit step needs an elevated logon task:
    schtasks /Create /TN "Jarvis P4 guardian" /SC ONLOGON /RL HIGHEST /TR ^
      "powershell -NoProfile -WindowStyle Hidden -ExecutionPolicy Bypass -File C:\Users\mbuya\Downloads\jarvis-main\jarvis-main\scripts\p4\p4-guardian.ps1"
#>
param(
    [int]$HotC = 85,
    [int]$CriticalC = 90,
    [int]$SafePowerW = 60,
    [int]$IntervalS = 30,
    [string]$Ollama = "http://127.0.0.1:11434",
    [string]$Dir = "B:\JarvisAI\p4",
    [int]$DownTicks = 3,
    [string]$TrayApp = "B:\JarvisAI\Ollama\ollama app.exe",
    # 2026-10-13: the tray app auto-updated its server to 0.40.3, which ships no Vulkan runner, and its CUDA runner's
    # PTX needs a driver newer than the P4's 551.61 ("PTX was compiled with an unsupported toolchain"). The portable
    # 0.33.3 server here has its own matching Vulkan runner: 31 tok/s on the card, against 5 on the CPU. The guardian
    # serves with it directly; the tray app (and its updates) is no longer started at logon.
    [string]$Server = "B:\JarvisAI\Ollama\ollama.exe",
    [int]$BootWaitS = 20
)

$ErrorActionPreference = "Continue"
New-Item -ItemType Directory -Force -Path $Dir | Out-Null

# One guardian only (2026-10-27: a double-click and a "run as admin" started four, and two of them kept restarting
# Ollama under each other). A named mutex is per machine session; a second copy finds it held and leaves at once.
$created = $false
$script:Single = New-Object System.Threading.Mutex($true, "Global\JarvisP4Guardian", [ref]$created)
if (-not $created) { exit 0 }
$smi = (Get-Command nvidia-smi -ErrorAction SilentlyContinue).Source
if (-not $smi) { $smi = Join-Path $env:ProgramFiles "NVIDIA Corporation\NVSMI\nvidia-smi.exe" }
if (-not (Test-Path $smi)) { $smi = Join-Path $env:SystemRoot "System32\nvidia-smi.exe" }
$hotStreak = 0
$downStreak = 0
# The Dell's half of Skye, every ten minutes: containers up, backups off the B: disk (dell-heal.ps1, 2026-10-27).
. (Join-Path $PSScriptRoot "dell-heal.ps1")
$healEvery = [Math]::Max(1, [int](600 / $IntervalS))
$tick = 0
$lastHeal = ""

function Unload-All {
    try {
        $loaded = (Invoke-RestMethod "$Ollama/api/ps" -TimeoutSec 5).models
        foreach ($m in $loaded) {
            $body = @{ model = $m.name; keep_alive = 0 } | ConvertTo-Json
            Invoke-RestMethod "$Ollama/api/generate" -Method Post -Body $body -ContentType "application/json" -TimeoutSec 30 | Out-Null
        }
        return ($loaded | ForEach-Object { $_.name }) -join ","
    } catch { return "unload failed: $($_.Exception.Message)" }
}

function Ollama-Up {
    try { Invoke-RestMethod "$Ollama/api/version" -TimeoutSec 5 | Out-Null; return $true } catch { return $false }
}

function Restart-Ollama {
    Get-Process "ollama app", "ollama", "llama-server" -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
    Start-Sleep -Seconds 3
    if (Test-Path $Server) {
        # The P4 over Vulkan; CUDA off (its probe hangs or fails on this driver); his models and keep-alive.
        $env:OLLAMA_VULKAN = "1"
        $env:CUDA_VISIBLE_DEVICES = "-1"
        # His models live on B: (10-15: C: had lost the 4B instruct and the 8B; B: holds every model he uses).
        $env:OLLAMA_MODELS = "B:\JarvisAI\models"
        if (-not $env:OLLAMA_KEEP_ALIVE) { $env:OLLAMA_KEEP_ALIVE = "24h" }
        # One model on the card at a time (10-15: the 8B loaded beside the resident 4B overran the P4's 7.7 GB and the
        # Dell blue-screened twice, VIDEO_MEMORY_MANAGEMENT_INTERNAL 0x10E). Ollama unloads one before loading another.
        $env:OLLAMA_MAX_LOADED_MODELS = "1"
        $env:OLLAMA_NUM_PARALLEL = "1"
        $env:OLLAMA_HOST = "127.0.0.1:11434"
        Start-Process -FilePath $Server -ArgumentList "serve" -WindowStyle Hidden `
            -RedirectStandardError (Join-Path $Dir "ollama-server.log") -RedirectStandardOutput (Join-Path $Dir "ollama-server.out")
        return "started Ollama (P4, Vulkan)"
    }
    if (Test-Path $TrayApp) { Start-Process $TrayApp; return "restarted Ollama (tray)" }
    return "Ollama down and no server at $Server"
}

# A short wait after logon, then serve at once if nothing is serving.
Start-Sleep -Seconds $BootWaitS
if (-not (Ollama-Up)) { Restart-Ollama | Out-Null; $downStreak = -10 }

while ($true) {
    if (Ollama-Up) { $downStreak = 0 } else { $downStreak++ }
    $restart = ""
    if ($downStreak -ge $DownTicks) {
        $restart = Restart-Ollama
        # Room to start: on driver 551.78 the CUDA probe times out first, so discovery takes ~3.5 min before the API
        # answers (2026-10-27), and the first model load from the HDD ~70 s more. Ten quiet checks (~5 min) before the
        # next restart, else a guardian kills an Ollama that was about to answer.
        $downStreak = -10
    }
    if (($tick++ % $healEvery) -eq 0) {
        $heal = try { Invoke-DellHeal } catch { @{ did = @("heal failed: $($_.Exception.Message)") } }
        if ($heal.did) { $lastHeal = (Get-Date).ToString("s") + " " + ($heal.did -join "; ") }
        $script:Dell = $heal
    }
    $row = & $smi --query-gpu=temperature.gpu,power.draw,power.limit,utilization.gpu,memory.used,clocks_throttle_reasons.active --format=csv,noheader,nounits 2>$null | Select-Object -First 1
    $now = Get-Date
    if ($row) {
        $t, $draw, $limit, $util, $memUsed, $throttle = ($row.Split(",") | ForEach-Object { $_.Trim() })
        $action = $restart
        if ([int]$t -ge $HotC) { $hotStreak++ } else { $hotStreak = 0 }
        if ($hotStreak -ge 2) {
            $action = "hot: unloaded " + (Unload-All)
            if ([int]$t -ge $CriticalC) {
                & $smi -pl $SafePowerW 2>$null | Out-Null
                $action += "; power limit -> $SafePowerW W (if elevated)"
            }
            $hotStreak = 0
        }
        $line = "{0},{1},{2},{3},{4},{5},{6},{7}" -f $now.ToString("s"), $t, $draw, $limit, $util, $memUsed, $throttle, $action
        Add-Content -Path (Join-Path $Dir ("telemetry-" + $now.ToString("yyyy-MM-dd") + ".csv")) -Value $line
        @{ at = $now.ToString("o"); temperature_c = [int]$t; power_w = [double]$draw; power_limit_w = [double]$limit; utilization_pct = [int]$util; memory_used_mib = [int]$memUsed; throttle = $throttle; last_action = $action; ollama_up = ($downStreak -le 0); dell_server = $script:Dell.server; dell_docker = $script:Dell.docker; last_heal = $lastHeal } |
            ConvertTo-Json | Set-Content -Path (Join-Path $Dir "status.json") -Encoding utf8
    } else {
        @{ at = $now.ToString("o"); error = "nvidia-smi returned nothing"; last_action = $restart } | ConvertTo-Json | Set-Content -Path (Join-Path $Dir "status.json") -Encoding utf8
    }
    Start-Sleep -Seconds $IntervalS
}
