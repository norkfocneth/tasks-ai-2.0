package dev.taskai.domain

import java.util.Locale

/**
 * Extracts structured personal facts, preferences, goals, aliases, and episodic context
 * from natural Hinglish/Hindi/English messages without requiring any cloud LLM.
 */
object MemoryExtractor {
    data class ExtractedFact(
        val slotKey: String,
        val kind: String, // "Profile" or "Memory"
        val note: String,
        val tags: List<String>,
        val salience: Double = 1.0,
        val aliasPair: Pair<String, String>? = null,
    )

    private val explicitNameEn = Regex("""(?i)\b(?:my name is|call me)\s+([a-z\u0900-\u097F][a-z\u0900-\u097F\s.'-]{0,27}?)(?=\s*(?:[.!,।]| and | aur | from | in | at | based |$))""")
    private val iAmNameEn = Regex("""(?i)\b(?:i am|i'm)\s+([a-z\u0900-\u097F][a-z\u0900-\u097F\s.'-]{0,27}?)(?=\s*(?:[.!,।]| and | aur | from | in | at | based |$))""")
    private val structuredName = Regex("""(?i)^name\s*:\s*([a-z\u0900-\u097F][a-z\u0900-\u097F\s.'-]{0,27})$""")
    private val nameHi = Regex("""(?i)\b(?:mera naam|मेरा नाम)\s+([a-z\u0900-\u097F][a-z\u0900-\u097F\s.'-]{0,27}?)\s+(?:hai|है)\b""")
    private val locationEn = Regex("""(?i)\b(?:i am from|i'm from|i live in|i stay in|based in)\s+([a-zA-Z\u0900-\u097F][a-zA-Z\u0900-\u097F\s,.-]{1,48})""")
    private val nameTailLocationEn = Regex("""(?i)\b(?:my name is|i am|i'm)\s+(?-i:[A-Z\u0900-\u097F][a-z\u0900-\u097F.'-]{1,24})(?:\s+(?-i:[A-Z\u0900-\u097F][a-z\u0900-\u097F.'-]{1,24}))?\s+(?:from|based in)\s+((?-i:[A-Z\u0900-\u097F])[a-zA-Z\u0900-\u097F\s,.-]{1,40})""")
    private val locationHi = Regex("""(?i)\b(?:main|mein|मैं)\s+([a-zA-Z\u0900-\u097F][a-zA-Z\u0900-\u097F\s,.-]{1,40}?)\s+(?:se hoon|se hun|mein rehta hoon|mein rehti hoon|से हूँ|में रहता हूँ|में रहती हूँ)\b""")

    private val nonNameWords = setOf(
        "sir", "bro", "bhai", "yaar", "boss", "buddy", "dost", "madam",
        "bored", "stuck", "sleepy", "hungry", "thirsty", "confused", "happy", "sad", "angry",
        "anxious", "exhausted", "sick", "ill", "late", "early", "ready", "alone", "sorry",
        "done", "frustrated", "lost", "depressed", "motivated", "demotivated", "chill",
        "okay", "ok", "tired", "busy", "stressed", "free", "good", "fine", "great", "well",
        "bad", "upset", "worried", "scared", "nervous", "excited", "awake", "asleep",
        "overwhelmed", "drained", "lazy", "unwell", "calm", "relaxed", "tense", "annoyed",
        "irritated", "disappointed", "proud", "grateful", "thankful", "focused", "distracted",
        "able", "unable", "sure", "certain", "right", "wrong", "available", "present", "absent",
        "offline", "online", "here", "there", "home", "back", "out", "away",
        "a", "an", "the", "my", "your", "his", "her", "this", "that", "it",
        "not", "very", "so", "really", "quite", "too", "super", "totally", "literally", "just",
        "still", "already", "also", "almost", "nearly", "pretty", "kind", "sort",
        "from", "in", "at", "on", "to", "for", "with", "about", "as", "by", "of", "into",
        "going", "coming", "doing", "trying", "feeling", "getting", "having", "looking",
        "waiting", "thinking", "planning", "preparing", "studying", "working", "building",
        "learning", "living", "staying", "taking", "making", "running", "eating", "sleeping",
        "later", "tomorrow", "today", "tonight", "now", "soon", "anytime", "maybe", "please",
        "thaka", "thaki", "pareshan", "udaas", "khush", "bore", "ready",
    )
    private val disallowedFollowUp = Regex("""^\s+(?:with|of|on|to|for|about|as|by|into|onto|because|since|that|which|who|trying|feeling|doing|going)\b""", RegexOption.IGNORE_CASE)

