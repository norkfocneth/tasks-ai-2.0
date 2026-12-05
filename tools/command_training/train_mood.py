"""Build a zero-leakage Hinglish/Hindi/English emotion & speech-act dataset and train mood_model.json."""
from __future__ import annotations

import json
import random
from pathlib import Path

from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import classification_report, f1_score
from sklearn.pipeline import FeatureUnion, Pipeline

from lexicon_data import expand_for_semantic
from train import export_intent_json

DIR = Path(__file__).resolve().parent
ASSETS_AI = DIR.parents[1] / "app" / "src" / "main" / "assets" / "ai"


def build_mood_samples() -> tuple[list[tuple[str, str]], list[tuple[str, str]]]:
    rng = random.Random(99)

    train_data: dict[str, list[str]] = {
        "HAPPY_WIN": [
            "Code chal gaya yaar!", "Finally bug fix ho gaya", "Maza aa gaya aaj",
            "Exam bahut mast gaya!", "I aced my DBMS viva today", "Yay I finished all tasks",
            "Hackathon mein select ho gaye hum!", "Feeling so proud and happy today",
            "Aaj ka din super productive tha", "Sab kuch time pe complete kar liya",
            "Internship interview cleared!", "Bohot khush hoon aaj", "Awesome it worked!",
            "Got full marks in lab quiz", "Workout mast raha aaj", "Success! Everything compiled",
            "Aaj mood bahut accha hai", "I feel unstoppable right now", "Maja aaya code karke",
            "Great news test went awesome", "Solved 5 problems today", "Super happy with progress",
            "Finally completed the assignment", "Paper badhiya gaya aaj", "Sab kaam niptaa liya",
            "Nailed it today", "Feeling great and proud", "Everything worked cleanly",
        ],
        "TIRED_LOW": [
            "Bahut thak gaya hoon yaar", "Neend aa rahi hai bahut", "Aankhein band ho rahi hain",
            "Energy bilkul zero lag rahi hai", "I am completely exhausted today",
            "Feeling drained and sleepy", "Aaj kuch karne ka mann nahi kar raha",
            "Body toot rahi hai workout ke baad", "Dimaag kaam nahi kar raha ab",
            "Bahut alas aa raha hai", "Feeling sleepy while studying", "Burnout sa lag raha hai",
            "Thoda low feel ho raha hai aaj", "Raat bhar nahi soya thik se",
            "Just feeling lazy and worn out", "Mann udas sa hai aaj", "Exhausted from classes",
            "Too sleepy to focus", "Haalat kharab hai neend se", "Break chahiye thak gaya",
            "Feeling worn out tonight", "Zero motivation left today", "Dimaag hang ho gaya",
        ],
        "STRESSED_ANXIOUS": [
            "Bahut tension ho rahi hai kal exam hai", "I am feeling super stressed and anxious",
            "Ghabrahat ho rahi hai viva ki", "Syllabus dekh ke panic ho raha hai",
            "Bahut pressure lag raha hai deadlines ka", "Dar lag raha hai exam mein kya hoga",
            "Overwhelmed with so many assignments", "Meri fat rahi hai kal presentation hai",
            "Kuch yaad nahi reh raha stress mein", "Worried about placement and internship",
            "Tension ke maare neend nahi aa rahi", "Too much workload right now",
            "Headache ho raha hai pressure se", "Anxious about tomorrow's test",
            "Nervous before the viva", "Itna syllabus bacha hai dar lag raha",
            "Anxiety feel ho rahi hai exams ki", "Pressure bahut zyada hai",
        ],
        "FRUSTRATED_STUCK": [
            "Dimag kharab ho gaya is error se", "Kuch bhi kaam nahi kar raha yaar",
            "Bug fix hi nahi ho raha ghante bhar se", "I am totally stuck on this code",
            "Yeh logic samajh hi nahi aa raha", "Pak gaya hoon debugging karte karte",
            "Why is this failing again and again", "Bahut irritate ho raha hoon",
            "Error pe error aa raha hai", "Nothing makes sense in this topic",
            "Frustrated with this assignment", "Yaar yeh crash kyun ho raha hai",
            "Solution hi nahi mil raha", "Ghanto se stuck hoon is problem pe",
            "This bug is annoying me", "Samajh nahi aa raha kyun fail ho raha",
        ],
        "CASUAL_BANTER": [
            "Aur batao kya haal hai", "Bore ho raha hoon yaar", "Chai peene ja raha hoon",
            "Tu insaan hai kya", "Koi badhiya si baat sunao", "Haha sahi kaha tune",
            "Kya chal raha hai aajkal", "Bas aise hi timepass kar raha", "Tu mast dost hai",
            "Just chilling right now", "Kuch interesting batao bore ho gaya",
            "Aaj weather mast hai", "Late night coding chal rahi hai", "Chalo gappe maarte hain",
            "Coffee break time!", "Hey buddy what's cooking", "Kaise ho mere AI dost",
            "Shukriya yaar tu best hai", "Good night dost", "Good morning bhai",
            "Kya haal chaal hain", "Koi movie ya video suggest karo", "Bas chill maar raha",
            "Tum kaafi smart ho yaar", "Chai break le raha", "Haha mast tha yeh",
            "Hello buddy", "Hi friend", "What are you doing right now",
        ],
        "NEUTRAL": [
            "Set an alarm for 6:30 AM", "Remind me to drink water in 20 minutes",
            "Open Spotify", "Search binary trees on YouTube", "DBMS exam 15/12/2026 10am",
            "What do you remember about my goal", "Plan my day", "Meri working style kaisi hai",
            "Add task revise OS notes", "ACID properties in DBMS explain karo",
            "TCP vs UDP difference", "Cancel my morning alarm", "Move alarm to 7 AM",
            "Remember my hostel room is 214", "What is active recall", "How do I prep for hackathon",
            "List my pending assignments", "Aaj kya deadlines hain", "Git merge vs rebase",
        ],
    }

    eval_data: dict[str, list[str]] = {
        "HAPPY_WIN": [
            "Finally assignment complete ho gaya maza aa gaya", "Today went super well I solved 5 problems",
            "Bohot badhiya lag raha hai test accha hua", "Nailed the coding round!",
            "Yay code ran without a single error", "Aaj ka din kaafi satisfying tha",
        ],
        "TIRED_LOW": [
            "Neend se haalat kharab hai", "Thakan lag rahi hai break chahiye",
            "Too tired to open my laptop tonight", "Aaj bilkul energy nahi bachi",
            "Feeling worn down and unmotivated", "Dimag hang ho raha hai neend se",
        ],
        "STRESSED_ANXIOUS": [
            "Kal paper hai aur kuch tayari nahi lag rahi", "Deadlines dekh ke anxiety ho rahi hai",
            "Feeling nervous before the interview", "Bahut zyada tension feel ho rahi",
            "Panic ho raha hai itna syllabus bacha hai", "Overwhelmed with back to back tests",
        ],
        "FRUSTRATED_STUCK": [
            "This bug is driving me crazy", "2 ghante se stuck hoon solution nahi mil raha",
            "Sar dard ho gaya code debug karte karte", "Irritated because nothing works",
            "Samajh nahi aa raha error kahan se aa raha", "Stuck badly on this DP problem",
        ],
        "CASUAL_BANTER": [
            "Kya haal chaal hain bhai", "Bahut bore ho raha kuch baat karo",
            "Chai break ke baad milte hain", "Haha you are actually smart",
            "Late night jaag rahe ho kya tum bhi", "Just hanging out nothing special",
            "Tell me something fun", "You're a cool assistant",
        ],
        "NEUTRAL": [
            "Wake me up tomorrow at 7 AM", "Remind me at 6 PM to workout",
            "Launch Chrome", "YouTube pe system design dikhao", "OS paper 20/12/2026",
            "Show my saved memories", "What should I focus on next", "Summarize my study habits",
            "Add task push GitHub code", "1NF vs 3NF difference in DBMS",
            "Cancel my alarm", "Shift alarm 15 minutes later", "My favourite subject is ML",
        ],
    }

    # Light combinatorial augmentation on train only
    prefixes_hi = ["", "yaar ", "bhai ", "aaj "]
    train_rows: list[tuple[str, str]] = []
    seen: set[str] = set()
    eval_rows: list[tuple[str, str]] = []
    for label, items in eval_data.items():
        for txt in items:
            seen.add(txt.casefold())
            eval_rows.append((txt, label))

    for label, items in train_data.items():
        for txt in items:
            if txt.casefold() not in seen:
                seen.add(txt.casefold())
                train_rows.append((txt, label))
            if label != "NEUTRAL":
                for p in prefixes_hi:
                    aug = (p + txt).strip()
                    if aug.casefold() not in seen and rng.random() < 0.7:
                        seen.add(aug.casefold())
                        train_rows.append((aug, label))

    rng.shuffle(train_rows)
    rng.shuffle(eval_rows)
    return train_rows, eval_rows


