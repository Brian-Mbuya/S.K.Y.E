# Skye-specialist reader — fine-tune kit

Why this exists, the research behind it and the honest verdict on the
"397B on a laptop" story: `docs/reports/2026-11-15-mvp-model.md`.

Quick path:

1. `python3 make_dataset.py` → `train.jsonl` (116) + `dev.jsonl` (16).
   Held-out eval lines are never included. Optional: `--labels <export>` to
   fold in the phone's LabelBook verdicts.
2. On free Kaggle/Colab (GPU T4, internet on): `pip install unsloth`, upload
   the two jsonl files, run `train_lora_kaggle.py`. Takes minutes.
3. Download the `skye-reader-gguf/` output, copy the `.gguf` to the Dell,
   `ollama create skye-reader -f Modelfile` (fix the FROM path).
4. Judge before adopting: `server/evals/messages` on the held-out lines.
   Adopt only if held-out kind beats the serving p4-instruct (34/40) without raising
   wrong-and-confident (1).

Never train on the P4 (Pascal, passive cooling, BSOD history).
`train.jsonl`/`dev.jsonl` are generated — rebuild, don't hand-edit.