    private val studyEn = Regex("""(?i)\b(?:i am studying|i'm studying|i study|i am in|i'm in)\s+([^.!?।]{3,90})""")
    private val studyHi = Regex("""(?i)\b(?:main|mein|मैं)\s+([^.!?।]{3,80}?)\s+(?:padh raha|padh rahi|mein hoon|kar raha|kar rahi|student hoon)\b""")

    private val buildingEn = Regex("""(?i)\b(?:i am building|i'm building|i am working on|my project is|main .* bana raha)\s+([^.!?।]{3,90})""")

    private val goalEn = Regex("""(?i)\b(?:my goal is|my target is|i want to crack|i want to become|i am aiming for)\s+([^.!?।]{3,100})""")
    private val goalHi = Regex("""(?i)\b(?:mera goal|mera target|mera lakshya|मेरा लक्ष्य)\s+([^.!?।]{3,90}?)\s+(?:hai|है)\b""")

    private val studyTimePref = Regex("""(?i)\b(?:i prefer studying|i study best|best study time|mera best .* time|padhna pasand|padhta hoon|padhti hoon)\b[^.!?।]{0,80}""")
    private val wakeSleepPref = Regex("""(?i)\b(?:i (?:usually )?(?:wake up|sleep)|main .* (?:uthta|uthti|sota|soti) hoon)\b[^.!?।]{0,70}""")
    private val focusBlockPref = Regex("""(?i)\b(?:i focus best|pomodoro|deep work)\b[^.!?।]{0,80}""")

    private val likeEn = Regex("""(?i)\b(?:i like|i love|i prefer)\s+([^.!?।]{2,70})""")
    private val dislikeEn = Regex("""(?i)\b(?:i hate|i dislike|i don't like|i dont like)\s+([^.!?।]{2,70})""")
    private val likeHi = Regex("""(?i)\b(?:mujhe|mjhe|मुझे)\s+([^.!?।]{2,70}?)\s+(?:bahut )?(?:pasand hai|accha lagta hai|पसंद है)\b""")
    private val dislikeHi = Regex("""(?i)\b(?:mujhe|mjhe|मुझे)\s+([^.!?।]{2,70}?)\s+(?:nahi pasand|pasand nahi|पसंद नहीं)\b""")

    private val teammateEn = Regex("""(?i)\b([A-Z][a-z]{1,24})\s+is my\s+(?:hackathon\s+)?(teammate|friend|partner|mentor|brother|sister)\b""")
    private val teammateHi = Regex("""(?i)\b(?:mera|meri)\s+(dost|teammate|partner|mentor|bhai)\s+([a-zA-Z]{2,24})\b[^.!?।]{0,50}""")

    private val toughSubject = Regex("""(?i)\b(?:mera|my)\s+([a-z0-9\s]{2,32}?)\s+(?:exam|subject|paper|topic)?\s*(?:tough|hard|difficult|weak|mushkil)\b[^.!?।]{0,40}""")
    private val favSubject = Regex("""(?i)\b(?:my fav(?:ourite)?|mera fav(?:ourite)?)\s+(?:subject|topic|language)\s+(?:is|hai)\s+([^.!?।]{2,50})""")

    private val aliasPattern = Regex("""(?i)\b([a-z0-9]{2,14})\s+(?:matlab|means|=|stands for)\s+([a-z0-9\s]{3,50})""")

    private val explicitRemember = Regex(
        """(?i)^(?:please\s+)?(?:remember(?:\s+that|\s+this)?|keep in mind(?:\s+that)?|note(?:\s+that|\s+this)?|save(?:\s+this)?\s+(?:to|in)\s+memory|yaad rakhna|yaad rakh lena|note kar lo|ye baat note kar lo|isse memory mein save karo|mere baare mein yaad rakho)\s*[:,-]?\s+(.+)$"""
    )

    private val questionEnd = Regex("""\?$""")
    private val commandPrefix = Regex("""(?i)^(?:set |create |open |launch |start |cancel |delete |move |reschedule |remind me|search |find |add task)""")

