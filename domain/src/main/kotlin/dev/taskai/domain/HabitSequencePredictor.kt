package dev.taskai.domain

import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/**
 * Engine 2: Lightweight Temporal Pattern & Markov Sequence Predictor for Jarvis recommendations.
 * Learns (DayType x TimeSlot x Mood -> Next Action/Topic) and action transitions cleanly offline.
 */
class HabitSequencePredictor {
    data class Prediction(
        val headline: String,
        val suggestedTitle: String? = null,
        val suggestedKind: String? = null,
        val suggestedMinutes: Int? = null,
    )

    private val slotTopicCounts = LinkedHashMap<String, MutableMap<String, Int>>() // "WEEKDAY_EVENING" -> topic -> count
    private val slotActionCounts = LinkedHashMap<String, MutableMap<String, Int>>() // "WEEKEND_MORNING" -> intent -> count
    private val transitions = LinkedHashMap<String, MutableMap<String, Int>>() // prevIntent -> nextIntent -> count
    private var lastAction: String = ""
    private var lastLateNightStudyAt: Long = 0L

    fun timeBucket(zdt: ZonedDateTime): String = when (zdt.hour) {
        in 5..11 -> "MORNING"
        in 12..16 -> "AFTERNOON"
        in 17..21 -> "EVENING"
        else -> "LATE_NIGHT"
    }

    private fun slotKey(zdt: ZonedDateTime): String {
        val dayType = if (zdt.dayOfWeek == DayOfWeek.SATURDAY || zdt.dayOfWeek == DayOfWeek.SUNDAY) "WEEKEND" else "WEEKDAY"
        return "${dayType}_${timeBucket(zdt)}"
    }

    @Synchronized
    fun observeTurn(
        intent: String,
        topic: String?,
        nowMillis: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ) {
        val zdt = Instant.ofEpochMilli(nowMillis).atZone(zone)
        val sk = slotKey(zdt)

        val actMap = slotActionCounts.getOrPut(sk) { linkedMapOf() }
        actMap[intent] = (actMap[intent] ?: 0) + 1

        if (lastAction.isNotBlank() && intent != "NO_ACTION") {
            val txMap = transitions.getOrPut(lastAction) { linkedMapOf() }
            txMap[intent] = (txMap[intent] ?: 0) + 1
        }
        if (intent != "NO_ACTION") lastAction = intent

        val cleanTopic = topic?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.length >= 3 }
        if (cleanTopic != null) {
            val tMap = slotTopicCounts.getOrPut(sk) { linkedMapOf() }
            tMap[cleanTopic] = (tMap[cleanTopic] ?: 0) + 1
        }

