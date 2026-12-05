"""Build an extensive bilingual English/Hinglish offline RAG knowledge base for TaskAI."""
from __future__ import annotations

import json
from pathlib import Path

OUT_KB = Path(__file__).resolve().parents[2] / "app" / "src" / "main" / "assets" / "ai" / "rag_kb.json"

KB_CARDS = [
    # --- Study, Focus & Exam Mastery ---
    {
        "id": "kb_focus_procrastination",
        "topic": "procrastination_start",
        "tags": ["focus", "procrastination", "mann", "alas", "delay", "assignment", "start"],
        "queries": [
            "padhai mein mann nahi lag raha",
            "kaam start karne ka mann nahi hai",
            "how to stop procrastinating on assignments",
            "feeling lazy to study or code",
            "I keep delaying my work",
        ],
        "hinglish": "Jab kaam start karne ka mann na kare, toh 5-Minute Rule use karo: sirf 5 minute ke liye ek chhota step (jaise file kholna ya pehla question padhna) shuru karo. Momentum aate hi resistance toot jaata hai. Chaho toh main abhi 25 minute ka focus reminder laga doon?",
        "en": "Use the 5-Minute Rule: commit to just one tiny step for 5 minutes (open the file or solve one question). Once momentum starts, resistance drops. Want me to set a 25-minute focus reminder?",
        "offer": {"kind": "Spoken reminder", "title": "25-min focus sprint", "minutes": 25},
    },
    {
        "id": "kb_exam_last_day",
        "topic": "exam_cram_triage",
        "tags": ["exam", "revision", "1 day", "kal exam", "datesheet", "pariksha", "last minute"],
        "queries": [
            "kal exam hai jaldi kaise revise karu",
            "best way to revise DBMS or OS in one day",
            "how to study when exam is tomorrow",
            "last minute exam preparation tips",
            "syllabus bahut zyada hai kya karu",
        ],
        "hinglish": "Last-day revision mein poori book padhne ki galti mat karo: 1) Past year questions aur high-weightage units pehle nikalo, 2) Har topic ke 3 key points bina dekhe likho (Active Recall), 3) Sone se pehle 20 min sirf formulas/diagrams dekho — neend memory lock karti hai.",
        "en": "For last-day exam prep, skip cover-to-cover reading: 1) Prioritize high-weightage units and past papers, 2) Write 3 key takeaways per topic from memory (active recall), 3) Review formulas/diagrams briefly before sleeping so memory consolidates.",
    },
    {
        "id": "kb_active_recall",
        "topic": "active_recall_feynman",
        "tags": ["active recall", "feynman", "memory", "yaad", "study technique", "spaced repetition"],
        "queries": [
            "active recall kya hota hai",
            "padha hua yaad kaise rakhein",
            "what is Feynman technique and spaced repetition",
            "notes padhne ke baad bhool jaata hoon",
            "how to remember concepts longer",
        ],
        "hinglish": "Sirf notes baar-baar padhne se illusion of learning hota hai. Active Recall matlab book band karke khud se questions poochna, aur Feynman method se topic ko bilkul simple bhasha mein samjhana. Saath mein Day 1, Day 3, Day 7 par quick revision (Spaced Repetition) karo — yaad pakka ho jayega.",
        "en": "Re-reading creates an illusion of mastery. Active Recall means closing the book and testing yourself, while Feynman checks whether you can explain it simply. Pair both with spaced reviews on Days 1, 3, and 7.",
    },
    {
        "id": "kb_sleep_energy",
        "topic": "sleep_tiredness",
        "tags": ["neend", "sleep", "tired", "thak", "burnout", "break", "rest"],
        "queries": [
            "bahut neend aa rahi hai kya karu",
            "thak gaya hoon padhai nahi ho rahi",
            "should I sleep 6 hours or pull an all nighter before exam",
            "feeling sleepy and exhausted while studying",
            "burnout feel ho raha hai",
        ],
        "hinglish": "Agar aankhein band ho rahi hain toh 20 minute ka power nap + thanda paani best hai, lekin agar exam kal subah hai toh 5.5–6 ghante ki neend lena all-nighter se 10x better hota hai — bina neend ke brain recall block kar deta hai. Abhi 20 min nap ka alarm lagayein?",
        "en": "If you are crashing mid-session, a 20-minute power nap plus water beats forcing blurry reading. Before an exam, 6 hours of sleep outperforms an all-nighter because sleep is required for recall and focus.",
        "offer": {"kind": "Voice alarm", "title": "Power nap", "minutes": 20},
    },
    {
        "id": "kb_exam_stress",
        "topic": "stress_anxiety",
        "tags": ["stress", "tension", "anxiety", "nervous", "ghabrahat", "overwhelmed"],
        "queries": [
            "exam ki tension ho rahi hai",
            "I am feeling stressed and overwhelmed",
            "ghabrahat ho rahi hai kaise shaant rahu",
            "bahut pressure lag raha hai",
            "exam anxiety kaise kam karein",
        ],
        "hinglish": "Lamba saans lo (4 sec andar, 4 sec hold, 6 sec bahar — 4 baar). Stress tab badhta hai jab poora pahad ek saath dekhte ho. Aaj sirf agle ek ghante ka target fix karo aur baaki sab abhi side mein rakho. Chaho toh pending tasks mein se ek easy win chunte hain?",
        "en": "Try four slow cycles of 4-4-6 breathing. Overwhelm comes from staring at everything at once. Pick just one doable 30-minute win right now and ignore the rest until that block ends.",
    },
    {
        "id": "kb_pomodoro_deepwork",
        "topic": "pomodoro_focus",
        "tags": ["pomodoro", "focus", "phone", "distraction", "deep work", "concentrate"],
        "queries": [
            "how to use Pomodoro technique for coding or study",
            "phone distraction kaise rokein",
            "padhai pe dhyan kaise lagayein",
            "how to focus without checking my phone",
            "deep work session kaise karein",
        ],
        "hinglish": "Coding aur complex study ke liye 45/10 block (45 min deep work, 10 min bina phone walk/water break) 25/5 se better kaam karta hai. Phone dusre kone mein ya DND pe rakho, aur session shuru hone se pehle ek clear output define karo (jaise '2 SQL problems solve').",
        "en": "For coding and deep study, 45/10 blocks beat 25/5 because you stay in flow longer. Put your phone out of reach on DND and define one concrete output before starting each block.",
    },
    {
        "id": "kb_morning_vs_night",
        "topic": "chronotype_routine",
        "tags": ["morning", "night owl", "subah", "raat", "routine", "wake up", "chronotype"],
        "queries": [
            "subah padhna better hai ya raat ko",
            "night owl ke liye best study routine kya hai",
            "subah jaldi uthne ke tips batao",
            "how to stop snoozing morning alarms",
            "best time of day for hard study",
        ],
        "hinglish": "Best time woh nahi jo duniya bole, woh hai jab tumhara dimaag sabse sharp ho! Hard conceptual study/coding apni peak energy window mein rakho, aur low-energy hours mein notes formatting ya revision. Subah uthna ho toh alarm phone se 2 kadam door rakho aur uthte hi dhoop/paani lo.",
        "en": "Schedule hard problem-solving during your personal peak energy window rather than forcing someone else's clock. Save routine chores for low-energy hours. To stop snoozing morning alarms, keep the phone out of arm's reach and get bright light immediately.",
    },
    {
        "id": "kb_assignment_breakdown",
        "topic": "task_chunking",
        "tags": ["assignment", "project", "big task", "breakdown", "deadline", "planning"],
        "queries": [
            "bada assignment ya project kaise complete karu",
            "how to break down a huge task or syllabus",
            "deadline paas hai aur kaam bahut bacha hai",
            "overwhelmed by multiple deadlines",
        ],
        "hinglish": "Bade assignment ko 3 micro-milestones mein todo: 1) Setup + rough skeleton (20%), 2) Core logic / main answers (60%), 3) Formatting + proofread (20%). Deadline se kam se kam 24 ghante pehle 80% draft ready rakhne ka target rakho taaki last-minute panic na ho.",
        "en": "Split any large assignment into 3 milestones: 1) Skeleton & requirements (20%), 2) Core execution (60%), 3) Polish & verification (20%). Aim to hit 80% completion 24 hours before the deadline.",
    },
    {
        "id": "kb_viva_presentation",
        "topic": "viva_interview",
        "tags": ["viva", "presentation", "interview", "explain", "communication"],
        "queries": [
            "viva ya project presentation ki taiyari kaise karein",
            "how to explain my project in interview or viva",
            "viva mein questions ke jawab kaise dein",
        ],
        "hinglish": "Viva ya interview mein project 3 steps mein samjhao: Problem kya thi -> Architecture/Algorithm kya choose kiya aur KYUN -> Real edge case ya result kya aaya. Agar koi sawal na aaye toh guess mat karo, clearly batao ki tum is approach se debug/solve karoge.",
        "en": "Structure viva/interview explanations in 3 parts: Problem -> Architecture choice and trade-offs -> Concrete outcome/metrics. If stumped, reason aloud transparently instead of guessing.",
    },
    {
        "id": "kb_consistency_habit",
        "topic": "habit_loop",
        "tags": ["consistency", "habit", "aadat", "daily", "streak", "discipline"],
        "queries": [
            "daily study consistency kaise banaye rakhein",
            "how to build a daily coding or workout habit",
            "2 din padhta hoon phir streak toot jaati hai",
        ],
        "hinglish": "Streak bachane ka rule: 'Never miss twice'. Busy din par 100% session nahi ho paaye toh sirf 10 minute ka minimum version (1 DSA problem ya 1 page revision) kar lo — isse habit loop alive rehta hai aur Task AI ke pattern tracker mein bhi consistency dikhegi.",
        "en": "Follow the 'Never Miss Twice' rule: on hectic days, shrink the session to a 10-minute minimum (one problem or one page) instead of zero. Keeping the habit loop unbroken matters more than intensity.",
    },
    # --- CS Core Subjects & Quick Revision ---
    {
        "id": "kb_dbms_normalization",
        "topic": "dbms_normalization",
        "tags": ["dbms", "normalization", "1nf", "2nf", "3nf", "bcnf", "sql", "database"],
        "queries": [
            "DBMS normalization quick revision",
            "1NF 2NF 3NF BCNF mein kya difference hai",
            "explain database normalization for exam",
        ],
        "hinglish": "DBMS Normalization short cheat-sheet: 1NF = Atomic values, no repeating groups; 2NF = 1NF + no partial dependency (non-prime attribute depends on whole candidate key); 3NF = 2NF + no transitive dependency; BCNF = har determinant X->Y mein X superkey hona chahiye.",
        "en": "DBMS Normalization quick sheet: 1NF = atomic values; 2NF = no partial dependency on part of a composite key; 3NF = no transitive dependency (non-prime -> non-prime); BCNF = for every non-trivial FD X->Y, X must be a superkey.",
    },
    {
        "id": "kb_dbms_acid_index",
        "topic": "dbms_acid_transactions",
        "tags": ["dbms", "acid", "transaction", "indexing", "b tree", "b+ tree", "sql"],
        "queries": [
            "ACID properties in DBMS",
            "B tree vs B+ tree difference",
            "database transaction and indexing revision",
        ],
        "hinglish": "ACID = Atomicity (all or nothing), Consistency (valid state before & after), Isolation (concurrent transactions don't corrupt), Durability (committed data survives crash). B+ Tree mein saara data sirf leaf nodes par linked list mein hota hai — isliye range queries bahut fast hoti hain!",
        "en": "ACID: Atomicity (all-or-nothing), Consistency (preserves invariants), Isolation (concurrent safety), Durability (persisted after commit). In B+ Trees, all data pointers live in linked leaf nodes, making range scans fast.",
    },
    {
        "id": "kb_os_deadlock",
        "topic": "os_deadlock_scheduling",
        "tags": ["os", "operating system", "deadlock", "coffman", "scheduling", "semaphore", "mutex"],
        "queries": [
            "OS deadlock conditions kya hoti hain",
            "CPU scheduling algorithms OS revision",
            "mutex vs semaphore difference in OS",
        ],
        "hinglish": "Deadlock ke 4 Coffman conditions ek saath chahiye: 1) Mutual Exclusion, 2) Hold and Wait, 3) No Preemption, 4) Circular Wait. Mutex ek ownership lock hai (sirf lock lene wala thread unlock karega), jabki Semaphore ek signaling counter hai multiple threads/resources ke liye.",
        "en": "Deadlock requires all 4 Coffman conditions: Mutual Exclusion, Hold & Wait, No Preemption, and Circular Wait. A Mutex is an ownership-based binary lock; a Semaphore is a signaling counter coordinating access across threads.",
    },
    {
        "id": "kb_os_paging_thrashing",
        "topic": "os_memory_virtual",
        "tags": ["os", "paging", "segmentation", "thrashing", "virtual memory", "tlb", "cache"],
        "queries": [
            "paging vs segmentation OS",
            "what is thrashing and page fault",
            "virtual memory quick revision",
        ],
        "hinglish": "Paging memory ko fixed-size frames/pages mein todta hai (external fragmentation khatam, internal thoda rehta hai). Segmentation logical units (code, stack, heap) mein todta hai. Thrashing tab hota hai jab OS ka zyada time kaam karne ke bajaye page swapping mein lag jaata hai — Working Set Model isse rokta hai.",
        "en": "Paging splits memory into fixed-size pages (eliminates external fragmentation); Segmentation uses logical variable-sized segments. Thrashing occurs when excessive paging leaves little CPU time for actual execution.",
    },
    {
        "id": "kb_cn_osi_tcp",
        "topic": "cn_networking_basics",
        "tags": ["cn", "computer networks", "osi", "tcp", "udp", "http", "dns", "ip"],
        "queries": [
            "TCP vs UDP difference",
            "OSI 7 layers yaad karne ki trick",
            "HTTP vs HTTPS and DNS working",
        ],
        "hinglish": "OSI 7 Layers (neeche se upar): Physical -> Data Link -> Network -> Transport -> Session -> Presentation -> Application ('Please Do Not Throw Sausage Pizza Away'). TCP connection-oriented, reliable, ordered hai (3-way handshake); UDP connectionless aur fast hai (gaming, streaming, DNS).",
        "en": "OSI 7 Layers (bottom-up): Physical, Data Link, Network, Transport, Session, Presentation, Application. TCP is reliable, ordered, connection-oriented (3-way handshake); UDP is lightweight, connectionless, low-latency (streaming/DNS/gaming).",
    },
    {
        "id": "kb_oop_pillars",
        "topic": "oop_concepts",
        "tags": ["oop", "oops", "encapsulation", "inheritance", "polymorphism", "abstraction", "java", "kotlin"],
        "queries": [
            "4 pillars of OOP with examples",
            "compile time vs runtime polymorphism",
            "abstract class vs interface",
        ],
        "hinglish": "OOP ke 4 pillars: Encapsulation (data + methods bundle + access control), Abstraction (essential behaviour dikhana, details chhupana), Inheritance (reuse), Polymorphism (overloading = compile-time, overriding = runtime dynamic dispatch). Interface contract deta hai, abstract class shared state + partial implementation.",
        "en": "4 OOP pillars: Encapsulation (bundling & hiding state), Abstraction (exposing essential behavior), Inheritance (reuse), Polymorphism (overloading at compile-time, overriding via runtime dispatch).",
    },
    {
        "id": "kb_dsa_prep",
        "topic": "dsa_coding_roadmap",
        "tags": ["dsa", "coding", "internship", "placement", "leetcode", "interview", "programming"],
        "queries": [
            "DSA kaise start karu placement ke liye",
            "internship interview prep tips",
            "how to get better at coding interviews",
            "DSA aur development kaise balance karein",
            "best way to master LeetCode patterns",
        ],
        "hinglish": "Random 500 questions ratne se better hai 12 core patterns master karna: Two Pointers, Sliding Window, Binary Search, Recursion/Backtracking, Trees/BFS-DFS, Heap, aur 1D/2D DP. Roz 2 medium pattern problems + 1 real project commit internship aur placement dono strong rakhte hain.",
        "en": "Master the 12 core DSA patterns instead of random grinding: Two Pointers, Sliding Window, Binary Search, Backtracking, Trees/Graphs (BFS/DFS), Heaps, and DP. Pair 2 daily problems with real project commits.",
    },
    {
        "id": "kb_dsa_complexity",
        "topic": "dsa_complexity_cheatsheet",
        "tags": ["dsa", "time complexity", "big o", "sorting", "binary search", "dp", "graph"],
        "queries": [
            "time complexity of sorting algorithms",
            "when to use BFS vs DFS vs Dijkstra",
            "binary search edge cases and template",
        ],
        "hinglish": "Quick DSA rules: Unweighted shortest path = BFS; Weighted non-negative = Dijkstra O((V+E) log V); Cycle/Components/Topological sort = DFS/Kahn. Merge Sort hamesha O(n log n) stable hai; Quick Sort average O(n log n) in-place. Constraints n<=10^5 -> O(n log n), n<=10^3 -> O(n^2), n<=20 -> bitmask/backtracking.",
        "en": "Rule of thumb: BFS for unweighted shortest path, Dijkstra for non-negative weighted graphs, DFS/Kahn for topological sort. Constraints guide: n<=10^5 needs O(n log n) or O(n); n<=10^3 fits O(n^2); n<=20 suggests backtracking/bitmask DP.",
    },
    {
        "id": "kb_system_design",
        "topic": "system_design_basics",
        "tags": ["system design", "scaling", "cache", "redis", "load balancer", "sharding", "cap"],
        "queries": [
            "best way to learn system design",
            "CAP theorem aur caching kaise samjhein",
            "how to scale a backend from 1k to 1M users",
        ],
        "hinglish": "System Design 5 building blocks: Load Balancer (traffic split) -> Stateless App Servers -> Redis/CDN Cache (read speed) -> DB Read Replicas + Sharding (write scale) -> Message Queue (async heavy jobs). CAP Theorem: network partition aane par Consistency (CP) ya Availability (AP) mein se ek choose karna padta hai.",
        "en": "Core System Design blocks: Load Balancer -> Stateless Services -> Cache/CDN -> DB Replication & Sharding -> Async Queues. Under CAP Theorem, when a network partition happens, choose Consistency (CP) or Availability (AP).",
    },
    {
        "id": "kb_sql_queries",
        "topic": "sql_cheatsheet",
        "tags": ["sql", "join", "group by", "having", "window function", "dbms"],
        "queries": [
            "WHERE vs HAVING difference in SQL",
            "SQL joins explained simply",
            "second highest salary SQL query",
        ],
        "hinglish": "SQL Order of Execution: FROM -> JOIN -> WHERE -> GROUP BY -> HAVING -> SELECT -> ORDER BY -> LIMIT. Isliye `WHERE` group se pehle rows filter karta hai aur `HAVING` aggregate (`COUNT/SUM`) ke baad! 2nd highest salary ke liye `DENSE_RANK() OVER (ORDER BY salary DESC)` sabse clean hai.",
        "en": "SQL execution order: FROM -> JOIN -> WHERE -> GROUP BY -> HAVING -> SELECT -> ORDER BY -> LIMIT. `WHERE` filters raw rows; `HAVING` filters grouped aggregates. Use `DENSE_RANK()` for Nth highest queries.",
    },
    {
        "id": "kb_git_workflow",
        "topic": "git_commands",
        "tags": ["git", "github", "commit", "rebase", "merge", "branch"],
        "queries": [
            "git merge vs git rebase",
            "last commit undo kaise karein git mein",
            "useful git commands for projects",
        ],
        "hinglish": "`git merge` history preserve karke merge commit banata hai (shared branches ke liye safe); `git rebase` clean linear history banata hai (local feature branch ke liye best). Last commit undo karke changes rakhne ke liye `git reset --soft HEAD~1` use karo.",
        "en": "`git merge` preserves history (safe for shared branches); `git rebase` replays commits linearly (great for local cleanup). Use `git reset --soft HEAD~1` to undo the last commit while keeping staged changes.",
    },
    {
        "id": "kb_android_compose",
        "topic": "android_kotlin_dev",
        "tags": ["android", "kotlin", "compose", "viewmodel", "coroutines", "room"],
        "queries": [
            "Android Jetpack Compose best practices",
            "ViewModel StateFlow Room architecture",
            "Kotlin coroutines Dispatchers IO vs Default",
        ],
        "hinglish": "Clean Android Architecture: UI (Jetpack Compose stateless composables) <- StateFlow <- ViewModel <- Repository/Domain <- Room/DataStore. Disk/DB/Network ke liye `Dispatchers.IO`, aur heavy ML/vector math/CPU work ke liye `Dispatchers.Default` use karo taaki main thread 60/120fps smooth rahe!",
        "en": "Android clean flow: Stateless Compose UI <- StateFlow <- ViewModel <- Domain/Repository <- Room/DataStore. Use `Dispatchers.IO` for storage/network and `Dispatchers.Default` for CPU/ML math to keep frames smooth.",
    },
    # --- Hackathons, Startups & Career ---
    {
        "id": "kb_hackathon_playbook",
        "topic": "hackathon_strategy",
        "tags": ["hackathon", "devfolio", "pitch", "mvp", "team", "demo", "build"],
        "queries": [
            "hackathon mein jeetne ke tips do",
            "how to prepare for a 24 hour hackathon",
            "hackathon ka MVP aur pitch kaise banayein",
            "hackathon team mein kaam kaise baantein",
            "should I join hackathon during semester",
        ],
        "hinglish": "Hackathon jeetne ka formula: 1) Pehle 2 ghante mein problem + crisp 1-flow MVP lock karo (features kam, polish zyada), 2) Live working demo > 20 slides, 3) End ke 3 ghante sirf demo video, edge-case stability aur 2-min pitch rehearsal ke liye bachao. Exam date check karne ke liye 'Should I join hackathon' pooch sakte ho!",
        "en": "To win a hackathon: 1) Lock a single crisp user flow in the first 2 hours, 2) Prioritize a reliable live demo over bloated features, 3) Reserve the final 3 hours strictly for integration, demo recording, and a sharp 2-minute pitch.",
    },
    {
        "id": "kb_resume_projects",
        "topic": "resume_career",
        "tags": ["resume", "cv", "internship", "project", "ats", "github", "job"],
        "queries": [
            "tech resume mein projects kaise likhein",
            "how to make resume ATS friendly for SWE internship",
            "Android AI project ko resume mein kaise standout banayein",
        ],
        "hinglish": "Har project bullet mein XYZ formula lagao: 'Built [X] using [Tech] achieving [Measurable Y]'. Generic 'Todo App' ki jagah real engineering metrics likho — jaise 'Offline Hybrid RAG + ML intent router with <5ms inference and AES-GCM Keystore vault in Kotlin'.",
        "en": "Use the XYZ resume formula: 'Accomplished [X] as measured by [Y] by doing [Z]'. Highlight concrete engineering depth—latency, offline encryption, test coverage, and architectural trade-offs.",
    },
    # --- AI, RAG & TaskAI Offline System ---
    {
        "id": "kb_rag_explained",
        "topic": "rag_ai_architecture",
        "tags": ["ai", "ml", "rag", "embeddings", "bm25", "offline ai", "vector"],
        "queries": [
            "RAG kya hota hai aur kaise kaam karta hai",
            "how does offline AI work without LLM",
            "what is hybrid RAG and continual learning",
            "how does Task AI work offline without API key",
        ],
        "hinglish": "Offline Hybrid RAG mein 3 cheezein saath kaam karti hain: 1) Dense Neural Semantic Vectors (MiniLM/SVD) jo matlab samajhte hain, 2) Hinglish-expanded BM25 jo exact words pakadta hai, aur 3) Continual Episodic + Behavioral Memory jo tumhari baaton aur task timings se khud seekhti rehti hai — bina kisi cloud LLM ya API key ke!",
        "en": "Offline Hybrid RAG combines Dense Semantic Embeddings (for meaning), Hinglish-expanded BM25 (for exact terms), and a Continual Episodic + Behavioral Memory layer that adapts from every chat and task outcome—100% locally without any cloud LLM or API key.",
    },
    {
        "id": "kb_taskai_capabilities",
        "topic": "app_capabilities",
        "tags": ["taskai", "help", "features", "offline", "alarm", "reminder", "datesheet", "memory", "habits"],
        "queries": [
            "tum kya kya kar sakte ho offline",
            "what can Task AI do without internet or API key",
            "how do alarms and reminders work here",
            "how do you learn my patterns and memories",
            "offline datesheet kaise scan karein",
        ],
        "hinglish": "Main bina internet aur bina API key ke yeh sab kar sakta hoon: 1) Hinglish/Hindi/English mein Alarms, Spoken Reminders, Tasks aur Fuzzy App Launches, 2) Photo/PDF datesheet se offline OCR deadlines nikalna, 3) Tumhari baaton se facts aur preferences automatic yaad rakhna (Continual RAG), aur 4) Tumhare complete/snooze timings se tumhari working habits seekhna!",
        "en": "Completely offline with no API key, I can: 1) Handle alarms, spoken reminders, tasks, and fuzzy app launches across English/Hinglish/Hindi, 2) Extract deadlines from photos/PDFs via offline OCR, 3) Continually learn facts and preferences from your chats via local RAG, and 4) Track your productivity patterns and peak hours.",
    },
    # --- Health, Daily Routine & Conversational Support ---
    {
        "id": "kb_hydration_health",
        "topic": "health_habits",
        "tags": ["water", "paani", "eyes", "health", "workout", "posture", "break"],
        "queries": [
            "coding karte waqt aankhein dard ho rahi hain",
            "daily health habits for students and developers",
            "screen fatigue kaise kam karein",
            "workout aur padhai kaise manage karein",
        ],
        "hinglish": "20-20-20 rule follow karo: har 20 minute mein 20 feet door 20 second dekho. Coding/study ke saath 20-30 min brisk workout ya walk mood aur working memory dono boost karti hai — aur roz paani ke liye ek recurring reminder set rakhna helpful rehta hai.",
        "en": "Follow the 20-20-20 eye rule every 20 minutes, keep water beside your desk, and fit 20-30 minutes of movement daily—it directly sharpens working memory and mood.",
    },
    {
        "id": "kb_low_mood_encouragement",
        "topic": "motivation_support",
        "tags": ["demotivated", "sad", "udass", "fail", "back", "stuck", "confused", "lost"],
        "queries": [
            "bahut demotivated feel ho raha hai",
            "I feel stuck and nothing is working",
            "kuch samajh nahi aa raha kya karu life mein",
            "aaj bilkul mood kharab hai",
        ],
        "hinglish": "Koi baat nahi — har builder aur student ke slow days aate hain. Aaj khud ko judge mat karo; bas ek chhota kaam (10 min walk, desk saaf karna, ya ek simple task tick karna) complete karo. Chaho toh apni pending list mein se sabse chhota kaam nikal ke dein?",
        "en": "Slow or overwhelming days happen to every builder and student. Don't judge your whole trajectory from one tired day—pick one tiny 10-minute reset win right now. Want me to pick the easiest pending item for you?",
    },
]


def main() -> None:
    OUT_KB.parent.mkdir(parents=True, exist_ok=True)
    OUT_KB.write_text(json.dumps(KB_CARDS, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"Wrote {len(KB_CARDS)} curated RAG KB cards to {OUT_KB}")


if __name__ == "__main__":
    main()
