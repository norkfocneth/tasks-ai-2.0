"""End-to-end Offline Personal Jarvis trainer (Zero LLM, Zero Internet GK):
1. Samples free open-source Hinglish companion & empathy datasets from HuggingFace datasets-server (cached locally).
2. Rebuilds expanded dialogue_bank.json, mood_model.json, intent_model.json, and svd_embedder.{json,bin}.
3. Simulates a 10-feature Disjoint LinUCB Contextual Bandit across realistic user personas and exports rl_prior.json.
"""
from __future__ import annotations

import json
import math
import random
import re
import time
import urllib.parse
import urllib.request
from pathlib import Path

import joblib
import numpy as np
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import classification_report, f1_score
from sklearn.pipeline import FeatureUnion, Pipeline

from build_dialogue_bank import DIALOGUE_CARDS, OUT_BANK
from lexicon_data import expand_for_semantic
from merge_user_datasets_and_train import curate_nlu_and_sft
from train import export_intent_json, train_and_export_svd
from train_mood import build_mood_samples, mine_external_mood_rows

DIR = Path(__file__).resolve().parent
ASSETS_AI_DIR = DIR.parents[1] / "app" / "src" / "main" / "assets" / "ai"
CACHE_PATH = DIR / "artifacts" / "hf_companion_cache.json"

ARM_NAMES = [
    "EMPATHY_FIRST",
    "ACTION_NUDGE",
    "MEMORY_CALLBACK",
    "CHALLENGE_PUSH",
    "BRIEF_COMPANION",
]
FEATURE_DIM = 10  # [bias, morning, afternoon, evening, lateNight, stress, tired, frust, pos, engaged]

RX_CLEAN_TEXT = re.compile(r"\s+")
RX_DEVANAGARI_OR_NOISE = re.compile(r"https?://|www\.|[@#]\w{3,}|<[^>]+>")


def _is_clean_roman_hinglish(text: str) -> bool:
    t = text.strip()
    if len(t) < 6 or len(t) > 165:
        return False
    if RX_DEVANAGARI_OR_NOISE.search(t):
        return False
    ascii_ratio = sum(1 for ch in t if ord(ch) < 128) / max(1, len(t))
    return ascii_ratio >= 0.85


def _infer_mood_label(text: str) -> str:
    low = text.casefold()
    if re.search(r"\b(tension|stress|anxious|anxiety|nervous|panic|worried|scared|dar|ghabrahat|overwhelmed|exam)\b", low):
        return "STRESSED_ANXIOUS"
    if re.search(r"\b(thak|tired|sleepy|neend|exhausted|drained|burnout|lonely|akela|sad|udas|depressed|low)\b", low):
        return "TIRED_LOW"
    if re.search(r"\b(stuck|frustrated|angry|annoyed|irritat|error|bug|dimag kharab|pak gaya|hate|bakwas)\b", low):
        return "FRUSTRATED_STUCK"
    if re.search(r"\b(yay|happy|awesome|amazing|maza|khush|won|cleared|proud|love|great|best|passed|excited)\b", low):
        return "HAPPY_WIN"
    return "CASUAL_BANTER"


def _fetch_hf_rows(dataset: str, max_rows: int) -> list[dict]:
    q = urllib.parse.quote(dataset, safe="")
    splits_url = f"https://datasets-server.huggingface.co/splits?dataset={q}"
    req = urllib.request.Request(splits_url, headers={"User-Agent": "TaskAI-OfflineTrainer/1.0"})
    splits_data = json.loads(urllib.request.urlopen(req, timeout=10).read().decode("utf-8"))
    splits = splits_data.get("splits", [])
    cfg, split = (splits[0]["config"], splits[0]["split"]) if splits else ("default", "train")

    collected: list[dict] = []
    offset = 0
    while len(collected) < max_rows:
        length = min(100, max_rows - len(collected))
        rows_url = f"https://datasets-server.huggingface.co/rows?dataset={q}&config={cfg}&split={split}&offset={offset}&length={length}"
        req2 = urllib.request.Request(rows_url, headers={"User-Agent": "TaskAI-OfflineTrainer/1.0"})
        payload = json.loads(urllib.request.urlopen(req2, timeout=12).read().decode("utf-8"))
        batch = payload.get("rows", [])
        if not batch:
            break
        collected.extend(r.get("row", {}) for r in batch if isinstance(r, dict) and r.get("row"))
        offset += len(batch)
        if len(batch) < length:
            break
    return collected


