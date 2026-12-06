package dev.taskai.domain

import java.time.*
import java.time.temporal.ChronoUnit
import java.util.Locale

object Deadlines {
    val kinds = setOf("Exam", "Assignment", "Hackathon")
    private val numeric = Regex("""\b(?:(\d{4})-(\d{1,2})-(\d{1,2})|(\d{1,2})[./-](\d{1,2})[./-](\d{4}))\b""")
    private val monthDate = Regex("""\b(\d{1,2})(?:st|nd|rd|th)?\s+(jan\w*|feb\w*|mar\w*|apr\w*|may|jun\w*|jul\w*|aug\w*|sep\w*|oct\w*|nov\w*|dec\w*)(?:[, ]+([0-9]{4}))?\b""", RegexOption.IGNORE_CASE)
    private val relative = Regex("""\b(\d+|ek|one|two|do|five|paanch|ten|das)\s*(days?|din|weeks?|hafte?|hafta|months?|mahine?|mahina)\b""", RegexOption.IGNORE_CASE)
    private val tomorrow = Regex("""(?i)(?<![\p{L}\p{M}])(?:tomorrow|kal|कल)(?![\p{L}\p{M}])""")
    private val dayAfter = Regex("""(?i)(?<![\p{L}\p{M}])(?:day after tomorrow|parso|परसों)(?![\p{L}\p{M}])""")
    private val weekday = Regex("""(?i)(?<![\p{L}\p{M}])(?:next\s+)?(monday|tuesday|wednesday|thursday|friday|saturday|sunday|somwar|mangalwar|budhwar|guruwar|shukrawar|shaniwar|ravivar)(?![\p{L}\p{M}])""")
    private val past = Regex("""(?i)(?<![\p{L}\p{M}])(?:yesterday|was|tha|thi|था|थी|थे)(?![\p{L}\p{M}])""")
    private val clock = Regex(
        """(?i)(?:(?<![\p{L}\p{N}])(am|pm|subah|morning|savere|dophar|dopahar|afternoon|shaam|sham|evening|raat|night|सुबह|दोपहर|शाम|रात)\s*(?:ke|ko|me|mein|pe|par)?\s*)?\b(\d{1,2})(?::(\d{2}))?\s*(am|pm|baje|बजे)?(?:\s*(?:ke|ko|me|mein|pe|par))?(?:\s+(am|pm|subah|morning|savere|dophar|dopahar|afternoon|shaam|sham|evening|raat|night|सुबह|दोपहर|शाम|रात)(?![\p{L}\p{N}]))?"""
    )
    private val amPeriods = setOf("am", "subah", "morning", "savere", "सुबह")
    private val pmPeriods = setOf("pm", "dophar", "dopahar", "afternoon", "shaam", "sham", "evening", "raat", "night", "दोपहर", "शाम", "रात")

    fun kind(s: String): String? = when {
        Regex("""hackathon|hackthon|hackaton|registration|हैकाथॉन""", RegexOption.IGNORE_CASE).containsMatchIn(s) -> "Hackathon"
        Regex("""assignment|assgn|assgnmnt|asignmnt|submission|असाइनमेंट""", RegexOption.IGNORE_CASE).containsMatchIn(s) -> "Assignment"
        Regex("""exam|\bexm\b|paper|\bpapr\b|datesheet|परीक्षा|एग्जाम|एग्ज़ाम""", RegexOption.IGNORE_CASE).containsMatchIn(s) -> "Exam"
        else -> null
    }

