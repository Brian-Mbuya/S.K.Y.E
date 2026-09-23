<#
.SYNOPSIS
  Is the Tesla P4 ready to be Jarvis's brain? Run once the card and the driver are in.

.DESCRIPTION
  Read-only apart from a short benchmark on models already pulled. Checks, in order:
    1. nvidia-smi exists and sees a Tesla P4 (compute 6.1, ~7.6 GiB).
    2. The driver is R570 or newer (Ollama needs >= 570 for compute 5.0-6.2) - and
       notes that R580 is the last branch that supports Pascal: stay on it.
    3. The link is PCIe x16, the idle temperature is sane, the power limit is known.
    4. Ollama sees the card (its server log names the GPU) and runs on it.
    5. Tokens per second for qwen3:1.7b and qwen3:4b, prompt and generation.
  Prints PASS/FAIL per line and what to do about each failure.

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File scripts\p4\p4-preflight.ps1
#>
param(
    [string]$Ollama = "http://127.0.0.1:11434",
    [string[]]$Models = @("qwen3:1.7b", "qwen3:4b")
)

$ErrorActionPreference = "Continue"
$failures = 0
function Pass($m) { Write-Host "  PASS  $m" -ForegroundColor Green }
function Fail($m, $fix) { Write-Host "  FAIL  $m" -ForegroundColor Red; if ($fix) { Write-Host "        -> $fix" -ForegroundColor DarkYellow }; $script:failures++ }
function Note($m) { Write-Host "  note  $m" -ForegroundColor Gray }

Write-Host "`nTesla P4 preflight - $(Get-Date -Format 'yyyy-MM-dd HH:mm')`n"

# --- 1. the driver sees the card -------------------------------------------------------
$smi = (Get-Command nvidia-smi -ErrorAction SilentlyContinue).Source
if (-not $smi) { $smi = "$env:SystemRoot\System32\nvidia-smi.exe" }
if (-not (Test-Path $smi)) {
    Fail "nvidia-smi not found" "Install the NVIDIA Data Center driver (R580 branch) for Windows 10 64-bit, Tesla P4. Reboot."
    exit 1
}
$fields = "name,driver_version,compute_cap,memory.total,temperature.gpu,power.draw,power.limit,power.min_limit,pcie.link.gen.current,pcie.link.width.current,driver_model.current"
$row = & $smi --query-gpu=$fields --format=csv,noheader,nounits 2>$null | Select-Object -First 1
if (-not $row) { Fail "nvidia-smi ran but reported no GPU" "Reseat the card in the x16 slot; check Device Manager for code 43/12." ; exit 1 }
$v = $row.Split(",") | ForEach-Object { $_.Trim() }
$name, $driver, $cc, $mem, $temp, $draw, $limit, $minLimit, $gen, $width, $mode = $v
if ($name -match "P4") { Pass "card: $name" } else { Fail "card is '$name', not a Tesla P4" $null }
if ($cc -eq "6.1") { Pass "compute capability $cc (Pascal)" } else { Note "compute capability '$cc'" }
if ([double]$mem -gt 7000) { Pass "memory $mem MiB" } else { Fail "memory $mem MiB" "Expected ~7680 MiB." }
$major = [int]($driver.Split(".")[0])
if ($major -ge 570) { Pass "driver $driver (>= 570, what Ollama needs for compute 6.1)" } else { Fail "driver $driver is older than 570" "Install R580 (the last branch for Pascal)." }
if ($major -gt 589) { Fail "driver $driver is newer than R580" "Newer branches drop Pascal. Go back to R580 and pin it." }
Note "driver model: $mode (TCC is fine for Ollama; WSL2/Docker GPU passthrough would need WDDM - Jarvis runs Ollama natively, so leave it)"

# --- 2. the slot, the heat, the power ----------------------------------------------------
if ([int]$width -ge 16) { Pass "PCIe gen $gen x$width" } else { Fail "PCIe x$width" "Move the card to the x16 slot (the OptiPlex 3060 SFF's long slot)." }
if ([double]$temp -lt 55) { Pass "idle temperature $temp C" } else { Fail "idle temperature $temp C" "Airflow: the P4 is passive - fit the fan (docs/TESLA_P4.md) before any load." }
Note "power: drawing $draw W of a $limit W limit (minimum $minLimit W). In a 200 W SFF, 'nvidia-smi -pl 60' (admin) costs little speed: inference is memory-bound."

