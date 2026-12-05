"""Prepare compact SentencePiece Unigram vocab and precompute MiniLM KB embeddings."""
from __future__ import annotations

import json
import math
import shutil
from pathlib import Path

import numpy as np
import onnxruntime as ort
from tokenizers import Tokenizer

from lexicon_data import expand_for_semantic

DIR = Path(__file__).resolve().parent
ASSETS_AI = DIR.parents[1] / "app" / "src" / "main" / "assets" / "ai"
EMBEDDER_DIR = ASSETS_AI / "embedder"


def viterbi_unigram(piece_str: str, vocab_scores: dict[str, float], unk_id: int, vocab_ids: dict[str, int]) -> list[int]:
    """Exact pure-algorithm SentencePiece Unigram Viterbi tokenizer (mirrors Kotlin implementation)."""
    n = len(piece_str)
    if n == 0:
        return []
    best_score = [-1e18] * (n + 1)
    best_len = [1] * (n + 1)
    best_id = [unk_id] * (n + 1)
    best_score[0] = 0.0
    max_piece = 16
    for i in range(n):
        if best_score[i] <= -1e17:
            continue
        limit = min(n, i + max_piece)
        matched = False
        for j in range(i + 1, limit + 1):
            sub = piece_str[i:j]
            pid = vocab_ids.get(sub)
            if pid is not None:
                matched = True
                cand = best_score[i] + vocab_scores[sub]
                if cand > best_score[j]:
                    best_score[j] = cand
                    best_len[j] = j - i
                    best_id[j] = pid
        if not matched:
            cand = best_score[i] - 10.0
            if cand > best_score[i + 1]:
                best_score[i + 1] = cand
                best_len[i + 1] = 1
                best_id[i + 1] = unk_id
    out: list[int] = []
    pos = n
    while pos > 0:
        out.append(best_id[pos])
        pos -= best_len[pos]
    out.reverse()
    # Collapse consecutive <unk> tokens like SentencePiece does
    collapsed: list[int] = []
    for tid in out:
        if tid == unk_id and collapsed and collapsed[-1] == unk_id:
            continue
        collapsed.append(tid)
    return collapsed


def tokenize_xlmr(text: str, vocab_scores: dict[str, float], vocab_ids: dict[str, int], max_len: int = 128) -> list[int]:
    words = text.strip().split()
    ids = [0]  # <s>
    for w in words:
        piece_str = "\u2581" + w
        ids.extend(viterbi_unigram(piece_str, vocab_scores, 3, vocab_ids))
        if len(ids) >= max_len - 1:
            break
    ids = ids[: max_len - 1]
    ids.append(2)  # </s>
    return ids


def mean_pool_and_norm(last_hidden: np.ndarray, mask: np.ndarray) -> np.ndarray:
    mask_exp = mask[:, :, None].astype(np.float32)
    summed = (last_hidden * mask_exp).sum(axis=1)
    counts = np.clip(mask_exp.sum(axis=1), 1e-9, None)
    emb = summed / counts
    norm = np.linalg.norm(emb, axis=1, keepdims=True)
    return (emb / np.clip(norm, 1e-9, None)).astype(np.float32)