def mine_external_mood_rows(seen: set[str], rng: random.Random) -> list[tuple[str, str]]:
    """Mine balanced clean Hinglish mood & neutral samples from v2_train.jsonl and taskai_dataset.jsonl."""
    import re
    v2_path = Path(r"c:\Users\FOCNETH\Downloads\v2_train.jsonl")
    td_path = Path(r"c:\Users\FOCNETH\Downloads\taskai_dataset.jsonl")
    buckets: dict[str, list[str]] = {
        "STRESSED_ANXIOUS": [],
        "TIRED_LOW": [],
        "FRUSTRATED_STUCK": [],
        "HAPPY_WIN": [],
        "CASUAL_BANTER": [],
        "NEUTRAL": [],
    }
    rx_stress = re.compile(r"\b(tension|stress|panic|dar|anxiety|ghabrahat|overwhelmed|nervous)\b", re.I)
    rx_tired = re.compile(r"\b(thak|neend|sleepy|tired|exhausted|alas|drained|burnout|low feel|udas)\b", re.I)
    rx_frust = re.compile(r"\b(stuck|bug|error|irritate|dimag kharab|frustrat|crash|pak gaya|chhod dun)\b", re.I)
    rx_happy = re.compile(r"\b(yay|happy|aced|cleared|chal gaya|khush|won|maza aa|badhiya gaya|nailed)\b", re.I)

    def add_unique(label: str, text: str) -> None:
        t = re.sub(r"\s{2,}", " ", text).strip()
        k = t.casefold()
        if len(t) >= 4 and k not in seen:
            seen.add(k)
            buckets[label].append(t)

    if v2_path.exists():
        for line in v2_path.read_text(encoding="utf-8").splitlines():
            if not line.strip():
                continue
            r = json.loads(line)
            cat = r.get("category", "")
            msgs = r.get("messages", [])
            if cat == "no_tool" and msgs:
                u = msgs[0].get("content") or ""
                if rx_stress.search(u):
                    add_unique("STRESSED_ANXIOUS", u)
                elif rx_tired.search(u):
                    add_unique("TIRED_LOW", u)
                elif rx_frust.search(u):
                    add_unique("FRUSTRATED_STUCK", u)
                elif rx_happy.search(u):
                    add_unique("HAPPY_WIN", u)
                else:
                    add_unique("CASUAL_BANTER", u)

    if td_path.exists():
        for line in td_path.read_text(encoding="utf-8").splitlines():
            if not line.strip():
                continue
            r = json.loads(line)
            intent = r.get("intent", "")
            msgs = r.get("messages", [])
            if not msgs:
                continue
            u = msgs[0].get("content") or ""
            if intent == "small_talk_humanlike":
                if rx_stress.search(u):
                    add_unique("STRESSED_ANXIOUS", u)
                elif rx_tired.search(u):
                    add_unique("TIRED_LOW", u)
                elif rx_frust.search(u):
                    add_unique("FRUSTRATED_STUCK", u)
                elif rx_happy.search(u):
                    add_unique("HAPPY_WIN", u)
                else:
                    add_unique("CASUAL_BANTER", u)
            elif intent in ("set_alarm", "set_reminder", "add_deadline", "add_exam_datesheet", "open_app", "youtube_search", "add_task", "mark_done", "ask_pending", "list_tasks"):
                if len(buckets["NEUTRAL"]) < 600:
                    add_unique("NEUTRAL", u)

    out: list[tuple[str, str]] = []
    caps = {
        "STRESSED_ANXIOUS": 180,
        "TIRED_LOW": 160,
        "FRUSTRATED_STUCK": 120,
        "HAPPY_WIN": 120,
        "CASUAL_BANTER": 220,
        "NEUTRAL": 220,
    }
    for label, cap in caps.items():
        items = buckets[label]
        rng.shuffle(items)
        for t in items[:cap]:
            out.append((t, label))
    return out


