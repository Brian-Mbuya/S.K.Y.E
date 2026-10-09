# The Tesla P4 in the Dell — Jarvis's brain, on the desk (2026-09-23)

Brian: *"I have the tesla p4 coming in soon … it has got a lot of flaws."* It does.
None of them is a reason not to do it; each has a fix. This is the plan, measured
against **this** box: a **Dell OptiPlex 3060 SFF** (motherboard `04Y8V0`, BIOS
1.32.0, i3-8100, 16 GB, 200 W PSU, one low-profile PCIe x16 slot).

## What the card is

| | Tesla P4 |
|---|---|
| Chip | GP104 (Pascal), compute capability **6.1** |
| Memory | 8 GB GDDR5, ~192 GB/s |
| Power | 75 W max, **all from the slot** (no power cable) |
| Size | low-profile, single slot, ~168 mm |
| Cooling | **none** — a passive heatsink built for server airflow |
| Outputs | none — it only computes |

## The flaws, and what overcomes each

| Flaw | Why it matters here | Fix |
|---|---|---|
| **No fan** | An SFF case has almost no airflow; a passive P4 under load goes past 85 °C and throttles. | Fit active cooling **before** the first real load. Best for an SFF: a replacement heatsink with its own fan that keeps the card single-slot/low-profile (e.g. the n3rdware T4/P4 active cooler: 170×69×20 mm, 55 mm PWM fan on a 4-pin header, reported ~47 °C). Cheaper: a 40–60 mm blower on a 3D-printed shroud (check it still fits — shrouds add length), or a slim 60 mm fan over the fins, powered from a SATA-power adapter. **And** `scripts/p4/p4-guardian.ps1` unloads the models at 85 °C so a fan failure can't cook it. |
| **Pascal is old** | CUDA 13 dropped Pascal. | Ollama ships a CUDA 12 runner beside the CUDA 13 one and picks it for Pascal — both installs on this Dell have `lib\ollama\cuda_v12`. Needs driver **≥ 570**; **R580 is the last branch for Pascal** — install R580 and stay there. |
| **Auto-updates** | Ollama updated itself on this Dell at 09:05 today (0.33.3 → 0.34.3). The release that deletes the CUDA 12 runner ends Pascal support silently. | Turn off auto-update in the Ollama app once the card works; keep `B:\JarvisAI\Ollama` (0.33.3, has `cuda_v12`) as the pinned fallback. The preflight checks the runner is still there. |
| **FP16 is crippled on GP104** | Half-precision runs at a fraction of FP32. | Quantised GGUF (Q4_K_M/Q8) runs through llama.cpp's integer kernels (DP4A), which Pascal does well. Never run FP16 models on it. |
| **8 GB** | The big models do not fit. | qwen3:4b (2.5 GB, already pulled) + embeddinggemma fit together; qwen3:8b Q4 (~5.2 GB) fits with ~2 GB of context. That is exactly the size class Jarvis needs. |
| **200 W PSU** | i3 65 W + P4 75 W + board/disks ~30 W ≈ 170 W peak. | Fits. For headroom and heat, cap the card: `nvidia-smi -pl 60` (elevated). Inference is memory-bound; the cap costs little speed. |
| **No display output** | — | The i3's UHD 630 drives the screen; the P4 only computes. Nothing to do. |
| **Datacenter driver mode (TCC)** | Windows puts Tesla cards in TCC. WSL2/Docker GPU passthrough needs WDDM. | Jarvis runs Ollama **natively on Windows** (the server container reaches it at `host.docker.internal:11434`), so TCC is fine. No passthrough needed. |

## The day it arrives

1. Power off, unplug. Fit the cooler to the card first (thermal pads as shipped).
   Card into the x16 slot, fan to a header or SATA power.
2. Boot. Install **NVIDIA Data Center driver, R580 branch, Windows 10 64-bit,
   Tesla P4** from nvidia.com (driver search → Data Center / Tesla → P-Series → Tesla P4).
   Reboot.
3. Restart Ollama (quit the tray app, start it again), then run:
   `powershell -ExecutionPolicy Bypass -File scripts\p4\p4-preflight.ps1`
   It checks the card, the driver branch, x16, temperature, that Ollama found the GPU
   and still has the CUDA 12 runner, and benchmarks qwen3:1.7b and qwen3:4b.
