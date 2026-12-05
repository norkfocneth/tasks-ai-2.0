"""QLoRA Supervised Fine-Tuning for Qwen2.5-0.5B-Instruct on TaskAI Hinglish conversations + GGUF export."""
from __future__ import annotations

import argparse
import json
import shutil
import subprocess
import sys
from pathlib import Path

BASE_MODEL = "Qwen/Qwen2.5-0.5B-Instruct"
ROOT = Path(__file__).resolve().parent
DEFAULT_CORPUS = ROOT / "hinglish_sft_v2_curated.jsonl"
DEFAULT_OUT = ROOT / "artifacts" / "qwen_hinglish_sft"
LLAMA_CPP = ROOT.parents[1] / "tools" / "native" / "llama.cpp"


def mask_non_assistant_tokens(input_ids: list[int], tokenizer) -> list[int]:
    """Compute cross-entropy loss ONLY on assistant spans (`<|im_start|>assistant\\n ... <|im_end|>`)."""
    im_start = tokenizer.convert_tokens_to_ids("<|im_start|>")
    im_end = tokenizer.convert_tokens_to_ids("<|im_end|>")
    asst_seq = tokenizer.encode("assistant\n", add_special_tokens=False)
    labels = [-100] * len(input_ids)
    i = 0
    n = len(input_ids)
    k = len(asst_seq)
    while i < n:
        if input_ids[i] == im_start and input_ids[i + 1 : i + 1 + k] == asst_seq:
            j = i + 1 + k
            while j < n:
                labels[j] = input_ids[j]
                if input_ids[j] == im_end:
                    j += 1
                    break
                j += 1
            i = j
        else:
            i += 1
    if all(x == -100 for x in labels):
        return input_ids.copy()
    return labels