def load_hf_companion_rows(force_refresh: bool = False) -> list[tuple[str, str]]:
    if CACHE_PATH.is_file() and not force_refresh:
        cached = json.loads(CACHE_PATH.read_text(encoding="utf-8"))
        return [(r["text"], r["mood"]) for r in cached]

    sources = [
        ("hbpkillerX/hinglish-saathi-diverse", 300),
        ("Abhishekcr448/Hinglish-Everyday-Conversations-1M", 300),
        ("empathetic_dialogues", 250),
    ]
    extracted: list[tuple[str, str]] = []
    seen: set[str] = set()

    for ds, limit in sources:
        try:
            rows = _fetch_hf_rows(ds, limit)
            before = len(extracted)
            for row in rows:
                candidates: list[str] = []
                if isinstance(row.get("messages"), list):
                    for msg in row["messages"]:
                        if isinstance(msg, dict) and msg.get("role") == "user" and msg.get("content"):
                            candidates.append(str(msg["content"]))
                for key in ("utterance", "prompt", "context", "query", "user", "text", "input"):
                    val = row.get(key)
                    if isinstance(val, str) and val.strip():
                        candidates.append(val.replace("_comma_", ","))
                for raw in candidates:
                    clean = RX_CLEAN_TEXT.sub(" ", raw).strip()
                    if not _is_clean_roman_hinglish(clean):
                        continue
                    cf = clean.casefold()
                    if cf in seen:
                        continue
                    seen.add(cf)
                    extracted.append((clean, _infer_mood_label(clean)))
            print(f"[HF] {ds}: fetched {len(rows)} rows -> kept {len(extracted) - before} clean utterances")
        except Exception as exc:
            print(f"[HF] Skipped {ds} cleanly ({exc})")

    CACHE_PATH.parent.mkdir(parents=True, exist_ok=True)
    CACHE_PATH.write_text(
        json.dumps([{"text": t, "mood": m} for t, m in extracted], ensure_ascii=False, indent=2),
        encoding="utf-8",
    )
    return extracted


def build_jarvis_nlu_extras() -> list[dict]:
    """Extra Personal Jarvis utterances covering metric logs, habit/RL introspection, and style feedback."""
    extra_pairs = [
        # ASK_HABITS (metrics, Jarvis learned stats, insights)
        ("Aaj weight 73.8 hai", "ASK_HABITS"),
        ("Weight is 72.4 kg today", "ASK_HABITS"),
        ("Mera wazan 74.1 kg ho gaya", "ASK_HABITS"),
        ("Aaj 6.5 hours soya hoon", "ASK_HABITS"),
        ("Slept 7 hours last night", "ASK_HABITS"),
        ("Drank 2.5 L water today", "ASK_HABITS"),
        ("Aaj 3 litre paani piya", "ASK_HABITS"),
        ("Studied 4 hours today", "ASK_HABITS"),
        ("Aaj 3.5 ghante padhai ki", "ASK_HABITS"),
        ("Jarvis kya seekha hai mere baare mein", "ASK_HABITS"),
        ("What have you learned about me so far", "ASK_HABITS"),
        ("Show my weight history and sleep trend", "ASK_HABITS"),
        ("Mera weight trend dikhao", "ASK_HABITS"),
        ("Show my metrics and jarvis insights", "ASK_HABITS"),
        # PLAN_SCHEDULE (next action prediction / project resume)
        ("Next kya karu abhi", "PLAN_SCHEDULE"),
        ("Abhi kaunsa kaam resume karun", "PLAN_SCHEDULE"),
        ("Predict what I should do next", "PLAN_SCHEDULE"),
        ("Project kahan chhoota tha aaj kya start karein", "PLAN_SCHEDULE"),
        # SAVE_MEMORY (project resume cursor & 12-domain facts)
        ("Project TaskAI mein RL engine pe chhoota tha", "SAVE_MEMORY"),
        ("Remember I stopped at chapter 4 of Operating Systems", "SAVE_MEMORY"),
        ("Yaad rakhna mujhe evening walk pasand hai", "SAVE_MEMORY"),
        ("Mera hostel room number 308 hai", "SAVE_MEMORY"),
        # NO_ACTION (feedback / RL signals & companion banter)
        ("Chhota bol yaar lamba mat likh", "NO_ACTION"),
        ("Sahi bola dost mast laga", "NO_ACTION"),
        ("Abhi mood nahi hai baad mein", "NO_ACTION"),
        ("Aaj bahut akela lag raha hai", "NO_ACTION"),
        ("Lagta hai mujhse nahi hoga aaj", "NO_ACTION"),
    ]
    return [{"text": txt, "intent": intent, "split": "train"} for txt, intent in extra_pairs]


