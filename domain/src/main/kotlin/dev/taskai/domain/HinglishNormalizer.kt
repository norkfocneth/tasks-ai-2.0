package dev.taskai.domain

import java.util.Locale

/**
 * Normalizes multilingual English, Hinglish, and Hindi text, expands semantic concepts,
 * bridges personal aliases, and handles Indian time expressions and fuzzy string matching.
 */
object HinglishNormalizer {
    private val nonWord = Regex("""[^\p{L}\p{N}\s:./'-]""")
    private val multiSpace = Regex("""\s+""")
    private val hinglishHints = setOf(
        "hai", "hain", "kya", "kab", "kal", "aaj", "parso", "subah", "shaam", "dophar", "raat",
        "mujhe", "mere", "mera", "meri", "yaar", "bhai", "karo", "kar", "kholo", "baje", "padhai",
        "padhna", "kaam", "yaad", "dila", "rakh", "rakhna", "nahi", "nahin", "mat", "band", "hatao",
        "batao", "dikhao", "kaise", "kaisa", "kaisi", "aadat", "aadatein", "neend", "thak", "paani",
        "ho", "gaya", "karna", "chahiye", "wala", "pe", "par", "mein", "se", "ke", "ko", "liye",
        "bhul", "bhool", "jau", "jaaun", "jaau", "rha", "raha", "rahi", "bje",
    )

    private var synonyms: Map<String, List<String>> = defaultSynonyms()
    private var slang: Map<String, String> = defaultSlang()
    private var devanagariMap: Map<String, String> = defaultDevanagari()

    @Synchronized
    fun loadLexicon(jsonText: String) {
        runCatching {
            val root = MiniJson.parse(jsonText).asObj()
            val synObj = root["synonyms"].asObj()
            if (synObj.isNotEmpty()) {
                synonyms = synObj.mapValues { (_, v) -> v.asArr().map { it.asStr() }.filter { it.isNotBlank() } }
            }
            val slangObj = root["slang"].asObj()
            if (slangObj.isNotEmpty()) {
                slang = slangObj.mapValues { (_, v) -> v.asStr() }
            }
            val devObj = root["devanagariMap"].asObj()
            if (devObj.isNotEmpty()) {
                devanagariMap = devObj.mapValues { (_, v) -> v.asStr() }
            }
        }
    }

    fun normalize(text: String): String {
        var s = text.trim()
            .map { if (it in '०'..'९') '0' + (it - '०') else it }
            .joinToString("")
        for ((dev, rom) in devanagariMap.entries.sortedByDescending { it.key.length }) {
            if (dev in s) s = s.replace(dev, " $rom ")
        }
        s = s.lowercase(Locale.ROOT).replace(nonWord, " ")
        val tokens = s.split(multiSpace).filter { it.isNotBlank() }.map { slang[it] ?: it }
        return tokens.joinToString(" ").trim()
    }

    fun expandForSemantic(text: String, customAliases: Map<String, String> = emptyMap()): String {
        val norm = normalize(text)
        if (norm.isBlank()) return ""
        val extra = LinkedHashSet<String>()
        for ((key, syns) in synonyms) {
            val matched = if (' ' in key) norm.contains(key) else Regex("""\b${Regex.escape(key)}\b""").containsMatchIn(norm)
            if (matched) extra.addAll(syns)
        }
        for ((alias, expansion) in customAliases) {
            val key = normalize(alias)
            if (key.isNotBlank() && Regex("""\b${Regex.escape(key)}\b""").containsMatchIn(norm)) {
                extra.addAll(normalize(expansion).split(' ').filter { it.isNotBlank() })
            }
        }
        return if (extra.isEmpty()) norm else "$norm ${extra.joinToString(" ")}"
    }

    /** Detects whether text is primarily Devanagari Hindi ("hi"), Romanized Hinglish ("hinglish"), or English ("en"). */
    fun detectLanguage(text: String): String {
        if (text.any { it in '\u0900'..'\u097F' }) return "hi"
        val tokens = normalize(text).split(' ').filter { it.isNotBlank() }
        val hits = tokens.count { it in hinglishHints }
        return if (hits >= 1 && (hits >= 2 || tokens.size <= 6)) "hinglish" else "en"
    }

