"""Build a large, balanced, zero-leakage multilingual English/Hinglish/Hindi NLU dataset."""
from __future__ import annotations

import json
import random
from pathlib import Path

from lexicon_data import HINGLISH_SLANG_SPELLING

DIR = Path(__file__).resolve().parent
BASE_DATASET = DIR / "dataset.jsonl"
OUT_DATASET = DIR / "generated_dataset.jsonl"

APPS = [
    "ChatGPT", "Chat GPT", "WhatsApp", "YouTube", "Spotify", "Instagram", "Chrome",
    "Google Maps", "Maps", "Calculator", "Gallery", "Camera", "Gmail", "Clock",
    "Telegram", "Discord", "VS Code", "Notion", "LinkedIn", "Settings", "Calendar",
    "PhonePe", "Paytm", "Swiggy", "Zomato", "Flipkart", "Amazon", "GitHub",
]

YT_QUERIES = [
    "DSA binary trees", "system design interview", "dynamic programming playlist",
    "Kotlin Jetpack Compose tutorial", "machine learning math", "lo-fi study music",
    "OS scheduling algorithms", "DBMS normalization", "Android Studio debugging",
    "hackathon pitch deck examples", "linear algebra 3blue1brown", "Python pandas crash course",
    "morning stretching routine", "chess gambits", "React hooks explained",
    "SQL joins tutorial", "computer networks OSI model", "sliding window problems",
]

TASK_TITLES = [
    "finish DBMS lab record", "revise operating systems notes", "push code to GitHub",
    "buy notebooks", "clean my study desk", "review DSA graphs", "prepare slides for demo",
    "complete math tutorial sheet", "update resume", "pack laptop charger",
    "read research paper", "submit internship form", "practice SQL queries",
    "backup project files", "fix login bug in app", "pay hostel fee", "email professor",
    "print lab manual", "refactor ViewModel tests", "organize study folder",
]

REMINDER_SUBJECTS = [
    "workout", "drink water", "take medicine", "call mom", "call dad",
    "revise DBMS", "attend standup", "submit assignment", "practice DSA",
    "pack bag", "pay mess bill", "stretch break", "take eyes off screen",
    "join team call", "read notes", "take evening walk", "fill attendance form",
]

DEADLINE_SUBJECTS = [
    "DBMS", "Operating Systems", "Computer Networks", "DSA", "Machine Learning",
    "Discrete Math", "Software Engineering", "Compiler Design", "Cloud Computing",
    "Computer Architecture", "Linear Algebra", "Cyber Security",
]

HACKATHONS = [
    "CodeFest", "HackIndia", "BuildWithAI", "Smart India Hackathon", "ETHIndia",
    "DevSummit", "FinTech Hack", "CampusBuild", "GenAI Sprint", "HackOverflow",
]

TIMES_EN = [
    "5 AM", "6:30 AM", "7:15 AM", "8 AM", "9:45 AM", "11:30 AM",
    "2 PM", "4:30 PM", "5:17 PM", "6 PM", "7:45 PM", "9 PM", "10:30 PM", "18:45",
]

TIMES_HI = [
    "5 baje", "6:30 baje", "7 baje", "8:15 baje", "9 baje", "10:30 baje",
    "paanch baje", "chhe baje", "saat baje", "aath baje", "nau baje",
]