def main() -> None:
    parser = argparse.ArgumentParser(description="Fine-tune Qwen2.5-0.5B-Instruct for TaskAI Hinglish.")
    parser.add_argument("--corpus", type=Path, default=DEFAULT_CORPUS)
    parser.add_argument("--out", type=Path, default=DEFAULT_OUT)
    parser.add_argument("--epochs", type=int, default=1)
    parser.add_argument("--batch-size", type=int, default=8)
    parser.add_argument("--grad-accum", type=int, default=4)
    parser.add_argument("--max-length", type=int, default=320)
    parser.add_argument("--lr", type=float, default=2e-4)
    parser.add_argument("--outtype", choices=["f16", "bf16", "q8_0"], default="q8_0")
    parser.add_argument("--no-gguf", action="store_true")
    parser.add_argument("--allow-cpu", action="store_true")
    args = parser.parse_args()

    try:
        import torch
        from datasets import Dataset
        from peft import LoraConfig, get_peft_model
        from transformers import (
            AutoModelForCausalLM,
            AutoTokenizer,
            DataCollatorForSeq2Seq,
            Trainer,
            TrainingArguments,
        )
    except ImportError as exc:
        raise SystemExit(
            f"Missing GPU fine-tuning dependencies ({exc}). Install once in venv:\n"
            "  uv pip install torch transformers peft datasets accelerate sentencepiece gguf"
        ) from exc

    if not torch.cuda.is_available() and not args.allow_cpu:
        raise SystemExit("CUDA GPU is not available (use --allow-cpu only if intentional).")

    records = [json.loads(line) for line in args.corpus.read_text(encoding="utf-8").splitlines() if line.strip()]
    gpu_name = torch.cuda.get_device_name(0) if torch.cuda.is_available() else "CPU"
    print(f"Loaded {len(records)} Hinglish/English SFT samples on {gpu_name} (CUDA={torch.cuda.is_available()})")

    tokenizer = AutoTokenizer.from_pretrained(BASE_MODEL)
    if tokenizer.pad_token is None:
        tokenizer.pad_token = tokenizer.eos_token

    def tokenize_row(row: dict) -> dict:
        text = tokenizer.apply_chat_template(row["messages"], tokenize=False, add_generation_prompt=False)
        enc = tokenizer(text, truncation=True, max_length=args.max_length)
        enc["labels"] = mask_non_assistant_tokens(enc["input_ids"], tokenizer)
        return enc

    col_names = list(records[0].keys()) if records else ["messages"]
    ds = Dataset.from_list(records).map(tokenize_row, remove_columns=col_names)
    dtype = torch.bfloat16 if torch.cuda.is_available() and torch.cuda.is_bf16_supported() else torch.float16
    model = AutoModelForCausalLM.from_pretrained(BASE_MODEL, dtype=dtype, device_map="auto")
    lora_cfg = LoraConfig(
        r=16,
        lora_alpha=32,
        lora_dropout=0.05,
        bias="none",
        task_type="CAUSAL_LM",
        target_modules=["q_proj", "k_proj", "v_proj", "o_proj", "gate_proj", "up_proj", "down_proj"],
    )
    model = get_peft_model(model, lora_cfg)
    model.print_trainable_parameters()

    adapter_dir = args.out / "lora_adapter"
    merged_dir = args.out / "merged_hf"
    args.out.mkdir(parents=True, exist_ok=True)

    train_args = TrainingArguments(
        output_dir=str(adapter_dir),
        per_device_train_batch_size=args.batch_size,
        gradient_accumulation_steps=args.grad_accum,
        num_train_epochs=args.epochs,
        learning_rate=args.lr,
        lr_scheduler_type="cosine",
        warmup_steps=25,
        bf16=(dtype == torch.bfloat16),
        fp16=(dtype == torch.float16),
        logging_steps=20,
        save_strategy="epoch",
        report_to="none",
        dataloader_num_workers=0,
    )
    trainer = Trainer(
        model=model,
        args=train_args,
        train_dataset=ds,
        data_collator=DataCollatorForSeq2Seq(tokenizer=tokenizer, padding=True),
    )
    trainer.train()

    merged = model.merge_and_unload()
    merged.eval()
    merged.save_pretrained(merged_dir, safe_serialization=True)
    tokenizer.save_pretrained(merged_dir)
    print(f"Merged fine-tuned HF weights saved to {merged_dir}")

    # Run concise Hinglish sanity-check inference directly from merged fine-tuned weights.
    sys_check = (
        "You are Task AI, an offline friend living inside the user's phone. "
        "Speak naturally in warm Roman Hinglish like a smart, caring Indian friend (never Devanagari script, concise 1-3 short sentences). "
        "Do NOT invent fake alarms or claim you ran device tools unless confirmed."
    )
    for prompt in [
        "kaise ho yaar?",
        "kal subah exam hai bahut tension ho rahi hai",
        "bore ho raha hoon kuch batao",
        "yeh alarm kal subah ke liye band karna hai?",
    ]:
        chat_in = tokenizer.apply_chat_template(
            [{"role": "system", "content": sys_check}, {"role": "user", "content": prompt}],
            tokenize=False,
            add_generation_prompt=True,
        )
        inputs = tokenizer(chat_in, return_tensors="pt").to(merged.device)
        with torch.no_grad():
            out_ids = merged.generate(
                **inputs,
                max_new_tokens=96,
                do_sample=False,
                pad_token_id=tokenizer.eos_token_id,
            )
        reply = tokenizer.decode(out_ids[0][inputs["input_ids"].shape[1] :], skip_special_tokens=True).strip()
        print(f"  SAMPLE IN : {prompt!r}\n  SAMPLE OUT: {reply!r}")

    if args.no_gguf:
        return

    converter = LLAMA_CPP / "convert_hf_to_gguf.py"
    out_gguf = args.out / f"taskai-qwen2.5-0.5b-hinglish-{args.outtype}.gguf"
    if converter.exists():
        subprocess.run(
            [sys.executable, str(converter), str(merged_dir), "--outfile", str(out_gguf), "--outtype", args.outtype],
            check=True,
        )
        size_mb = out_gguf.stat().st_size / (1024 * 1024)
        print(f"Converted {args.outtype.upper()} GGUF ready for TaskAI Import .gguf: {out_gguf} ({size_mb:.1f} MB)")
        quantizer = shutil.which("llama-quantize")
        if quantizer and args.outtype in ("f16", "bf16"):
            q4_gguf = args.out / "taskai-qwen2.5-0.5b-hinglish-q4_0.gguf"
            subprocess.run([quantizer, str(out_gguf), str(q4_gguf), "Q4_0"], check=True)
            print(f"Quantized mobile Q4_0 GGUF ready to import in TaskAI: {q4_gguf}")
    else:
        print(f"Warning: GGUF converter not found at {converter}")


if __name__ == "__main__":
    main()