# --- 3. Ollama is on the card -------------------------------------------------------------
try {
    $ver = (Invoke-RestMethod "$Ollama/api/version" -TimeoutSec 5).version
    Pass "Ollama $ver answering at $Ollama"
} catch {
    Fail "Ollama not answering at $Ollama" "Start it: the tray app, or B:\JarvisAI\Ollama\ollama.exe serve with OLLAMA_MODELS=C:\JarvisAI\models"
    exit 1
}
$log = Join-Path $env:LOCALAPPDATA "Ollama\server.log"
if (Test-Path $log) {
    $gpuLine = Select-String -Path $log -Pattern "inference compute" | Select-Object -Last 1
    if ($gpuLine -and $gpuLine.Line -match "cuda|CUDA") { Pass "Ollama found the GPU: $($gpuLine.Line.Substring([Math]::Max(0, $gpuLine.Line.IndexOf('inference'))))" }
    elseif ($gpuLine) { Fail "Ollama's last compute line is not CUDA: $($gpuLine.Line)" "Restart Ollama after the driver install; check that lib\ollama\cuda_v12 exists (Pascal needs the CUDA 12 runner)." }
    else { Note "no 'inference compute' line in $log yet - restart Ollama and rerun" }
}
$runner = Join-Path $env:LOCALAPPDATA "Programs\Ollama\lib\ollama\cuda_v12"
if (Test-Path $runner) { Pass "CUDA 12 runner present ($runner) - the one Pascal uses" } else { Fail "no CUDA 12 runner in the installed Ollama" "An update removed it: reinstall the last version that ships cuda_v12, or use B:\JarvisAI\Ollama. Turn Ollama auto-update off." }

# --- 4. how fast --------------------------------------------------------------------------
$prompt = ("Jarvis is a personal assistant for a computer science student in Chuka, Kenya. " * 20) + "Summarise the student's Wednesday in one sentence."
foreach ($m in $Models) {
    try {
        $body = @{ model = $m; prompt = $prompt; stream = $false; think = $false; options = @{ num_predict = 128 } } | ConvertTo-Json -Depth 4
        $r = Invoke-RestMethod "$Ollama/api/generate" -Method Post -Body $body -ContentType "application/json" -TimeoutSec 600
        $pp = if ($r.prompt_eval_duration) { [math]::Round($r.prompt_eval_count / ($r.prompt_eval_duration / 1e9), 1) } else { 0 }
        $tg = if ($r.eval_duration) { [math]::Round($r.eval_count / ($r.eval_duration / 1e9), 1) } else { 0 }
        $ps = (Invoke-RestMethod "$Ollama/api/ps" -TimeoutSec 5).models | Where-Object { $_.name -like "$m*" } | Select-Object -First 1
        $onGpu = if ($ps -and $ps.size -gt 0) { [math]::Round(100 * $ps.size_vram / $ps.size) } else { -1 }
        $msg = "$m : prompt $pp tok/s, generate $tg tok/s, $onGpu% in VRAM"
        if ($onGpu -ge 99 -and $tg -gt 15) { Pass $msg } else { Fail $msg "Expect ~100% in VRAM and >15 tok/s on the P4; check the server log for why it fell back to CPU." }
    } catch {
        Fail "$m benchmark failed: $($_.Exception.Message)" "Is the model pulled? (ollama list)"
    }
}
$hot = & $smi --query-gpu=temperature.gpu --format=csv,noheader,nounits 2>$null
Note "temperature after the benchmark: $hot C (keep it under ~80; scripts\p4\p4-guardian.ps1 unloads models at 85)"

Write-Host ""
if ($failures -eq 0) {
    Write-Host "All good. Move the brain onto the card:" -ForegroundColor Green
    Write-Host "  cd server; uv run python -m scripts.model_profile p4" -ForegroundColor Green
} else {
    Write-Host "$failures check(s) failed - fix them before 'model_profile p4'." -ForegroundColor Red
}