    /** Preprocesses natural Indian time idioms like "sawa 6", "paune 7", "sadhe 8", "dophar 2" into clean forms. */
    fun normalizeTimeIdioms(raw: String): String {
        var s = raw.trim()
        s = s.replace(Regex("""(?i)\b(?:sawa|सवा)\s+(\d{1,2})\b""")) { "${it.groupValues[1]}:15" }
        s = s.replace(Regex("""(?i)\b(?:sadhe|saade|साढ़े)\s+(\d{1,2})\b""")) { "${it.groupValues[1]}:30" }
        s = s.replace(Regex("""(?i)\b(?:paune|पौने)\s+(\d{1,2})\b""")) {
            val h = it.groupValues[1].toIntOrNull() ?: 12
            val prev = if (h <= 1) 12 else h - 1
            "$prev:45"
        }
        s = s.replace(Regex("""(?i)\b(?:dophar|dopahar|दोपहर)\b"""), "pm")
        s = s.replace(Regex("""(?i)(?<=\d)\s*bje\b"""), " baje")
        s = s.replace(Regex("""(?i)\bbje\b"""), "baje")
        return s
    }

    /** Damerau-Levenshtein similarity in [0.0, 1.0] for typo-tolerant app/entity matching. */
    fun similarity(a: String, b: String): Double {
        if (a == b) return 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val maxLen = maxOf(a.length, b.length)
        val dist = damerauLevenshtein(a, b)
        return (1.0 - dist.toDouble() / maxLen).coerceIn(0.0, 1.0)
    }

    private fun damerauLevenshtein(a: String, b: String): Int {
        val m = a.length
        val n = b.length
        val d = Array(m + 1) { IntArray(n + 1) }
        for (i in 0..m) d[i][0] = i
        for (j in 0..n) d[0][j] = j
        for (i in 1..m) {
            for (j in 1..n) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var best = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    best = minOf(best, d[i - 2][j - 2] + 1)
                }
                d[i][j] = best
            }
        }
        return d[m][n]
    }

    private fun defaultSynonyms(): Map<String, List<String>> = mapOf(
        "padhai" to listOf("study", "exam", "revision", "academics"),
        "padhna" to listOf("study", "read", "learn", "revision"),
        "pariksha" to listOf("exam", "test", "paper"),
        "kaam" to listOf("task", "work", "assignment", "todo"),
        "khatam" to listOf("finish", "done", "complete"),
        "ho gaya" to listOf("done", "finished", "completed"),
        "kar liya" to listOf("done", "finished", "completed"),
        "yaad dila" to listOf("remind", "reminder"),
        "yaad rakh" to listOf("remember", "memory", "save"),
        "yaad" to listOf("memory", "recall"),
        "dhyan" to listOf("focus", "concentration"),
        "mann" to listOf("focus", "mood", "motivation"),
        "aaj" to listOf("today"),
        "kal" to listOf("tomorrow"),
        "parso" to listOf("day after tomorrow"),
        "subah" to listOf("morning", "am"),
        "shaam" to listOf("evening", "pm"),
        "raat" to listOf("night", "pm"),
        "aadat" to listOf("habit", "pattern", "routine"),
        "aadatein" to listOf("habits", "patterns", "routine"),
        "tareeka" to listOf("method", "pattern", "style"),
        "neend" to listOf("sleep", "tired", "rest", "fatigue"),
        "thak" to listOf("tired", "fatigue", "exhausted", "burnout"),
        "paani" to listOf("water", "hydration"),
        "kholo" to listOf("open", "launch", "start"),
        "band" to listOf("cancel", "stop", "close"),
        "hatao" to listOf("delete", "remove", "cancel"),
        "badlo" to listOf("change", "move", "reschedule"),
        "mat" to listOf("dont", "not", "never"),
        "nahi" to listOf("no", "not"),
    )

    private fun defaultSlang(): Map<String, String> = mapOf(
        "kl" to "kal", "mrng" to "morning", "evng" to "evening", "tmrw" to "tomorrow",
        "krdo" to "kar do", "krna" to "karna", "kro" to "karo", "bje" to "baje",
        "subh" to "subah", "sham" to "shaam", "mjhe" to "mujhe", "btao" to "batao",
        "yt" to "youtube", "watsapp" to "whatsapp", "spotyfi" to "spotify", "plz" to "please",
        "exm" to "exam", "papr" to "paper",
    )

    private fun defaultDevanagari(): Map<String, String> = mapOf(
        "अलार्म" to "alarm", "रिमाइंडर" to "reminder", "असाइनमेंट" to "assignment",
        "परीक्षा" to "exam", "हैकाथॉन" to "hackathon", "यूट्यूब" to "youtube",
        "सुबह" to "subah", "शाम" to "shaam", "आज" to "aaj", "कल" to "kal",
        "बजे" to "baje", "खोलो" to "kholo", "लगा दो" to "laga do",
        "याद दिला दो" to "yaad dila do", "याद रखना" to "yaad rakhna",
        "बंद कर दो" to "band kar do", "हो गया" to "ho gaya", "पढ़ाई" to "padhai",
    )
}