def train_models(hf_rows: list[tuple[str, str]]) -> None:
    # 1. Write enriched dialogue bank
    OUT_BANK.parent.mkdir(parents=True, exist_ok=True)
    OUT_BANK.write_text(json.dumps(DIALOGUE_CARDS, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"[DialogueBank] Exported {len(DIALOGUE_CARDS)} cards -> {OUT_BANK.name}")

    # 2. Retrain Intent Classifier + Joint SVD Embedder
    rng = random.Random(42)
    base_train, base_eval = curate_nlu_and_sft(rng)
    eval_keys = {r["text"].casefold() for r in base_eval}
    jarvis_extra = [r for r in build_jarvis_nlu_extras() if r["text"].casefold() not in eval_keys]
    train_rows = base_train + jarvis_extra * 3

    train_norm = [expand_for_semantic(r["text"]) for r in train_rows]
    eval_norm = [expand_for_semantic(r["text"]) for r in base_eval]
    y_train = [r["intent"] for r in train_rows]
    y_eval = [r["intent"] for r in base_eval]

    word_vec = TfidfVectorizer(
        analyzer="word",
        ngram_range=(1, 3),
        sublinear_tf=True,
        max_features=7500,
        token_pattern=r"(?u)\b[\w':.-]+\b",
    )
    char_vec = TfidfVectorizer(analyzer="char_wb", ngram_range=(3, 5), sublinear_tf=True, max_features=7500)
    pipe = Pipeline([
        ("features", FeatureUnion([("word", word_vec), ("char", char_vec)])),
        ("clf", LogisticRegression(C=3.5, max_iter=1200, class_weight="balanced", random_state=42)),
    ])
    pipe.fit(train_norm, y_train)
    preds = pipe.predict(eval_norm)
    intent_f1 = f1_score(y_eval, preds, average="macro")
    print(f"[IntentModel] Train={len(train_rows)}, Held-out Eval={len(base_eval)}, Macro F1={intent_f1:.4f}")

    fu = pipe.named_steps["features"]
    export_intent_json(fu.named_transformers["word"], fu.named_transformers["char"], pipe.named_steps["clf"], ASSETS_AI_DIR / "intent_model.json")
    joblib.dump(pipe, DIR / "artifacts" / "intent.joblib")

    # Jointly fit SVD embedder across NLU + Dialogue Bank + RAG KB + HF companion texts
    dialogue_docs = [
        expand_for_semantic(" ".join([c.get("id", ""), " ".join(c.get("tags", [])), " ".join(c.get("queries", []))]))
        for c in DIALOGUE_CARDS
    ]
    hf_sample_docs = [expand_for_semantic(t) for t, _ in hf_rows[:350]]
    train_and_export_svd(train_norm + dialogue_docs + hf_sample_docs, ASSETS_AI_DIR / "rag_kb.json", ASSETS_AI_DIR / "svd_embedder.json")

    # 3. Retrain Mood Classifier with HF Hinglish Companion & Empathy Data
    mood_train, mood_eval = build_mood_samples()
    seen_all = {t.casefold() for t, _ in mood_eval} | {t.casefold() for t, _ in mood_train}
    ext_mood = mine_external_mood_rows(seen_all, random.Random(42))
    hf_clean = []
    for txt, m in hf_rows:
        if txt.casefold() not in seen_all:
            seen_all.add(txt.casefold())
            hf_clean.append((txt, m))
    # Cap casual banter from HF so rare classes (stress/tired/frust/win) stay balanced
    hf_capped = []
    counts: dict[str, int] = {}
    for txt, m in hf_clean:
        cap = 160 if m == "CASUAL_BANTER" else 120
        if counts.get(m, 0) < cap:
            counts[m] = counts.get(m, 0) + 1
            hf_capped.append((txt, m))

    combined_mood = mood_train * 3 + ext_mood + hf_capped
    X_m_train = [expand_for_semantic(t) for t, _ in combined_mood]
    y_m_train = [y for _, y in combined_mood]
    X_m_eval = [expand_for_semantic(t) for t, _ in mood_eval]
    y_m_eval = [y for _, y in mood_eval]

    m_word = TfidfVectorizer(analyzer="word", ngram_range=(1, 2), sublinear_tf=True, max_features=3800, token_pattern=r"(?u)\b[\w':.-]+\b")
    m_char = TfidfVectorizer(analyzer="char_wb", ngram_range=(3, 5), sublinear_tf=True, max_features=4200)
    m_pipe = Pipeline([
        ("features", FeatureUnion([("word", m_word), ("char", m_char)])),
        ("clf", LogisticRegression(C=3.0, max_iter=1000, class_weight="balanced", random_state=42)),
    ])
    m_pipe.fit(X_m_train, y_m_train)
    m_preds = m_pipe.predict(X_m_eval)
    mood_f1 = f1_score(y_m_eval, m_preds, average="macro")
    print(f"[MoodModel] Train={len(combined_mood)} (+{len(hf_capped)} HF companion), Eval={len(mood_eval)}, Macro F1={mood_f1:.4f}")
    mfu = m_pipe.named_steps["features"]
    export_intent_json(mfu.named_transformers["word"], mfu.named_transformers["char"], m_pipe.named_steps["clf"], ASSETS_AI_DIR / "mood_model.json")


def _synthetic_reward(ctx: np.ndarray, arm_idx: int, rng: random.Random) -> float:
    arm = ARM_NAMES[arm_idx]
    morning, afternoon, evening, late = ctx[1], ctx[2], ctx[3], ctx[4]
    stressed, tired, frust, pos = ctx[5], ctx[6], ctx[7], ctx[8]

    mean = 0.05
    if stressed or tired:
        if arm == "EMPATHY_FIRST":
            mean = 0.78
        elif arm == "BRIEF_COMPANION":
            mean = 0.65 if late else 0.45
        elif arm == "CHALLENGE_PUSH":
            mean = -0.82
        elif arm == "ACTION_NUDGE":
            mean = -0.35 if late else 0.15
        elif arm == "MEMORY_CALLBACK":
            mean = 0.25
    elif frust:
        if arm == "EMPATHY_FIRST":
            mean = 0.72
        elif arm == "MEMORY_CALLBACK":
            mean = 0.38
        elif arm == "BRIEF_COMPANION":
            mean = 0.30
        elif arm == "CHALLENGE_PUSH":
            mean = -0.70
        else:
            mean = 0.05
    elif pos and (morning or afternoon or evening):
        if arm == "ACTION_NUDGE":
            mean = 0.75
        elif arm == "CHALLENGE_PUSH":
            mean = 0.68
        elif arm == "MEMORY_CALLBACK":
            mean = 0.62
        elif arm == "BRIEF_COMPANION":
            mean = 0.35
        else:
            mean = 0.20
    else:
        if arm == "MEMORY_CALLBACK":
            mean = 0.55
        elif arm == "ACTION_NUDGE":
            mean = 0.58 if (morning or afternoon) else 0.25
        elif arm == "BRIEF_COMPANION":
            mean = 0.50 if late else 0.35
        elif arm == "EMPATHY_FIRST":
            mean = 0.30
        else:
            mean = 0.22

    sample = mean + rng.gauss(0.0, 0.18)
    if sample >= 0.60:
        return 1.0
    if sample >= 0.05:
        return 0.4
    if sample >= -0.45:
        return -0.6
    return -1.0


def simulate_and_export_linucb_prior(steps: int = 3000) -> None:
    rng = random.Random(2026)
    alpha = 0.55
    A = [np.eye(FEATURE_DIM, dtype=np.float64) for _ in ARM_NAMES]
    b = [np.zeros(FEATURE_DIM, dtype=np.float64) for _ in ARM_NAMES]

    rewards_log: list[float] = []
    t0 = time.perf_counter()

    for _ in range(steps):
        ctx = np.zeros(FEATURE_DIM, dtype=np.float64)
        ctx[0] = 1.0
        slot = rng.choices([1, 2, 3, 4], weights=[0.28, 0.28, 0.26, 0.18])[0]
        ctx[slot] = 1.0
        mood_slot = rng.choices([5, 6, 7, 8, -1], weights=[0.20, 0.18, 0.14, 0.28, 0.20])[0]
        if mood_slot > 0:
            ctx[mood_slot] = 1.0
        ctx[9] = rng.uniform(0.2, 0.95)

        best_arm = 0
        best_ucb = -1e9
        for arm_idx in range(len(ARM_NAMES)):
            a_inv = np.linalg.inv(A[arm_idx])
            theta = a_inv @ b[arm_idx]
            exploit = float(theta @ ctx)
            explore = alpha * math.sqrt(max(0.0, float(ctx @ a_inv @ ctx)))
            ucb = exploit + explore
            if ucb > best_ucb:
                best_ucb = ucb
                best_arm = arm_idx

        reward = _synthetic_reward(ctx, best_arm, rng)
        rewards_log.append(reward)
        A[best_arm] += np.outer(ctx, ctx)
        b[best_arm] += reward * ctx

    elapsed_ms = (time.perf_counter() - t0) * 1000.0
    early_avg = sum(rewards_log[:400]) / 400.0
    late_avg = sum(rewards_log[-400:]) / 400.0
    print(f"[LinUCB Sim] {steps} turns in {elapsed_ms:.1f} ms ({elapsed_ms/steps:.4f} ms/turn) | early_avg={early_avg:.3f} -> late_avg={late_avg:.3f}")

    # Scale prior matrices cleanly (0.15x) so live user interactions quickly personalize on-device
    prior_scale = 0.15
    arms_payload = {}
    for idx, name in enumerate(ARM_NAMES):
        scaled_a = np.eye(FEATURE_DIM) + (A[idx] - np.eye(FEATURE_DIM)) * prior_scale
        scaled_b = b[idx] * prior_scale
        arms_payload[name] = {
            "A": [round(float(x), 5) for x in scaled_a.reshape(-1)],
            "b": [round(float(x), 5) for x in scaled_b],
        }

    prior_path = ASSETS_AI_DIR / "rl_prior.json"
    prior_path.write_text(
        json.dumps({"version": 1, "dim": FEATURE_DIM, "alpha": 0.65, "arms": arms_payload}, separators=(",", ":")),
        encoding="utf-8",
    )
    print(f"[LinUCB Prior] Exported -> {prior_path.name} ({prior_path.stat().st_size} bytes)")


def main() -> None:
    hf_rows = load_hf_companion_rows(force_refresh=False)
    train_models(hf_rows)
    simulate_and_export_linucb_prior(3000)


if __name__ == "__main__":
    main()
