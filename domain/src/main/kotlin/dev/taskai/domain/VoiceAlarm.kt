package dev.taskai.domain

import java.time.ZonedDateTime

object VoiceAlarm {
    private val phrases = listOf(
        Regex("""(?:please )?(?:(?:set|create) (?:an? |the )?alarm(?: for| at)?|alarm(?: for| at)?) (?:(tomorrow|today) )?(?:at )?(?:(morning|evening) )?(\d{1,2})(?::(\d{2}))?\s*(am|pm)?(?: (tomorrow|today))?(?: (morning|evening))?""", RegexOption.IGNORE_CASE),
        Regex("""(?:(kal|aaj|कल|आज) )?(subah|shaam|सुबह|शाम) (\d{1,2})(?::(\d{2}))?\s*(?:baje|बजे) (?:ka |का )?(?:alarm|अलार्म) (?:set kar do|laga do|सेट कर दो|लगा दो)""", RegexOption.IGNORE_CASE)
    )

    private val spokenHours = listOf(
        "one|ek|एक", "two|do|दो", "three|teen|तीन", "four|chaar|चार", "five|paanch|panch|पाँच|पांच",
        "six|chhe|छह", "seven|saat|सात", "eight|aath|आठ", "nine|nau|नौ", "ten|das|दस",
        "eleven|gyarah|ग्यारह", "twelve|barah|बारह"
    ).mapIndexed { index, words ->
        Regex("""(?<![\p{L}\p{M}])(?:$words)(?= (?:a\.?m\.?|p\.?m\.?|baje|बजे|tomorrow|today|morning|evening)(?![\p{L}\p{M}]))""") to (index + 1).toString()
    }

    fun parse(transcript: String, now: ZonedDateTime): ZonedDateTime? {
        var text = transcript.trim().trimEnd('.', '!', '।').lowercase()
            .map { if (it in '०'..'९') '0' + (it - '०') else it }.joinToString("")
            .replace(Regex("""\s+"""), " ")
        text = text.replace(Regex("""(?<![\p{L}])([ap])\.\s*m\.?(?![\p{L}])"""), "$1m")
        spokenHours.forEach { (pattern, hour) -> text = pattern.replace(text, hour) }
        val match = phrases[0].matchEntire(text)
        val groups = (match ?: phrases[1].matchEntire(text) ?: return null).groupValues
        if (groups[1].isNotBlank() && groups.getOrElse(6) { "" }.isNotBlank()) return null
        if (groups[2].isNotBlank() && groups.getOrElse(7) { "" }.isNotBlank()) return null
        val day = groups[1].ifBlank { groups.getOrElse(6) { "" } }
        val period = groups[2].ifBlank { groups.getOrElse(7) { "" } }
        val amPm = groups.getOrElse(5) { "" }.ifBlank {
            when (period) {
                "morning", "subah", "सुबह" -> "am"
                "evening", "shaam", "शाम" -> "pm"
                else -> ""
            }
        }
        if (period.isNotBlank() && ((period in setOf("morning", "subah", "सुबह")) != (amPm == "am"))) return null
        val hour = groups[3].toInt()
        val minute = groups[4].toIntOrNull() ?: 0
        if (minute !in 0..59) return null
        val clockHour = if (amPm.isNotEmpty()) {
            if (hour !in 1..12) return null
            hour % 12 + if (amPm == "pm") 12 else 0
        } else {
            if (hour !in 13..23 && hour != 0) return null
            hour
        }
        val time = now.toLocalDate().atTime(clockHour, minute).atZone(now.zone)
        val due = when (day) {
            "tomorrow", "kal", "कल" -> time.plusDays(1)
            "today", "aaj", "आज" -> time
            else -> if (time.isAfter(now)) time else time.plusDays(1)
        }
        return due.takeIf { it.isAfter(now) }
    }
}
