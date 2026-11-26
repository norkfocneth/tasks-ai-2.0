package dev.taskai.domain

import java.time.ZonedDateTime

object AlarmFollowUp {
    const val move = "Move alarm"
    const val cancel = "Cancel alarm"

    private val cancelRequest = Regex(
        """(?:cancel|delete) (?:it|that alarm|(?:my |the )?alarm)|(?:wahi|woh|wo|usko|alarm) (?:cancel|band) (?:kar do|karo)|(?:वही|वो|उसको|अलार्म) (?:रद्द|बंद) कर दो""",
        RegexOption.IGNORE_CASE,
    )
    private val moveRequest = Regex(
        """(?:move|change|reschedule) (?:it|that alarm|(?:my |the )?alarm) to (.+)|(?:nahi|nahin|no)[, ]+(.+?) (?:kar do|karo|instead)|(?:wahi|usko) (.+?) (?:kar do|karo)|(?:नहीं|उसे|उसको)[, ]+(.+?) कर दो""",
        RegexOption.IGNORE_CASE,
    )
    private val clock = Regex("""(\d{1,2})(?::(\d{2}))?(?:\s*(am|pm|baje|बजे))?""", RegexOption.IGNORE_CASE)
    private val delay = Regex("""(?:in )?(\d{1,3}) (minutes?|mins?|minute|मिनट)(?: (?:later|baad|बाद))?""", RegexOption.IGNORE_CASE)

    data class Target(val id: Long, val due: Long)

    fun resolve(text: String, now: ZonedDateTime, target: () -> Target?): DeviceCommands.Result {
        val command = text.trim().trimEnd('.', '!', '।').trim()
        val cancel = cancelRequest.matches(command)
        val requested = moveRequest.matchEntire(command)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
        if (!cancel && requested == null) return DeviceCommands.Result.Unhandled
        val alarm = target() ?: return DeviceCommands.Result.Clarify("Which alarm? Open Aaj ka Brief to find the alarm you want to change.")
        val due = java.time.Instant.ofEpochMilli(alarm.due).atZone(now.zone)
        if (!due.isAfter(now)) return DeviceCommands.Result.Clarify("That alarm has already passed.")
        val newDue = if (cancel) null else {
            moveTime(requireNotNull(requested), due, now)?.takeIf { it.isAfter(now) }
                ?: return DeviceCommands.Result.Clarify("Give a future time, such as “Move that alarm to 6:30 AM.”")
        }
        return DeviceCommands.Result.Ready(
            Plan(if (cancel) this.cancel else move, "Task AI alarm", newDue?.toInstant()?.toEpochMilli(), alarm.id, alarm.due)
        )
    }

    private fun moveTime(value: String, existing: ZonedDateTime, now: ZonedDateTime): ZonedDateTime? {
        val text = value.map { if (it in '०'..'९') '0' + (it - '०') else it }.joinToString("")
        if (text.equals("aadha ghanta baad", true) || text == "आधा घंटा बाद") return existing.plusMinutes(30)
        delay.matchEntire(text)?.let {
            val minutes = it.groupValues[1].toLong().takeIf { m -> m > 0 } ?: return null
            return (if (text.startsWith("in ", true)) now else existing).plusMinutes(minutes)
        }
        val match = clock.matchEntire(text) ?: return null
        val hour = match.groupValues[1].toInt()
        val minute = match.groupValues[2].toIntOrNull() ?: 0
        if (hour !in 0..23 || minute !in 0..59) return null
        val period = match.groupValues[3].lowercase(java.util.Locale.ROOT)
        val newHour = when {
            period in setOf("am", "pm") && hour !in 1..12 -> return null
            period == "am" -> hour % 12
            period == "pm" -> hour % 12 + 12
            hour in 1..12 -> hour % 12 + if (existing.hour >= 12) 12 else 0
            else -> hour
        }
        return existing.withHour(newHour).withMinute(minute).withSecond(0).withNano(0)
    }
}
