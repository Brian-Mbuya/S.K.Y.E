<#
.SYNOPSIS
  Keeps the passively-cooled Tesla P4 from cooking itself in the OptiPlex SFF.

.DESCRIPTION
  Every 30 s: read temperature, power, utilisation, memory and throttle reasons;
  append them to C:\JarvisAI\p4\telemetry-YYYY-MM-DD.csv and write the latest to
  C:\JarvisAI\p4\status.json (the file Jarvis's diagnostics can read).

  When the card reaches -HotC (85 C) twice in a row it asks Ollama to unload every
  loaded model (keep_alive 0), so the card idles and cools; at -CriticalC (90 C) it
  also tries to lower the power limit (needs an elevated shell; skipped otherwise).
  It never kills a process and never touches anything but Ollama's own API.

  Install as a logon task (run once, elevated so the power limit can be set):
    schtasks /Create /TN "Jarvis P4 guardian" /SC ONLOGON /RL HIGHEST /TR ^
      "powershell -NoProfile -WindowStyle Hidden -ExecutionPolicy Bypass -File C:\Users\mbuya\Downloads\jarvis-main\jarvis-main\scripts\p4\p4-guardian.ps1"
#>
param(
    [int]$HotC = 85,
    [int]$CriticalC = 90,
    [int]$SafePowerW = 60,
    [int]$IntervalS = 30,
    [string]$Ollama = "http://127.0.0.1:11434",
    [string]$Dir = "C:\JarvisAI\p4"
)

$ErrorActionPreference = "Continue"
New-Item -ItemType Directory -Force -Path $Dir | Out-Null
$smi = (Get-Command nvidia-smi -ErrorAction SilentlyContinue).Source
if (-not $smi) { $smi = "$env:SystemRoot\System32\nvidia-smi.exe" }
$hotStreak = 0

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

while ($true) {
    $row = & $smi --query-gpu=temperature.gpu,power.draw,power.limit,utilization.gpu,memory.used,clocks_throttle_reasons.active --format=csv,noheader,nounits 2>$null | Select-Object -First 1
    $now = Get-Date
    if ($row) {
        $t, $draw, $limit, $util, $memUsed, $throttle = ($row.Split(",") | ForEach-Object { $_.Trim() })
        $action = ""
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
        @{ at = $now.ToString("o"); temperature_c = [int]$t; power_w = [double]$draw; power_limit_w = [double]$limit; utilization_pct = [int]$util; memory_used_mib = [int]$memUsed; throttle = $throttle; last_action = $action } |
            ConvertTo-Json | Set-Content -Path (Join-Path $Dir "status.json") -Encoding utf8
    } else {
        @{ at = $now.ToString("o"); error = "nvidia-smi returned nothing" } | ConvertTo-Json | Set-Content -Path (Join-Path $Dir "status.json") -Encoding utf8
    }
    Start-Sleep -Seconds $IntervalS
}
