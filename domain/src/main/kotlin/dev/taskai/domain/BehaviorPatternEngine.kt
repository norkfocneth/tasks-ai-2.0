package dev.taskai.domain

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.roundToInt

/**
 * Continually learns how the user works from every task, reminder, alarm, snooze, skip,
 * completion, app launch, and chat interaction — 100% locally and deterministically.
 */
class BehaviorPatternEngine {
    data class CategoryStats(
        var created: Int = 0,
        var completed: Int = 0,
        var skipped: Int = 0,
        var snoozed: Int = 0,
        var onTime: Int = 0,
        var overdue: Int = 0,
        var totalLeadHours: Double = 0.0,
        var leadSamples: Int = 0,
    ) {
        val completionRate: Double
            get() {
                val closed = completed + skipped
                return if (closed == 0) 0.75 else completed.toDouble() / closed
            }
        val snoozeRate: Double
            get() = if (created == 0) 0.0 else (snoozed.toDouble() / created).coerceIn(0.0, 1.0)
        val avgLeadHours: Double
            get() = if (leadSamples == 0) 24.0 else totalLeadHours / leadSamples
    }

    data class RankedPlan(
        val id: Long,
        val kind: String,
        val title: String,
        val due: Long?,
        val score: Double,
        val reason: String,
    )

    private val activeHours = IntArray(24)
    private val completionHours = IntArray(24)
    private val snoozeHours = IntArray(24)
    private val alarmHours = IntArray(24)
    private val categoryStats = LinkedHashMap<String, CategoryStats>()
    private val topicCounts = LinkedHashMap<String, Int>()
    private val langCounts = LinkedHashMap<String, Int>()
    private val appHours = LinkedHashMap<String, IntArray>()
    private val itemCreatedAt = LinkedHashMap<Long, Long>()
    private var totalInteractions = 0

    @Synchronized
    fun recordMessage(text: String, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()) {
        val zdt = Instant.ofEpochMilli(nowMillis).atZone(zone)
        activeHours[zdt.hour]++
        totalInteractions++
        val lang = HinglishNormalizer.detectLanguage(text)
        langCounts[lang] = (langCounts[lang] ?: 0) + 1
        for (tag in MemoryExtractor.keywordTags(text)) {
            if (tag.length >= 3) topicCounts[tag] = (topicCounts[tag] ?: 0) + 1
        }
    }

    @Synchronized
    fun recordItemCreated(
        id: Long,
        kind: String,
        title: String,
        dueMillis: Long?,
        createdAtMillis: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ) {
        if (id > 0) itemCreatedAt[id] = createdAtMillis
        val stats = categoryStats.getOrPut(kind) { CategoryStats() }
        stats.created++
        val zdt = Instant.ofEpochMilli(createdAtMillis).atZone(zone)
        activeHours[zdt.hour]++
        if (dueMillis != null) {
            val lead = ((dueMillis - createdAtMillis) / 3_600_000.0).coerceAtLeast(0.0)
            stats.totalLeadHours += lead
            stats.leadSamples++
            if (kind == DeviceCommands.scheduledAlarm || kind == "Alarm") {
                val dueHour = Instant.ofEpochMilli(dueMillis).atZone(zone).hour
                alarmHours[dueHour]++
            }
        }
        for (tag in MemoryExtractor.keywordTags(title)) {
            topicCounts[tag] = (topicCounts[tag] ?: 0) + 1
        }
        trimTrackedCreationMap()
    }

    @Synchronized
    fun recordItemCompleted(
        id: Long,
        kind: String,
        title: String,
        dueMillis: Long?,
        completedAtMillis: Long,
        skipped: Boolean = false,
        zone: ZoneId = ZoneId.systemDefault(),
    ) {
        val stats = categoryStats.getOrPut(kind) { CategoryStats() }
        if (skipped) stats.skipped++ else stats.completed++
        val zdt = Instant.ofEpochMilli(completedAtMillis).atZone(zone)
        if (!skipped) completionHours[zdt.hour]++
        activeHours[zdt.hour]++
        if (!skipped && dueMillis != null) {
            if (completedAtMillis <= dueMillis) stats.onTime++ else stats.overdue++
        }
        itemCreatedAt.remove(id)
        for (tag in MemoryExtractor.keywordTags(title)) {
            topicCounts[tag] = (topicCounts[tag] ?: 0) + 1
        }
    }

