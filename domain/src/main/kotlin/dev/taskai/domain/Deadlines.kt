package dev.taskai.domain

import java.time.*
import java.time.temporal.ChronoUnit
import java.util.Locale

object Deadlines {
    val kinds = setOf("Exam", "Assignment", "Hackathon")
    private val numeric = Regex("""\b(?:(\d{4})-(\d{1,2})-(\d{1,2})|(\d{1,2})[./-](\d{1,2})[./-](\d{4}))\b""")
    private val monthDate = Regex("""\b(\d{1,2})(?:st|nd|rd|th)?\s+(jan\w*|feb\w*|mar\w*|apr\w*|may|jun\w*|jul\w*|aug\w*|sep\w*|oct\w*|nov\w*|dec\w*)(?:[, ]+([0-9]{4}))?\b""", RegexOption.IGNORE_CASE)
    private val relative = Regex("""\b(\d+|ek|one|ten|das|five|paanch)\s*(days?|din|months?|mahine?|mahina)\b""", RegexOption.IGNORE_CASE)
    private val tomorrow = Regex("""(?i)(?<![\p{L}\p{M}])(?:tomorrow|kal|कल)(?![\p{L}\p{M}])""")
    private val dayAfter = Regex("""(?i)(?<![\p{L}\p{M}])(?:day after tomorrow|parso|परसों)(?![\p{L}\p{M}])""")
    private val weekday = Regex("""(?i)(?<![\p{L}\p{M}])(?:next\s+)?(monday|tuesday|wednesday|thursday|friday|saturday|sunday|somwar|mangalwar|budhwar|guruwar|shukrawar|shaniwar|ravivar)(?![\p{L}\p{M}])""")
    private val past = Regex("""(?i)(?<![\p{L}\p{M}])(?:yesterday|was|tha|thi|था|थी|थे)(?![\p{L}\p{M}])""")
    private val clock = Regex("""\b(\d{1,2})(?::(\d{2})\s*(am|pm)?|\s*(am|pm))\b""", RegexOption.IGNORE_CASE)
    fun kind(s: String): String? = when {
        Regex("hackathon|registration|हैकाथॉन", RegexOption.IGNORE_CASE).containsMatchIn(s) -> "Hackathon"
        Regex("assignment|submission|असाइनमेंट", RegexOption.IGNORE_CASE).containsMatchIn(s) -> "Assignment"
        Regex("exam|paper|datesheet|परीक्षा|एग्जाम|एग्ज़ाम", RegexOption.IGNORE_CASE).containsMatchIn(s) -> "Exam"
        else -> null
    }

    fun parse(line: String, fallback: String?, now: ZonedDateTime): Plan? = runCatching {
        val normalized = line.map { c -> if(c in '०'..'९') ('0'.code+c.code-'०'.code).toChar() else c }.joinToString("")
            .replace("दस दिन","10 din").replace("एक महीने","1 month").replace("एक माह","1 month")
            .replace("दिन बाद","din baad").replace("महीने बाद","months later")
        val kind = kind(normalized) ?: fallback ?: return null
        val parts = normalized.split('|', limit = 2)
        val head = parts.first()
        val n = numeric.find(head)
        val m = monthDate.find(head)
        val r = relative.find(head)
        val today = now.toLocalDate()
        val (date, token) = when {
            n != null -> {
                val g = n.groupValues
                (if (g[1].isNotEmpty()) LocalDate.of(g[1].toInt(), g[2].toInt(), g[3].toInt())
                else LocalDate.of(g[6].toInt(), g[5].toInt(), g[4].toInt())) to n.value
            }
            m != null -> {
                val month = Month.values().first { it.name.startsWith(m.groupValues[2].take(3).uppercase(Locale.ROOT)) }
                val d = LocalDate.of(m.groupValues[3].toIntOrNull() ?: today.year, month, m.groupValues[1].toInt())
                (if (m.groupValues[3].isEmpty() && d < today) d.plusYears(1) else d) to m.value
            }
            r != null -> {
                val count = when (val s = r.groupValues[1].lowercase()) {
                    "one","ek" -> 1L; "ten","das" -> 10L; "five","paanch" -> 5L; else -> s.toLong()
                }
                (if(r.groupValues[2].lowercase().startsWith("m")) today.plusMonths(count) else today.plusDays(count)) to r.value
            }
            else -> {
                val tMatch = tomorrow.find(head)?.takeUnless { past.containsMatchIn(head) }
                val pMatch = dayAfter.find(head)?.takeUnless { past.containsMatchIn(head) }
                val wMatch = weekday.find(head)?.takeUnless { past.containsMatchIn(head) }
                when {
                    pMatch != null -> today.plusDays(2) to pMatch.value
                    tMatch != null -> today.plusDays(1) to tMatch.value
                    wMatch != null -> {
                        val targetDow = parseWeekday(wMatch.groupValues[1])
                        var d = today.plusDays(1)
                        while (d.dayOfWeek != targetDow) d = d.plusDays(1)
                        d to wMatch.value
                    }
                    else -> return@runCatching null
                }
            }
        }
        val time = clock.find(head)
        val hour = time?.let {
            val h = it.groupValues[1].toInt()
            val a = (it.groupValues[3]+it.groupValues[4]).lowercase()
            if (a.isEmpty()) h else { require(h in 1..12); h%12 + if(a=="pm") 12 else 0 }
        } ?: 9
        val at = date.atTime(hour,time?.groupValues?.get(2)?.toIntOrNull() ?: 0).atZone(now.zone)
        require(at > now)
        var title = head.replace(token,"")
        if(time != null) title = title.replace(time.value,"")
        title = title.replace(Regex("""(?i)\s+\b(due|in|by|at|on|baad|later|ko|hai)\b(?=\s|$)""")," ").replace(Regex("""\s{2,}""")," ")
        title = title.trim(' ', '-', ':', ',').trim().ifBlank { kind }
        Plan(kind, (title + (parts.getOrNull(1)?.let { "\n"+it.trim() } ?: "")).trim(), at.toInstant().toEpochMilli())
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