KB_QUESTIONS_TRAIN = [
    "Padhai mein mann nahi lag raha yaar", "Bahut neend aa rahi hai kya karu",
    "I am feeling stressed about exams", "Exam anxiety kaise kam karein",
    "How to use Pomodoro technique for coding", "DSA kaise start karu placement ke liye",
    "Best way to revise DBMS in one day", "Hackathon mein jeetne ke tips do",
    "How do I stop procrastinating on assignments", "Active recall kya hota hai",
    "How can I focus without checking my phone", "Subah jaldi uthne ke tips batao",
    "What is spaced repetition", "How does Task AI work offline without API key",
    "Mera dimaag thak gaya hai break kaise lu", "Should I sleep 6 hours or 8 hours before exam",
    "Tell me how Feynman technique works", "Night owl ke liye best study routine kya hai",
    "Internship interview prep tips", "ACID properties in DBMS explain karo",
    "Deadlock conditions in OS kya hoti hain", "TCP vs UDP difference samjhao",
    "OSI 7 layers trick batao", "OOP ke 4 pillars explain karo",
    "Git merge vs git rebase mein kya fark hai", "WHERE vs HAVING difference in SQL",
    "System design basics kaise padhein", "Resume mein projects kaise likhein",
    "Viva mein project kaise explain karein", "Coding karte waqt aankhein dard ho rahi hain",
    "2 din padhta hoon phir streak toot jaati hai", "Bahut demotivated feel ho raha hai",
    "Bada assignment kaise complete karu", "RAG kya hota hai aur kaise kaam karta hai",
    "Android Compose ViewModel best practices", "Time complexity of merge sort vs quick sort",
    "When to use BFS vs DFS vs Dijkstra", "B+ tree vs B tree difference",
    "Paging vs segmentation in operating systems", "CAP theorem kya hota hai",
]

KB_QUESTIONS_EVAL = [
    "Mera focus toot raha hai padhai pe dhyan kaise lagau",
    "Feeling burned out from coding assignments",
    "How to prepare for a 24 hour hackathon",
    "Kal exam hai aur tension ho rahi hai",
    "Best way to learn system design",
    "Offline RAG memory kaise kaam karti hai",
    "Subah padhna better hai ya raat ko",
    "Tips to avoid snoozing morning alarms",
    "DBMS 1NF 2NF 3NF BCNF short mein samjhao",
    "Mutex aur semaphore mein kya difference hai",
    "Thrashing in OS kya hota hai",
    "How to make my SWE resume ATS friendly",
    "LeetCode patterns kaise master karein",
    "I feel stuck and overwhelmed with syllabus",
    "Daily study consistency kaise banaye rakhein",
]


def add_typo_variant(text: str, rng: random.Random) -> str:
    words = text.split()
    if len(words) < 3:
        return text
    idx = rng.randrange(len(words))
    w = words[idx]
    swaps = {v: k for k, v in HINGLISH_SLANG_SPELLING.items() if len(k) >= 2}
    low = w.lower()
    if low in swaps:
        words[idx] = swaps[low]
        return " ".join(words)
    if len(w) >= 5 and w.isalpha() and rng.random() < 0.7:
        p = rng.randint(1, len(w) - 2)
        words[idx] = w[:p] + w[p + 1] + w[p] + w[p + 2 :]
    return " ".join(words)