    fun parse(line: String, fallback: String?, now: ZonedDateTime): Plan? = runCatching {
        val digitFixed = line.map { c -> if (c in '०'..'९') ('0'.code + c.code - '०'.code).toChar() else c }.joinToString("")
            .replace("दस दिन", "10 din")
            .replace("एक महीने", "1 month")
            .replace("एक माह", "1 month")
            .replace(Regex("""(?i)\bek\s+(?:mahine|mahina)\b"""), "1 month")
            .replace(Regex("""(?i)\bek\s+(?:hafte|hafta)\b"""), "1 week")
            .replace("दिन बाद", "din baad")
            .replace("महीने बाद", "months later")
        val normalized = HinglishNormalizer.normalizeTimeIdioms(digitFixed)
            .replace(Regex("""(?i)\bexm\b"""), "exam")
            .replace(Regex("""(?i)\bpapr\b"""), "paper")
            .replace(Regex("""(?i)\bsubh\b"""), "subah")
            .replace(Regex("""(?i)\bsham\b"""), "shaam")
            .replace(Regex("""(?i)\b(?:assgn|assgnmnt|asignmnt)\b"""), "assignment")
            .replace(Regex("""(?i)\b(?:hackthon|hackaton)\b"""), "hackathon")
        val kind = kind(normalized) ?: fallback ?: return null
        val parts = normalized.split('|', limit = 2)
        val head = parts.first()
        val n = numeric.find(head)
        val m = monthDate.find(head)
        val r = relative.find(head)
        val today = now.toLocalDate()
        val (date, dateRange) = when {
            n != null -> {
                val g = n.groupValues
                (if (g[1].isNotEmpty()) LocalDate.of(g[1].toInt(), g[2].toInt(), g[3].toInt())
                else LocalDate.of(g[6].toInt(), g[5].toInt(), g[4].toInt())) to n.range
            }
            m != null -> {
                val month = Month.values().first { it.name.startsWith(m.groupValues[2].take(3).uppercase(Locale.ROOT)) }
                val d = LocalDate.of(m.groupValues[3].toIntOrNull() ?: today.year, month, m.groupValues[1].toInt())
                (if (m.groupValues[3].isEmpty() && d < today) d.plusYears(1) else d) to m.range
            }
            r != null -> {
                val count = when (val s = r.groupValues[1].lowercase()) {
                    "one", "ek" -> 1L; "two", "do" -> 2L; "five", "paanch" -> 5L; "ten", "das" -> 10L; else -> s.toLong()
                }
                val unit = r.groupValues[2].lowercase()
                val d = when {
                    unit.startsWith("m") -> today.plusMonths(count)
                    unit.startsWith("w") || unit.startsWith("h") -> today.plusWeeks(count)
                    else -> today.plusDays(count)
                }
                d to r.range
            }
            else -> {
                val tMatch = tomorrow.find(head)?.takeUnless { past.containsMatchIn(head) }
                val pMatch = dayAfter.find(head)?.takeUnless { past.containsMatchIn(head) }
                val wMatch = weekday.find(head)?.takeUnless { past.containsMatchIn(head) }
                when {
                    pMatch != null -> today.plusDays(2) to pMatch.range
                    tMatch != null -> today.plusDays(1) to tMatch.range
                    wMatch != null -> {
                        val targetDow = parseWeekday(wMatch.groupValues[1])
                        var d = today.plusDays(1)
                        while (d.dayOfWeek != targetDow) d = d.plusDays(1)
                        d to wMatch.range
                    }
                    else -> return@runCatching null
                }
            }
        }
        val token = head.substring(dateRange.first, dateRange.last + 1)

        var matchedClock: MatchResult? = null
        var resolvedHour = 9
        var resolvedMin = 0
        for (cm in clock.findAll(head)) {
            if (cm.range.first <= dateRange.last && cm.range.last >= dateRange.first) continue
            val prePeriod = cm.groupValues[1].lowercase(Locale.ROOT)
            val h = cm.groupValues[2].toIntOrNull() ?: continue
            val minStr = cm.groupValues[3]
            val suffix = cm.groupValues[4].lowercase(Locale.ROOT)
            val postPeriod = cm.groupValues[5].lowercase(Locale.ROOT)
            if (prePeriod.isBlank() && suffix.isBlank() && postPeriod.isBlank() && minStr.isBlank()) continue
            val min = minStr.toIntOrNull() ?: 0
            if (min !in 0..59) continue

            val isAm = prePeriod in amPeriods || suffix == "am" || postPeriod in amPeriods
            val isPm = prePeriod in pmPeriods || suffix == "pm" || postPeriod in pmPeriods
            if (isAm && isPm) return@runCatching null

            val h24 = when {
                isAm -> {
                    if (h !in 1..12) continue
                    h % 12
                }
                isPm -> {
                    if (h !in 1..12) continue
                    (h % 12) + 12
                }
                suffix == "baje" || suffix == "बजे" -> {
                    when (h) {
                        in 13..23 -> h
                        12 -> 12
                        in 7..11 -> h
                        in 1..6 -> h + 12
                        else -> continue
                    }
                }
                else -> {
                    if (h !in 0..23) continue
                    h
                }
            }
            matchedClock = cm
            resolvedHour = h24
            resolvedMin = min
            break
        }

        val at = date.atTime(resolvedHour, resolvedMin).atZone(now.zone)
        require(at > now)
        var title = head
        val kiMatch = Regex("""(?i)^(.+?)\b(?:ki|that)\s+(.+)$""").matchEntire(head)
        if (kiMatch != null) {
            val preKi = kiMatch.groupValues[1]
            val postKi = kiMatch.groupValues[2]
            if (Regex("""(?i)\b(?:bhul|bhool|karna|krna|rha|raha|rahi|jau|jaaun|jaau|yaad|remind)\b""").containsMatchIn(preKi) &&
                postKi.isNotBlank()
            ) {
                title = postKi
            }
        }
        if (matchedClock != null) {
            val tv = matchedClock.value.trim()
            title = title.replace(
                Regex("""(?i)(?:\b(?:at|on|by|pe|par|ko|me|mein)\s+)?${Regex.escape(tv)}(?:\s+\b(?:ke|ko|pe|par|me|mein)\b)?"""),
                " ",
            )
        }
        title = title.replace(
            Regex("""(?i)(?:\b(?:is|due|in|by|at|on)\s+)?${Regex.escape(token)}(?:\s+\b(?:away|baad|later|ko)\b)?"""),
            " ",
        )
        title = title
            .replace(Regex("""(?i)\b(?:kal|aaj|parso|tomorrow|today)\b"""), " ")
            .replace(Regex("""(?i)\b(?:bhul|bhool|na|naa|rha|raha|rahi|jau|jaaun|jaau|karna|krna|kar|me|mein|main|mera|meri|mere|miss|yaad|rakhna|dila|dilana|dilaun|remind|reminder)\b"""), " ")
            .replace(Regex("""(?i)\baway\b"""), " ")
            .replace(Regex("""(?i)\b(?:hai|hoga)\b(?=\s|$)"""), " ")
            .replace(Regex("""(?i)^\s*(?:due|in|by|at|on|baad|later|ko|ka|ki|ke)\b"""), " ")
            .replace(Regex("""(?i)\b(?:due|in|by|at|on|baad|later|ko|ka|ki|ke)\s*$"""), " ")
            .replace(Regex("""\s{2,}"""), " ")
            .trim(' ', '-', ':', ',')
            .trim()
        if (kind == "Exam") {
            val withoutPaper = title.replace(Regex("""(?i)\b(?:paper|datesheet)\b"""), " ").replace(Regex("""\s{2,}"""), " ").trim()
            if (withoutPaper.isNotBlank()) title = withoutPaper
        }
        if (kind == "Assignment" && title.equals("assignment submit", ignoreCase = true)) {
            title = "Submit Assignment"
        }
        title = formatDeadlineTitle(title, kind).ifBlank { kind }
        Plan(kind, (title + (parts.getOrNull(1)?.let { "\n" + it.trim() } ?: "")).trim(), at.toInstant().toEpochMilli())
    }.getOrNull()