    @Synchronized
    fun recordItemSnoozed(kind: String, snoozedAtMillis: Long, zone: ZoneId = ZoneId.systemDefault()) {
        val stats = categoryStats.getOrPut(kind) { CategoryStats() }
        stats.snoozed++
        val zdt = Instant.ofEpochMilli(snoozedAtMillis).atZone(zone)
        snoozeHours[zdt.hour]++
    }

    @Synchronized
    fun recordAppLaunch(appName: String, atMillis: Long, zone: ZoneId = ZoneId.systemDefault()) {
        val hour = Instant.ofEpochMilli(atMillis).atZone(zone).hour
        val hist = appHours.getOrPut(appName.trim()) { IntArray(24) }
        hist[hour]++
    }

    @Synchronized
    fun preferredLanguage(): String {
        val hi = (langCounts["hi"] ?: 0) + (langCounts["hinglish"] ?: 0)
        val en = langCounts["en"] ?: 0
        return if (hi > en) "hinglish" else "en"
    }

    /** Identifies peak productivity window and chronotype from completion + activity histograms. */
    @Synchronized
    fun chronotypeSummary(): Pair<String, List<Int>> {
        val signal = IntArray(24) { h -> completionHours[h] * 3 + activeHours[h] }
        val total = signal.sum()
        if (total < 3) return "Balanced" to listOf(9, 18, 21)
        val rankedHours = (0..23).sortedByDescending { signal[it] }.take(3).filter { signal[it] > 0 }
        val morning = (5..11).sumOf { signal[it] }
        val afternoon = (12..17).sumOf { signal[it] }
        val night = (18..23).sumOf { signal[it] } + (0..4).sumOf { signal[it] }
        val label = when {
            morning >= afternoon && morning >= night -> "Early Bird (Morning-focused)"
            night >= morning && night >= afternoon -> "Night Owl (Evening/Late-night)"
            afternoon >= morning && afternoon >= night -> "Daytime Focus"
            else -> "Balanced"
        }
        return label to rankedHours.ifEmpty { listOf(9, 17, 21) }
    }

    @Synchronized
    fun procrastinationRisk(kind: String, dueMillis: Long?, nowMillis: Long): Double {
        val stats = categoryStats[kind] ?: return 0.25
        val snoozeRisk = stats.snoozeRate * 0.55
        val skipRisk = (1.0 - stats.completionRate) * 0.45
        val base = (snoozeRisk + skipRisk).coerceIn(0.05, 0.95)
        if (dueMillis == null) return base
        val hoursLeft = (dueMillis - nowMillis) / 3_600_000.0
        val urgencyBoost = when {
            hoursLeft <= 0 -> 0.35
            hoursLeft <= 6 -> 0.25
            hoursLeft <= 24 -> 0.15
            else -> 0.0
        }
        return (base + urgencyBoost).coerceIn(0.0, 1.0)
    }

    @Synchronized
    fun suggestBestHour(kind: String): Int {
        if (kind == DeviceCommands.scheduledAlarm || kind == "Alarm") {
            val bestAlarm = alarmHours.indices.maxByOrNull { alarmHours[it] }
            if (bestAlarm != null && alarmHours[bestAlarm] > 0) return bestAlarm
            return 7
        }
        val (_, peaks) = chronotypeSummary()
        return peaks.firstOrNull() ?: 19
    }

    @Synchronized
    fun topAppsForHour(hour: Int, limit: Int = 3): List<String> {
        val h = hour.coerceIn(0, 23)
        return appHours.entries
            .map { (name, hist) -> name to (hist[h] * 2 + hist.sum()) }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
    }

    @Synchronized
    fun topTopics(limit: Int = 5): List<String> {
        val ignore = setOf("alarm", "task", "reminder", "open", "today", "tomorrow", "subah", "shaam", "baje", "please", "yaad")
        return topicCounts.entries
            .filter { it.key !in ignore && it.value >= 1 }
            .sortedByDescending { it.value }
            .take(limit)
            .map { it.key }
    }

