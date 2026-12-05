package dev.taskai.domain

import java.util.Locale

/**
 * Multi-turn conversational state tracker for human-like continuity across turns and app restarts:
 * tracks active subject/topic, 8-turn sliding conversation history, AI's last follow-up question,
 * daily episodic mood/topic summaries, actionable offers, and non-repeating phrasing rotation.
 */
class DialogueState {
    data class Offer(
        val kind: String,
        val title: String,
        val minutes: Int,
    )

    data class SlotDraft(
        val intentKind: String, // "Exam", "Assignment", "Hackathon", "Voice alarm", "Spoken reminder"
        var subject: String? = null,
        var dateIso: String? = null, // yyyy-MM-dd
        var dayLabel: String? = null,
        var hour24: Int? = null,
        var minute: Int? = null,
        var awaitingSlot: String, // "SUBJECT", "DATE", "TIME", "PERIOD"
        var pendingHour12: Int? = null,
        var venue: String? = null,
    )

    data class TurnRecord(
        val role: String, // "user" or "assistant"
        val text: String,
        val intent: String,
        val mood: String,
        val ts: Long,
    )

    data class DailyEpisode(
        val date: String,
        val topics: MutableList<String> = mutableListOf(),
        val moodCounts: MutableMap<String, Int> = linkedMapOf(),
        var interactions: Int = 0,
    )

    sealed interface OfferDecision {
        data class Accepted(val offer: Offer) : OfferDecision
        data object Declined : OfferDecision
        data object Unrelated : OfferDecision
    }

    var activeTopic: String = ""
        private set
    var pendingOffer: Offer? = null
        private set
    var lastAiQuestionIntent: String = ""
        private set
    var lastProactiveDate: String = ""
        private set
    var activeSlotDraft: SlotDraft? = null
        private set

    private val recentVariantKeys = ArrayDeque<String>()
    private val recentTurns = ArrayDeque<TurnRecord>()
    private val recentTopics = ArrayDeque<String>()
    private val dailyEpisodes = ArrayDeque<DailyEpisode>()

    private val affirmative = Regex(
        """(?i)^(?:haan|ha|han|hn|yes|yep|yeah|yup|sure|ok|okay|thik hai|theek hai|kar do|kr do|laga do|laga de|chalo|bilkul|zaroor|please do|do it|set it|haan kar do|haan laga do|yes please)[.!। ]*$"""
    )
    private val negative = Regex(
        """(?i)^(?:nahi|nahin|na|no|nope|mat|rehne do|chhodo|skip|not now|baad mein|no thanks)[.!। ]*$"""
    )
    private val pronounCue = Regex(
        """(?i)\b(?:uske|iske|uska|iska|usko|isko|usse|isse|it|that|this topic|is subject|is exam)\b"""
    )
    private val topicHints = listOf(
        "dbms", "operating system", "os", "computer networks", "cn", "dsa", "sql",
        "system design", "oop", "oops", "git", "android", "kotlin", "compose",
        "hackathon", "workout", "gym", "internship", "placement", "viva", "assignment", "exam",
        "physics", "maths", "chemistry", "java", "python", "react",
    )

    fun evaluateOfferReply(rawQuery: String): OfferDecision {
        val offer = pendingOffer ?: return OfferDecision.Unrelated
        val q = rawQuery.trim()
        return when {
            affirmative.matches(q) -> {
                pendingOffer = null
                OfferDecision.Accepted(offer)
            }
            negative.matches(q) -> {
                pendingOffer = null
                OfferDecision.Declined
            }
            else -> {
                pendingOffer = null
                OfferDecision.Unrelated
            }
        }
    }

    fun offerAction(offer: Offer?) {
        pendingOffer = offer
    }

    fun setLastQuestion(intent: String?) {
        lastAiQuestionIntent = intent.orEmpty()
    }

    fun updateSlotDraft(draft: SlotDraft?) {
        activeSlotDraft = draft
    }

    fun consumeLastQuestion(): String {
        val current = lastAiQuestionIntent
        lastAiQuestionIntent = ""
        return current
    }

    fun markProactiveShown(dateStr: String) {
        lastProactiveDate = dateStr
    }

