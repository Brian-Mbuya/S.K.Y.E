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
    [int]$BootWaitS = 90
)

$ErrorActionPreference = "Continue"
New-Item -ItemType Directory -Force -Path $Dir | Out-Null
$smi = (Get-Command nvidia-smi -ErrorAction SilentlyContinue).Source
if (-not $smi) { $smi = Join-Path $env:ProgramFiles "NVIDIA Corporation\NVSMI\nvidia-smi.exe" }
if (-not (Test-Path $smi)) { $smi = Join-Path $env:SystemRoot "System32\nvidia-smi.exe" }
$hotStreak = 0
$downStreak = 0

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
    if (Test-Path $TrayApp) { Start-Process $TrayApp; return "restarted Ollama" }
    return "Ollama down and no tray app at $TrayApp"
}

# The tray app gets its own chance after a logon first.
Start-Sleep -Seconds $BootWaitS

while ($true) {
    if (Ollama-Up) { $downStreak = 0 } else { $downStreak++ }
    $restart = ""
    if ($downStreak -ge $DownTicks) {
        $restart = Restart-Ollama
        # Room to start: Vulkan discovery takes ~20 s and the first model load from the HDD ~70 s.
        $downStreak = -4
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
        @{ at = $now.ToString("o"); temperature_c = [int]$t; power_w = [double]$draw; power_limit_w = [double]$limit; utilization_pct = [int]$util; memory_used_mib = [int]$memUsed; throttle = $throttle; last_action = $action; ollama_up = ($downStreak -le 0) } |
            ConvertTo-Json | Set-Content -Path (Join-Path $Dir "status.json") -Encoding utf8
    } else {
        @{ at = $now.ToString("o"); error = "nvidia-smi returned nothing"; last_action = $restart } | ConvertTo-Json | Set-Content -Path (Join-Path $Dir "status.json") -Encoding utf8
    }
    Start-Sleep -Seconds $IntervalS
}
