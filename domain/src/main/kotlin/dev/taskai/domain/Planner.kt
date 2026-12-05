package dev.taskai.domain

import java.time.*

data class Plan(
    val kind: String,
    val title: String,
    val due: Long? = null,
    val targetId: Long? = null,
    val expectedDue: Long? = null,
    val recurrenceRule: String? = null,
)

object Planner {
    private val reminder =
        Regex(
            """(?:remind(?:\s+me)?|(?:set|add|create)\s+(?:an?\s+)?(?:spoken\s+|voice\s+)?reminder)\s+(?:(?:to|for|about)\s+)?(.+?)\s+in\s+(\d{1,5})\s+(minutes?|hours?|days?)""",
            RegexOption.IGNORE_CASE,
        )
    private val alarm =
        Regex(
            """(?:set (?:an? )?)?alarm (?:for |at )?(\d{1,2}):(\d{2})(?:\s*([ap]m))?""",
            RegexOption.IGNORE_CASE,
        )

    private val spokenAlarm = Regex(
        """(?i)(?:alarm|अलार्म)\s+(?:set\s+)?(?:for\s+|at\s+)?(\d{1,2})(?::(\d{2}))?\s*([ap]m)|(?:subah|shaam|सुबह|शाम)\s+(\d{1,2})(?::(\d{2}))?(?:\s*(?:baje|बजे))?"""
    )

    private fun spokenAlarmRequest(text: String, now: ZonedDateTime): Plan? {
        if (!text.contains("alarm", true) && !text.contains("अलार्म")) return null
        // Clock's intent accepts a time of day. Explicit calendar dates need separate review.
        if (Regex("""(?i)tomorrow|\bkal\b|कल""").containsMatchIn(text)) return null
        val match = spokenAlarm.find(text) ?: return null
        val groups = match.groupValues
        val hour = (groups[1].ifEmpty { groups[4] }).toInt()
        val minute = groups[2].ifEmpty { groups[5] }.ifEmpty { "0" }.toInt()
        if (hour !in 1..12 || minute !in 0..59) return null
        val pm = groups[3].equals("pm", true) || match.value.startsWith("shaam", true) || match.value.startsWith("शाम")
        val clockHour = hour % 12 + if (pm) 12 else 0
        var due = now.toLocalDate().atTime(clockHour, minute).atZone(now.zone)
        if (!due.isAfter(now)) due = due.plusDays(1)
        return Plan("Alarm", "Task AI alarm", due.toInstant().toEpochMilli())
    }

    fun parse(raw: String, now: ZonedDateTime): Plan? {
        val s = raw.trim().map { char ->
            if (char in '०'..'९') ('0'.code + char.code - '०'.code).toChar() else char
        }.joinToString("")
        AppNames.requestedApp(s)?.let { return Plan("App", it) }
        fun tail(prefix: String) = s.drop(prefix.length).trim().take(250)
        for ((prefix, kind) in
            listOf(
                "add task " to "Task",
                "task: " to "Task",
                "remember " to "Memory",
            )) {
            if (s.startsWith(prefix, true) && tail(prefix).isNotBlank())
                return Plan(kind, tail(prefix))
        }
        reminder.matchEntire(s)?.let {
            val (name, quantity, unit) = it.destructured
            val n = quantity.toLong()
            if (n == 0L) return null
            val time =
                when (unit.lowercase().first()) {
                    'h' -> now.plusHours(n)
                    'd' -> now.plusDays(n)
                    else -> now.plusMinutes(n)
                }
            return Plan("Reminder", name.take(250), time.toInstant().toEpochMilli())
        }
        alarm.matchEntire(s)?.let {
            val (hh, mm, period) = it.destructured
            val hour = hh.toInt()
            val minute = mm.toInt()
            if (minute !in 0..59 || (if (period.isBlank()) hour !in 0..23 else hour !in 1..12))
                return null
            val h =
                if (period.isBlank()) hour else hour % 12 + if (period.equals("pm", true)) 12 else 0
            var t = now.toLocalDate().atTime(h, minute).atZone(now.zone)
            if (!t.isAfter(now)) t = t.plusDays(1)
            return Plan("Alarm", "Task AI alarm", t.toInstant().toEpochMilli())
        }
        return spokenAlarmRequest(s, now)
    }
}