    fun extract(rawMessage: String, fromProfileSetup: Boolean = false): List<ExtractedFact> {
        val cleaned = rawMessage.trim().replace(Regex("""\s+"""), " ")
        if (cleaned.length < 4) return emptyList()
        val facts = ArrayList<ExtractedFact>()

        // Explicit remember command gets highest salience even before sentence splitting
        explicitRemember.matchEntire(cleaned)?.let { m ->
            val body = m.groupValues[1].trim().take(280)
            if (body.isNotBlank()) {
                val subFacts = extractSentences(body, fromProfileSetup)
                if (subFacts.isNotEmpty()) {
                    return subFacts.map { it.copy(salience = 1.35) }
                }
                val tags = keywordTags(body)
                return listOf(ExtractedFact("explicit:${HinglishNormalizer.normalize(body).take(48)}", "Memory", body, tags, 1.3))
            }
        }

        // Do not auto-extract memories from questions or action commands unless in profile setup
        if (!fromProfileSetup && (questionEnd.containsMatchIn(cleaned) || commandPrefix.containsMatchIn(cleaned))) {
            // Still capture explicit user vocabulary definitions if present
            aliasPattern.find(cleaned)?.let { am ->
                val short = am.groupValues[1].trim()
                val full = am.groupValues[2].trim().trimEnd('.', '!', '।')
                if (short.isNotBlank() && full.isNotBlank()) {
                    facts += ExtractedFact("alias:${short.lowercase(Locale.ROOT)}", "Profile", "$short means $full", listOf("alias", short.lowercase()), 1.25, short to full)
                }
            }
            return facts
        }

        facts.addAll(extractSentences(cleaned, fromProfileSetup))
        return facts.distinctBy { it.slotKey }
    }

    private fun extractSentences(text: String, fromProfileSetup: Boolean): List<ExtractedFact> {
        val out = ArrayList<ExtractedFact>()
        val sentences = text.split(Regex("""(?<=[.!?\n।])\s+|;\s+""")).map { it.trim().trimEnd('.', '!', '।') }.filter { it.length >= 4 }
        for (sent in sentences) {
            aliasPattern.find(sent)?.let { m ->
                val short = m.groupValues[1].trim()
                val full = m.groupValues[2].trim()
                out += ExtractedFact("alias:${short.lowercase(Locale.ROOT)}", "Profile", "$short means $full", listOf("alias", short.lowercase()), 1.3, short to full)
            }
            extractValidatedName(sent)?.let { name ->
                out += ExtractedFact("identity.name", "Profile", "Name: $name", listOf("identity", "name", name.lowercase(Locale.ROOT)), 1.25)
            }
            (locationHi.find(sent) ?: locationEn.find(sent) ?: nameTailLocationEn.find(sent))?.let { m ->
                val loc = m.groupValues[1].trim().trimEnd(',', '.', '!', '।')
                if (loc.length >= 2) {
                    out += ExtractedFact("context.location", "Profile", "Location: $loc", keywordTags(loc) + "location", 1.15)
                }
            }
            (studyHi.find(sent) ?: studyEn.find(sent))?.let { m ->
                out += ExtractedFact("identity.education", "Profile", "Studying: ${sent.take(160)}", keywordTags(m.groupValues[1]) + "education", 1.2)
            }
            buildingEn.find(sent)?.let {
                out += ExtractedFact("context.project:${HinglishNormalizer.normalize(sent).take(32)}", "Profile", sent.take(180), keywordTags(sent) + "project", 1.2)
            }
            (goalHi.find(sent) ?: goalEn.find(sent))?.let { m ->
                out += ExtractedFact("goal.primary", "Profile", "Goal: ${m.groupValues[1].trim().take(150)}", keywordTags(m.groupValues[1]) + "goal", 1.3)
            }
            if (studyTimePref.containsMatchIn(sent)) {
                out += ExtractedFact("preference.study_time", "Profile", sent.take(180), keywordTags(sent) + "study_time", 1.25)
            }
            if (wakeSleepPref.containsMatchIn(sent)) {
                out += ExtractedFact("preference.wake_sleep", "Profile", sent.take(180), keywordTags(sent) + "routine", 1.2)
            }
            if (focusBlockPref.containsMatchIn(sent)) {
                out += ExtractedFact("preference.focus_style", "Profile", sent.take(180), keywordTags(sent) + "focus", 1.2)
            }
            favSubject.find(sent)?.let { m ->
                out += ExtractedFact("preference.fav_subject", "Profile", "Favourite subject: ${m.groupValues[1].trim()}", keywordTags(m.groupValues[1]) + "subject", 1.15)
            }
            toughSubject.find(sent)?.let { m ->
                val sub = m.groupValues[1].trim()
                out += ExtractedFact("context.tough:${sub.lowercase()}", "Memory", sent.take(180), keywordTags(sub) + "difficulty", 1.15)
            }
            teammateEn.find(sent)?.let { m ->
                val person = m.groupValues[1].trim()
                out += ExtractedFact("person:${person.lowercase()}", "Memory", sent.take(180), listOf("person", person.lowercase(), m.groupValues[2].lowercase()), 1.15)
            }
            teammateHi.find(sent)?.let { m ->
                val person = m.groupValues[2].trim()
                out += ExtractedFact("person:${person.lowercase()}", "Memory", sent.take(180), listOf("person", person.lowercase(), m.groupValues[1].lowercase()), 1.15)
            }
            (dislikeHi.find(sent) ?: dislikeEn.find(sent))?.let { m ->
                val item = m.groupValues[1].trim().take(80)
                out += ExtractedFact("preference.dislike:${HinglishNormalizer.normalize(item).take(30)}", "Memory", "Dislikes: $item", keywordTags(item) + "dislike", 1.1)
            }
            if (dislikeHi.find(sent) == null && dislikeEn.find(sent) == null) {
                (likeHi.find(sent) ?: likeEn.find(sent))?.let { m ->
                    val item = m.groupValues[1].trim().take(80)
                    if (!item.contains("to ", true) || item.length <= 45) {
                        out += ExtractedFact("preference.like:${HinglishNormalizer.normalize(item).take(30)}", "Memory", "Likes/Prefers: $item", keywordTags(item) + "preference", 1.1)
                    }
                }
            }
            // During explicit profile setup, preserve concise standalone declarative sentences not matched above
            if (fromProfileSetup && out.none { it.note.contains(sent.take(24), true) } && sent.length >= 10) {
                out += ExtractedFact("profile:${HinglishNormalizer.normalize(sent).take(40)}", "Profile", sent.take(240), keywordTags(sent), 1.0)
            }
        }
        return out
    }

