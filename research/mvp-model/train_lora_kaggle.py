#!/usr/bin/env python3
"""LoRA fine-tune of Skye's reader — runs on FREE Kaggle (T4 x2) or Colab (T4).

NOT for the Dell: the P4 is Pascal (no bf16, no Unsloth support, passive
cooling, a blue-screen history). Training happens in the free cloud; only the
finished GGUF comes home to Ollama on the P4.

Steps (Kaggle):
  1. New notebook, GPU T4, internet ON.
  2. Upload research/mvp-model/train.jsonl and dev.jsonl (made by make_dataset.py)
     as a dataset, or drop them in /kaggle/working.
  3. !pip install unsloth
  4. %run train_lora_kaggle.py   (or paste it into one cell)
  5. Download skye-reader-gguf/ from the output; put the .gguf on the Dell and
     `ollama create skye-reader -f Modelfile`.

Base model: unsloth/Qwen3-4B-Instruct-2507 — the same model the P4 serves
today (qwen3:4b-instruct-2507), so the tune is a strict upgrade path and the
before/after eval is apples to apples.
"""

from __future__ import annotations

import json
import os

MAXLEN = 3072  # a rendered reading prompt is ~1.4k tokens; headroom for history
TRAIN = os.environ.get("SKYE_TRAIN", "train.jsonl")
DEV = os.environ.get("SKYE_DEV", "dev.jsonl")
OUT = os.environ.get("SKYE_OUT", "skye-reader")


def main() -> None:
    from datasets import Dataset
    from unsloth import FastLanguageModel
    from trl import SFTConfig, SFTTrainer

    model, tokenizer = FastLanguageModel.from_pretrained(
        model_name="unsloth/Qwen3-4B-Instruct-2507",
        max_seq_length=MAXLEN,
        load_in_4bit=True,  # QLoRA: fits a free T4 (16 GB)
    )
    model = FastLanguageModel.get_peft_model(
        model,
        r=16,
        lora_alpha=32,
        lora_dropout=0.0,
        target_modules=["q_proj", "k_proj", "v_proj", "o_proj",
                        "gate_proj", "up_proj", "down_proj"],
        use_gradient_checkpointing="unsloth",
        random_state=11,
    )

    def load(path: str) -> Dataset:
        rows = [json.loads(line) for line in open(path, encoding="utf-8")]
        texts = [
            tokenizer.apply_chat_template(
                r["messages"], tokenize=False, add_generation_prompt=False
            )
            for r in rows
        ]
        return Dataset.from_dict({"text": texts})

    trainer = SFTTrainer(
        model=model,
        tokenizer=tokenizer,
        train_dataset=load(TRAIN),
        eval_dataset=load(DEV) if os.path.exists(DEV) else None,
        args=SFTConfig(
            dataset_text_field="text",
            max_seq_length=MAXLEN,
            per_device_train_batch_size=2,
            gradient_accumulation_steps=4,
            num_train_epochs=3,          # ~130 samples: 3 epochs, minutes on a T4
            learning_rate=2e-4,
            lr_scheduler_type="cosine",
            warmup_ratio=0.1,
            logging_steps=5,
            eval_strategy="epoch" if os.path.exists(DEV) else "no",
            save_strategy="no",
            output_dir="out",
            seed=11,
            report_to="none",
        ),
    )
    trainer.train()

    # Merged GGUF for Ollama on the P4. q4_k_m ≈ 2.5 GB — same class the P4
    # serves today, well inside its 7.7 GB.
    model.save_pretrained_gguf(f"{OUT}-gguf", tokenizer, quantization_method="q4_k_m")
    print(f"done: {OUT}-gguf/  → copy the .gguf to the Dell, then:")
    print("  ollama create skye-reader -f research/mvp-model/Modelfile")
    print("  (point the Modelfile FROM line at the copied .gguf path)")
    print("Judge it with server/evals/messages on the HELD-OUT lines before it serves.")


if __name__ == "__main__":
    main()
