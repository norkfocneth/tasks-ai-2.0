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

    private val hinglish = Regex("""(?:(?:mujhe|mere ko) )?(?:(aaj|kal) )?(?:(subah|shaam|dophar|raat) )?(\d{1,2})(?::(\d{2}))?\s*(am|pm)?(?: baje)? (.+?) (?:yaad dila dena|yaad dilana|yaad dila do)""")
    private val leadSetReminder = Regex("""^(?:please\s+)?(?:(?:set|add|create)\s+(?:a\s+|an\s+)?(?:spoken\s+|voice\s+)?reminder|reminder|remind(?:\s+me)?)\s*(?:for|to|about)?\s*""")
    private val hinglishReminderCard = Regex("""^(?:(?:mujhe|mere ko)\s+)?(?:(aaj|kal)\s+)?(?:(subah|shaam|dophar|raat)\s+)?(.+?)(?:\s+(?:ka|ke|ki))?\s+reminder\s+(?:at\s+|on\s+|for\s+)?(?:(aaj|kal)\s+)?(?:(subah|shaam|dophar|raat)\s+)?(\d{1,2})(?::(\d{2}))?\s*(am|pm)?(?:\s*baje)?(?:\s*(?:pe|par))?\s*(?:set\s+kar\s+do|laga\s+do|rakh\s+do|lagao)?$""")

    private val dailyCue = Regex("""(?i)(?<![\p{L}\p{M}])(?:daily|every\s+day|each\s+day|everyday|har\s+roz|rozana|roz|नियमित|रोज़|रोज)(?![\p{L}\p{M}])""")
    private val bareDisallowed = Regex("""(?i)\b(?:alarm|remind|reminder|yaad\s+dila|was|were|did|had|finished|completed|tha|thi|the|gaya|gayi|था|थी|थे)\b""")
    private val bareHabitGuard = Regex("""(?i)\b(?:i\s+(?:usually\s+)?(?:wake\s+up|get\s+up|sleep|go|study|eat|work|leave|reach|take)|uthta|uthti|sota|soti|padhta|padhti|jaata|jaati|hota\s+hai|hoti\s+hai)\b""")
    private val bareTimeFirst = Regex("""^(?:(today|tomorrow|aaj|kal)\s+)?(?:at\s+|on\s+)?(?:(morning|evening|afternoon|night|subah|shaam|dophar|raat|am|pm)\s+)?(\d{1,2})(?::(\d{2}))?\s*(am|pm|baje|बजे)?(?:\s+(today|tomorrow|aaj|kal))?(?:\s+(morning|evening|afternoon|night|subah|shaam|dophar|raat))?\s+(?:for\s+|to\s+|about\s+)?(.+)$""")
    private val bareTaskFirst = Regex("""^(.+?)\s+(?:at\s+|on\s+|for\s+)?(?:(today|tomorrow|aaj|kal)\s+)?(?:(morning|evening|afternoon|night|subah|shaam|dophar|raat|am|pm)\s+)?(\d{1,2})(?::(\d{2}))?\s*(am|pm|baje|बजे)?(?:\s+(today|tomorrow|aaj|kal))?(?:\s+(morning|evening|afternoon|night|subah|shaam|dophar|raat))?$""")

    /** A complete local expression is required. An ambiguous time never schedules anything. */
    fun parse(value: String, now: ZonedDateTime): Plan? = resolve(value, now).plan

    fun resolve(value: String, now: ZonedDateTime): Result {
        val raw = value.trim().trimEnd('.', '!', '।')
        val digitNormalized = raw.map { c -> if (c in '०'..'९') ('0'.code + c.code - '०'.code).toChar() else c }.joinToString("")
        val idiomNormalized = HinglishNormalizer.normalizeTimeIdioms(digitNormalized)
        val isDaily = dailyCue.containsMatchIn(idiomNormalized)
        val recurrenceRule = if (isDaily) "DAILY" else null
        val textWithoutDaily = (if (isDaily) dailyCue.replace(idiomNormalized, " ") else idiomNormalized)
            .lowercase(Locale.ROOT)
            .replace(Regex("""\s+"""), " ")
            .trim()
            .replace(Regex("""\b(today|tomorrow) at """), "$1 ")
            .replace(Regex("""(?<![a-z])(?:paanch|panch|five)(?= (?:am|pm|baje|today|tomorrow)\b|$)"""), "5")
        // Accept dotted meridiems and natural "set reminder for X at 2 pm" phrasings.
        val cleanText = textWithoutDaily.replace(Regex("""(?<![a-z])([ap])\.\s*m\.?(?![a-z])"""), "$1m")
        val normalized = if (leadSetReminder.containsMatchIn(cleanText) && !cleanText.startsWith("remind me ")) {
            cleanText.replaceFirst(leadSetReminder, "remind me ").replace(Regex("""\s+"""), " ").trim()
        } else {
            cleanText
        }
        val first = timeFirst.matchEntire(normalized)
        val match = if (first == null) english.matchEntire(normalized) else null
        val local = if (first == null && match == null) hinglish.matchEntire(normalized) else null
        val hindiCard = if (first == null && match == null && local == null) hinglishReminderCard.matchEntire(cleanText) else null

        if (first == null && match == null && local == null && hindiCard == null) {
            resolveBareErrand(raw, cleanText, recurrenceRule, now)?.let { return it }
            val hasTime = Regex("""\b\d{1,2}(?::\d{2})?\s*(?:am|pm)\b""").containsMatchIn(normalized)
            return Result(problem = if (hasTime) Problem.MISSING_SUBJECT else Problem.MISSING_TIME)
        }
        val groups = (first ?: match ?: local ?: requireNotNull(hindiCard)).groupValues
        val firstDay = when {
            hindiCard != null -> groups[1]
            match != null -> groups[3]
            else -> groups[1]
        }
        val lastDay = when {
            first != null -> groups[6]
            match != null -> groups[8]
            hindiCard != null -> groups[4]
            else -> ""
        }
        if (firstDay.isNotBlank() && lastDay.isNotBlank() && firstDay != lastDay) {
            return Result(problem = Problem.INVALID_TIME)
        }
        val day = firstDay.ifBlank { lastDay }
        val period = when {
            hindiCard != null -> groups[2].ifBlank { groups[5] }
            match != null -> groups[4]
            else -> groups[2]
        }
        val hour = groups[when {
            hindiCard != null -> 6
            match != null -> 5
            else -> 3
        }].toInt()
        val minute = groups[when {
            hindiCard != null -> 7
            match != null -> 6
            else -> 4
        }].toIntOrNull() ?: 0
        val amPm = groups[when {
            hindiCard != null -> 8
            match != null -> 7
            else -> 5
        }]
        if (hour !in 0..23 || minute !in 0..59) return Result(problem = Problem.INVALID_TIME)
        val explicit = when (period) {
            "morning", "subah", "am" -> "am"
            "evening", "shaam", "dophar", "raat", "pm" -> "pm"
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
        var date = now.toLocalDate().plusDays(if (day in setOf("tomorrow", "kal")) 1 else 0)
        var due = date.atTime(resolved, minute).atZone(now.zone)
        if (!due.isAfter(now)) {
            if (day.isEmpty() && meridiem.isNotEmpty()) {
                // Roll explicit AM/PM without "today"/"aaj" to tomorrow just like clock alarms.
                date = date.plusDays(1)
                due = date.atTime(resolved, minute).atZone(now.zone)
            } else {
                return Result(problem = Problem.PAST_TIME)
            }
        }
        val subject = groups[when {
            first != null -> 7
            match != null -> 1
            hindiCard != null -> 3
            else -> 6
        }].replace(Regex("""^(?:to|for|about)\s+"""), "").trim().take(250)
        if (subject.isBlank()) return Result(problem = Problem.MISSING_SUBJECT)
        val originalSubject = raw.indexOf(subject, ignoreCase = true)
        val title = if (originalSubject >= 0) raw.substring(originalSubject, originalSubject + subject.length) else subject
        return Result(plan = Plan(kind, title, due.toInstant().toEpochMilli(), recurrenceRule = recurrenceRule))
    }

    private fun resolveBareErrand(
        raw: String,
        cleanText: String,
        recurrenceRule: String?,
        now: ZonedDateTime,
    ): Result? {
        if (raw.endsWith('?') || leadSetReminder.containsMatchIn(cleanText)) return null
        if (bareDisallowed.containsMatchIn(cleanText) || bareHabitGuard.containsMatchIn(cleanText)) return null
        if (Regex("""^(?:what|when|where|who|why|how|is|are|do|does|did|can|will|should)\b""").containsMatchIn(cleanText)) return null

        val tf = bareTimeFirst.matchEntire(cleanText)
        val bf = if (tf == null) bareTaskFirst.matchEntire(cleanText) else null
        val m = tf ?: bf ?: return null
        val g = m.groupValues

        val rawSubject: String
        val day1: String
        val prePeriod: String
        val hStr: String
        val minStr: String
        val suffix: String
        val day2: String
        val postPeriod: String
        if (tf != null) {
            day1 = g[1]; prePeriod = g[2]; hStr = g[3]; minStr = g[4]; suffix = g[5]; day2 = g[6]; postPeriod = g[7]; rawSubject = g[8]
        } else {
            rawSubject = g[1]; day1 = g[2]; prePeriod = g[3]; hStr = g[4]; minStr = g[5]; suffix = g[6]; day2 = g[7]; postPeriod = g[8]
        }

        val hasExplicitClockCue = prePeriod.isNotBlank() || postPeriod.isNotBlank() ||
            suffix in setOf("am", "pm", "baje", "बजे") ||
            (minStr.isNotBlank() && (hStr.toIntOrNull()?.let { it in 13..23 || it == 0 } == true))
        if (!hasExplicitClockCue) return null

        val hour = hStr.toIntOrNull() ?: return null
        val minute = minStr.toIntOrNull() ?: 0
        if (hour !in 0..23 || minute !in 0..59) return Result(problem = Problem.INVALID_TIME)

        if (day1.isNotBlank() && day2.isNotBlank() && day1 != day2) return Result(problem = Problem.INVALID_TIME)
        val day = day1.ifBlank { day2 }

        val period = prePeriod.ifBlank { postPeriod }
        val explicitPeriod = when (period) {
            "morning", "subah", "am" -> "am"
            "evening", "afternoon", "night", "shaam", "dophar", "raat", "pm" -> "pm"
            else -> ""
        }
        val amPm = if (suffix == "am" || suffix == "pm") suffix else ""
        if (explicitPeriod.isNotBlank() && amPm.isNotBlank() && explicitPeriod != amPm) {
            return Result(problem = Problem.INVALID_TIME)
        }
        val meridiem = amPm.ifBlank { explicitPeriod }
        val resolved = if (meridiem.isNotBlank()) {
            if (hour !in 1..12) return Result(problem = Problem.INVALID_TIME)
            hour % 12 + if (meridiem == "pm") 12 else 0
        } else {
            if (hour in 1..12) return Result(problem = Problem.AMBIGUOUS_TIME)
            hour
        }

        val subject = rawSubject
            .replace(Regex("""^(?:to|for|about|at|on|ka|ki|ke)\s+"""), "")
            .replace(Regex("""\s+(?:ka|ki|ke|at|on|for)$"""), "")
            .trim()
            .take(250)
        if (subject.isBlank() || subject.length < 2) return Result(problem = Problem.MISSING_SUBJECT)
        if (Regex("""^(?:minutes?|mins?|hours?|hrs?|days?|am|pm|baje|today|tomorrow|aaj|kal)$""").matches(subject)) {
            return null
        }

        var date = now.toLocalDate().plusDays(if (day in setOf("tomorrow", "kal")) 1 else 0)
        var due = date.atTime(resolved, minute).atZone(now.zone)
        if (!due.isAfter(now)) {
            if (day.isEmpty() && meridiem.isNotEmpty()) {
                date = date.plusDays(1)
                due = date.atTime(resolved, minute).atZone(now.zone)
            } else {
                return Result(problem = Problem.PAST_TIME)
            }
        }
        val originalIdx = raw.indexOf(subject, ignoreCase = true)
        val title = if (originalIdx >= 0) raw.substring(originalIdx, originalIdx + subject.length) else subject
        return Result(plan = Plan(kind, title, due.toInstant().toEpochMilli(), recurrenceRule = recurrenceRule))
    }
}