def main() -> None:
    train_rows, eval_rows = build_mood_samples()
    seen_all = {t.casefold() for t, _ in eval_rows} | {t.casefold() for t, _ in train_rows}
    ext = mine_external_mood_rows(seen_all, random.Random(42))
    # Keep core clean base samples repeated lightly so small handcrafted classes stay crisp alongside external data.
    combined_train = train_rows * 2 + ext
    print(f"Training mood classifier on {len(combined_train)} phrases (+{len(ext)} from external Hinglish datasets)")

    X_train = [expand_for_semantic(t) for t, _ in combined_train]
    y_train = [y for _, y in combined_train]
    X_eval = [expand_for_semantic(t) for t, _ in eval_rows]
    y_eval = [y for _, y in eval_rows]

    word_vec = TfidfVectorizer(analyzer="word", ngram_range=(1, 2), sublinear_tf=True, max_features=3500, token_pattern=r"(?u)\b[\w':.-]+\b")
    char_vec = TfidfVectorizer(analyzer="char_wb", ngram_range=(3, 5), sublinear_tf=True, max_features=4000)
    pipe = Pipeline([
        ("features", FeatureUnion([("word", word_vec), ("char", char_vec)])),
        ("clf", LogisticRegression(C=3.0, max_iter=1000, class_weight="balanced", random_state=42)),
    ])
    pipe.fit(X_train, y_train)
    preds = pipe.predict(X_eval)
    print(classification_report(y_eval, preds, zero_division=0))
    print(f"Mood Macro F1 ({len(eval_rows)} eval): {f1_score(y_eval, preds, average='macro'):.4f}")

    fu = pipe.named_steps["features"]
    export_intent_json(
        fu.named_transformers["word"],
        fu.named_transformers["char"],
        pipe.named_steps["clf"],
        ASSETS_AI / "mood_model.json",
    )
    print(f"Exported mood_model.json to {ASSETS_AI}")


if __name__ == "__main__":
    main()
