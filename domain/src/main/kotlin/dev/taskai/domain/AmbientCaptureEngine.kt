package dev.taskai.domain

import java.time.ZonedDateTime
import java.util.Locale

/**
 * Zero-friction offline extraction of real commitments, bills, medicine doses,
 * meetings, and deadlines from noisy notifications, shared text, or OCR screenshots.
 */
object AmbientCaptureEngine {
    data class CaptureCandidate(
        val title: String,
        val suggestedKind: String,
        val dueMillis: Long?,
        val sourceLabel: String,
        val snippet: String,
        val confidence: Double,
        val fingerprint: String,
    )

    private val noiseSpam = Regex(
        """(?i)\b(?:otp|one[- ]time password|verification code|cvv|debited|credited|a/c\s*xx|upi\s*ref|% off|flat \d+%|discount|coupon|flash sale|unsubscribe|promo|cashback|win rs|lottery|missed voice call|missed video call|typing\.\.\.|recording audio|Wait while messages|checking for new messages)\b"""
    )

    private val trivialBanter = setOf(
        "ok", "okay", "k", "kk", "hmm", "hmmm", "haan", "han", "ha", "acha", "accha",
        "theek", "thik", "thanks", "thank you", "shukriya", "gm", "gn", "good morning",
        "good night", "haha", "hehe", "lol", "nice", "cool", "bro", "yaar", "hi", "hello", "hey",
    )

    private val commitmentCues = Regex(
        """(?i)\b(?:call|meeting|meet|zoom|gmeet|teams|submit|submission|deadline|due|exam|test|viva|quiz|assignment|hackathon|project|pay|payment|bill|fee|fees|medicine|tablet|dose|dawai|doctor|appointment|interview|ppt|slides|send|bhej|bhejna|kal|parso|tomorrow|tonight|subah|shaam|raat|baje|remind|yaad)\b"""
    )

    private val urgencyNoiseSender = Regex("""(?i)\b(?:swiggy|zomato|amazon|flipkart|myntra|paytm|phonepe|hdfc|icici|sbi|axis|airtel|jio|uber|ola|irctc|bookmyshow)\b""")

    private val dueAmountOrBill = Regex("""(?i)\b(?:bill|fee|fees|rent|emi|recharge|invoice|payment)\b.*\b(?:due|last date|by|before|on)\b|\b(?:due date)\b""")
    private val meetingCue = Regex("""(?i)\b(?:call|meeting|meet|sync|standup|interview|session|zoom|gmeet|viva|class|lecture|appointment)\b""")
    private val explicitClock = Regex("""(?i)\b(\d{1,2})(?::(\d{2}))?\s*(am|pm|baje)\b""")
    private val relativeDay = Regex("""(?i)\b(?:(today|aaj)|(tomorrow|kal)|(parso|day after tomorrow)|(tonight|raat)|(subah|morning)|(shaam|evening))\b""")
    private val cleanPrefix = Regex("""(?i)^(?:please\s+|kindly\s+|hey\s+|hi\s+|bro\s+|yaar\s+|arre\s+|pls\s+)+""")

    /** Analyzes a single incoming notification (e.g., WhatsApp/Telegram/SMS/Email). */
    fun extractFromNotification(
        sourceApp: String,
        sender: String,
        body: String,
        now: ZonedDateTime = ZonedDateTime.now(),
    ): CaptureCandidate? {
        val raw = body.trim().replace(Regex("""\s+"""), " ")
        if (raw.length < 7) return null
        val norm = HinglishNormalizer.normalize(raw)
        if (norm in trivialBanter) return null
        if (noiseSpam.containsMatchIn(raw)) return null
        if (urgencyNoiseSender.containsMatchIn(sender) && !dueAmountOrBill.containsMatchIn(raw)) return null
        if (raw.endsWith('?') && !explicitClock.containsMatchIn(raw) && !dueAmountOrBill.containsMatchIn(raw)) return null
        if (!commitmentCues.containsMatchIn(raw) && !explicitClock.containsMatchIn(raw)) return null

        val sourceLabel = listOf(sourceApp.trim(), sender.trim()).filter { it.isNotBlank() }.joinToString(" · ")
            .ifBlank { "Notification" }
        return extractCore(raw, sender.trim(), sourceLabel, now)
    }

