package dev.taskai.domain

import java.time.ZonedDateTime
import java.util.Locale

object SpokenReminder {
    const val kind = "Spoken reminder"
    const val interval = 300_000L

    private val english = Regex("""remind me (?!(?:today|tomorrow|at|on|morning|evening|\d)\b)(.+?) (at |on )?(?:(today|tomorrow) )?(?:(morning|evening) )?(\d{1,2})(?::(\d{2}))?\s*(am|pm)?(?: (today|tomorrow))?""")
    private val timeFirst = Regex("""remind me (?:(today|tomorrow) )?(?:at )?(?:(morning|evening) )?(\d{1,2})(?::(\d{2}))?\s*(am|pm)?(?: (today|tomorrow))? (?:for |to |about )(.+)""")
    enum class Problem { MISSING_TIME, AMBIGUOUS_TIME, PAST_TIME, INVALID_TIME, MISSING_SUBJECT }
    data class Result(val plan: Plan? = null, val problem: Problem? = null)

    private val hinglish = Regex("""(?:(?:mujhe|mere ko) )?(?:(aaj|kal) )?(?:(subah|shaam) )?(\d{1,2})(?::(\d{2}))?\s*(am|pm)?(?: baje)? (.+?) (?:yaad dila dena|yaad dilana|yaad dila do)""")

    /** A complete local expression is required. An ambiguous time never schedules anything. */
    fun parse(value: String, now: ZonedDateTime): Plan? = resolve(value, now).plan

    fun resolve(value: String, now: ZonedDateTime): Result {
        val raw = value.trim().trimEnd('.', '!', '।')
        val text = raw.lowercase(Locale.ROOT).replace(Regex("""\s+"""), " ")
            .replace(Regex("""\b(today|tomorrow) at """), "$1 ")
            .replace(Regex("""(?<![a-z])(?:paanch|panch|five)(?= (?:am|pm|baje|today|tomorrow)\b|$)"""), "5")
        // Accept dotted meridiems as well as AM and PM.
        val normalized = text.replace(Regex("""(?<![a-z])([ap])\.\s*m\.?(?![a-z])"""), "$1m")
        val first = timeFirst.matchEntire(normalized)
        val match = if (first == null) english.matchEntire(normalized) else null
        val local = if (first == null && match == null) hinglish.matchEntire(normalized) else null
        if (first == null && match == null && local == null) {
            val hasTime = Regex("""\b\d{1,2}(?::\d{2})?\s*(?:am|pm)\b""").containsMatchIn(normalized)
            return Result(problem = if (hasTime) Problem.MISSING_SUBJECT else Problem.MISSING_TIME)
        }
        val groups = (first ?: match ?: requireNotNull(local)).groupValues
        val firstDay = groups[if (match != null) 3 else 1]
        val lastDay = when {
            first != null -> groups[6]
            match != null -> groups[8]
            else -> ""
        }
        if (firstDay.isNotBlank() && lastDay.isNotBlank() && firstDay != lastDay) {
            return Result(problem = Problem.INVALID_TIME)
        }
        val day = firstDay.ifBlank { lastDay }
        val period = groups[if (match != null) 4 else 2]
        val hour = groups[if (match != null) 5 else 3].toInt()
        val minute = groups[if (match != null) 6 else 4].toIntOrNull() ?: 0
        val amPm = groups[if (match != null) 7 else 5]
        if (hour !in 0..23 || minute !in 0..59) return Result(problem = Problem.INVALID_TIME)
        val explicit = when (period) {
            "morning", "subah" -> "am"
            "evening", "shaam" -> "pm"
            else -> ""
        }
        if (explicit.isNotBlank() && amPm.isNotBlank() && explicit != amPm) return Result(problem = Problem.INVALID_TIME)
        val meridiem = amPm.ifBlank { explicit }
        val resolved = if (meridiem.isNotBlank()) {
            if (hour !in 1..12) return Result(problem = Problem.INVALID_TIME)
            hour % 12 + if (meridiem == "pm") 12 else 0
        } else {
            if (hour in 1..12) return Result(problem = Problem.AMBIGUOUS_TIME)
            hour
        }
        val date = now.toLocalDate().plusDays(if (day in setOf("tomorrow", "kal")) 1 else 0)
        val due = date.atTime(resolved, minute).atZone(now.zone)
        if (!due.isAfter(now)) return Result(problem = Problem.PAST_TIME)
        val subject = groups[when {
            first != null -> 7
            match != null -> 1
            else -> 6
        }].removePrefix("to ").trim().take(250)
        val originalSubject = raw.indexOf(subject, ignoreCase = true)
        val title = if (originalSubject >= 0) raw.substring(originalSubject, originalSubject + subject.length) else subject
        return Result(plan = Plan(kind, title, due.toInstant().toEpochMilli()))
    }
}
