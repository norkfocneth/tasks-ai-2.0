"""Train CPU-only ML Intent Classifier + Dense SVD Semantic Embedder and export for Android."""
from __future__ import annotations

import argparse
import json
import struct
from pathlib import Path

import joblib
import numpy as np
from sklearn.decomposition import TruncatedSVD
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import classification_report, f1_score
from sklearn.pipeline import FeatureUnion, Pipeline
from sklearn.preprocessing import normalize

from lexicon_data import expand_for_semantic, normalize_text

DIRECTORY = Path(__file__).resolve().parent
ASSETS_AI_DIR = DIRECTORY.parents[1] / "app" / "src" / "main" / "assets" / "ai"


def load_rows(paths: list[Path]) -> tuple[list[dict], list[dict]]:
    train_map: dict[str, dict] = {}
    eval_map: dict[str, dict] = {}
    for path in paths:
        if not path.exists():
            continue
        for line in path.read_text(encoding="utf-8").splitlines():
            if not line.strip():
                continue
            row = json.loads(line)
            key = row["text"].strip().casefold()
            if row["split"] == "train" and key not in eval_map:
                train_map[key] = row
            elif row["split"] == "eval" and key not in train_map:
                eval_map[key] = row
    return list(train_map.values()), list(eval_map.values())


def export_intent_json(
    word_vec: TfidfVectorizer,
    char_vec: TfidfVectorizer,
    clf: LogisticRegression,
    out_path: Path,
) -> None:
    """Export TF-IDF + LogisticRegression weights in a compact JSON format for pure Kotlin inference."""
    # Round floats to 5 decimals so JSON stays compact and fast to parse on mobile.
    def rlist(arr) -> list[float]:
        return [round(float(x), 5) for x in arr]

    word_vocab = {tok: int(idx) for tok, idx in word_vec.vocabulary_.items()}
    char_vocab = {tok: int(idx) for tok, idx in char_vec.vocabulary_.items()}
    payload = {
        "version": 2,
        "classes": [str(c) for c in clf.classes_],
        "wordNgramRange": list(word_vec.ngram_range),
        "charNgramRange": list(char_vec.ngram_range),
        "wordVocab": word_vocab,
        "wordIdf": rlist(word_vec.idf_),
        "charVocab": char_vocab,
        "charIdf": rlist(char_vec.idf_),
        "coef": [rlist(row) for row in clf.coef_],
        "intercept": rlist(clf.intercept_),
    }
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(json.dumps(payload, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")


def train_and_export_svd(
    corpus_texts: list[str],
    kb_path: Path,
    out_svd_json: Path,
    n_components: int = 128,
) -> None:
    """Train a bilingual Hinglish+English SVD Dense Semantic Embedder for zero-JNI RAG fallback/fusion."""
    kb_cards = json.loads(kb_path.read_text(encoding="utf-8")) if kb_path.exists() else []
    docs = list(corpus_texts)
    for card in kb_cards:
        docs.append(
            expand_for_semantic(
                " ".join(
                    [
                        card.get("topic", ""),
                        " ".join(card.get("tags", [])),
                        " ".join(card.get("queries", [])),
                        card.get("hinglish", ""),
                        card.get("en", ""),
                    ]
                )
            )
        )
    vec = TfidfVectorizer(
        analyzer="word",
        ngram_range=(1, 2),
        sublinear_tf=True,
        min_df=1,
        max_features=4500,
        token_pattern=r"(?u)\b[\w']+\b",
    )
    tfidf = vec.fit_transform(docs)
    dims = min(n_components, tfidf.shape[0] - 1, tfidf.shape[1] - 1)
    svd = TruncatedSVD(n_components=dims, random_state=42)
    svd.fit(tfidf)
    # components_: shape (dims, n_vocab) -> transpose to (n_vocab, dims) for fast Kotlin sparse lookup!
    proj = svd.components_.T.astype(np.float32)

    vocab_list = [None] * len(vec.vocabulary_)
    for tok, idx in vec.vocabulary_.items():
        vocab_list[idx] = tok

    # Save metadata + IDF in JSON and projection matrix in compact float32 binary
    meta = {
        "dims": int(dims),
        "vocab": vocab_list,
        "idf": [round(float(x), 5) for x in vec.idf_],
    }
    out_svd_json.write_text(json.dumps(meta, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
    bin_path = out_svd_json.with_suffix(".bin")
    bin_path.write_bytes(proj.tobytes())
    print(f"Exported SVD semantic embedder: vocab={len(vocab_list)}, dims={dims} -> {out_svd_json.name} + {bin_path.name}")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dataset", type=Path, default=DIRECTORY / "generated_dataset.jsonl")
    parser.add_argument("--extra-dataset", type=Path, default=DIRECTORY / "dataset.jsonl")
    parser.add_argument("--output", type=Path, default=DIRECTORY / "artifacts" / "intent.joblib")
    parser.add_argument("--export-dir", type=Path, default=ASSETS_AI_DIR)
    args = parser.parse_args()

    train, evaluation = load_rows([args.extra_dataset, args.dataset])
    if not train or not evaluation:
        parser.error("Non-empty train/eval splits required.")

    train_norm = [expand_for_semantic(r["text"]) for r in train]
    eval_norm = [expand_for_semantic(r["text"]) for r in evaluation]
    y_train = [r["intent"] for r in train]
    y_eval = [r["intent"] for r in evaluation]

    word_vec = TfidfVectorizer(
        analyzer="word",
        ngram_range=(1, 3),
        sublinear_tf=True,
        max_features=6000,
        token_pattern=r"(?u)\b[\w':.-]+\b",
    )
    char_vec = TfidfVectorizer(
        analyzer="char_wb",
        ngram_range=(3, 5),
        sublinear_tf=True,
        max_features=6500,
    )
    features = FeatureUnion([("word", word_vec), ("char", char_vec)])
    clf = LogisticRegression(C=4.0, max_iter=1000, random_state=42)
    pipe = Pipeline([("features", features), ("clf", clf)])
    pipe.fit(train_norm, y_train)

    preds = pipe.predict(eval_norm)
    macro_f1 = f1_score(y_eval, preds, average="macro")
    print(classification_report(y_eval, preds, zero_division=0))
    print(f"Macro F1 on held-out eval ({len(evaluation)} samples): {macro_f1:.4f}")
    misses = [(r["text"], r["intent"], p) for r, p in zip(evaluation, preds) if r["intent"] != p]
    print(f"Sample misclassifications ({len(misses)} total):")
    for txt, gold, pred in misses[:20]:
        print(f"  [{gold} -> {pred}] {txt}")

    args.output.parent.mkdir(parents=True, exist_ok=True)
    joblib.dump(pipe, args.output)
    fitted_union = pipe.named_steps["features"]
    fitted_word = fitted_union.named_transformers["word"]
    fitted_char = fitted_union.named_transformers["char"]
    fitted_clf = pipe.named_steps["clf"]
    export_intent_json(fitted_word, fitted_char, fitted_clf, args.export_dir / "intent_model.json")
    train_and_export_svd(train_norm, args.export_dir / "rag_kb.json", args.export_dir / "svd_embedder.json")
    print(f"Trained on {len(train)} phrases, exported Android assets to {args.export_dir}")


if __name__ == "__main__":
    main()
