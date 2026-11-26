package dev.taskai.domain

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * Pure-Kotlin offline AI brain combining ML intent classification, continual RAG,
 * automatic memory extraction, behavioral pattern learning, and style-grounded responses.
 */
class OfflineBrain(
    val classifier: OfflineIntentClassifier? = null,
    val rag: HybridRagEngine = HybridRagEngine(),
    val behavior: BehaviorPatternEngine = BehaviorPatternEngine(),
) {
    data class LiveItem(
        val id: Long,
        val kind: String,
        val text: String,
        val due: Long?,
        val done: Boolean,
    )

    data class BrainResponse(
        val reply: String? = null,
        val plan: Plan? = null,
        val extractedMemories: List<MemoryExtractor.ExtractedFact> = emptyList(),
        val markDoneItem: LiveItem? = null,
        val openSheetCategory: String? = null,
        val meridiemDraft: String? = null,
        val handledIntent: String = "NO_ACTION",
    )

    private var lastUserMessage: String = ""
    private var lastPredictedIntent: String = "NO_ACTION"

    fun processChat(
        rawQuery: String,
        style: LocalStyle,
        liveItems: List<LiveItem>,
        installedAppLabels: List<Pair<String, String>> = emptyList(), // (label, packageName)
        now: ZonedDateTime = ZonedDateTime.now(),
    ): BrainResponse {
        val q = rawQuery.trim()
        if (q.isEmpty()) return BrainResponse(reply = "Bolo, kya help kar sakta hoon?")
        val nowMillis = now.toInstant().toEpochMilli()
        val aliases = rag.aliases()

        // 1. Continually observe message language, hour, and topics
        behavior.recordMessage(q, nowMillis, now.zone)
        val useHinglish = when (HinglishNormalizer.detectLanguage(q)) {
            "hi", "hinglish" -> true
            else -> behavior.preferredLanguage() == "hinglish" && q.length <= 16
        }

        // 2. Check for online user correction ("galat samjhe", "no I meant ...", "actually remind me")
        val correctionIntent = detectCorrectionFeedback(q)
        if (correctionIntent != null && lastUserMessage.isNotBlank()) {
            classifier?.learnCorrection(lastUserMessage, correctionIntent)
        }

        // 3. Automatic continual memory & alias extraction from conversation
        val memories = MemoryExtractor.extract(q, fromProfileSetup = false)
        memories.forEach { fact ->
            rag.learnEpisode(
                text = fact.note,
                kind = if (fact.aliasPair != null) "Alias" else "Fact",
                tags = fact.tags,
                nowMillis = nowMillis,
                salience = fact.salience,
                aliasPair = fact.aliasPair,
            )
        }

        // 4. Preprocess natural Hinglish time idioms before running slot parsers
        val timeNormalized = HinglishNormalizer.preprocessTimeIdiomsSafe(q)

        // 5. Predict intent using ML model (with online continual weights)
        val prediction = classifier?.predict(q, aliases)
        val mlIntent = prediction?.intent ?: "NO_ACTION"
        val mlConf = prediction?.confidence ?: 0.0

        lastUserMessage = q
        lastPredictedIntent = mlIntent

        // 6. Explicit memory recall ("mere baare mein kya yaad hai", "what did I say about goal", etc.)
        if (mlIntent == "RECALL_MEMORY" && mlConf >= 0.42 || isExplicitMemoryRecall(q)) {
            val recallReply = answerMemoryRecall(q, liveItems, style, useHinglish, nowMillis)
            return BrainResponse(
                reply = recallReply,
                extractedMemories = memories,
                handledIntent = "RECALL_MEMORY",
            )
        }

        // 7. Behavioral Habit & Pattern Introspection ("meri working style kaisi hai", "when am I productive")
        if ((mlIntent == "ASK_HABITS" && mlConf >= 0.45) || isExplicitHabitQuery(q)) {
            val report = behavior.buildHabitReport(useHinglish)
            return BrainResponse(
                reply = adaptLength(report, style),
                extractedMemories = memories,
                handledIntent = "ASK_HABITS",
            )
        }

        // 8. Explicit "Remember ..." / "Yaad rakhna ..." command
        if (mlIntent == "SAVE_MEMORY" && mlConf >= 0.55 && memories.isNotEmpty()) {
            val savedSummary = memories.joinToString("; ") { it.note }
            val msg = if (useHinglish) "Yaad rakh liya: $savedSummary" else "Got it, I'll remember: $savedSummary"
            return BrainResponse(
                reply = msg,
                extractedMemories = memories,
                handledIntent = "SAVE_MEMORY",
            )
        }

        // 9. Natural Hinglish/English conversational task creation if strict Planner didn't catch it
        if (mlIntent == "ADD_TASK" && mlConf >= 0.60) {
            extractTaskTitle(q)?.let { title ->
                return BrainResponse(
                    reply = if (useHinglish) "Naya task review ke liye ready hai." else "Review the proposed task.",
                    plan = Plan("Task", title),
                    extractedMemories = memories,
                    handledIntent = "ADD_TASK",
                )
            }
        }

        // 10. Planning / Schedule / Upcoming deadlines / Priority recommendation
        if ((mlIntent == "PLAN_SCHEDULE" && mlConf >= 0.48) || isPlanningQuery(q)) {
            val planReply = buildSmartScheduleReply(q, liveItems, style, useHinglish, now)
            return BrainResponse(
                reply = planReply,
                extractedMemories = memories,
                handledIntent = "PLAN_SCHEDULE",
            )
        }

        // 11. Fuzzy App launch fallback for voice/typo requests ("watsapp kholo", "open spotyfi")
        if (mlIntent == "OPEN_APP" && mlConf >= 0.55 && installedAppLabels.isNotEmpty()) {
            val requested = AppNames.requestedApp(timeNormalized) ?: q
            val best = installedAppLabels
                .map { (label, pkg) -> label to AppNames.fuzzyRank(label, pkg, requested) }
                .filter { it.second <= 3 }
                .minByOrNull { it.second }
            if (best != null) {
                return BrainResponse(
                    reply = if (useHinglish) "${best.first} open karne ke liye ready hai — confirm karo." else "Prepared to open ${best.first}. Review before continuing.",
                    plan = Plan("App", best.first),
                    extractedMemories = memories,
                    handledIntent = "OPEN_APP",
                )
            }
        }

        // 12. Smart reminder suggestion when user explicitly asks for reminder without an hour ("kal workout yaad dila dena")
        if (mlIntent == "SET_REMINDER" && mlConf >= 0.62 && hasReminderCue(q) && !hasExplicitClock(timeNormalized)) {
            val bestHour = behavior.suggestBestHour(SpokenReminder.kind)
            val suggestedTime = formatHour12(bestHour)
            val subject = extractReminderSubject(q)
            val reply = if (useHinglish) {
                "Kis time yaad dilaun? Tumhare pattern ke hisaab se $suggestedTime best rahega — jaise likho: \"Kal $suggestedTime $subject yaad dila do\"."
            } else {
                "What time should I remind you? Based on your pattern, $suggestedTime works well — try: \"Remind me tomorrow at $suggestedTime to $subject\"."
            }
            return BrainResponse(
                reply = reply,
                extractedMemories = memories,
                handledIntent = "SET_REMINDER",
            )
        }

        // 13. Continual RAG Knowledge + Personal Context Answer (ZERO LLM, 100% Grounded!)
        val liveDocs = buildLiveRagDocs(liveItems, now.zone)
        val hits = rag.retrieve(q, liveDocs, nowMillis, topK = 5)

        // Learn meaningful declarative statements into episodic store for future queries
        if (memories.isEmpty() && !q.endsWith('?') && q.split(' ').size >= 5 && mlIntent == "NO_ACTION") {
            rag.learnEpisode(q.take(240), "Episode", MemoryExtractor.keywordTags(q), nowMillis, salience = 0.75)
        }

        val composed = composeRagResponse(q, hits, style, useHinglish, memories)
        return BrainResponse(
            reply = composed,
            extractedMemories = memories,
            handledIntent = mlIntent,
        )
    }

    private fun answerMemoryRecall(
        query: String,
        liveItems: List<LiveItem>,
        style: LocalStyle,
        hinglish: Boolean,
        nowMillis: Long,
    ): String {
        val memNotes = liveItems.filter { it.kind == "Memory" || it.kind == "Profile" }
        val genericRecall = HinglishNormalizer.normalize(query) in setOf(
            "what do you remember about me", "show my memories", "mere baare mein kya yaad hai",
            "show saved notes", "tell me everything you know about me", "tumhe mere baare mein kya kya yaad hai",
            "recall my saved profile notes", "meri purani baatein dikhao",
        )
        if (genericRecall) {
            val limit = if (style.length == "short") 4 else 8
            val combined = memNotes.map { it.text }.distinct().takeLast(limit)
            if (combined.isEmpty() && rag.episodeCount() == 0) {
                return if (hinglish) "Abhi mere paas koi saved memory nahi hai. Mujhse apna goal, study timing, ya koi baat share karo — main apne aap yaad rakh lunga!"
                else "I don't have any saved notes yet. Share your goals, routines, or say \"Remember …\" and I'll learn them."
            }
            return if (hinglish) {
                "Mujhe tumhare baare mein yeh baatein yaad hain:\n" + combined.joinToString("\n") { "• ${it.take(220)}" }
            } else {
                "Here is what I remember about you:\n" + combined.joinToString("\n") { "• ${it.take(220)}" }
            }
        }

        val memDocs = memNotes.map { Triple("mem:${it.id}", it.text, null as Long?) }
        val hits = rag.retrieve(query, memDocs, nowMillis, topK = 4)
            .filter { it.source == "episode" || it.source == "live" }
            .filter { it.score >= 0.18 }
        if (hits.isEmpty()) {
            return if (hinglish) "Is topic par mujhe abhi koi purani memory nahi mili. Tum mujhe abhi bata sakte ho, main yaad rakh lunga!"
            else "I couldn't find a saved memory matching that topic yet. Tell me now and I'll remember it!"
        }
        val lines = hits.take(if (style.length == "short") 2 else 4).joinToString("\n") { "• ${it.text.take(220)}" }
        return if (hinglish) "Yeh dekho mujhe iske baare mein kya yaad hai:\n$lines"
        else "Here's what I found in your memory:\n$lines"
    }

    private fun buildSmartScheduleReply(
        query: String,
        liveItems: List<LiveItem>,
        style: LocalStyle,
        hinglish: Boolean,
        now: ZonedDateTime,
    ): String {
        val pending = liveItems.filter { !it.done && (it.kind in Deadlines.kinds || it.kind in setOf("Task", "Reminder", SpokenReminder.kind, AlertsKindAlias)) }
        if (pending.isEmpty()) {
            return if (hinglish) "Abhi tumhari list bilkul clear hai! Koi pending deadline ya task nahi hai — aaj apni skill/DSA ya rest par focus kar sakte ho."
            else "Your schedule is clear right now—no pending tasks or deadlines."
        }
        val plans = pending.map { it.id to Plan(it.kind, it.text.substringBefore('\n'), it.due) }
        val ranked = behavior.prioritizeItems(plans, now.toInstant().toEpochMilli(), now.zone)
        val (chrono, peaks) = behavior.chronotypeSummary()
        val limit = if (style.length == "short") 3 else 5
        val fmt = DateTimeFormatter.ofPattern("EEE, d MMM · h:mm a")
        val bullets = ranked.take(limit).mapIndexed { idx, r ->
            val dueStr = r.due?.let { Instant.ofEpochMilli(it).atZone(now.zone).format(fmt) } ?: "anytime"
            "${idx + 1}. [${r.kind}] ${r.title} ($dueStr — ${r.reason})"
        }.joinToString("\n")

        val peakText = formatHour12(peaks.firstOrNull() ?: 19)
        return if (hinglish) {
            "Tumhare $chrono pattern ke hisaab se (peak focus ~ $peakText) aaj ki top priorities:\n$bullets\n\nTip: Sabse pehle #1 niptao, phir 10 min break lena."
        } else {
            "Prioritized for your $chrono rhythm (peak around $peakText):\n$bullets\n\nTip: Knock out #1 first while energy is high."
        }
    }

    private fun composeRagResponse(
        query: String,
        hits: List<HybridRagEngine.RagCandidate>,
        style: LocalStyle,
        hinglish: Boolean,
        justLearned: List<MemoryExtractor.ExtractedFact>,
    ): String {
        val bestKb = hits.firstOrNull { it.source == "kb" && it.score >= 0.24 }
        val relevantMem = hits.firstOrNull { (it.source == "episode" || it.source == "live") && it.score >= 0.28 }
        val suffix = style.address.takeIf { it.isNotBlank() }?.let { ", $it" }.orEmpty()

        val core = if (bestKb != null) {
            if (hinglish) bestKb.hinglishText ?: bestKb.text else bestKb.enText ?: bestKb.text
        } else if (relevantMem != null) {
            if (hinglish) "Tumhare context se related yeh note mila: ${relevantMem.text}"
            else "From your saved context: ${relevantMem.text}"
        } else if (justLearned.isNotEmpty()) {
            val saved = justLearned.joinToString("; ") { it.note }
            if (hinglish) "Samajh gaya$suffix! Maine yeh baat yaad rakh li hai: $saved."
            else "Got it$suffix! I've remembered: $saved."
        } else {
            val (chrono, peaks) = behavior.chronotypeSummary()
            if (hinglish) {
                "Samajh gaya$suffix! Main tumhari chats aur kaam karne ke pattern ($chrono, peak ~${formatHour12(peaks.first())}) se lagatar seekh raha hoon. Tum mujhse study/coding topics pooch sakte ho, deadlines/alarms set karwa sakte ho, ya apni habits pooch sakte ho."
            } else {
                "Got it$suffix! I'm continually learning from our chats and your work rhythm ($chrono, peak ~${formatHour12(peaks.first())}). Ask me study/coding questions, manage tasks & alarms, or ask about your habits anytime."
            }
        }

        val withMemory = if (bestKb != null && relevantMem != null && style.length != "short") {
            val prefix = if (hinglish) "\n\nTumhare saved context se: " else "\n\nRelated note from your memory: "
            core + prefix + relevantMem.text.take(140)
        } else if (bestKb != null && justLearned.isNotEmpty() && style.length != "short") {
            val prefix = if (hinglish) "\n\n(Yaad rakh liya: " else "\n\n(Remembered: "
            "$core$prefix${justLearned.first().note.take(100)})"
        } else core

        return adaptLength(withMemory, style)
    }

    private fun adaptLength(text: String, style: LocalStyle): String {
        if (style.length == "short" && text.length > 220) {
            val cut = text.indexOf('.', 120).takeIf { it in 120..220 } ?: 210
            return text.substring(0, cut).trimEnd() + "."
        }
        return text
    }

    private fun buildLiveRagDocs(items: List<LiveItem>, zone: ZoneId): List<Triple<String, String, Long?>> {
        val fmt = DateTimeFormatter.ofPattern("d MMM h:mm a")
        return items.filter { it.kind != "You" && it.kind != "Assistant" }.takeLast(60).map { item ->
            val dueTxt = item.due?.let { " due " + Instant.ofEpochMilli(it).atZone(zone).format(fmt) }.orEmpty()
            val status = if (item.done) " [completed]" else ""
            Triple("${item.kind}:${item.id}", "${item.kind}: ${item.text}$dueTxt$status", item.due)
        }
    }

    private fun detectCorrectionFeedback(q: String): String? {
        val norm = HinglishNormalizer.normalize(q)
        if (!Regex("""\b(?:galat|wrong|nahi mera matlab|no i meant|actually|not that)\b""").containsMatchIn(norm)) return null
        return when {
            Regex("""\balarm\b""").containsMatchIn(norm) -> "SET_ALARM"
            Regex("""\b(?:remind|reminder|yaad dila)\b""").containsMatchIn(norm) -> "SET_REMINDER"
            Regex("""\b(?:task|todo)\b""").containsMatchIn(norm) -> "ADD_TASK"
            Regex("""\b(?:remember|memory|yaad rakh)\b""").containsMatchIn(norm) -> "SAVE_MEMORY"
            else -> "NO_ACTION"
        }
    }

    private fun isExplicitMemoryRecall(q: String): Boolean =
        Regex("""(?i)\b(?:remember about|my memories|mere baare mein kya yaad|kya yaad hai|maine kya bataya|show saved notes|what did i say about|recall my)\b""")
            .containsMatchIn(q)

    private fun isExplicitHabitQuery(q: String): Boolean =
        Regex("""(?i)\b(?:working style|meri habits|my habits|aadatein|what patterns|learned about me|kab productive|most productive|snooze pattern|kaam karne ka tareeka|behavior pattern)\b""")
            .containsMatchIn(q)

    private fun isPlanningQuery(q: String): Boolean =
        Regex("""(?i)\b(?:plan my day|plan my study|what should i do next|aaj kya karu|prioritize|upcoming deadlines|pending tasks|sabse zaroori kaam)\b""")
            .containsMatchIn(q)

    private fun extractTaskTitle(q: String): String? {
        val stripped = q.trim()
            .replace(Regex("""(?i)^(?:add (?:this to my )?tasks?|create (?:a )?task|save (?:a )?task(?: for)?|to ?do mein daal do|mera kaam add karo|task add kar do|naya task|ek task likh lo)\s*[:,-]?\s*"""), "")
            .trim()
        return stripped.takeIf { it.length in 2..200 && it.length < q.trim().length }
    }

    private fun hasReminderCue(q: String): Boolean =
        Regex("""(?i)\b(?:remind|reminder|yaad dila|yaad dilana)\b""").containsMatchIn(q)

    private fun hasExplicitClock(q: String): Boolean =
        Regex("""(?i)\b(?:\d{1,2}(?::\d{2})?\s*(?:am|pm|baje)|in \d+ (?:min|hour|day))\b""").containsMatchIn(q)

    private fun extractReminderSubject(q: String): String =
        q.replace(Regex("""(?i)\b(?:kal|aaj|parso|tomorrow|today|remind me|to|for|about|yaad dila do|yaad dilana|yaad dila dena|ka reminder|laga do|mujhe)\b"""), " ")
            .replace(Regex("""\s+"""), " ").trim().ifBlank { "study" }.take(60)

    private fun formatHour12(hour24: Int): String {
        val h = ((hour24 % 24) + 24) % 24
        return when {
            h == 0 -> "12 AM"
            h < 12 -> "$h AM"
            h == 12 -> "12 PM"
            else -> "${h - 12} PM"
        }
    }

    companion object {
        private const val AlertsKindAlias = "Voice alarm"
    }
}

internal fun HinglishNormalizer.preprocessTimeIdiomsSafe(raw: String): String = normalizeTimeIdioms(raw)