    /** Analyzes multi-line OCR text from a screenshot, WhatsApp chat photo, bill, or datesheet. */
    fun extractFromOcrText(
        sourceLabel: String,
        rawText: String,
        now: ZonedDateTime = ZonedDateTime.now(),
    ): List<CaptureCandidate> {
        val lines = rawText.lines()
            .map { it.trim().replace(Regex("""\s+"""), " ") }
            .filter { it.length >= 6 && !noiseSpam.containsMatchIn(it) }
            .distinct()
        if (lines.isEmpty()) return emptyList()

        val found = LinkedHashMap<String, CaptureCandidate>()
        var i = 0
        while (i < lines.size && found.size < 6) {
            val single = extractCore(lines[i], sender = "", sourceLabel = sourceLabel, now = now)
            if (single != null) {
                found.putIfAbsent(single.fingerprint, single)
                i++
            } else if (i + 1 < lines.size) {
                val merged = extractCore("${lines[i]} ${lines[i + 1]}", sender = "", sourceLabel = sourceLabel, now = now)
                if (merged != null) {
                    found.putIfAbsent(merged.fingerprint, merged)
                    i += 2
                } else {
                    i++
                }
            } else {
                i++
            }
        }
        return found.values.toList()
    }

    private fun extractCore(
        raw: String,
        sender: String,
        sourceLabel: String,
        now: ZonedDateTime,
    ): CaptureCandidate? {
        // 1. Direct dated deadline (Exam / Assignment / Hackathon / dated bill).
        val dlKind = Deadlines.kind(raw) ?: if (dueAmountOrBill.containsMatchIn(raw)) "Reminder" else null
        Deadlines.parse(raw, dlKind, now)?.let { plan ->
            val kind = if (plan.kind in Deadlines.kinds) plan.kind else SpokenReminder.kind
            val cleanTitle = polishTitle(plan.title, sender, kind)
            return CaptureCandidate(
                title = cleanTitle,
                suggestedKind = kind,
                dueMillis = plan.due,
                sourceLabel = sourceLabel,
                snippet = raw.take(180),
                confidence = 0.90,
                fingerprint = fingerprint(cleanTitle, plan.due),
            )
        }

        // 2. Spoken reminder / explicit set-reminder grammar.
        SpokenReminder.parse(raw, now)?.let { plan ->
            val cleanTitle = polishTitle(plan.title, sender, SpokenReminder.kind)
            return CaptureCandidate(
                title = cleanTitle,
                suggestedKind = SpokenReminder.kind,
                dueMillis = plan.due,
                sourceLabel = sourceLabel,
                snippet = raw.take(180),
                confidence = 0.88,
                fingerprint = fingerprint(cleanTitle, plan.due),
            )
        }

        // 3. Natural conversational promise/meeting/medicine/submission with clock or day cue.
        val clockMatch = explicitClock.find(raw)
        val dayMatch = relativeDay.find(raw)
        val hasActionNoun = meetingCue.containsMatchIn(raw) || dueAmountOrBill.containsMatchIn(raw) ||
            Regex("""(?i)\b(?:submit|send|bhej|bhejna|medicine|dawai|tablet|assignment|project|exam|quiz|viva|reply|form)\b""").containsMatchIn(raw)

        if (clockMatch != null && (hasActionNoun || sender.isNotBlank())) {
            val due = resolveClockWithDay(raw, clockMatch, now) ?: return null
            val stripped = stripTemporalTokens(raw)
            val title = polishTitle(stripped, sender, SpokenReminder.kind)
            if (title.length < 3) return null
            return CaptureCandidate(
                title = title,
                suggestedKind = SpokenReminder.kind,
                dueMillis = due,
                sourceLabel = sourceLabel,
                snippet = raw.take(180),
                confidence = 0.82,
                fingerprint = fingerprint(title, due),
            )
        }

        // 4. Strong day-only actionable commitment without clock -> stage for 9:00 AM / 6:00 PM follow-up.
        if (dayMatch != null && hasActionNoun) {
            val targetDate = when {
                dayMatch.groupValues[3].isNotBlank() -> now.toLocalDate().plusDays(2)
                dayMatch.groupValues[2].isNotBlank() -> now.toLocalDate().plusDays(1)
                else -> now.toLocalDate()
            }
            val defaultHour = when {
                dayMatch.groupValues[4].isNotBlank() || dayMatch.groupValues[6].isNotBlank() -> 20
                dayMatch.groupValues[5].isNotBlank() -> 9
                targetDate == now.toLocalDate() -> maxOf(now.hour + 2, 18).coerceAtMost(21)
                else -> 10
            }
            var dueZdt = targetDate.atTime(defaultHour, 0).atZone(now.zone)
            if (!dueZdt.isAfter(now)) dueZdt = now.plusHours(1)
            val due = dueZdt.toInstant().toEpochMilli()
            val stripped = stripTemporalTokens(raw)
            val title = polishTitle(stripped, sender, SpokenReminder.kind)
            if (title.length < 3) return null
            return CaptureCandidate(
                title = title,
                suggestedKind = SpokenReminder.kind,
                dueMillis = due,
                sourceLabel = sourceLabel,
                snippet = raw.take(180),
                confidence = 0.72,
                fingerprint = fingerprint(title, due),
            )
        }

        return null
    }

