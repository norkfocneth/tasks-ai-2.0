package dev.taskai.domain

import java.time.ZonedDateTime
import java.util.Locale

/** Resolves a command without changing device state. Callers decide how to confirm it. */
object DeviceCommands {
    const val youtubeSearch = "Search YouTube"
    private val youtube = "(?:youtube|you tube|yt|यूट्यूब|यू ट्यूब)"
    private val youtubeRequests = listOf(
        Regex("""^(?:search|look up|find) (.+?) (?:on|in) $youtube$""", RegexOption.IGNORE_CASE),
        Regex("""^$youtube (?:pe|par|पे|पर) (.+?) (?:search (?:karo|kar do)|dikhao|dikhado|दिखाओ|सर्च करो|खोजो)$""", RegexOption.IGNORE_CASE),
    )

    const val scheduledAlarm = "Voice alarm"

    sealed interface Result {
        data class Ready(val plan: Plan) : Result
        data class Clarify(val question: String, val meridiemDraft: String? = null) : Result
        data object Unhandled : Result
    }

    private val alarmRequest = Regex(
        """^(?:please )?(?:(?:set|create) (?:an? |the )?alarm\b|alarm(?: (?:for|at|\d)|$))|(?:alarm|अलार्म) (?:set kar do|laga do|सेट कर दो|लगा दो)$"""
    )
    private val alarmHourWithoutPeriod = Regex("""(?:^| )(?:at |for )?(?:today |tomorrow )?(1[0-2]|0?[1-9])(?::[0-5]\d)?(?: today| tomorrow)?$""")
    private val periodReply = Regex("""(?i)^(?:(?:no|nahi|nahin)[ ,]+)?(am|pm|a\.m\.|p\.m\.|subah|shaam|सुबह|शाम)[.!।]?$""")
    private val timeWithoutPeriod = Regex("""(?<![\p{L}\p{N}:])(?:1[0-2]|0?[1-9])(?::[0-5]\d)?(?![\p{L}\p{N}:])""")
    private val timeWithPeriod = Regex("""\b\d{1,2}(?::\d{2})?\s*(?:am|pm)\b""")
    private val negated = Regex(
        """^(?:(?:please )?(?:do not|don't|dont|never)\b|mat\b|मत(?: |$))|(?:kholo|khol do|laga do) mat$"""
    )
    private val reminderEnding = Regex(""" (?:yaad dila dena|yaad dilana|yaad dila do)$""")
    private val reminderLead = Regex("""^(?:please\s+)?(?:remind\s+me(?:\s|$)|remind\s+(?:for|to|about)\s+|(?:set|add|create)\s+(?:an?\s+)?(?:spoken\s+|voice\s+)?reminder\b|reminder\s+(?:for|to|about|at|\d)\b)""")
    private val hinglishReminderCue = Regex("""\breminder\b.*\b(?:laga|lagao|rakh|set)\b""")

    fun resolve(raw: String, now: ZonedDateTime): Result {
        val text = HinglishNormalizer.normalizeTimeIdioms(raw).trim().trimEnd('.', '!', '।').trim()
            .map { if (it in '०'..'९') '0' + (it - '०') else it }.joinToString("")
            .replace(Regex("""\s+"""), " ")
        val lower = text.lowercase(Locale.ROOT)
        if (negated.containsMatchIn(lower)) return Result.Clarify("Okay. No action taken.")
        if (text.endsWith('?') && !lower.startsWith("remind me ")) return Result.Unhandled
        val videoQuery = youtubeRequests.firstNotNullOfOrNull { it.matchEntire(text)?.groupValues?.get(1) }
        if (!videoQuery.isNullOrBlank()) {
            val query = videoQuery.replace(Regex("""(?i) (?:ki videos?|की वीडियो)$"""), "").trim().take(250)
            if (query.isNotBlank()) return Result.Ready(Plan(youtubeSearch, query))
        }
        val hindi = text.replace("याद दिला देना", "yaad dila dena")
            .replace("याद दिलाना", "yaad dilana").replace("याद दिला दो", "yaad dila do")
            .replace("मुझे ", "").replace("आज ", "aaj ").replace("कल ", "kal ")
            .replace("सुबह ", "subah ").replace("शाम ", "shaam ").replace(" बजे", " baje")
        if (reminderLead.containsMatchIn(lower) ||
            reminderEnding.containsMatchIn(hindi.lowercase(Locale.ROOT)) ||
            hinglishReminderCue.containsMatchIn(lower)
        ) {
            val reminder = SpokenReminder.resolve(hindi, now)
            reminder.plan?.let { return Result.Ready(it) }
            Planner.parse(text, now)?.takeIf { it.kind == "Reminder" }?.let {
                return Result.Ready(it.copy(kind = SpokenReminder.kind))
            }
            return when (reminder.problem) {
                SpokenReminder.Problem.PAST_TIME -> Result.Clarify("That time has passed. What future time should I use?")
                SpokenReminder.Problem.AMBIGUOUS_TIME -> Result.Clarify("AM or PM?", text)
                SpokenReminder.Problem.INVALID_TIME -> Result.Clarify("Please correct the time in your reminder.")
                else -> Result.Unhandled
            }
        }
        VoiceAlarm.parse(text, now)?.let {
            return Result.Ready(Plan(scheduledAlarm, "Task AI alarm", it.toInstant().toEpochMilli()))
        }
        if (alarmRequest.containsMatchIn(lower)) {
            if (!timeWithPeriod.containsMatchIn(lower) && alarmHourWithoutPeriod.containsMatchIn(lower) &&
                !Regex("""\b(?:morning|evening)\b""").containsMatchIn(lower)
            ) return Result.Clarify("AM or PM?", text)
            return Result.Clarify("Use a future time with AM or PM, for example “Set an alarm for tomorrow at 6:30 AM.”")
        }
        return Planner.parse(text, now)?.takeUnless { it.kind == "Alarm" }?.let(Result::Ready)
            ?: Result.Unhandled
    }

    /** A bare period only applies to the immediately preceding ambiguous command. */
    fun completePeriod(draft: String, reply: String): String? {
        val period = periodReply.matchEntire(reply.trim())?.groupValues?.get(1)?.lowercase(Locale.ROOT)
            ?: return null
        val suffix = if (period in setOf("pm", "p.m.", "shaam", "शाम")) "PM" else "AM"
        val candidates = timeWithoutPeriod.findAll(draft).toList()
        val time = candidates.singleOrNull() ?: return null
        return draft.replaceRange(time.range, "${time.value} $suffix")
    }
}