    private fun extractValidatedName(sent: String): String? {
        structuredName.matchEntire(sent)?.let { m ->
            return validateNameCandidate(m.groupValues[1], requireCapitalized = false)
        }
        nameHi.find(sent)?.let { m ->
            return validateNameCandidate(m.groupValues[1], requireCapitalized = false)
        }
        explicitNameEn.find(sent)?.let { m ->
            val tail = sent.substring((m.range.last + 1).coerceAtMost(sent.length))
            if (!disallowedFollowUp.containsMatchIn(tail)) {
                validateNameCandidate(m.groupValues[1], requireCapitalized = false)?.let { return it }
            }
        }
        iAmNameEn.find(sent)?.let { m ->
            val tail = sent.substring((m.range.last + 1).coerceAtMost(sent.length))
            if (!disallowedFollowUp.containsMatchIn(tail)) {
                validateNameCandidate(m.groupValues[1], requireCapitalized = true)?.let { return it }
            }
        }
        return null
    }

    private fun validateNameCandidate(raw: String, requireCapitalized: Boolean): String? {
        val candidate = raw.trim().replace(Regex("""\s+"""), " ")
        if (candidate.length !in 2..28) return null
        val words = candidate.split(' ').filter { it.isNotBlank() }
        if (words.isEmpty() || words.size > 3) return null
        val firstChar = words[0].first()
        if (requireCapitalized && firstChar in 'a'..'z') return null
        if (words.any { it.lowercase(Locale.ROOT).trim('.', '\'', '-') in nonNameWords }) return null
        if (candidate.any { it.isDigit() }) return null
        return if (firstChar in 'a'..'z') {
            words.joinToString(" ") { w -> w.replaceFirstChar { it.uppercase(Locale.ROOT) } }
        } else {
            candidate
        }
    }

    fun keywordTags(text: String): List<String> {
        val stop = setOf("the", "and", "for", "with", "that", "this", "hai", "hain", "mein", "karna", "hoon", "main", "mera", "meri", "mere", "very", "about")
        return HinglishNormalizer.normalize(text).split(' ')
            .filter { it.length >= 3 && it !in stop }
            .distinct()
            .take(8)
    }
}