    private fun resolveClockWithDay(raw: String, match: MatchResult, now: ZonedDateTime): Long? {
        val rawHour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: 0
        val unit = match.groupValues[3].lowercase(Locale.ROOT)
        if (rawHour !in 0..23 || minute !in 0..59) return null

        val lower = raw.lowercase(Locale.ROOT)
        val hasMorning = Regex("""\b(?:morning|subah)\b""").containsMatchIn(lower)
        val hasEvening = Regex("""\b(?:evening|shaam|tonight|raat|night)\b""").containsMatchIn(lower)
        val hour24 = when {
            unit == "pm" -> (rawHour % 12) + 12
            unit == "am" -> rawHour % 12
            hasEvening && rawHour in 1..11 -> rawHour + 12
            hasMorning && rawHour == 12 -> 0
            rawHour in 1..7 -> rawHour + 12 // Afternoon/evening heuristics for bare 1..7 baje
            else -> rawHour
        }
        val dayShift = when {
            Regex("""\b(?:parso|day after tomorrow)\b""").containsMatchIn(lower) -> 2L
            Regex("""\b(?:tomorrow|kal)\b""").containsMatchIn(lower) -> 1L
            else -> 0L
        }
        var dt = now.toLocalDate().plusDays(dayShift).atTime(hour24, minute).atZone(now.zone)
        if (!dt.isAfter(now) && dayShift == 0L) {
            dt = dt.plusDays(1)
        }
        return if (dt.isAfter(now)) dt.toInstant().toEpochMilli() else null
    }

    private fun stripTemporalTokens(raw: String): String = raw
        .replace(cleanPrefix, "")
        .replace(explicitClock, " ")
        .replace(relativeDay, " ")
        .replace(Regex("""(?i)\b(?:at|on|by|before|pe|par|ko|ka|ki|ke|mein|karte hain|karna hai|kar lete hain|bhejna|hai|ho|karo)\b"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim(' ', '-', ':', ',', '.', '!', '?')

    private fun polishTitle(rawTitle: String, sender: String, kind: String): String {
        val cleaned = rawTitle.replace(cleanPrefix, "").trim(' ', '-', ':', ',', '.').take(72)
        if (sender.isNotBlank() && meetingCue.containsMatchIn(cleaned) && !cleaned.contains(sender, ignoreCase = true)) {
            return "$cleaned ($sender)".take(80)
        }
        return cleaned.ifBlank { if (kind in Deadlines.kinds) kind else "Follow up" }
    }

    fun fingerprint(title: String, dueMillis: Long?): String {
        val normTitle = HinglishNormalizer.normalize(title).replace(Regex("""[^\p{L}\p{N}]+"""), "")
        val hourBucket = (dueMillis ?: 0L) / 1_800_000L
        return "${normTitle.take(36)}_$hourBucket"
    }
}
