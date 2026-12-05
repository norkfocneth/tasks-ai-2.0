package dev.taskai.domain

import java.util.Locale

/**
 * Pure-Kotlin offline importer that parses user-exported ChatGPT conversations.json,
 * Gemini / JSONL chat logs, or plain-text personal prompts, extracting:
 * 1) User communication style traits (Hinglish/English mix, slang, preferred length, tone)
 * 2) Strictly personal memories, goals, subjects & daily routines (filtering out generic trivia/GK).
 */
object PersonalDatasetImporter {
    const val UNIVERSAL_MEMORY_PROMPT: String =
        "Summarize everything you know about me from our past chats into this exact structured format with zero extra commentary or fluff:\n" +
            "Name: <my name or nickname>\n" +
            "Language & Style: <languages I use (e.g., Hinglish, English, Hindi), tone, reply length preference, slang>\n" +
            "Studies/Work: <degree, branch, job, current projects, subjects>\n" +
            "Goals: <career, exam, fitness, or personal targets>\n" +
            "Daily Routine: <wake/sleep times, study/work hours, recurring habits>\n" +
            "Preferences: <likes, dislikes, preferred study methods, aliases/shortcuts>\n" +
            "Challenges: <tough subjects, blockers, distractions, weak areas>"

    data class ImportResult(
        val extractedMemories: List<String>,
        val styleSignature: String,
        val suggestedTone: String,
        val suggestedLength: String,
        val suggestedCasual: Boolean,
        val parsedUserMessages: Int,
        val detectedFormat: String,
        val extractedName: String? = null,
    )

