# Skye reader fine-tune, run as one Kaggle script kernel (GPU T4, internet on).
# Built by research/mvp-model/push_kaggle.py, which inlines the data below.
# 1) scores the BASE model's raw kind on the held-out lines, 2) QLoRA-tunes it,
# 3) scores the TUNED model on the same lines, 4) exports a q4_k_m GGUF.
# Raw kind only (no checked()), so the numbers compare base vs tuned, not the full Dell path.
import json, os, re, subprocess, sys, time

subprocess.run([sys.executable, "-m", "pip", "install", "-q", "unsloth"], check=True)

TRAIN = json.loads(r'''__TRAIN__''')
DEV = json.loads(r'''__DEV__''')
HELD = json.loads(r'''__HELD__''')
KINDS = ["confirm", "cancel", "move", "venue", "event", "task", "ask", "fyi", "noise"]
CAP = 20  # per kind: run 2 (67 noise, 52 fyi of 190) collapsed onto "noise"


def _kind(r):
    m = re.search(r'"kind"\s*:\s*"([a-z]+)"', r["messages"][-1]["content"])
    return m.group(1) if m else None


_n = {}
TRAIN = [r for r in TRAIN if _n.setdefault(_kind(r), 0) < CAP and not _n.update({_kind(r): _n[_kind(r)] + 1})]
print("TRAIN after cap", len(TRAIN), _n, flush=True)

from unsloth import FastLanguageModel  # noqa: E402
import torch  # noqa: E402
from datasets import Dataset  # noqa: E402
from trl import SFTConfig, SFTTrainer  # noqa: E402

model, tok = FastLanguageModel.from_pretrained(
    model_name="unsloth/Qwen3-4B-Instruct-2507", max_seq_length=3072, load_in_4bit=True
)


def kind_of(text):
    m = re.search(r'"kind"\s*:\s*"([a-z]+)"', text)
    return m.group(1) if m and m.group(1) in KINDS else None


def score(tag):
    FastLanguageModel.for_inference(model)
    right = wrong_sure = 0
    t0 = time.time()
    rows = []
    for h in HELD:
        msgs = [{"role": "user", "content": h["prompt"] + "\n\nReturn ONLY the JSON reading."}]
        ids = tok.apply_chat_template(msgs, add_generation_prompt=True, return_tensors="pt").to("cuda")
        with torch.no_grad():
            out = model.generate(input_ids=ids, max_new_tokens=160, do_sample=False)
        text = tok.decode(out[0][ids.shape[1]:], skip_special_tokens=True)
        k = kind_of(text)
        ok = k in h["kinds"] or (h["abstain_ok"] and k in ("fyi", None))
        right += ok
        if not ok and k not in (None, "fyi"):
            wrong_sure += 1
        rows.append({"id": h["id"], "want": h["kinds"], "got": k})
    res = {"tag": tag, "right": right, "of": len(HELD), "wrong_not_fyi": wrong_sure,
           "secs_per_line": round((time.time() - t0) / len(HELD), 2)}
    print("SCORE", json.dumps(res), flush=True)
    json.dump({"score": res, "rows": rows}, open(f"/kaggle/working/score_{tag}.json", "w"))
    return res


base = score("base")

model = FastLanguageModel.get_peft_model(
    model, r=16, lora_alpha=32, lora_dropout=0.0,
    target_modules=["q_proj", "k_proj", "v_proj", "o_proj", "gate_proj", "up_proj", "down_proj"],
    use_gradient_checkpointing="unsloth", random_state=11,
)


def ds(rows):
    return Dataset.from_dict({"text": [tok.apply_chat_template(r["messages"], tokenize=False) for r in rows]})


from unsloth.chat_templates import train_on_responses_only  # noqa: E402

FastLanguageModel.for_training(model)
trainer = SFTTrainer(
    model=model, tokenizer=tok, train_dataset=ds(TRAIN), eval_dataset=ds(DEV),
    args=SFTConfig(dataset_text_field="text", max_seq_length=3072, per_device_train_batch_size=2,
                   gradient_accumulation_steps=4, num_train_epochs=2, learning_rate=1e-4,
                   lr_scheduler_type="cosine", warmup_ratio=0.1, logging_steps=5,
                   eval_strategy="epoch", save_strategy="no", output_dir="out", seed=11,
                   report_to="none"),
)
# Loss on the answer only: the ~3k-token prompt otherwise swamps the ~60-token reading.
trainer = train_on_responses_only(trainer, instruction_part="<|im_start|>user\n",
                                  response_part="<|im_start|>assistant\n")
trainer.train()

tuned = score("tuned")
json.dump({"base": base, "tuned": tuned}, open("/kaggle/working/summary.json", "w"))
print("SUMMARY", json.dumps({"base": base, "tuned": tuned}), flush=True)

if tuned["right"] <= base["right"] or tuned["wrong_not_fyi"] > base["wrong_not_fyi"]:
    print("NOT BETTER than base: no GGUF", flush=True)
    raise SystemExit(0)
model.save_pretrained_gguf("/kaggle/working/skye-reader-gguf", tok, quantization_method="q4_k_m")
print("GGUF DONE", os.listdir("/kaggle/working/skye-reader-gguf"), flush=True)