    /** Ranks pending tasks/deadlines using urgency, user procrastination risk, and current hour fit. */
    @Synchronized
    fun prioritizeItems(items: List<Pair<Long, Plan>>, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): List<RankedPlan> {
        val nowHour = Instant.ofEpochMilli(nowMillis).atZone(zone).hour
        val (_, peakHours) = chronotypeSummary()
        val inPeak = nowHour in peakHours
        return items.map { (id, p) ->
            val hoursLeft = p.due?.let { (it - nowMillis) / 3_600_000.0 } ?: 72.0
            val urgency = when {
                hoursLeft <= 0 -> 10.0
                hoursLeft <= 6 -> 8.5
                hoursLeft <= 24 -> 6.5
                hoursLeft <= 72 -> 4.5
                else -> 2.5
            }
            val kindWeight = when (p.kind) {
                "Exam" -> 2.5
                "Assignment" -> 2.0
                "Hackathon" -> 1.4
                SpokenReminder.kind, "Reminder" -> 1.6
                else -> 1.2
            }
            val risk = procrastinationRisk(p.kind, p.due, nowMillis)
            val peakBonus = if (inPeak && p.kind in setOf("Exam", "Assignment", "Task")) 1.2 else 0.0
            val score = urgency + kindWeight + risk * 2.5 + peakBonus
            val reason = when {
                hoursLeft <= 0 -> "overdue"
                hoursLeft <= 24 -> "due within 24h"
                risk >= 0.45 -> "high snooze/delay risk based on your pattern"
                p.kind == "Exam" -> "exam priority"
                else -> "fits your upcoming schedule"
            }
            RankedPlan(id, p.kind, p.title, p.due, score, reason)
        }.sortedByDescending { it.score }
    }

    @Synchronized
    fun buildHabitReport(hinglish: Boolean): String {
        val totalCreated = categoryStats.values.sumOf { it.created }
        val totalDone = categoryStats.values.sumOf { it.completed }
        val totalSkipped = categoryStats.values.sumOf { it.skipped }
        val totalSnoozed = categoryStats.values.sumOf { it.snoozed }
        val closed = totalDone + totalSkipped
        val ratePct = if (closed > 0) ((totalDone * 100.0) / closed).roundToInt() else null
        val (chrono, peaks) = chronotypeSummary()
        val peakStr = peaks.joinToString(", ") { formatHour(it) }
        val worstCat = categoryStats.entries
            .filter { it.value.created > 0 }
            .maxByOrNull { it.value.snoozeRate + (1.0 - it.value.completionRate) }
        val bestAlarmHour = alarmHours.indices.maxByOrNull { alarmHours[it] }?.takeIf { alarmHours[it] > 0 }
        val topics = topTopics(4)

        if (totalCreated == 0 && totalInteractions < 3) {
            return if (hinglish) {
                "Main abhi tumhare patterns seekhna shuru kar raha hoon! Jaise-jaise tum tasks add karoge, complete/snooze karoge, ya mujhse baat karoge, main tumhare peak hours, procrastination triggers aur working style automatically track kar lunga."
            } else {
                "I'm just starting to learn your patterns! As you add tasks, complete or snooze reminders, and chat with me, I'll automatically model your peak hours, snooze triggers, and work rhythm."
            }
        }

        return if (hinglish) {
            buildString {
                append("Tumhara learned behavior profile:\n")
                append("• Work Style: $chrono (peak hours: $peakStr)\n")
                if (ratePct != null) append("• Completion Rate: $ratePct% ($totalDone done, $totalSkipped skipped, $totalSnoozed snoozes)\n")
                else append("• Activity Tracked: $totalInteractions chats, $totalCreated scheduled items\n")
                if (bestAlarmHour != null) append("• Typical Wake/Alarm Time: ${formatHour(bestAlarmHour)}\n")
                if (worstCat != null && (worstCat.value.snoozed > 0 || worstCat.value.skipped > 0)) {
                    append("• Attention Trigger: '${worstCat.key}' items sabse zyada snooze/skip hote hain — inhe apne peak hour (${formatHour(peaks.first())}) par rakhna best rahega.\n")
                }
                if (topics.isNotEmpty()) append("• Top Focus Topics: ${topics.joinToString(", ")}")
            }.trim()
        } else {
            buildString {
                append("Your learned behavioral profile:\n")
                append("• Work Style: $chrono (peak hours: $peakStr)\n")
                if (ratePct != null) append("• Completion Rate: $ratePct% ($totalDone completed, $totalSkipped skipped, $totalSnoozed snoozes)\n")
                else append("• Activity Tracked: $totalInteractions messages, $totalCreated scheduled items\n")
                if (bestAlarmHour != null) append("• Usual Alarm Window: ${formatHour(bestAlarmHour)}\n")
                if (worstCat != null && (worstCat.value.snoozed > 0 || worstCat.value.skipped > 0)) {
                    append("• Friction Point: '${worstCat.key}' tasks see the most snoozes/skips — try scheduling them during your peak slot (${formatHour(peaks.first())}).\n")
                }
                if (topics.isNotEmpty()) append("• Top Focus Topics: ${topics.joinToString(", ")}")
            }.trim()
        }
    }