def build_records() -> list[dict[str, str]]:
    rng = random.Random(42)
    records: list[dict[str, str]] = []
    seen: set[str] = set()

    def push(text: str, intent: str, split: str) -> None:
        cleaned = " ".join(text.strip().split())
        key = cleaned.casefold()
        if not cleaned or key in seen:
            return
        seen.add(key)
        records.append({"text": cleaned, "intent": intent, "split": split})

    for line in BASE_DATASET.read_text(encoding="utf-8").splitlines():
        if line.strip():
            row = json.loads(line)
            push(row["text"], row["intent"], row["split"])

    # SET_ALARM
    train_alarm = [
        "Set an alarm for {day_en} at {t_en}", "Wake me up {day_en} {t_en}", "Alarm for {t_en}",
        "Create an alarm at {t_en} {day_en}", "{day_hi} {period_hi} {t_hi} alarm laga do",
        "{period_hi} {t_hi} ka alarm set kar do", "{day_hi} {period_hi} {t_hi} jaga dena",
        "Mujhe {day_hi} {period_hi} {t_hi} utha dena", "Mere liye {t_en} ka alarm rakh do",
    ]
    eval_alarm = [
        "Please schedule my alarm at {t_en} {day_en}", "Set alarm {day_en} morning {t_en}",
        "{day_hi} {t_hi} pe alarm baje aisa set karo", "Alarm lagao {day_hi} {period_hi} {t_hi}",
        "Need a wakeup alarm at {t_en}",
    ]
    for split, tpls, n in [("train", train_alarm, 180), ("eval", eval_alarm, 45)]:
        for _ in range(n):
            txt = rng.choice(tpls).format(
                day_en=rng.choice(["today", "tomorrow", ""]),
                t_en=rng.choice(TIMES_EN),
                day_hi=rng.choice(["aaj", "kal", "parso", ""]),
                t_hi=rng.choice(TIMES_HI),
                period_hi=rng.choice(["subah", "shaam", "raat"]),
            )
            push(txt, "SET_ALARM", split)

    # EDIT_ALARM
    train_edit = [
        "Move the alarm to {t_en}", "Change that alarm to {t_en}",
        "Reschedule my alarm {delta} minutes later", "Shift alarm to {t_en}",
        "Nahi, {t_hi} kar do", "Usko {delta} minute baad kar do",
        "Wahi alarm {t_hi} pe badal do", "Alarm ka time {t_en} kar do",
        "Aadha ghanta baad kar do alarm", "Alarm ko {delta} min aage shift karo",
    ]
    eval_edit = [
        "Push my alarm ahead by {delta} minutes", "Update that alarm time to {t_en}",
        "Nahin yaar {t_hi} pe shift karo", "Us alarm ko {delta} min aage badhao",
    ]
    for split, tpls, n in [("train", train_edit, 150), ("eval", eval_edit, 40)]:
        for _ in range(n):
            txt = rng.choice(tpls).format(
                t_en=rng.choice(TIMES_EN), t_hi=rng.choice(TIMES_HI),
                delta=rng.choice([5, 10, 15, 20, 30, 45, 60]),
            )
            push(txt, "EDIT_ALARM", split)

    # CANCEL_ALARM
    train_cancel_tpls = [
        "Cancel my {slot} alarm", "Delete that {slot} alarm", "Turn off the {slot} alarm",
        "Remove my {slot} alarm", "{slot} alarm band karo", "{slot} alarm hata do",
        "{slot} alarm radd kar do", "{slot} wala alarm cancel kar do",
        "Stop my {slot} alarm", "Erase the {slot} alarm",
    ]
    eval_cancel_tpls = [
        "Please turn off the {slot} alarm", "Delete upcoming {slot} alarm",
        "Kal ka {slot} alarm radd karo", "Uss {slot} alarm ko band kar dijiye",
    ]
    for split, tpls, slots in [
        ("train", train_cancel_tpls, ["morning", "6 AM", "7 AM", "evening", "subah", "kal", "today", "next", ""]),
        ("eval", eval_cancel_tpls, ["5 AM", "8:30 AM", "night", "shaam", "tomorrow", ""]),
    ]:
        for slot in slots:
            for tpl in tpls:
                push(tpl.format(slot=slot), "CANCEL_ALARM", split)

    # OPEN_APP
    train_open = ["Open {app}", "Launch {app}", "Start {app}", "Fire up {app}", "Run {app} for me", "{app} kholo", "{app} open karo", "{app} chalao", "{app} ko khol do", "{app} start kar do"]
    eval_open = ["Please open {app} app", "Could you launch {app}", "Open {app} right now", "Mujhe {app} kholna hai open karo"]
    for split, tpls, apps in [("train", train_open, APPS[:22]), ("eval", eval_open, APPS[14:])]:
        for app in apps:
            for tpl in tpls:
                txt = tpl.format(app=app)
                push(txt, "OPEN_APP", split)
                if split == "train" and rng.random() < 0.2:
                    push(add_typo_variant(txt, rng), "OPEN_APP", split)

    # SEARCH_IN_APP
    train_yt = [
        "Search {q} on YouTube", "Find {q} on YT", "Look up {q} on YouTube", "Pull up {q} on YouTube",
        "YouTube pe {q} search karo", "YT par {q} dikhao", "YouTube pe {q} ki video chalao",
        "YT pe {q} khojo", "YouTube par {q} dhoondh ke dikhao",
    ]
    eval_yt = [
        "Show me {q} videos in YouTube", "Search YouTube for {q}",
        "Watch {q} on YT search", "YT mein {q} search karna",
    ]
    for split, tpls, qs in [("train", train_yt, YT_QUERIES[:13]), ("eval", eval_yt, YT_QUERIES[12:])]:
        for q in qs:
            for tpl in tpls:
                push(tpl.format(q=q), "SEARCH_IN_APP", split)

    # SET_REMINDER
    train_rem = [
        "Remind me to {sub} at {t_en}", "Remind me {day_en} at {t_en} for {sub}",
        "Remind me in {m} minutes to {sub}", "Remind me in {h} hours to {sub}",
        "Ping me at {t_en} about {sub}", "Notify me at {t_en} to {sub}",
        "{day_hi} {period_hi} {t_hi} {sub} yaad dila do", "{t_en} pe {sub} yaad dila dena",
        "{sub} ke liye {t_en} reminder rakh do", "Mujhe {m} minute baad {sub} yaad dilana",
        "{day_hi} {sub} ka reminder laga do", "Set a spoken reminder for {sub} at {t_en}",
        "Yaar {day_hi} {period_hi} {t_hi} mujhe {sub} bata dena",
    ]
    eval_rem = [
        "Ping me {day_en} at {t_en} for {sub}", "Remind me after {m} mins to {sub}",
        "Kal {period_hi} {t_hi} {sub} yaad dila dena please", "Create a reminder at {t_en} for {sub}",
    ]
    for split, tpls, n in [("train", train_rem, 190), ("eval", eval_rem, 50)]:
        for _ in range(n):
            txt = rng.choice(tpls).format(
                sub=rng.choice(REMINDER_SUBJECTS), t_en=rng.choice(TIMES_EN), t_hi=rng.choice(TIMES_HI),
                day_en=rng.choice(["today", "tomorrow"]), day_hi=rng.choice(["aaj", "kal", "parso"]),
                period_hi=rng.choice(["subah", "shaam", "dophar"]),
                m=rng.choice([5, 10, 15, 20, 30, 45]), h=rng.choice([1, 2, 3]),
            )
            push(txt, "SET_REMINDER", split)

    # ADD_TASK
    train_task = [
        "Add task {task}", "Task: {task}", "Create a to-do to {task}",
        "Put {task} on my task list", "Mera kaam add karo {task}",
        "To do mein daal do {task}", "Task add kar do {task}",
        "Mujhe {task} karna hai add task", "Naya task: {task}",
        "Add this to my tasks: {task}", "Save a todo to {task}",
    ]
    eval_task = [
        "Add {task} to my todo list", "Save task for {task}",
        "Ek task likh lo {task}", "Meri task list mein {task} jodo",
        "Please create a task: {task}",
    ]
    for split, tpls, items in [("train", train_task, TASK_TITLES[:14]), ("eval", eval_task, TASK_TITLES[14:])]:
        for task in items:
            for tpl in tpls:
                push(tpl.format(task=task), "ADD_TASK", split)

    # ADD_DEADLINE
    train_dl = [
        "{sub} exam 15/12/2026 10am", "{sub} assignment 22/12/2026 5pm",
        "{hack} hackathon 18/12/2026 6pm | Overnight", "{sub} assignment in {d} days",
        "{sub} exam {d} din baad hai", "{sub} datesheet add karo 20/12/2026",
        "Add deadline {sub} assignment kal",
    ]
    eval_dl = [
        "{sub} paper 28/12/2026 9:30am", "{hack} registration 25/12/2026 | ₹50k",
        "{sub} submission {d} days later", "Track hackathon {hack} 30/12/2026",
    ]
    for split, tpls, n in [("train", train_dl, 150), ("eval", eval_dl, 40)]:
        for _ in range(n):
            push(rng.choice(tpls).format(
                sub=rng.choice(DEADLINE_SUBJECTS), hack=rng.choice(HACKATHONS),
                d=rng.choice([3, 5, 7, 10, 14, 21]),
            ), "ADD_DEADLINE", split)

    # MARK_DONE
    train_done = [
        "{sub} assignment ho gaya", "{sub} kar liya maine", "I finished {sub}",
        "Completed {sub} task", "Done with {sub}", "Registered for {hack}",
        "{sub} submit kar diya", "{sub} wala kaam khatam", "Stop reminders for {sub}",
        "{sub} reminder band kar do ho gaya",
    ]
    eval_done = [
        "Marked {sub} as complete", "Maine {sub} nipat liya hai",
        "Finished my {sub} work", "{hack} registration done ho gaya",
    ]
    for split, tpls, n in [("train", train_done, 140), ("eval", eval_done, 40)]:
        subs = DEADLINE_SUBJECTS + ["workout", "DSA practice", "OS notes"]
        for _ in range(n):
            push(rng.choice(tpls).format(sub=rng.choice(subs), hack=rng.choice(HACKATHONS)), "MARK_DONE", split)

    # SAVE_MEMORY (explicit + rich personal facts)
    facts_train = [
        "I prefer studying late at night", "Mujhe subah chai peena pasand hai",
        "Mera naam Arnav hai aur main BTech CSE 3rd year mein hoon",
        "My goal is to crack a summer software internship",
        "I focus best with 45 minute Pomodoro blocks",
        "Mujhe Android aur AI projects banana pasand hai",
        "Rahul is my hackathon teammate for backend",
        "Mera DBMS exam tough lag raha hai",
        "I usually wake up around 7 AM",
        "Mera favourite subject Machine Learning hai",
        "My target company is Google for internship",
        "Mujhe coffee se zyada adrak chai pasand hai",
        "Main roz raat 11 baje ke baad DSA solve karta hoon",
        "My hostel room number is 214",
        "My mentor advised me to focus on system design",
    ]
    facts_eval = [
        "I work out in the evening after 6 PM",
        "Mera laptop charger bag ke side pocket mein rehta hai",
        "Subah 8 se 11 mera best deep work time hai",
        "Mujhe short aur seedhe jawab pasand hain",
        "My viva for Computer Networks is in lab 3",
        "Mera dost Aman frontend developer hai",
    ]
    train_mem_tpls = [
        "Remember {mem}", "Remember that {mem}", "Remember this: {mem}",
        "Save this in memory: {mem}", "Isse memory mein save karo: {mem}",
        "Yaad rakhna {mem}", "Note kar lo {mem}", "Mere baare mein yaad rakho {mem}",
        "Keep a note: {mem}", "Bhoolna mat {mem}", "Store this fact: {mem}",
        "Save to memory: {mem}", "Ye baat note kar lo: {mem}",
    ]
    eval_mem_tpls = [
        "Keep in mind that {mem}", "Please remember that {mem}",
        "Yaad rakh lena {mem}", "Memory mein add kar do: {mem}",
    ]
    for split, tpls, facts in [("train", train_mem_tpls, facts_train), ("eval", eval_mem_tpls, facts_eval)]:
        for f in facts:
            for tpl in tpls:
                push(tpl.format(mem=f), "SAVE_MEMORY", split)

    # RECALL_MEMORY (diverse query forms)
    recall_topics_train = [
        "goal", "exam", "hackathon teammate", "study time", "chai preference",
        "hostel room", "internship", "favourite subject", "wake up time", "DBMS",
        "routine", "Android project", "mentor advice", "notes", "profile",
    ]
    recall_topics_eval = [
        "laptop charger", "deep work time", "workout schedule", "viva lab",
        "reply preference", "frontend friend", "saved memories",
    ]
    train_rec_tpls = [
        "What do you remember about my {t}", "Maine kya bataya tha {t} ke baare mein",
        "Do you remember my {t}", "Show memory about {t}", "Mera {t} kya tha",
        "Tell me what I saved about {t}", "Yaad hai mera {t}",
        "Recall what I told you about my {t}", "Check my saved notes for {t}",
        "Check memory for {t}", "What did I tell you earlier about my {t}",
    ]
    eval_rec_tpls = [
        "What did I share earlier about {t}", "Look up my memory for {t}",
        "Tumhe mere {t} ke baare mein kya yaad hai", "Maine apna {t} kya bataya tha",
    ]
    for split, tpls, topics in [("train", train_rec_tpls, recall_topics_train), ("eval", eval_rec_tpls, recall_topics_eval)]:
        for t in topics:
            for tpl in tpls:
                push(tpl.format(t=t), "RECALL_MEMORY", split)
    for p in ["What do you remember about me", "Show my memories", "Mere baare mein kya yaad hai", "Show saved notes"]:
        push(p, "RECALL_MEMORY", "train")
    for p in ["Tell me everything you know about me", "Recall my saved profile notes", "Tumhe mere baare mein kya kya yaad hai"]:
        push(p, "RECALL_MEMORY", "eval")

    # ASK_HABITS (pattern, habit, productivity introspection)
    habit_train_tpls = [
        "Meri {dim} kaisi hai", "What have you learned about my {dim}",
        "Show my {dim}", "Analyze my {dim}", "Mere {dim} ke baare mein batao",
        "How is my {dim} lately", "What patterns do you see in my {dim}",
        "Tumne mere {dim} se kya seekha", "What have you noticed about my {dim}",
        "Give insights on my {dim}", "Mera {dim} pattern kaisa chal raha hai",
    ]
    habit_eval_tpls = [
        "Tell me insights about my {dim}", "Summarize my {dim}",
        "Mere {dim} ka analysis do", "What did you learn from my {dim}",
    ]
    dims_train = [
        "working style", "productivity", "study habits", "snooze pattern",
        "task completion rate", "peak hours", "procrastination habits",
        "daily routine", "assignment behavior", "alarm habits", "aadatein",
        "kaam karne ka tareeka", "behavior patterns", "focus timing", "consistency",
        "procrastination triggers", "task patterns",
    ]
    dims_eval = [
        "task execution patterns", "study rhythm",
        "evening productivity", "completion speed", "missed reminder trends",
    ]
    for split, tpls, dims in [("train", habit_train_tpls, dims_train), ("eval", habit_eval_tpls, dims_eval)]:
        for d in dims:
            for tpl in tpls:
                push(tpl.format(dim=d), "ASK_HABITS", split)
    for p in [
        "Am I a morning person or night owl", "When am I most productive",
        "Main kab sabse zyada kaam karta hoon", "Do I usually finish tasks early or late",
        "Kis time main sabse zyada tasks complete karta hoon",
    ]:
        push(p, "ASK_HABITS", "train")
    for p in ["Do I usually finish tasks early or last minute", "Am I more productive at night or morning"]:
        push(p, "ASK_HABITS", "eval")

    # PLAN_SCHEDULE (day planning, priority, deadlines, hackathon worth-it)
    plan_train_tpls = [
        "Plan my {horizon}", "What should I {verb} {horizon}",
        "Aaj mujhe kya {verb_hi} chahiye", "Prioritize my {items} for {horizon}",
        "Show my upcoming {items}", "When are my {items}",
        "Mere {items} kab hain", "{items} ki list dikhao",
        "Help me schedule my {horizon}", "Organize my {items} for {horizon}",
        "Which {items} should I finish first", "Sabse pehle kaunsa {items} niptau",
        "What {items} are due soon", "Mere pending {items} batao",
    ]
    plan_eval_tpls = [
        "Which {items} should I tackle {horizon}", "Show pending {items} for {horizon}",
        "Suggest a plan for {horizon}", "List upcoming {items} due soon",
    ]
    for split, tpls in [("train", plan_train_tpls), ("eval", plan_eval_tpls)]:
        horizons = ["day", "evening", "study session", "morning", "weekend"] if split == "train" else ["today", "tonight", "next 2 hours"]
        items = ["tasks", "exams", "assignments", "deadlines", "hackathons"] if split == "train" else ["pending work", "upcoming tests", "reminders"]
        verbs = ["do next", "focus on", "finish first"] if split == "train" else ["work on now", "complete first"]
        verbs_hi = ["karna", "padhna", "niptana"] if split == "train" else ["complete karna", "start karna"]
        for h in horizons:
            for it in items:
                for tpl in tpls:
                    push(tpl.format(horizon=h, items=it, verb=rng.choice(verbs), verb_hi=rng.choice(verbs_hi)), "PLAN_SCHEDULE", split)
    for p in ["Should I join this hackathon", "Hackathon mein jaana chahiye kya", "Aaj ka sabse zaroori kaam kya hai"]:
        push(p, "PLAN_SCHEDULE", "train")
    for p in ["Is the hackathon worth it with my exams", "Abhi sabse pehle kaunsa task niptau"]:
        push(p, "PLAN_SCHEDULE", "eval")

    # NO_ACTION (negations, KB questions, small talk, style prefs, how-tos)
    neg_train = [
        "Don't set an alarm", "Do not open Spotify", "Alarm mat lagao", "Reminder mat banao",
        "Spotify mat kholo", "Do not delete my alarm", "Never set alarm at 4 AM",
        "WhatsApp mat kholna", "Cancel mat karo alarm", "Task mat add karo",
        "Do not create a reminder", "Please don't set an alarm at 6 AM", "YouTube mat kholna",
        "I might set an alarm tomorrow", "Maybe I will open Chrome later",
        "I am thinking about setting a reminder", "Kal main 7 baje uthunga",
        "Aaj main 10 baje soya tha", "Subah 6 baje uthna mushkil hota hai",
        "Do I already have an alarm at 7 AM", "How do I change an alarm",
    ]
    neg_eval = [
        "Please don't open WhatsApp right now", "Alarm mat set karna", "YouTube mat kholo",
        "Do not create a reminder for that", "Don't delete anything",
        "I might set an alarm later", "Kya mere paas pehle se alarm hai",
        "Aaj main 8 baje soya tha", "I will probably set a reminder later",
    ]
    small_train = [
        "Hi", "Hello", "Hey bro", "Namaste", "Kaise ho", "Kya kar rahe ho",
        "Thanks yaar", "Shukriya", "Good morning", "Good night", "Kya haal hai",
        "Call me sir", "Keep replies short", "Be more formal", "Mujhe sir bulao",
        "Reply in detail", "Use a friendly tone", "How do alarms work",
        "Can you explain how to set a reminder", "What is YouTube",
        "Calculator kya hota hai", "Kal main 6 baje uthunga", "I saw GTA 6 videos on YouTube",
    ]
    small_eval = [
        "Hey buddy what's up", "Dhanyavaad bhai", "Reply briefly please",
        "Kya haal chaal hain dost", "Be more casual", "How can I change my orb style",
        "Aaj main 8 baje soya tha", "I heard about CodeFest hackathon yesterday",
    ]
    for app in APPS[:10]:
        push(f"Don't open {app}", "NO_ACTION", "train")
        push(f"Do not launch {app}", "NO_ACTION", "train")
        push(f"{app} mat kholo", "NO_ACTION", "train")
        push(f"Please don't start {app}", "NO_ACTION", "train")
    for app in APPS[10:15]:
        push(f"Please don't open {app} right now", "NO_ACTION", "eval")
        push(f"{app} mat kholna yaar", "NO_ACTION", "eval")
    for p in neg_train + small_train + KB_QUESTIONS_TRAIN:
        push(p, "NO_ACTION", "train")
    for p in neg_eval + small_eval + KB_QUESTIONS_EVAL:
        push(p, "NO_ACTION", "eval")

    rng.shuffle(records)
    return records


def main() -> None:
    records = build_records()
    OUT_DATASET.write_text(
        "\n".join(json.dumps(r, ensure_ascii=False) for r in records) + "\n",
        encoding="utf-8",
    )
    train_n = sum(1 for r in records if r["split"] == "train")
    eval_n = sum(1 for r in records if r["split"] == "eval")
    print(f"Generated {len(records)} unique phrases -> train={train_n}, eval={eval_n} at {OUT_DATASET}")


if __name__ == "__main__":
    main()
