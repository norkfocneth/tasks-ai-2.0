# TaskAI Supported Repetitive Tasks & Capability Catalog

TaskAI is a **100% free, 100% local, AES-256 encrypted** personal AI assistant supporting English, Hindi, and Hinglish voice and text workflows with zero cloud dependencies.

---

## 1. Daily Recurring Habits
Schedules daily spoken voice reminders anchored to your exact local wall-clock time (`HH:mm`). Marking a daily reminder **Done** (via button, notification, or voice) automatically advances it to the next future day.

- **English examples:**
  - `2:00 PM daily medicine`
  - `Remind me every day at 8:00 AM for walk`
  - `Daily 9:00 PM journal`
- **Hinglish / Hindi examples:**
  - `Roz 2 pm medicine`
  - `Har roz subah 8 baje walk`
  - `Rozana raat 10 baje revision yaad dila do`

## 2. One-Time Errands
Quickly schedules one-time spoken reminders from bare `<time> <task>` or `<task> <time>` phrases as well as natural reminder sentences, while safely ignoring questions, past-tense updates, and profile statements (e.g., *"I wake up at 7 am"*).

- **English examples:**
  - `4:00 PM spiral binding`
  - `Set reminder for courier pickup at 6 PM`
  - `Remind me in 20 minutes to stretch`
- **Hinglish / Hindi examples:**
  - `Aaj shaam 5 baje courier pickup yaad dila do`
  - `Kal 4 pm notebook print`
  - `15 minute baad paani peene ka reminder laga do`

## 3. Advance Multi-Day Events & Venues
Tracks exams, assignments, and hackathons with venue/location context preserved (`at <place>`, `in <room>`) and schedules advance spoken + notification alerts at **10 days, 5 days, 2 days, and 1 day** before (9:00 AM) as well as at the event time.

- **English examples:**
  - `My GATE exam is 1 month away at IIT Delhi`
  - `DBMS exam in 30 days at LH-1`
  - `OS Exam 15/04/2026 9:30 AM | Main Hall`
- **Hinglish / Hindi examples:**
  - `Kal subah 7 baje mera DBMS exam hai in Room 204`
  - `Assignment ek mahine baad submit karna hai`
  - `Parso 10 am OS paper hai`

## 4. Voice Alarms & 5-Minute Persistent Follow-Ups
At trigger time, TaskAI activates proactively, speaks the reminder aloud (skipping audio in Silent/DND mode; *Voice in Silent Mode* is marked **Coming Soon**), displays **3 quick response options** (*Done · Thank you*, *Snooze 5 min*, *Pick time*), and repeats every **5 minutes** until marked Done or confirmed verbally.

- **English examples:**
  - `Set an alarm for tomorrow at 6:30 AM`
  - `Done` / `Thank you` / `Thanks` (verbal completion)
  - `Move alarm 20 minutes later`
- **Hinglish / Hindi examples:**
  - `Kal subah 6:30 baje alarm laga do`
  - `Ho gaya` / `Kar liya` / `Le li` / `Band karo` (verbal completion)
  - `Usko 20 minute baad kar do`

## 5. Offline OCR & Datesheets
Extracts exam schedules, submission deadlines, and notices from photos or PDFs completely offline via on-device OCR and lets you review/save them into **Aaj ka Brief**.

- **Examples:**
  - Attach a datesheet photo to extract all exam dates
  - Paste multi-line schedule: `DBMS 12/03/2026 9am | Room 204`

## 6. App Launch & Share Capture
Launches installed apps with typo-tolerant fuzzy Hinglish matching, triggers in-app YouTube searches, and captures commitments from screenshots or messages shared to TaskAI.

- **English examples:**
  - `Open Spotify`
  - `Search binary trees on YouTube`
  - Share a message or screenshot directly to TaskAI
- **Hinglish / Hindi examples:**
  - `WhatsApp kholo`
  - `YouTube pe DBMS normalization search karo`

## 7. Encrypted Local Memory, Self-Learning & Universal Prompt Import
Automatically extracts your name, goals, preferences, personal aliases, and challenging subjects, adapts to your chronotype and reply style, and cleanly purges deleted memories from both storage and RAG vectors. Includes the built-in **"To get the prompt, click here"** Universal Memory Prompt generator for importing summaries from ChatGPT, Gemini, Claude, or other AI apps.

- **English examples:**
  - `Remember my goal is cracking GATE CS`
  - `What do you remember about me?`
  - Paste structured summaries (`Name:`, `Language & Style:`, `Studies/Work:`, `Goals:`, `Daily Routine:`, `Preferences:`, `Challenges:`)
- **Hinglish / Hindi examples:**
  - `Mera naam Priya hai aur DS matlab Data Structures`
  - `Mere baare mein kya yaad hai?`
  - `Meri working style aur habits kaisi hai?`

## 8. Low-Latency Offline Voice Conversation
Delivers fast local voice conversation using cached SVD + BM25 hybrid retrieval, KV-cache prefix reuse + token streaming, clause-by-clause TTS streaming, and immediate barge-in interruption.

- **Examples:**
  - Open **Live voice conversation** for hands-free Hinglish/English dialogue
  - Interrupt mid-response anytime without delay