    @Synchronized
    fun toJson(): String {
        val cats = categoryStats.mapValues { (_, s) ->
            mapOf(
                "created" to s.created, "completed" to s.completed, "skipped" to s.skipped,
                "snoozed" to s.snoozed, "onTime" to s.onTime, "overdue" to s.overdue,
                "totalLeadHours" to s.totalLeadHours, "leadSamples" to s.leadSamples,
            )
        }
        val apps = appHours.mapValues { (_, arr) -> arr.toList() }
        val payload = mapOf(
            "activeHours" to activeHours.toList(),
            "completionHours" to completionHours.toList(),
            "snoozeHours" to snoozeHours.toList(),
            "alarmHours" to alarmHours.toList(),
            "categories" to cats,
            "topics" to topicCounts,
            "langs" to langCounts,
            "apps" to apps,
            "totalInteractions" to totalInteractions,
        )
        return MiniJson.stringify(payload)
    }

    @Synchronized
    fun loadJson(json: String) {
        if (json.isBlank()) return
        runCatching {
            val root = MiniJson.parse(json).asObj()
            copyIntArray(root["activeHours"].asArr(), activeHours)
            copyIntArray(root["completionHours"].asArr(), completionHours)
            copyIntArray(root["snoozeHours"].asArr(), snoozeHours)
            copyIntArray(root["alarmHours"].asArr(), alarmHours)
            totalInteractions = root["totalInteractions"].asInt(0)
            categoryStats.clear()
            root["categories"].asObj().forEach { (k, v) ->
                val o = v.asObj()
                categoryStats[k] = CategoryStats(
                    created = o["created"].asInt(), completed = o["completed"].asInt(),
                    skipped = o["skipped"].asInt(), snoozed = o["snoozed"].asInt(),
                    onTime = o["onTime"].asInt(), overdue = o["overdue"].asInt(),
                    totalLeadHours = o["totalLeadHours"].asDbl(), leadSamples = o["leadSamples"].asInt(),
                )
            }
            topicCounts.clear()
            root["topics"].asObj().forEach { (k, v) -> topicCounts[k] = v.asInt() }
            langCounts.clear()
            root["langs"].asObj().forEach { (k, v) -> langCounts[k] = v.asInt() }
            appHours.clear()
            root["apps"].asObj().forEach { (k, v) ->
                val arr = IntArray(24)
                copyIntArray(v.asArr(), arr)
                appHours[k] = arr
            }
        }
    }

    private fun copyIntArray(src: List<Any?>, dst: IntArray) {
        for (i in 0 until minOf(src.size, dst.size)) dst[i] = src[i].asInt()
    }

    private fun trimTrackedCreationMap() {
        if (itemCreatedAt.size > 300) {
            val iter = itemCreatedAt.entries.iterator()
            repeat(itemCreatedAt.size - 200) { if (iter.hasNext()) { iter.next(); iter.remove() } }
        }
    }

    private fun formatHour(hour24: Int): String {
        val h = ((hour24 % 24) + 24) % 24
        return when {
            h == 0 -> "12 AM"
            h < 12 -> "$h AM"
            h == 12 -> "12 PM"
            else -> "${h - 12} PM"
        }
    }
}
