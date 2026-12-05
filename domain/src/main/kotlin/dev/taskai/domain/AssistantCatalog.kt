package dev.taskai.domain

/**
 * Structured registry of all repetitive tasks, proactive voice reminders, and offline
 * assistant capabilities supported by TaskAI.
 */
object AssistantCatalog {
    data class CapabilityCategory(
        val id: String,
        val title: String,
        val summary: String,
        val examplesEn: List<String>,
        val examplesHi: List<String>,
    ) {
        fun allExamples(): List<String> = examplesEn + examplesHi
    }

    val categories: List<CapabilityCategory> = listOf(
        CapabilityCategory(
            id = "daily_recurring",
            title = "Daily Recurring Habits",
            summary = "Schedules daily spoken voice reminders that repeat every day at your exact wall-clock time and roll forward automatically when marked done.",
            examplesEn = listOf(
                "2:00 PM daily medicine",
                "Remind me every day at 8:00 AM for walk",
                "Daily 9:00 PM journal",
            ),
            examplesHi = listOf(
                "Roz 2 pm medicine",
                "Har roz subah 8 baje walk",
                "Rozana raat 10 baje revision yaad dila do",
            ),
        ),
        CapabilityCategory(
            id = "one_time_errands",
            title = "One-Time Errands",
            summary = "Captures quick bare time-and-task errands or natural spoken reminders without requiring rigid command prefixes.",
            examplesEn = listOf(
                "4:00 PM spiral binding",
                "Set reminder for courier pickup at 6 PM",
                "Remind me in 20 minutes to stretch",
            ),
            examplesHi = listOf(
                "Aaj shaam 5 baje courier pickup yaad dila do",
                "Kal 4 pm notebook print",
                "15 minute baad paani peene ka reminder laga do",
            ),
        ),
        CapabilityCategory(
            id = "advance_events",
            title = "Advance Multi-Day Events",
            summary = "Tracks exams, assignments, and hackathons with venue/location preserved and schedules advance voice alerts 10d, 5d, 2d, and 1d before the deadline.",
            examplesEn = listOf(
                "My GATE exam is 1 month away at IIT Delhi",
                "DBMS exam in 30 days at LH-1",
                "OS Exam 15/04/2026 9:30 AM | Main Hall",
            ),
            examplesHi = listOf(
                "Kal subah 7 baje mera DBMS exam hai in Room 204",
                "Assignment ek mahine baad submit karna hai",
                "Parso 10 am OS paper hai",
            ),
        ),
        CapabilityCategory(
            id = "voice_alarms_followups",
            title = "Voice Alarms & 5-Min Follow-Ups",
            summary = "Speaks reminders proactively with 3 quick options (Done · Thank you, Snooze 5 min, Pick time) and repeats every 5 minutes until completed or confirmed verbally.",
            examplesEn = listOf(
                "Set an alarm for tomorrow at 6:30 AM",
                "Done / Thank you (to complete an active reminder)",
                "Move alarm 20 minutes later",
            ),
            examplesHi = listOf(
                "Kal subah 6:30 baje alarm laga do",
                "Ho gaya / Le li / Band karo (active reminder stop karne ke liye)",
                "Usko 20 minute baad kar do",
            ),
        ),
        CapabilityCategory(
            id = "offline_ocr",
            title = "Offline OCR & Datesheets",
            summary = "Scans exam datesheets, timetables, and notices from photos or PDFs 100% on-device with zero cloud upload.",
            examplesEn = listOf(
                "Attach a datesheet photo to extract all exam dates",
                "Paste multi-line schedule: DBMS 12/03/2026 9am | Room 204",
            ),
            examplesHi = listOf(
                "Datesheet ki photo bhej kar saare exams save karo",
                "Text paste karo aur Aaj ka Brief mein schedule lock karo",
            ),
        ),
        CapabilityCategory(
            id = "app_launch_share",
            title = "App Launch & Share Capture",
            summary = "Opens installed apps with typo-tolerant Hinglish voice matching, searches YouTube, and captures deadlines shared from other apps.",
            examplesEn = listOf(
                "Open Spotify",
                "Search binary trees on YouTube",
                "Share a WhatsApp notice or screenshot directly to TaskAI",
            ),
            examplesHi = listOf(
                "WhatsApp kholo",
                "YouTube pe DBMS normalization search karo",
                "Screenshot share karke deadline auto-capture karo",
            ),
        ),
        CapabilityCategory(
            id = "local_memory_import",
            title = "Local Memory & Universal Import",
            summary = "Learns your name, goals, routines, aliases, and study habits locally in AES-256 encrypted storage, with a one-click Universal Memory Prompt for external AI summaries.",
            examplesEn = listOf(
                "Remember my goal is cracking GATE CS",
                "What do you remember about me?",
                "Use \"To get the prompt, click here\" to import ChatGPT/Gemini/Claude summaries",
            ),
            examplesHi = listOf(
                "Mera naam Priya hai aur DS matlab Data Structures",
                "Mere baare mein kya yaad hai?",
                "Meri working style aur habits kaisi hai?",
            ),
        ),
        CapabilityCategory(
            id = "offline_voice",
            title = "Low-Latency Offline Voice",
            summary = "Runs fast local voice conversations with instant barge-in interruption, clause-streamed Hinglish/English TTS, and zero cloud dependency.",
            examplesEn = listOf(
                "Tap Live voice conversation for hands-free local chat",
                "Interrupt anytime mid-sentence to steer the conversation",
            ),
            examplesHi = listOf(
                "Live voice mode mein seedha Hinglish ya English mein baat karo",
                "Bolte waqt beech mein rok kar naya sawal ya reminder bolo",
            ),
        ),
    )

    fun allSupportedExamples(): List<String> = categories.flatMap { it.allExamples() }
}