4. Install the guardian as a logon task (the command is in the script's header).
5. When the preflight is all PASS: `cd server; uv run python -m scripts.model_profile p4`
   — the text roles move to the card (default = qwen3:4b). No restart: the provider reads
   the `models` rows per request.
6. Overnight, `ollama pull qwen3:8b` (~5.2 GB on this link), then
   `uv run python -m scripts.model_profile p4-8b`.
7. Turn Ollama auto-update off.

## What Jarvis gains

- **The brain moves from Claude-in-a-session to the desk.** Today every judgment that
  is not a rule waits for a session like this one. A routed turn on the 4B takes
  162 s on the i3 today; on the card it should take seconds — an estimate until the
  preflight's benchmark measures it.
- **Message understanding past regex.** MessageIntel stays first (deterministic,
  instant, on the phone). What it cannot place — a paragraph that is neither a listing
  nor a change — can go to the Dell's model as a *proposal*, never an action.
- **Voice.** Whisper (int8, which compute 6.1 supports) transcribes in real time on
  the P4; Piper speaks on the CPU. "Jarvis, what's next?" out loud becomes possible.
- **The phone's brain snapshot** (`GET /self/phone`, new today) is what a model on the
  Dell would read to reason about the phone's state — the same data Claude used today
  to find two silent bugs.

## Sources

- Ollama GPU requirements (compute ≥ 5.0; 5.0–6.2 need driver ≥ 570): https://ollama.readthedocs.io/en/gpu/
- Pascal after CUDA 13 (dual CUDA 12/13 runners, pin versions, Q4/Q5 not FP16): https://localaimaster.com/blog/pascal-gpus-after-cuda-13
- llama.cpp on Pascal: https://github.com/ggml-org/llama.cpp/discussions/19248
- SFF-friendly active cooler for P4/T4: https://n3rdware.com/gpu-coolers/testa-t4-p4-active-cooler
- 3D-printable P4 fan shroud: https://www.printables.com/model/910977-tesla-p4-fan-shroud/related
- OptiPlex 3060 SFF board 04Y8V0: https://dstockmicro.com/en/motherboard/37349-carte-mere-04y8v0-pour-dell-optiplex-3060-sff.html

## 2026-10-09: the card is in, running over Vulkan

The P4 went in on 2026-10-08 with a fan; it idles at 30 °C. Windows gave it driver **511.65**
(CUDA 11.6), too old for Ollama's CUDA 12 runner: GPU discovery hung and the server never came up
("timeout waiting for Ollama server to be ready"). Ollama 0.40 also ships a **Vulkan** runner, and the
511 driver speaks Vulkan, so the card works today without a driver install:

- user environment: `OLLAMA_VULKAN=1`, `CUDA_VISIBLE_DEVICES=-1` (skips the hanging CUDA probe),
  `OLLAMA_MODELS=B:\JarvisAI\models` (Jarvis's files moved to the HDD on 2026-10-08);
- Ollama finds "Tesla P4, Vulkan, 7.6 GiB"; qwen3:4b loads fully into VRAM (the first load from the
  HDD takes ~70 s, then it stays loaded) and generates ~38 tokens/s;
- `model_profile p4` applied: default and extraction on qwen3:4b, cheap on qwen3:1.7b.

The message reader on the card (`app/messages/understand.py`), measured on 12 lines that are not the
prompt's examples: 1 of 6 right with the old prompt (a small model under a JSON schema picks the first
kind it is offered); **12 of 12** with a `meaning` field first, examples in the prompt, and Python
reading the unit, day and clock from the message itself; ~2 s a line.
*Correction (same day): several of those 12 lines then became the prompt's examples, so 12/12 is not
a held-out number. On the shared golden set's 40 held-out lines: qwen3:4b 27/40, qwen3:1.7b 31/40
(`server/evals/messages/results.md`).*

Still worth doing: the **R580 driver** (`B:\JarvisAI\drivers\582.16.exe`, `p4-install.ps1`, run
elevated) — CUDA is faster than Vulkan on Pascal; after it, remove `CUDA_VISIBLE_DEVICES` and
`OLLAMA_VULKAN`. Then `ollama pull qwen3:8b` and `model_profile p4-8b`.

**Ollama after a reboot (2026-10-09).** After the Dell restarted, the tray app's server never came up
(an empty `server.log`, "timeout waiting for Ollama server to be ready") and the P4 sat idle.
`scripts/p4/p4-guardian.ps1` now restarts Ollama when its API has not answered for three checks
(90 s), and runs unelevated from the Startup folder ("Jarvis P4 guardian.lnk"); tested by stopping
Ollama: back in under two minutes. Its telemetry and `status.json` are in `B:\JarvisAI\p4`.