        val bucket = timeBucket(zdt)
        if (bucket == "LATE_NIGHT" || zdt.hour >= 22) {
            val isStudyWork = intent in setOf("PLAN_SCHEDULE", "ADD_DEADLINE", "ASK_HABITS") ||
                (cleanTopic != null && cleanTopic in setOf("dbms", "os", "dsa", "exam", "study", "assignment", "coding", "project"))
            if (isStudyWork) {
                lastLateNightStudyAt = nowMillis
            }
        }
    }

    @Synchronized
    fun topTopicForCurrentSlot(zdt: ZonedDateTime): Pair<String, Int>? {
        val exact = slotTopicCounts[slotKey(zdt)]
        val hit = exact?.entries?.maxByOrNull { it.value }?.takeIf { it.value >= 2 }
        if (hit != null) return hit.key to hit.value
        val bucket = timeBucket(zdt)
        return slotTopicCounts.entries
            .filter { it.key.endsWith("_$bucket") }
            .flatMap { it.value.entries }
            .groupBy({ it.key }, { it.value })
            .mapValues { it.value.sum() }
            .entries
            .maxByOrNull { it.value }
            ?.takeIf { it.value >= 2 }
            ?.let { it.key to it.value }
    }

    @Synchronized
    fun predictNext(
        liveItems: List<OfflineBrain.LiveItem>,
        metrics: PersonalMetricGraph,
        hinglish: Boolean,
        now: ZonedDateTime,
        nameSuffix: String,
    ): Prediction? {
        val nowMs = now.toInstant().toEpochMilli()

        // 1. Morning exam + recent late-night study guard
        val soonExam = liveItems.firstOrNull {
            !it.done && it.kind == "Exam" && it.due != null && (it.due - nowMs) in 1_800_000L..57_600_000L
        }
        val studiedLateRecently = lastLateNightStudyAt > 0L && (nowMs - lastLateNightStudyAt) in 0L..50_400_000L
        if (soonExam != null && studiedLateRecently) {
            val title = soonExam.text.substringBefore('\n')
            val msg = if (hinglish) {
                "Aaj tumhara **$title** hai aur kal raat tumne late tak padhai ki thi$nameSuffix — subah naya chapter mat kholna, sirf 15 min key points revise karo."
            } else {
                "Your **$title** is coming up and you studied late last night$nameSuffix—skip new chapters now and skim key points for 15 min."
            }
            return Prediction(msg, "Quick key-point revision ($title)", SpokenReminder.kind, 15)
        }

        // 2. Project resume cursor around user's active afternoon/evening habit
        val bucket = timeBucket(now)
        if (metrics.activeProjectCursor.isNotBlank() && bucket in setOf("AFTERNOON", "EVENING")) {
            val msg = if (hinglish) {
                "Is waqt tum aksar kaam resume karte ho$nameSuffix — **${metrics.activeProjectName}** mein **${metrics.activeProjectCursor}** se start karein?"
            } else {
                "You usually build momentum around now$nameSuffix—pick up **${metrics.activeProjectName}** at **${metrics.activeProjectCursor}**?"
            }
            return Prediction(msg, "Resume ${metrics.activeProjectName}", SpokenReminder.kind, 20)
        }

        // 3. Learned TimeSlot recurring topic nudge
        val frequentTopic = topTopicForCurrentSlot(now)
        if (frequentTopic != null) {
            val topicLabel = frequentTopic.first.replaceFirstChar { it.uppercase(Locale.ROOT) }
            val slotNice = when (bucket) {
                "MORNING" -> if (hinglish) "subah" else "this morning"
                "AFTERNOON" -> if (hinglish) "dopahar" else "this afternoon"
                "EVENING" -> if (hinglish) "shaam" else "this evening"
                else -> if (hinglish) "raat" else "tonight"
            }
            val msg = if (hinglish) {
                "Pattern check$nameSuffix: $slotNice ko tum aksar **$topicLabel** par kaam karte ho (${frequentTopic.second}x). Aaj bhi wahin se shuru karein?"
            } else {
                "Pattern check$nameSuffix: you frequently tackle **$topicLabel** $slotNice (${frequentTopic.second}x). Jump back in now?"
            }
            return Prediction(msg, "Work on $topicLabel", SpokenReminder.kind, 15)
        }
        return null
    }

    @Synchronized
    fun toJson(): String = MiniJson.stringify(
        mapOf(
            "slotTopics" to slotTopicCounts,
            "slotActions" to slotActionCounts,
            "transitions" to transitions,
            "lastAction" to lastAction,
            "lateStudyTs" to lastLateNightStudyAt,
        )
    )

    @Synchronized
    fun loadJson(json: String) {
        if (json.isBlank()) return
        runCatching {
            val root = MiniJson.parse(json).asObj()
            lastAction = root["lastAction"].asStr("")
            lastLateNightStudyAt = root["lateStudyTs"].asLong(0L)
            loadNestedCounts(root["slotTopics"].asObj(), slotTopicCounts)
            loadNestedCounts(root["slotActions"].asObj(), slotActionCounts)
            loadNestedCounts(root["transitions"].asObj(), transitions)
        }
    }

    private fun loadNestedCounts(
        src: Map<String, Any?>,
        dst: LinkedHashMap<String, MutableMap<String, Int>>,
    ) {
        dst.clear()
        src.forEach { (outer, innerAny) ->
            val innerMap = linkedMapOf<String, Int>()
            innerAny.asObj().forEach { (k, v) -> innerMap[k] = v.asInt() }
            if (innerMap.isNotEmpty()) dst[outer] = innerMap
        }
    }
}