    private val genericTriviaFilter = Regex(
        """(?i)\b(?:capital of|who invented|world war|mughal|history of|explain quantum|write an essay|python code to|def |class |SELECT \* FROM|http://|https://)\b"""
    )
    private val slangCandidates = listOf("yaar", "bhai", "bro", "boss", "dude", "sir", "dost")
    private val scheduleRoutineCue = Regex(
        """(?i)\b(?:wake up|uthta|sota|sleep|class|gym|college|office|workout|study|padhta|exam|deadline|subah|raat|routine|habit)\b"""
    )
    private val structuredHeaderRegex = Regex(
        """^(?:[-*•]\s*)?(?:\*{1,2}|#{1,3}\s*)?(Name|Language\s*(?:&|and)?\s*Style|Language|Style|Studies\s*/?\s*Work|Studies|Work|Goals?|Daily\s*Routine|Routine|Preferences?|Challenges?|Weaknesses?)(?:\*{1,2})?\s*:\s*(.*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val placeholderValue = Regex("""^(?:<[^>]+>|none|n/a|na|not\s+mentioned|not\s+specified|unknown|nothing|-+)$""", RegexOption.IGNORE_CASE)

    fun importRaw(rawText: String, maxMessages: Int = 600): ImportResult {
        val text = rawText.trim()
        if (text.isBlank()) {
            return ImportResult(emptyList(), "", "", "", false, 0, "Empty")
        }

        parseStructuredSummary(text)?.let { return it }

        val (userMsgs, format) = extractUserMessages(text, maxMessages)
        if (userMsgs.isEmpty()) {
            return ImportResult(emptyList(), "", "", "", false, 0, format)
        }

        // 1. Analyze personal communication style from user's own sentences
        var hinglishCount = 0
        var totalWords = 0
        val slangFreq = LinkedHashMap<String, Int>()
        var emojiHits = 0

        for (msg in userMsgs) {
            val lang = HinglishNormalizer.detectLanguage(msg)
            if (lang == "hi" || lang == "hinglish") hinglishCount++
            val words = msg.split(Regex("""\s+""")).filter { it.isNotBlank() }
            totalWords += words.size
            val norm = HinglishNormalizer.normalize(msg)
            for (s in slangCandidates) {
                if (Regex("""\b$s\b""").containsMatchIn(norm)) {
                    slangFreq[s] = (slangFreq[s] ?: 0) + 1
                }
            }
            if (msg.any { Character.getType(it) == Character.OTHER_SYMBOL.toInt() }) emojiHits++
        }

        val avgWords = totalWords.toDouble() / userMsgs.size.coerceAtLeast(1)
        val hinglishPct = (hinglishCount * 100) / userMsgs.size.coerceAtLeast(1)
        val topSlang = slangFreq.maxByOrNull { it.value }?.key
        val suggestedLength = if (avgWords <= 11.0) "short" else ""
        val suggestedCasual = topSlang != null || hinglishPct >= 25
        val suggestedTone = if (topSlang == "sir") "formal" else if (suggestedCasual) "friendly" else ""

        val sigParts = buildList {
            if (hinglishPct >= 30) add("Hinglish-heavy ($hinglishPct%)") else add("English-first")
            if (topSlang != null) add("uses '$topSlang'")
            if (avgWords <= 11.0) add("short punchy style") else add("detailed messages")
            if (emojiHits > 0) add("warm/expressive")
        }

        // 2. Extract durable personal facts, goals, routines & preferences (exclude world trivia/code dumps)
        val memories = LinkedHashSet<String>()
        var extractedName: String? = null
        for (msg in userMsgs) {
            if (msg.length < 4 || genericTriviaFilter.containsMatchIn(msg)) continue
            val facts = MemoryExtractor.extract(msg, fromProfileSetup = true)
            for (f in facts) {
                if (f.slotKey == "identity.name") {
                    extractedName = f.note.removePrefix("Name:").trim().takeIf { it.isNotBlank() }
                }
                if (f.note.length >= 6) memories.add(f.note.take(220))
            }
            if (memories.size < 25 && msg.length in 14..160 && !msg.endsWith('?') && scheduleRoutineCue.containsMatchIn(msg)) {
                val clean = msg.replace(Regex("""\s+"""), " ").trim()
                if (Regex("""(?i)\b(?:i |my |main |mujhe |mera |meri |mere )\b""").containsMatchIn(clean)) {
                    memories.add(clean)
                }
            }
            if (memories.size >= 25) break
        }

        return ImportResult(
            extractedMemories = memories.take(25),
            styleSignature = sigParts.joinToString(" · "),
            suggestedTone = suggestedTone,
            suggestedLength = suggestedLength,
            suggestedCasual = suggestedCasual,
            parsedUserMessages = userMsgs.size,
            detectedFormat = format,
            extractedName = extractedName,
        )
    }

    private fun parseStructuredSummary(raw: String): ImportResult? {
        if (raw.startsWith("{") || raw.startsWith("[")) return null
        val blocks = LinkedHashMap<String, MutableList<String>>()
        var currentHeader: String? = null
        var headerHits = 0

        for (line in raw.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val m = structuredHeaderRegex.matchEntire(trimmed)
            if (m != null) {
                headerHits++
                val canonical = canonicalHeader(m.groupValues[1])
                currentHeader = canonical
                val value = m.groupValues[2].trim().trimStart('*').trim()
                val list = blocks.getOrPut(canonical) { mutableListOf() }
                if (value.isNotBlank() && !placeholderValue.matches(value)) {
                    list.add(value)
                }
            } else if (currentHeader != null && (trimmed.startsWith("-") || trimmed.startsWith("*") || trimmed.startsWith("•"))) {
                val item = trimmed.trimStart('-', '*', '•', ' ').trim()
                if (item.isNotBlank() && !placeholderValue.matches(item)) {
                    blocks.getOrPut(currentHeader) { mutableListOf() }.add(item)
                }
            }
        }

        if (headerHits == 0) return null
        // Require either >= 2 structured headers or a single explicit Name:/Language & Style:/Studies/Work:/Goals:/Daily Routine:/Challenges: header
        val nonEmptyBlocks = blocks.filterValues { it.isNotEmpty() }
        if (nonEmptyBlocks.isEmpty()) return null

        val memories = LinkedHashSet<String>()
        var extractedName: String? = null
        var styleText = ""
        var suggestedTone = ""
        var suggestedLength = ""
        var suggestedCasual = false

        nonEmptyBlocks["Name"]?.firstOrNull()?.let { rawName ->
            val cleanName = rawName.replace(Regex("""[*_`]+"""), "").trim().take(40)
            if (cleanName.length >= 2 && !placeholderValue.matches(cleanName)) {
                extractedName = cleanName
                memories.add("Name: $cleanName")
            }
        }

        nonEmptyBlocks["Language & Style"]?.joinToString(", ")?.let { s ->
            styleText = s.take(180)
            val lower = s.lowercase(Locale.ROOT)
            val isHinglish = "hinglish" in lower || "hindi" in lower
            val isCasual = "casual" in lower || "friendly" in lower || "chill" in lower || "informal" in lower ||
                Regex("""\b(bhai|yaar|bro|buddy|dost)\b""").containsMatchIn(lower)
            val isFormal = "formal" in lower || "professional" in lower || Regex("""\bsir\b""").containsMatchIn(lower)
            val isShort = Regex("""\b(short|brief|crisp|concise|punchy|1\s*line|one\s*line|two\s*line)\b""").containsMatchIn(lower)
            val isDetailed = Regex("""\b(detailed|long|thorough|elaborate)\b""").containsMatchIn(lower)
            suggestedCasual = isCasual || (isHinglish && !isFormal)
            suggestedTone = when {
                isFormal -> "formal"
                suggestedCasual -> "friendly"
                else -> ""
            }
            suggestedLength = when {
                isShort -> "short"
                isDetailed -> "detailed"
                else -> ""
            }
        }

        for ((header, values) in nonEmptyBlocks) {
            if (header == "Name" || header == "Language & Style") continue
            val joined = values.joinToString("; ").trim().take(200)
            if (joined.length < 2 || genericTriviaFilter.containsMatchIn(joined)) continue
            val prefix = if (header == "Goals") "Goal" else header
            memories.add("$prefix: $joined".take(220))
            // Also extract alias definitions if present inside Preferences / Studies/Work
            for (v in values) {
                for (fact in MemoryExtractor.extract(v, fromProfileSetup = true)) {
                    if (fact.aliasPair != null) memories.add(fact.note.take(220))
                }
            }
        }

        val sigParts = buildList {
            if (styleText.isNotBlank()) add(styleText)
            if (suggestedTone == "friendly" && !styleText.contains("casual", true) && !styleText.contains("friendly", true)) add("friendly tone")
            if (suggestedLength == "short" && !styleText.contains("short", true)) add("short replies")
        }

        return ImportResult(
            extractedMemories = memories.take(25),
            styleSignature = sigParts.joinToString(" · "),
            suggestedTone = suggestedTone,
            suggestedLength = suggestedLength,
            suggestedCasual = suggestedCasual,
            parsedUserMessages = nonEmptyBlocks.size,
            detectedFormat = "Universal Memory Summary",
            extractedName = extractedName,
        )
    }

    private fun canonicalHeader(raw: String): String {
        val lower = raw.trim().lowercase(Locale.ROOT).replace(Regex("""\s+"""), " ")
        return when {
            lower == "name" -> "Name"
            lower.startsWith("language") || lower == "style" -> "Language & Style"
            lower.startsWith("stud") || lower == "work" -> "Studies/Work"
            lower.startsWith("goal") -> "Goals"
            lower.contains("routine") -> "Daily Routine"
            lower.startsWith("pref") -> "Preferences"
            lower.startsWith("challeng") || lower.startsWith("weak") -> "Challenges"
            else -> raw.trim()
        }
    }

    private fun extractUserMessages(raw: String, maxMessages: Int): Pair<List<String>, String> {
        val out = ArrayList<String>()
        // 1. Try JSON array (ChatGPT conversations.json or array of conversations/turns)
        if (raw.startsWith("[")) {
            val parsed = runCatching { MiniJson.parse(raw).asArr() }.getOrNull()
            if (parsed != null) {
                var isChatGpt = false
                for (entry in parsed) {
                    if (out.size >= maxMessages) break
                    val obj = entry.asObj()
                    val mapping = obj["mapping"]
                    if (mapping is Map<*, *>) {
                        isChatGpt = true
                        for (nodeAny in mapping.values) {
                            if (out.size >= maxMessages) break
                            val node = nodeAny.asObj()
                            val msg = node["message"]?.asObj() ?: continue
                            val author = msg["author"]?.asObj()?.get("role").asStr()
                            if (author == "user") {
                                val parts = msg["content"]?.asObj()?.get("parts")?.asArr().orEmpty()
                                val text = parts.joinToString(" ") { it.asStr() }.trim()
                                if (text.isNotBlank()) out.add(text.take(600))
                            }
                        }
                    } else {
                        collectTurns(obj, out, maxMessages)
                    }
                }
                if (out.isNotEmpty()) return out to if (isChatGpt) "ChatGPT Export" else "Chat JSON"
            }
        }

        // 2. Try single JSON object or JSONL lines (e.g., Gemini takeout / OpenAI JSONL / ShareGPT)
        if (raw.startsWith("{")) {
            val lines = raw.lineSequence().map { it.trim() }.filter { it.startsWith("{") }.toList()
            for (ln in lines) {
                if (out.size >= maxMessages) break
                val obj = runCatching { MiniJson.parse(ln).asObj() }.getOrNull() ?: continue
                collectTurns(obj, out, maxMessages)
            }
            if (out.isEmpty()) {
                val whole = runCatching { MiniJson.parse(raw).asObj() }.getOrNull()
                if (whole != null) collectTurns(whole, out, maxMessages)
            }
            if (out.isNotEmpty()) return out to "Gemini/JSONL"
        }

        // 3. Plain text / labeled chat lines / personal prompt lines
        for (line in raw.lineSequence()) {
            if (out.size >= maxMessages) break
            val clean = line.trim()
            if (clean.length < 4) continue
            val stripped = when {
                clean.startsWith("user:", true) -> clean.drop(5).trim()
                clean.startsWith("you:", true) -> clean.drop(4).trim()
                clean.startsWith("me:", true) -> clean.drop(3).trim()
                clean.startsWith("assistant:", true) || clean.startsWith("model:", true) || clean.startsWith("ai:", true) -> continue
                else -> clean
            }
            if (stripped.isNotBlank()) out.add(stripped.take(600))
        }
        return out to "Personal Text"
    }

    private fun collectTurns(obj: Map<String, Any?>, out: MutableList<String>, maxMessages: Int) {
        for (key in listOf("messages", "turns", "conversations", "contents", "history")) {
            val arr = obj[key]?.asArr() ?: continue
            for (item in arr) {
                if (out.size >= maxMessages) return
                val m = item.asObj()
                val role = (m["role"] ?: m["from"] ?: m["author"]).asStr().lowercase(Locale.ROOT)
                if (role in setOf("user", "human", "you", "me", "")) {
                    val content = m["content"].asStr().ifBlank { m["text"].asStr() }.ifBlank {
                        m["parts"]?.asArr()?.joinToString(" ") { p -> p.asObj()["text"].asStr().ifBlank { p.asStr() } }.orEmpty()
                    }
                    if (content.isNotBlank()) out.add(content.trim().take(600))
                }
            }
        }
        obj["prompt"]?.asStr()?.takeIf { it.isNotBlank() }?.let { if (out.size < maxMessages) out.add(it.take(600)) }
        obj["text"]?.asStr()?.takeIf { it.isNotBlank() }?.let { if (out.size < maxMessages) out.add(it.take(600)) }
    }
}