    /** Resolves conversational pronouns to the active topic when the topic isn't repeated. */
    fun resolveAnaphora(rawQuery: String): String {
        val q = rawQuery.trim()
        if (activeTopic.isBlank() || !pronounCue.containsMatchIn(q)) return q
        val normQ = HinglishNormalizer.normalize(q)
        if (HinglishNormalizer.normalize(activeTopic) in normQ) return q
        return "$q $activeTopic"
    }

    fun observeTopic(rawQuery: String) {
        val norm = HinglishNormalizer.normalize(rawQuery)
        val matched = topicHints.firstOrNull { Regex("""\b${Regex.escape(it)}\b""").containsMatchIn(norm) }
        if (matched != null) {
            val formatted = matched.uppercase(Locale.ROOT).takeIf { it.length <= 4 }
                ?: matched.replaceFirstChar { it.uppercase(Locale.ROOT) }
            activeTopic = formatted
            recentTopics.remove(formatted)
            recentTopics.addLast(formatted)
            if (recentTopics.size > 6) recentTopics.removeFirst()
        }
    }

    fun topicHistory(): List<String> = recentTopics.toList()

    @Synchronized
    fun recordTurn(role: String, text: String, intent: String, mood: String, ts: Long) {
        val clean = text.trim().take(280)
        if (clean.isEmpty()) return
        recentTurns.addLast(TurnRecord(role, clean, intent, mood, ts))
        while (recentTurns.size > 8) recentTurns.removeFirst()
    }

    @Synchronized
    fun replaceLastAssistantTurn(text: String, intent: String, mood: String, ts: Long) {
        val clean = text.trim().take(280)
        if (clean.isEmpty()) return
        val idx = recentTurns.indexOfLast { it.role == "assistant" }
        val record = TurnRecord("assistant", clean, intent, mood, ts)
        if (idx >= 0) {
            recentTurns[idx] = record
        } else {
            recordTurn("assistant", clean, intent, mood, ts)
        }
    }

    fun turns(): List<TurnRecord> = recentTurns.toList()

    fun recordDailyActivity(dateStr: String, mood: String) {
        val existing = dailyEpisodes.firstOrNull { it.date == dateStr }
        val episode = existing ?: DailyEpisode(date = dateStr).also {
            dailyEpisodes.addLast(it)
            while (dailyEpisodes.size > 14) dailyEpisodes.removeFirst()
        }
        episode.interactions++
        if (mood.isNotBlank() && mood != "CASUAL_BANTER") {
            episode.moodCounts[mood] = (episode.moodCounts[mood] ?: 0) + 1
        }
        if (activeTopic.isNotBlank() && activeTopic !in episode.topics) {
            episode.topics.add(activeTopic)
            if (episode.topics.size > 6) episode.topics.removeAt(0)
        }
    }

    fun previousDayEpisode(todayDateStr: String): DailyEpisode? =
        dailyEpisodes.lastOrNull { it.date != todayDateStr && it.topics.isNotEmpty() }

    fun weeklyEpisodesSummary(hinglish: Boolean): String {
        val activeDays = dailyEpisodes.toList().takeLast(5)
        if (activeDays.isEmpty()) {
            return if (hinglish) "Abhi tak pichhle dino ka conversation history record nahi hua hai. Roz baat karo, main tumhara timeline track rakhunga!"
            else "No multi-day conversation history recorded yet—chat with me daily and I'll track your progress!"
        }
        val lines = activeDays.joinToString("\n") { ep ->
            val topMood = ep.moodCounts.maxByOrNull { it.value }?.key?.lowercase()?.replace('_', ' ') ?: "balanced"
            val topics = ep.topics.joinToString(", ").ifBlank { "general chat" }
            "• ${ep.date}: $topics · vibe: $topMood (${ep.interactions} chats)"
        }
        return if (hinglish) "Tumhari recent daily timeline:\n$lines"
        else "Your recent daily summary:\n$lines"
    }

