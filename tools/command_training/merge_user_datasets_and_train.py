"""Merge TaskAI NLU datasets with v2_train.jsonl & taskai_dataset.jsonl, retrain Tier-1 APK assets, and curate SFT corpus."""
from __future__ import annotations

import json
import random
import re
from collections import Counter, defaultdict
from pathlib import Path

from lexicon_data import expand_for_semantic
from train import export_intent_json, load_rows, train_and_export_svd
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import classification_report, f1_score
from sklearn.pipeline import FeatureUnion, Pipeline
import joblib

DIR = Path(__file__).resolve().parent
ASSETS_AI_DIR = DIR.parents[1] / "app" / "src" / "main" / "assets" / "ai"
V2_TRAIN = Path(r"c:\Users\FOCNETH\Downloads\v2_train.jsonl")
TASKAI_DS = Path(r"c:\Users\FOCNETH\Downloads\taskai_dataset.jsonl")
SFT_BASE = DIR / "hinglish_sft_corpus.jsonl"
CURATED_SFT_OUT = DIR / "hinglish_sft_v2_curated.jsonl"
EXTRA_NLU_OUT = DIR / "merged_extra_nlu.jsonl"

# Maps 18 intents from taskai_dataset.jsonl onto TaskAI's 14 on-device intent classes.
TASKAI_INTENT_MAP = {
    "set_alarm": "SET_ALARM",
    "cancel_alarm": "CANCEL_ALARM",
    "snooze_alarm": "EDIT_ALARM",
    "set_reminder": "SET_REMINDER",
    "add_deadline": "ADD_DEADLINE",
    "add_exam_datesheet": "ADD_DEADLINE",
    "hackathon_add": "ADD_DEADLINE",
    "add_task": "ADD_TASK",
    "mark_done": "MARK_DONE",
    "save_memory": "SAVE_MEMORY",
    "recall_memory": "RECALL_MEMORY",
    "open_app": "OPEN_APP",
    "youtube_search": "SEARCH_IN_APP",
    "ask_pending": "PLAN_SCHEDULE",
    "list_tasks": "PLAN_SCHEDULE",
    "daily_brief": "PLAN_SCHEDULE",
    "hackathon_reminder": "PLAN_SCHEDULE",
    "small_talk_humanlike": "NO_ACTION",
}

V2_TOOL_TO_INTENT = {
    "set_alarm": "SET_ALARM",
    "cancel_alarm": "CANCEL_ALARM",
    "snooze_alarm": "EDIT_ALARM",
    "set_reminder": "SET_REMINDER",
    "create_deadline": "ADD_DEADLINE",
    "add_exam": "ADD_DEADLINE",
    "add_hackathon": "ADD_DEADLINE",
    "add_task": "ADD_TASK",
    "mark_task_done": "MARK_DONE",
    "save_memory": "SAVE_MEMORY",
    "recall_memory": "RECALL_MEMORY",
    "open_app": "OPEN_APP",
    "search_youtube": "SEARCH_IN_APP",
    "open_youtube": "OPEN_APP",
    "get_daily_brief": "PLAN_SCHEDULE",
    "get_pending_tasks": "PLAN_SCHEDULE",
    "list_tasks": "PLAN_SCHEDULE",
}

SYSTEM_PROMPT_SFT = (
    "You are Task AI, an offline friend living inside the user's phone. "
    "Speak naturally in warm Roman Hinglish or concise English matching the user, "
    "stay empathetic and concise (1-3 short sentences), and Do NOT invent fake alarms or claim you ran device tools unless confirmed."
)

GREETING_FILLERS = {
    "hi", "hello", "hey", "namaste", "good morning", "good evening", "good night",
    "hii", "helo", "ok", "okay", "suno", "sun", "haan", "bhai", "yaar", "bro",
}