    fun next(due: Long, after: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val end = Instant.ofEpochMilli(due).atZone(zone)
        return listOf(10L,5L,2L,1L,0L).map {
            if(it == 0L) due else end.toLocalDate().minusDays(it).atTime(9,0).atZone(zone).toInstant().toEpochMilli()
        }.firstOrNull { it > after }
    }
    fun countdown(due: Long, today: LocalDate = LocalDate.now()): String {
        val days = ChronoUnit.DAYS.between(today, Instant.ofEpochMilli(due).atZone(ZoneId.systemDefault()).toLocalDate())
        return when { days < 0 -> "${-days} din overdue"; days == 0L -> "Aaj"; days == 1L -> "Kal"; else -> "$days din" }
    }

    private fun formatDeadlineTitle(raw: String, kind: String): String {
        if (raw.isBlank()) return ""
        val acronyms = setOf("os", "dbms", "cn", "dsa", "oops", "oop", "toc", "coa", "ai", "ml", "dl", "sql", "gate", "jee", "neet", "upsc", "cat", "gre")
        val stopLower = setOf("my", "at", "in", "on", "near", "the", "a", "an", "and", "or", "for", "of", "to")
        val words = raw.split(Regex("""\s+""")).filter { it.isNotBlank() }
        val normalizedWords = words.mapIndexed { idx, w ->
            val low = w.lowercase(Locale.ROOT)
            when {
                low in acronyms -> low.uppercase(Locale.ROOT)
                low == "exam" -> "Exam"
                low == "assignment" -> "Assignment"
                low == "hackathon" -> "Hackathon"
                idx == 0 && low !in stopLower -> w.replaceFirstChar { it.uppercase(Locale.ROOT) }
                else -> w
            }
        }
        var res = normalizedWords.joinToString(" ").trim()
        if (kind == "Exam" && !Regex("""(?i)\b(?:exam|test|viva|quiz)\b""").containsMatchIn(res)) {
            val venueIdx = Regex("""(?i)\s+(?:at|in|near)\s+""").find(res)?.range?.first
            res = if (venueIdx != null) {
                res.substring(0, venueIdx).trim() + " Exam " + res.substring(venueIdx).trim()
            } else {
                "$res Exam"
            }
        }
        return res.trim()
    }

    private fun parseWeekday(token: String): DayOfWeek = when (token.lowercase(Locale.ROOT)) {
        "monday", "somwar" -> DayOfWeek.MONDAY
        "tuesday", "mangalwar" -> DayOfWeek.TUESDAY
        "wednesday", "budhwar" -> DayOfWeek.WEDNESDAY
        "thursday", "guruwar" -> DayOfWeek.THURSDAY
        "friday", "shukrawar" -> DayOfWeek.FRIDAY
        "saturday", "shaniwar" -> DayOfWeek.SATURDAY
        else -> DayOfWeek.SUNDAY
    }
}