    /** Picks a non-repeating natural phrasing variant for a given card ID. */
    fun pickVariant(cardId: String, variants: List<String>): String {
        if (variants.isEmpty()) return ""
        val chosenIdx = variants.indices.firstOrNull { idx -> "$cardId:$idx" !in recentVariantKeys }
            ?: (recentVariantKeys.size % variants.size)
        val key = "$cardId:$chosenIdx"
        recentVariantKeys.remove(key)
        recentVariantKeys.addLast(key)
        if (recentVariantKeys.size > 20) recentVariantKeys.removeFirst()
        return variants[chosenIdx]
    }

    @Synchronized
    fun exportJson(): String = MiniJson.stringify(
        mapOf(
            "activeTopic" to activeTopic,
            "lastQuestion" to lastAiQuestionIntent,
            "lastProactiveDate" to lastProactiveDate,
            "slotDraft" to activeSlotDraft?.let { s ->
                mapOf(
                    "intentKind" to s.intentKind,
                    "subject" to s.subject,
                    "dateIso" to s.dateIso,
                    "dayLabel" to s.dayLabel,
                    "hour24" to s.hour24,
                    "minute" to s.minute,
                    "awaitingSlot" to s.awaitingSlot,
                    "pendingHour12" to s.pendingHour12,
                    "venue" to s.venue,
                )
            },
            "recentTopics" to recentTopics.toList(),
            "recentVariants" to recentVariantKeys.toList(),
            "turns" to recentTurns.map {
                mapOf("role" to it.role, "text" to it.text, "intent" to it.intent, "mood" to it.mood, "ts" to it.ts)
            },
            "episodes" to dailyEpisodes.map {
                mapOf(
                    "date" to it.date,
                    "topics" to it.topics.toList(),
                    "moods" to it.moodCounts,
                    "interactions" to it.interactions,
                )
            },
        )
    )

    @Synchronized
    fun importJson(json: String) {
        if (json.isBlank()) return
        runCatching {
            val o = MiniJson.parse(json).asObj()
            activeTopic = o["activeTopic"].asStr()
            lastAiQuestionIntent = o["lastQuestion"].asStr()
            lastProactiveDate = o["lastProactiveDate"].asStr()
            val sd = o["slotDraft"]?.asObj()
            activeSlotDraft = if (sd != null && sd["intentKind"].asStr().isNotBlank()) {
                SlotDraft(
                    intentKind = sd["intentKind"].asStr(),
                    subject = sd["subject"].asStr().takeIf { it.isNotBlank() },
                    dateIso = sd["dateIso"].asStr().takeIf { it.isNotBlank() },
                    dayLabel = sd["dayLabel"].asStr().takeIf { it.isNotBlank() },
                    hour24 = sd["hour24"]?.asInt(),
                    minute = sd["minute"]?.asInt(),
                    awaitingSlot = sd["awaitingSlot"].asStr("TIME"),
                    pendingHour12 = sd["pendingHour12"]?.asInt(),
                    venue = sd["venue"].asStr().takeIf { it.isNotBlank() },
                )
            } else null
            recentTopics.clear()
            o["recentTopics"].asArr().forEach { recentTopics.addLast(it.asStr()) }
            recentVariantKeys.clear()
            o["recentVariants"].asArr().forEach { recentVariantKeys.addLast(it.asStr()) }
            recentTurns.clear()
            o["turns"].asArr().forEach { raw ->
                val t = raw.asObj()
                recentTurns.addLast(
                    TurnRecord(t["role"].asStr(), t["text"].asStr(), t["intent"].asStr("NO_ACTION"), t["mood"].asStr("NEUTRAL"), t["ts"].asLong())
                )
            }
            dailyEpisodes.clear()
            o["episodes"].asArr().forEach { raw ->
                val e = raw.asObj()
                val moods = LinkedHashMap<String, Int>()
                e["moods"].asObj().forEach { (k, v) -> moods[k] = v.asInt() }
                dailyEpisodes.addLast(
                    DailyEpisode(
                        date = e["date"].asStr(),
                        topics = e["topics"].asArr().map { it.asStr() }.toMutableList(),
                        moodCounts = moods,
                        interactions = e["interactions"].asInt(),
                    )
                )
            }
        }
    }
}