REPETITIVE_TAILS = (
    "Chaho toh aaj ka brief de du, 2 minute lagega.",
    "Kuch set karna ho — alarm, reminder, deadline — bas bol dena.",
    "Ek kaam karu kya — kal subah ka alarm abhi se set kar deta hu?",
    "Tum bas apne kaam par dhyaan do, yaad rakhne ka kaam mera hai.",
    "Waise kal ke liye kuch plan karna hai toh abhi bata do, main note kar lunga.",
    "Aur haan, koi deadline paas aaye toh main pehle hi yaad dila dunga.",
)


def clean_text_artifacts(text: str) -> str:
    text = re.sub(r"\bbaje baje\b", "baje", text, flags=re.IGNORECASE)
    text = re.sub(r"\byaar yaar\b", "yaar", text, flags=re.IGNORECASE)
    text = re.sub(r"\bbhai bhai\b", "bhai", text, flags=re.IGNORECASE)
    text = re.sub(r"\bok ok\b", "ok", text, flags=re.IGNORECASE)
    text = re.sub(r"\bkal subah raat\b", "kal raat", text, flags=re.IGNORECASE)
    text = re.sub(r"\bkal subah shaam\b", "kal shaam", text, flags=re.IGNORECASE)
    text = re.sub(r"\s{2,}", " ", text).strip()
    return text


def strip_boilerplate_tail(text: str) -> str:
    cleaned = clean_text_artifacts(text)
    for tail in REPETITIVE_TAILS:
        if cleaned.endswith(tail) and len(cleaned) > len(tail) + 18:
            cleaned = cleaned[: -len(tail)].strip()
    return cleaned


def _format_tool_system(tool_summary: str) -> str:
    return f"{SYSTEM_PROMPT_SFT} [Confirmed tool: {tool_summary}]"


def _extract_v2_tool_nlu_utterance(msgs: list[dict]) -> str:
    """Grab the actual user command right before the first assistant tool_calls turn."""
    last_user = ""
    for m in msgs:
        role = m.get("role")
        if role == "user" and m.get("content"):
            last_user = clean_text_artifacts(m["content"])
        elif role == "assistant" and m.get("tool_calls"):
            if last_user and len(last_user) >= 5 and last_user.casefold() not in GREETING_FILLERS:
                return last_user
            return ""
    return ""


def _convert_v2_tool_dialog(msgs: list[dict]) -> dict | None:
    """Convert v2_train multi-turn tool conversation into natural turns + [Confirmed tool] system metadata."""
    tool_notes: list[str] = []
    conv_body: list[dict] = []
    for m in msgs:
        role = m.get("role")
        if role == "assistant" and m.get("tool_calls"):
            for tc in m["tool_calls"]:
                fn = tc.get("function") or {}
                name = fn.get("name", "")
                raw_args = fn.get("arguments", "{}")
                try:
                    args_obj = json.loads(raw_args) if isinstance(raw_args, str) else raw_args
                except json.JSONDecodeError:
                    args_obj = raw_args
                if name:
                    tool_notes.append(f"{name}({json.dumps(args_obj, ensure_ascii=False)[:90]})")
            continue
        if role == "tool":
            continue
        if role in ("user", "assistant") and m.get("content"):
            conv_body.append({"role": role, "content": clean_text_artifacts(m["content"])})

    while len(conv_body) >= 1 and conv_body[-1]["role"] != "assistant":
        conv_body.pop()
    if len(conv_body) < 2 or not tool_notes:
        return None
    sys_msg = _format_tool_system("; ".join(tool_notes[:3]))
    return {"messages": [{"role": "system", "content": sys_msg}, *conv_body]}


