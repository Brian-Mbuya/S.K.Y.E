# ADR 0011 — Local models for background roles, hosted for the interactive one

Status: accepted (2026-09-10)

## Context

Gemini is charged per call and the bill is driven by volume, not by the calls
Brian notices. Memory extraction runs in a `BackgroundTask` after **every**
turn; embeddings run per message and per document chunk. The interactive chat
turn — the one where latency is visible — is a small share of the calls and the
only one where speed is worth paying for.

Ollama was installed on this host with `qwen3:1.7b` and `qwen3:4b`. Measured on
the actual machine (i3-8100, 15.8 GB RAM, CPU only):

| | cold load (HDD) | cold load (SSD) | warm tok/s | 120 tokens |
|---|---|---|---|---|
| `qwen3:1.7b` | — | 8.4 s | 7.8 | 15.8 s |
| `qwen3:4b` | **77.8 s** | 13.6 s | 3.8 | 32.3 s |

The models had been installed on `B:`, which is a WD5000AVDS — a 5400 rpm
mechanical disk. `C:` is an Intel SATA SSD. Loading the 4B model from the HDD
took 78 seconds, which alone nearly exhausts the 100-second interactive budget
in ADR 0009.

## Decision

**Models live on the SSD.** `OLLAMA_MODELS=C:\JarvisAI\models`, and
`OLLAMA_KEEP_ALIVE=30m` so a working session pays the load once rather than
every five minutes. The Ollama application itself stays on `B:` — the binary is
read at startup, the weights are read on every cold load, and only the second
one is worth SSD space.

**Local runs the background roles; hosted runs the interactive one.** At 3.8
tokens per second a 200-token answer takes nearly a minute, so a local model
cannot serve `default` without making Jarvis unusable — the exact complaint
this work exists to fix. But extraction has nobody waiting: 10–15 seconds in a
background task is free, and it happens after every single turn.

So `extraction` → `ollama_chat/qwen3:1.7b`; `default`, `cheap` and
`multimodal_ocr` stay on Gemini for now.

**The switch is a row, not a code change.** `provider.py` already splats a
model row's `params` into LiteLLM, so `api_base` reaches Ollama from the
`models` table. This keeps the V3 rule intact: no model-string literal in
Python, and the choice is auditable in one place.

```sql
UPDATE models SET
  model_string = 'ollama_chat/qwen3:1.7b',
  params = '{"api_base": "http://host.docker.internal:11434",
             "timeout": 180, "instructor_mode": "json_mode", "think": false}'
WHERE role = 'extraction';
```

**Instructor's mode is configuration, because it is a fact about the endpoint.**
Instructor defaults to tool-calling. Hosted models do that well; asked for a
tool call, Qwen3 1.7B returned 1,835 tokens of reasoning about whether it should
call the tool, and no call. The same model answers a JSON-schema request first
time. `instructor_mode` therefore travels in `params` beside `api_base` and is
popped before LiteLLM sees it, since LiteLLM rejects unknown arguments. A typo
falls back to the default rather than taking structured output down with it.

`think: false` is set for the same reason: Qwen3 emits a reasoning channel by
default, and paying seconds for deliberation about a two-field schema is waste.

**The container reaches Ollama over `host.docker.internal`.** Verified, and it
works with Ollama still bound to loopback — Docker Desktop proxies it. Ollama is
**not** bound to `0.0.0.0`, so it is not exposed to the tailnet or the LAN.

## Consequences

* Memory extraction stops costing money. It is the highest-frequency model call
  in the system and now runs on hardware already paid for.
* Extraction latency rises from roughly a second to 10–15. Nothing waits on it,
  and a failure was already best-effort.
* Ollama must be running for extraction to work. It is best-effort, so a stopped
  Ollama loses extraction for that turn rather than the turn itself — but it
  will be silent, and that is worth a health check later.
* About 3.6 GB of SSD is committed to model weights.

## Not done, deliberately

**Embeddings stay on Gemini.** They are the other high-volume cost and moving
them is tempting, but embedding dimensions are fixed at index creation and the
standing rule is that every embedding row records `model_version` and re-embeds
A/B before cutover, never in place. Switching `EMBEDDING_PROVIDER` would leave
existing vectors silently incomparable with new ones — retrieval would degrade
quietly, which is worse than the bill. This needs a re-embedding migration and
an A/B on JarvisMemEval, not a config flip.

**`cheap` stays hosted.** It is used on paths where a user is waiting.

**No wallet or cost ledger.** Worth having, but it is a separate piece of work
and this ADR is about where the calls run.