def main() -> None:
    tok_path = EMBEDDER_DIR / "tokenizer.json"
    onnx_src = EMBEDDER_DIR / "onnx" / "model_quantized.onnx"
    onnx_dst = EMBEDDER_DIR / "model_quantized.onnx"
    if onnx_src.exists() and not onnx_dst.exists():
        shutil.move(str(onnx_src), str(onnx_dst))
    if (EMBEDDER_DIR / "onnx").exists():
        shutil.rmtree(EMBEDDER_DIR / "onnx", ignore_errors=True)
    if (EMBEDDER_DIR / ".cache").exists():
        shutil.rmtree(EMBEDDER_DIR / ".cache", ignore_errors=True)

    if tok_path.exists():
        raw_tok = json.loads(tok_path.read_text(encoding="utf-8"))
        vocab_entries = raw_tok["model"]["vocab"]
        vocab_tsv = EMBEDDER_DIR / "unigram_vocab.tsv"
        with vocab_tsv.open("w", encoding="utf-8", newline="\n") as f:
            for piece, score in vocab_entries:
                clean_piece = piece.replace("\t", " ").replace("\n", " ").replace("\r", " ")
                f.write(f"{clean_piece}\t{score:.5f}\n")
        print(f"Exported {len(vocab_entries)} Unigram pieces to {vocab_tsv}")

        # Verify custom Viterbi matches HF tokenizer closely
        hf_tok = Tokenizer.from_file(str(tok_path))
        vocab_ids = {p: idx for idx, (p, _) in enumerate(vocab_entries)}
        vocab_scores = {p: float(sc) for p, sc in vocab_entries}
        for sample in [
            "DBMS normalization quick revision",
            "padhai mein mann nahi lag raha yaar",
            "कल सुबह 6 बजे अलार्म लगा दो",
        ]:
            hf_ids = hf_tok.encode(sample).ids
            our_ids = tokenize_xlmr(sample, vocab_scores, vocab_ids)
            print(f"Sample '{sample}': HF len={len(hf_ids)}, Custom len={len(our_ids)}, match={hf_ids == our_ids}")

        # Remove bloated 17MB tokenizer.json after conversion
        tok_path.unlink()

    # Precompute 384-dim embeddings for all RAG KB cards
    kb_path = ASSETS_AI / "rag_kb.json"
    kb_cards = json.loads(kb_path.read_text(encoding="utf-8"))
    raw_lines = (EMBEDDER_DIR / "unigram_vocab.tsv").read_text(encoding="utf-8").split("\n")
    vocab_entries_tsv = [ln for ln in raw_lines if ln]
    vocab_ids = {}
    vocab_scores = {}
    for idx, line in enumerate(vocab_entries_tsv):
        piece, score = line.rsplit("\t", 1)
        vocab_ids[piece] = idx
        vocab_scores[piece] = float(score)

    sess = ort.InferenceSession(str(onnx_dst), providers=["CPUExecutionProvider"])
    vectors: list[np.ndarray] = []
    for card in kb_cards:
        # Embed rich bilingual text (topic + queries + hinglish + en + expanded tags)
        doc_text = " . ".join(
            [
                card.get("topic", "").replace("_", " "),
                " ; ".join(card.get("queries", [])),
                card.get("en", ""),
                expand_for_semantic(card.get("hinglish", "")),
            ]
        )
        ids = tokenize_xlmr(doc_text, vocab_scores, vocab_ids, max_len=160)
        input_ids = np.array([ids], dtype=np.int64)
        mask = np.ones_like(input_ids, dtype=np.int64)
        type_ids = np.zeros_like(input_ids, dtype=np.int64)
        out = sess.run(None, {"input_ids": input_ids, "attention_mask": mask, "token_type_ids": type_ids})[0]
        vec = mean_pool_and_norm(out, mask)[0]
        vectors.append(vec)

    matrix = np.vstack(vectors).astype(np.float32)
    out_bin = ASSETS_AI / "rag_kb_minilm.bin"
    out_bin.write_bytes(matrix.tobytes())
    print(f"Precomputed {matrix.shape} MiniLM KB vectors -> {out_bin}")

    # Also precompute 384-dim MiniLM vectors for dialogue_bank.json if present
    dlg_path = ASSETS_AI / "dialogue_bank.json"
    if dlg_path.exists():
        dlg_cards = json.loads(dlg_path.read_text(encoding="utf-8"))
        dlg_vecs: list[np.ndarray] = []
        for card in dlg_cards:
            doc_text = " . ".join(
                [
                    card.get("mood", ""),
                    " ".join(card.get("tags", [])),
                    " ; ".join(card.get("queries", [])),
                    expand_for_semantic(" ".join(card.get("variants_hi", [])[:1])),
                    " ".join(card.get("variants_en", [])[:1]),
                ]
            )
            ids = tokenize_xlmr(doc_text, vocab_scores, vocab_ids, max_len=160)
            input_ids = np.array([ids], dtype=np.int64)
            mask = np.ones_like(input_ids, dtype=np.int64)
            type_ids = np.zeros_like(input_ids, dtype=np.int64)
            out = sess.run(None, {"input_ids": input_ids, "attention_mask": mask, "token_type_ids": type_ids})[0]
            dlg_vecs.append(mean_pool_and_norm(out, mask)[0])
        dlg_mat = np.vstack(dlg_vecs).astype(np.float32)
        dlg_bin = ASSETS_AI / "dialogue_bank_minilm.bin"
        dlg_bin.write_bytes(dlg_mat.tobytes())
        print(f"Precomputed {dlg_mat.shape} MiniLM Dialogue vectors -> {dlg_bin}")

    # Quick semantic retrieval sanity check
    q = "kal exam hai jaldi revise kaise karu"
    q_ids = tokenize_xlmr(expand_for_semantic(q), vocab_scores, vocab_ids, max_len=128)
    q_in = np.array([q_ids], dtype=np.int64)
    q_out = sess.run(None, {"input_ids": q_in, "attention_mask": np.ones_like(q_in), "token_type_ids": np.zeros_like(q_in)})[0]
    q_vec = mean_pool_and_norm(q_out, np.ones_like(q_in))[0]
    sims = matrix @ q_vec
    top3 = np.argsort(-sims)[:3]
    print("MiniLM Semantic Check for:", q)
    for r in top3:
        print(f"  {sims[r]:.3f} -> {kb_cards[r]['id']} ({kb_cards[r]['topic']})")


if __name__ == "__main__":
    main()