def curate_nlu_and_sft(rng: random.Random) -> tuple[list[dict], list[dict]]:
    eval_keys: set[str] = set()
    base_train, base_eval = load_rows([DIR / "dataset.jsonl", DIR / "generated_dataset.jsonl"])
    for r in base_eval:
        eval_keys.add(r["text"].strip().casefold())
    seen_train: set[str] = {r["text"].strip().casefold() for r in base_train}

    # Buckets for stratified balanced NLU sampling from external datasets
    nlu_buckets: dict[str, list[str]] = defaultdict(list)

    # SFT buckets
    sft_v2_no_tool: list[dict] = []
    sft_v2_clarify: list[dict] = []
    sft_v2_tool_confirm: list[dict] = []
    sft_td_smalltalk: dict[str, list[dict]] = defaultdict(list)
    sft_td_action_by_intent: dict[str, list[dict]] = defaultdict(list)

    # 1. Read v2_train.jsonl
    if V2_TRAIN.exists():
        for line in V2_TRAIN.read_text(encoding="utf-8").splitlines():
            if not line.strip():
                continue
            row = json.loads(line)
            cat = row.get("category", "")
            tools = row.get("tools_used", [])
            msgs = row.get("messages", [])

            # NLU extraction: use real command turn right before tool_calls (never greeting turn 1!)
            if cat == "no_tool":
                first_user = next((clean_text_artifacts(m.get("content") or "") for m in msgs if m.get("role") == "user"), "")
                if first_user and len(first_user) >= 4:
                    k = first_user.casefold()
                    if k not in eval_keys and k not in seen_train:
                        nlu_buckets["NO_ACTION"].append(first_user)
            elif cat == "tool_call" and len(tools) == 1 and tools[0] in V2_TOOL_TO_INTENT:
                cmd_user = _extract_v2_tool_nlu_utterance(msgs)
                if cmd_user:
                    k = cmd_user.casefold()
                    if k not in eval_keys and k not in seen_train:
                        nlu_buckets[V2_TOOL_TO_INTENT[tools[0]]].append(cmd_user)

            # SFT extraction: no_tool, clarification, plus grounded multi-turn tool confirmation
            if cat == "no_tool":
                conv = [{"role": "system", "content": SYSTEM_PROMPT_SFT}]
                valid = True
                for m in msgs:
                    content = clean_text_artifacts(m.get("content") or "")
                    if not content:
                        valid = False
                        break
                    conv.append({"role": m["role"], "content": content})
                if valid and len(conv) >= 3:
                    sft_v2_no_tool.append({"messages": conv})
            elif cat == "clarification":
                conv = [{"role": "system", "content": SYSTEM_PROMPT_SFT}]
                for m in msgs:
                    if m.get("role") == "assistant" and not m.get("content"):
                        break
                    if m.get("role") in ("user", "assistant") and m.get("content"):
                        conv.append({"role": m["role"], "content": clean_text_artifacts(m["content"])})
                while len(conv) > 1 and conv[-1]["role"] != "assistant":
                    conv.pop()
                if len(conv) >= 3 and conv[-1]["role"] == "assistant":
                    sft_v2_clarify.append({"messages": conv})
            elif cat in ("tool_call", "multi_tool") and len(sft_v2_tool_confirm) < 6000:
                converted = _convert_v2_tool_dialog(msgs)
                if converted is not None:
                    sft_v2_tool_confirm.append(converted)

    # 2. Read taskai_dataset.jsonl (README.pdf: Hinglish + English + typos-lite + intent/slots metadata)
    if TASKAI_DS.exists():
        for line in TASKAI_DS.read_text(encoding="utf-8").splitlines():
            if not line.strip():
                continue
            row = json.loads(line)
            raw_intent = row.get("intent", "")
            slots = row.get("slots") or {}
            msgs = row.get("messages", [])
            if len(msgs) < 2:
                continue
            user_txt = clean_text_artifacts(msgs[0].get("content") or "")
            asst_txt = clean_text_artifacts(msgs[1].get("content") or "")
            if not user_txt or not asst_txt:
                continue

            mapped = TASKAI_INTENT_MAP.get(raw_intent)
            key = user_txt.casefold()
            if mapped and key not in eval_keys and key not in seen_train:
                nlu_buckets[mapped].append(user_txt)

            if raw_intent == "small_talk_humanlike":
                clean_asst = strip_boilerplate_tail(asst_txt)
                skel = clean_asst[:48].casefold()
                if len(sft_td_smalltalk[skel]) < 50:
                    sft_td_smalltalk[skel].append(
                        {
                            "messages": [
                                {"role": "system", "content": SYSTEM_PROMPT_SFT},
                                {"role": "user", "content": user_txt},
                                {"role": "assistant", "content": clean_asst},
                            ]
                        }
                    )
            elif raw_intent and len(sft_td_action_by_intent[raw_intent]) < 1500:
                # Per README.pdf Item 1: embed intent/slots metadata in system prompt so chat model learns
                # TaskAI slot confirmation & clarifying questions WITHOUT inventing unconfirmed tool runs.
                slot_str = json.dumps(slots, ensure_ascii=False)[:140]
                sys_msg = _format_tool_system(f"intent={raw_intent}; slots={slot_str}")
                sft_td_action_by_intent[raw_intent].append(
                    {
                        "messages": [
                            {"role": "system", "content": sys_msg},
                            {"role": "user", "content": user_txt},
                            {"role": "assistant", "content": asst_txt},
                        ]
                    }
                )

    # Balance base_train so core TaskAI capabilities (especially ASK_HABITS, SAVE_MEMORY) are never drowned out.
    base_counts = Counter(r["intent"] for r in base_train)
    extra_nlu_rows: list[dict] = []
    target_per_class = 550
    for intent, texts in sorted(nlu_buckets.items()):
        uniq = list(dict.fromkeys(texts))
        rng.shuffle(uniq)
        room = max(220, target_per_class - base_counts.get(intent, 0))
        if intent == "NO_ACTION":
            room = 550
        for t in uniq[:room]:
            k = t.casefold()
            if k not in seen_train and k not in eval_keys:
                seen_train.add(k)
                extra_nlu_rows.append({"text": t, "intent": intent, "split": "train"})

    # Weight base_train rows robustly (5x for classes absent/weak in external datasets, 2x otherwise).
    balanced_base: list[dict] = []
    for r in base_train:
        reps = 5 if r["intent"] in ("ASK_HABITS", "SAVE_MEMORY") else 2
        if base_counts[r["intent"]] < 150:
            reps = max(reps, 3)
        balanced_base.extend([r] * reps)

    with EXTRA_NLU_OUT.open("w", encoding="utf-8", newline="\n") as f:
        for r in extra_nlu_rows:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")

    # Assemble balanced curated SFT dataset (~12,500 high-signal TaskAI Hinglish + English chats, per README.pdf)
    curated_sft: list[dict] = []
    if SFT_BASE.exists():
        curated_sft.extend(json.loads(l) for l in SFT_BASE.read_text(encoding="utf-8").splitlines() if l.strip())

    seen_sft: set[str] = {"|".join(m["content"].casefold() for m in ex["messages"][1:]) for ex in curated_sft}

    def add_capped(pool: list[dict], cap: int) -> int:
        rng.shuffle(pool)
        added = 0
        for ex in pool:
            sig = "|".join(m["content"].casefold() for m in ex["messages"][1:])
            if sig not in seen_sft:
                seen_sft.add(sig)
                curated_sft.append(ex)
                added += 1
            if added >= cap:
                break
        return added

    no_tool_added = add_capped(sft_v2_no_tool, 3500)
    clar_count = add_capped(sft_v2_clarify, 1000)
    smalltalk_flat = [ex for grp in sft_td_smalltalk.values() for ex in grp]
    st_count = add_capped(smalltalk_flat, 2200)
    v2_tool_added = add_capped(sft_v2_tool_confirm, 1500)

    td_action_added = 0
    for intent_name in sorted(sft_td_action_by_intent):
        td_action_added += add_capped(sft_td_action_by_intent[intent_name], 240)

    rng.shuffle(curated_sft)
    with CURATED_SFT_OUT.open("w", encoding="utf-8", newline="\n") as f:
        for r in curated_sft:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")

    print(f"Extra NLU rows written: {len(extra_nlu_rows)} -> {EXTRA_NLU_OUT.name}")
    print(
        f"Curated SFT rows written: {len(curated_sft)} "
        f"(base + v2_no_tool={no_tool_added} + clarify={clar_count} + td_smalltalk={st_count} "
        f"+ v2_tool={v2_tool_added} + td_17_intents={td_action_added}) -> {CURATED_SFT_OUT.name}"
    )
    return balanced_base + extra_nlu_rows, base_eval


def train_tier1_classifier_and_svd(train: list[dict], evaluation: list[dict]) -> None:
    print(f"Training Tier-1 NLU on {len(train)} phrases; evaluating on {len(evaluation)} held-out phrases...")
    train_norm = [expand_for_semantic(r["text"]) for r in train]
    eval_norm = [expand_for_semantic(r["text"]) for r in evaluation]
    y_train = [r["intent"] for r in train]
    y_eval = [r["intent"] for r in evaluation]

    word_vec = TfidfVectorizer(
        analyzer="word",
        ngram_range=(1, 3),
        sublinear_tf=True,
        max_features=7500,
        token_pattern=r"(?u)\b[\w':.-]+\b",
    )
    char_vec = TfidfVectorizer(
        analyzer="char_wb",
        ngram_range=(3, 5),
        sublinear_tf=True,
        max_features=7500,
    )
    features = FeatureUnion([("word", word_vec), ("char", char_vec)])
    clf = LogisticRegression(C=3.5, max_iter=1200, class_weight="balanced", random_state=42)
    pipe = Pipeline([("features", features), ("clf", clf)])
    pipe.fit(train_norm, y_train)

    preds = pipe.predict(eval_norm)
    macro_f1 = f1_score(y_eval, preds, average="macro")
    print(classification_report(y_eval, preds, zero_division=0))
    print(f"Held-out Eval Macro F1: {macro_f1:.4f}")

    # Sanity check critical prompts
    probes = [
        "kal subah 6:30 baje alarm laga do",
        "Usko 20 minute baad kar do",
        "Alarm band karo",
        "Spotify kholo",
        "YouTube pe DSA binary trees search karo",
        "Meri working style kaisi hai",
        "Pichhle dino ka summary dikhao",
        "Plan my day and upcoming deadlines",
        "YouTube mat kholo",
        "OS assignment",
        "random soch raha hoon yaar aaj",
        "set reminder for medicine at 2 pm",
        "arre bhul mat jana 12:50 baje medicine lena yaad dilana",
        "aaj kya pending hai",
        "task list batao",
        "alam set kro kal subah 6 baje",
        "exam add kro DBMS 14 may",
        "Keep in mind that subah 8 se 11 mera deep work time hai",
    ]
    for p in probes:
        probs = pipe.predict_proba([expand_for_semantic(p)])[0]
        top = probs.argmax()
        print(f"  PROBE {p!r:58} -> {pipe.classes_[top]:14} ({probs[top]:.3f})")

    out_joblib = DIR / "artifacts" / "intent.joblib"
    out_joblib.parent.mkdir(parents=True, exist_ok=True)
    joblib.dump(pipe, out_joblib)
    fitted_union = pipe.named_steps["features"]
    export_intent_json(
        fitted_union.named_transformers["word"],
        fitted_union.named_transformers["char"],
        pipe.named_steps["clf"],
        ASSETS_AI_DIR / "intent_model.json",
    )
    train_and_export_svd(train_norm, ASSETS_AI_DIR / "rag_kb.json", ASSETS_AI_DIR / "svd_embedder.json")


def main() -> None:
    rng = random.Random(42)
    train, evaluation = curate_nlu_and_sft(rng)
    train_tier1_classifier_and_svd(train, evaluation)


if __name__ == "__main__":
    main()
