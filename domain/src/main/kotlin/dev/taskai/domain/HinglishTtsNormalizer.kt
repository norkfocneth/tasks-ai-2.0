package dev.taskai.domain

import java.util.Locale

/**
 * Normalizes Hinglish, Hindi, and English text for natural offline speech synthesis:
 * - Cleans markdown/UI punctuation for smooth phrasing
 * - Splits replies into short streamable clauses for low time-to-first-audio
 * - Converts high-frequency Roman Hinglish vocabulary to Devanagari for Hindi neural/TTS voices
 *   while keeping genuine English & tech terms in English so bilingual speech sounds natural.
 */
object HinglishTtsNormalizer {
    private val markdownToken = Regex("""[*_`~#]+""")
    private val markdownLink = Regex("""\[([^\]\n]+)\]\([^)\n]+\)""")
    private val multiSpace = Regex("""\s+""")
    private val clauseBreak = Regex("""(?<=[।.!?])\s+|\n+""")

    // Romanized Hindi vocabulary mapped to crisp Devanagari for espeak-ng / Android hi-IN voices.
    // Intentionally excludes ambiguous short English words that also appear as Hinglish homographs
    // only when clearly harmless, and avoids converting pure English tech terms.
    private val romanToDevanagari = mapOf(
        "namaste" to "नमस्ते",
        "shukriya" to "शुक्रिया",
        "dhanyavaad" to "धन्यवाद",
        "dhanyawad" to "धन्यवाद",
        "arre" to "अरे",
        "arey" to "अरे",
        "yaar" to "यार",
        "bhai" to "भाई",
        "dost" to "दोस्त",
        "haan" to "हाँ",
        "hanji" to "हाँ जी",
        "nahi" to "नहीं",
        "nahin" to "नहीं",
        "kya" to "क्या",
        "kaise" to "कैसे",
        "kaisa" to "कैसा",
        "kaisi" to "कैसी",
        "kyun" to "क्यूँ",
        "kyunki" to "क्यूँकि",
        "kab" to "कब",
        "kahan" to "कहाँ",
        "kaun" to "कौन",
        "kis" to "किस",
        "kisi" to "किसी",
        "kitna" to "कितना",
        "kitni" to "कितनी",
        "kitne" to "कितने",
        "aaj" to "आज",
        "kal" to "कल",
        "parso" to "परसों",
        "subah" to "सुबह",
        "dophar" to "दोपहर",
        "dopahar" to "दोपहर",
        "shaam" to "शाम",
        "raat" to "रात",
        "din" to "दिन",
        "baje" to "बजे",
        "ghante" to "घंटे",
        "ghanta" to "घंटा",
        "waqt" to "वक्त",
        "samay" to "समय",
        "abhi" to "अभी",
        "turant" to "तुरंत",
        "phir" to "फिर",
        "fir" to "फिर",
        "pehle" to "पहले",
        "baad" to "बाद",
        "jab" to "जब",
        "tab" to "तब",
        "agar" to "अगर",
        "lekin" to "लेकिन",
        "magar" to "मगर",
        "aur" to "और",
        "ya" to "या",
        "bhi" to "भी",
        "sirf" to "सिर्फ",
        "bas" to "बस",
        "bilkul" to "बिल्कुल",
        "zaroor" to "ज़रूर",
        "zaroori" to "ज़रूरी",
        "shuru" to "शुरू",
        "khatam" to "ख़तम",
        "band" to "बंद",
        "khul" to "खुल",
        "kholo" to "खोलो",
        "chal" to "चल",
        "chalo" to "चलो",
        "ruko" to "रुको",
        "baitho" to "बैठो",
        "suno" to "सुनो",
        "dekho" to "देखो",
        "bolo" to "बोलो",
        "batao" to "बताओ",
        "bata" to "बता",
        "bataya" to "बताया",
        "samajh" to "समझ",
        "samjha" to "समझा",
        "samjhe" to "समझे",
        "socho" to "सोचो",
        "seekh" to "सीख",
        "padhai" to "पढ़ाई",
        "padhna" to "पढ़ना",
        "padho" to "पढ़ो",
        "padh" to "पढ़",
        "likho" to "लिखो",
        "kaam" to "काम",
        "karo" to "करो",
        "karna" to "करना",
        "karke" to "करके",
        "karenge" to "करेंगे",
        "karun" to "करूँ",
        "karu" to "करूँ",
        "karta" to "करता",
        "karti" to "करती",
        "karte" to "करते",
        "laga" to "लगा",
        "lagao" to "लगाओ",
        "lagana" to "लगाना",
        "lagayein" to "लगाएँ",
        "doon" to "दूँ",
        "dunga" to "दूँगा",
        "dega" to "देगा",
        "dena" to "देना",
        "dila" to "दिला",
        "dilaun" to "दिलाऊँ",
        "rakho" to "रखो",
        "rakhna" to "रखना",
        "rakhta" to "रखता",
        "rakhte" to "रखते",
        "rakha" to "रखा",
        "raha" to "रहा",
        "rahi" to "रही",
        "rahe" to "रहे",
        "gaya" to "गया",
        "gayi" to "गई",
        "gaye" to "गए",
        "hoga" to "होगा",
        "hogi" to "होगी",
        "honge" to "होंगे",
        "hota" to "होता",
        "hoti" to "होती",
        "hote" to "होते",
        "hai" to "है",
        "hain" to "हैं",
        "hoon" to "हूँ",
        "hun" to "हूँ",
        "main" to "मैं",
        "mein" to "में",
        "mera" to "मेरा",
        "meri" to "मेरी",
        "mere" to "मेरे",
        "mujhe" to "मुझे",
        "mujhse" to "मुझसे",
        "tum" to "तुम",
        "tumhe" to "तुम्हें",
        "tumhara" to "तुम्हारा",
        "tumhari" to "तुम्हारी",
        "tumhare" to "तुम्हारे",
        "aap" to "आप",
        "aapka" to "आपका",
        "aapki" to "आपकी",
        "aapke" to "आपके",
        "hum" to "हम",
        "humara" to "हमारा",
        "humari" to "हमारी",
        "humare" to "हमारे",
        "yeh" to "यह",
        "woh" to "वह",
        "iska" to "इसका",
        "iske" to "इसके",
        "isko" to "इसको",
        "uska" to "उसका",
        "uske" to "उसके",
        "usko" to "उसको",
        "yahan" to "यहाँ",
        "yahin" to "यहीं",
        "wahan" to "वहाँ",
        "ke" to "के",
        "ka" to "का",
        "ki" to "की",
        "ko" to "को",
        "se" to "से",
        "par" to "पर",
        "pe" to "पे",
        "tak" to "तक",
        "liye" to "लिए",
        "saath" to "साथ",
        "baare" to "बारे",
        "hisaab" to "हिसाब",
        "andar" to "अंदर",
        "bahar" to "बाहर",
        "paas" to "पास",
        "peeche" to "पीछे",
        "aage" to "आगे",
        "sab" to "सब",
        "sabse" to "सबसे",
        "kuch" to "कुछ",
        "koi" to "कोई",
        "baat" to "बात",
        "cheez" to "चीज़",
        "mann" to "मन",
        "dimaag" to "दिमाग़",
        "saans" to "साँस",
        "paani" to "पानी",
        "neend" to "नींद",
        "thak" to "थक",
        "ghabrao" to "घबराओ",
        "ghabrahat" to "घबराहट",
        "shaant" to "शांत",
        "accha" to "अच्छा",
        "acha" to "अच्छा",
        "badhiya" to "बढ़िया",
        "mast" to "मस्त",
        "chhota" to "छोटा",
        "bada" to "बड़ा",
        "naya" to "नया",
        "nayi" to "नई",
        "purani" to "पुरानी",
        "behtar" to "बेहतर",
        "aasaan" to "आसान",
        "mushkil" to "मुश्किल",
        "jaldi" to "जल्दी",
        "aaram" to "आराम",
        "thoda" to "थोड़ा",
        "thodi" to "थोड़ी",
        "bahut" to "बहुत",
        "zyada" to "ज़्यादा",
        "kam" to "कम",
        "mehnat" to "मेहनत",
        "yaad" to "याद",
        "bhul" to "भूल",
        "bhool" to "भूल",
        "jau" to "जाऊँ",
        "jaau" to "जाऊँ",
        "rha" to "रहा",
        "krna" to "करना",
        "bje" to "बजे",
        "galat" to "गलत",
        "sahi" to "सही",
        "matlab" to "मतलब",
        "seedha" to "सीधा",
        "lagatar" to "लगातार",
        "theek" to "ठीक",
        "thik" to "ठीक",
        "maza" to "मज़ा",
        "badhai" to "बधाई",
        "khud" to "ख़ुद",
        "ek" to "एक",
        "teen" to "तीन",
        "chaar" to "चार",
        "paanch" to "पाँच",
        "chhe" to "छह",
        "saat" to "सात",
        "aath" to "आठ",
        "nau" to "नौ",
        "das" to "दस",
        "bees" to "बीस",
        "pacchees" to "पच्चीस",
        "pachis" to "पच्चीस",
        "chahiye" to "चाहिए",
        "lagta" to "लगता",
        "lagti" to "लगती",
        "lagegi" to "लगेगी",
        "banta" to "बनता",
        "banti" to "बनती",
        "nikal" to "निकल",
        "nikalta" to "निकलता",
        "samjho" to "समझो",
        "batata" to "बताता",
        "sikhna" to "सीखना",
        "padhunga" to "पढूँगा",
        "karunga" to "करूँगा",
        "jaunga" to "जाऊँगा",
        "jaaunga" to "जाऊँगा",
        "bhookh" to "भूख",
        "thakawat" to "थकावट",
        "neendh" to "नींद",
        "khush" to "ख़ुश",
        "udaas" to "उदास",
        "udas" to "उदास",
        "chhutti" to "छुट्टी",
        "subeh" to "सुबह",
        "pata" to "पता",
        "sochta" to "सोचता",
        "sochti" to "सोचती",
        "sochte" to "सोचते",
        "sochna" to "सोचना",
        "likhta" to "लिखता",
        "likhti" to "लिखती",
        "likhna" to "लिखना",
        "likhne" to "लिखने",
        "likhkar" to "लिखकर",
        "bolta" to "बोलता",
        "bolti" to "बोलती",
        "bolna" to "बोलना",
        "bolne" to "बोलने",
        "sunna" to "सुनना",
        "sunne" to "सुनने",
        "sunkar" to "सुनकर",
        "dekhna" to "देखना",
        "dekhne" to "देखने",
        "dekhkar" to "देखकर",
        "samajhna" to "समझना",
        "samajhkar" to "समझकर",
        "padhne" to "पढ़ने",
        "padhkar" to "पढ़कर",
        "karne" to "करने",
        "milta" to "मिलता",
        "milti" to "मिलती",
        "milna" to "मिलना",
        "milne" to "मिलने",
        "aata" to "आता",
        "aati" to "आती",
        "aate" to "आते",
        "aana" to "आना",
        "aane" to "आने",
        "aakar" to "आकर",
        "jaata" to "जाता",
        "jaati" to "जाती",
        "jaate" to "जाते",
        "jaana" to "जाना",
        "jaane" to "जाने",
        "jakar" to "जाकर",
        "jaakar" to "जाकर",
        "rehta" to "रहता",
        "rehti" to "रहती",
        "rehte" to "रहते",
        "rehna" to "रहना",
        "rahne" to "रहने",
        "peena" to "पीना",
        "khana" to "खाना",
        "sona" to "सोना",
        "uthna" to "उठना",
        "uthta" to "उठता",
        "uthti" to "उठती",
        "uthkar" to "उठकर",
        "baithna" to "बैठना",
        "baithkar" to "बैठकर",
        "chalna" to "चलना",
        "chalta" to "चलता",
        "chalti" to "चलती",
        "hokar" to "होकर",
        "lekar" to "लेकर",
        "dekar" to "देकर",
        "rakhkar" to "रखकर",
    )

    // Common pure English vocabulary so rule-based Hinglish suffix transliteration never touches English words.
    private val commonEnglishKeep = setOf(
        "alarm", "reminder", "focus", "sprint", "study", "session", "schedule", "deadline", "deadlines",
        "exam", "exams", "assignment", "assignments", "hackathon", "hackathons", "project", "break",
        "task", "tasks", "note", "notes", "memory", "voice", "offline", "online", "setting", "settings",
        "chat", "plan", "priority", "priorities", "morning", "night", "today", "tomorrow", "water",
        "energy", "sleep", "coding", "code", "debug", "bug", "error", "app", "apps", "phone", "screen",
        "battery", "review", "confirm", "cancel", "delete", "open", "start", "stop", "ready", "minute",
        "minutes", "hour", "hours", "good", "great", "awesome", "nice", "cool", "sorry", "please",
        "thanks", "thank", "welcome", "hello", "hey", "chill", "vibe", "goal", "target", "momentum",
        "normal", "short", "long", "simple", "smart", "human", "power", "walk", "stretch", "refresh",
        "system", "design", "graph", "tree", "array", "stack", "queue", "binary", "search", "react",
        "android", "kotlin", "compose", "google", "youtube", "whatsapp", "spotify", "instagram", "gemini",
        "kokoro", "piper", "whisper", "silero", "neural", "check", "update", "report", "daily", "weekly",
        "data", "date", "dates", "create", "created", "complete", "completed", "medicine", "medicines",
        "routine", "routines", "website", "websites", "done", "one", "none", "line", "state", "rate",
        "late", "gate", "write", "site", "invite", "define", "combine", "engine", "machine", "examine",
        "determine", "imagine", "vaccine", "banana", "cinema", "camera", "marker", "speaker", "tracker",
        "worker", "ticket", "market", "wallet", "tablet", "spiral", "binding", "meeting", "calendar",
        "profile", "feature", "backup", "restore", "import", "export", "install", "submit", "finish",
        "status", "active", "silent", "answer", "lesson", "course", "college", "school", "office",
        "campus", "hostel", "dinner", "coffee", "health", "doctor", "library", "laptop", "desktop",
        "mobile", "claude", "chatgpt", "quota", "beta", "meta", "delta", "extra", "pasta", "arena",
    )

    private val hindiLongSuffixCue = Regex("""(?i)^[a-z]{4,}(?:unga|ungi|oonga|oongi|enge|oge|awat|wala|wali|wale|iyega)$""")
    private val hindiInflectionCue = Regex("""(?i)^[a-z]{3,}(?:ta|ti|te|na|ni|ne|kar)$""")
    private val englishSilentEGuard = Regex(
        """(?i).*(?:[aeiou]te|[aeiou]ne|ble|dle|gle|kle|ple|tle|zle|ace|ice|uce|age|ige|oge|uge|ake|ike|oke|uke|ale|ile|ole|ule|ame|ime|ome|ume|ape|ipe|ope|upe|are|ire|ore|ure|ase|ise|ose|use|ave|ive|ove)$"""
    )
    private val englishPrefixGuard = Regex("""(?i)^(?:qu|wh|wr|kn|ps|pn|rh|thr|squ|str|spr|scr|spl)""")
    private val englishClusterGuard = Regex("""(?i)(?:qu|wh|tion|sion|ture|sure|ck|tch|dge|igh|ough|augh|ph|ea|oa|ie|ei|eu|ui|oy|ey)""")
    private val nonHindiCGuard = Regex("""(?i)c(?!h)""")

    private fun isLikelyEnglishOrthography(lower: String): Boolean {
        if (lower.length <= 4) return true
        if (englishSilentEGuard.matches(lower)) return true
        if (englishPrefixGuard.containsMatchIn(lower)) return true
        if (englishClusterGuard.containsMatchIn(lower)) return true
        if (nonHindiCGuard.containsMatchIn(lower)) return true
        if ('v' in lower || 'q' in lower || 'x' in lower) return true
        return false
    }

    private fun shouldTransliterateRuleBased(lower: String): Boolean {
        if (lower in commonEnglishKeep || isLikelyEnglishOrthography(lower)) return false
        return hindiLongSuffixCue.matches(lower) || hindiInflectionCue.matches(lower)
    }
    private val vowelMatra = mapOf('a' to "", 'ā' to "ा", 'i' to "ि", 'ī' to "ी", 'u' to "ु", 'ū' to "ू", 'e' to "े", 'o' to "ो")
    private val vowelStandalone = mapOf('a' to "अ", 'i' to "इ", 'u' to "उ", 'e' to "ए", 'o' to "ओ")
    private val consonantMap = mapOf(
        'b' to "ब", 'c' to "क", 'd' to "द", 'f' to "फ", 'g' to "ग", 'h' to "ह",
        'j' to "ज", 'k' to "क", 'l' to "ल", 'm' to "म", 'n' to "न", 'p' to "प",
        'q' to "क", 'r' to "र", 's' to "स", 't' to "त", 'v' to "व", 'w' to "व",
        'x' to "क्स", 'y' to "य", 'z' to "ज़",
    )

    private val hindiDevanagariRegex = Regex("""[\u0900-\u097F]""")

    fun hasDevanagari(text: String): Boolean = hindiDevanagariRegex.containsMatchIn(text)

    fun shouldUseHindiVoice(text: String): Boolean =
        hasDevanagari(text) || HinglishNormalizer.detectLanguage(text) in setOf("hi", "hinglish")

    private fun isEmojiOrPictographCodePoint(cp: Int): Boolean =
        cp in 0x1F300..0x1FAFF ||
            cp in 0x2600..0x27BF ||
            cp == 0xFE0F ||
            cp == 0xFE0E ||
            cp == 0x200D

    private fun stripEmojisAndPictographs(text: String): String {
        var hasEmoji = false
        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            if (isEmojiOrPictographCodePoint(cp)) {
                hasEmoji = true
                break
            }
            i += Character.charCount(cp)
        }
        if (!hasEmoji) return text

        val sb = StringBuilder(text.length)
        i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            val count = Character.charCount(cp)
            if (isEmojiOrPictographCodePoint(cp)) {
                if (cp in 0x1F300..0x1FAFF || cp in 0x2600..0x27BF) {
                    if (sb.isNotEmpty() && sb[sb.length - 1] != ' ' && sb[sb.length - 1] != '\n') {
                        sb.append(' ')
                    }
                }
            } else {
                sb.appendCodePoint(cp)
            }
            i += count
        }
        return sb.toString()
    }

    fun sanitizeForSpeech(raw: String): String {
        if (raw.isBlank()) return ""
        var s = stripEmojisAndPictographs(raw.replace("\r\n", "\n").replace('\r', '\n'))
            .replace(Regex("""[ \t]+\n"""), "\n")
        // Unwrap markdown links [label](url) -> label before bracket-tag replacement
        s = s.replace(markdownLink, "$1")
        // Convert ~ before numbers (e.g. "~ 7 PM") into spoken "around" before stripping ~~strikethrough~~
        s = s.replace("~~", "")
        s = s.replace(Regex("""~(?=\s*\d)"""), "around ")
        // Strip markdown heading/blockquote/bullet prefixes on line starts
        s = s.replace(Regex("""(?m)^\s{0,3}(?:#{1,6}|>+)\s*"""), "")
        s = s.replace(Regex("""(?m)^\s*[-*•·]\s+"""), "")
        // Strip remaining markdown formatting tokens
        s = s.replace(markdownToken, "")
        // Convert visual separators, pipes, arrows, and dashes into natural spoken pauses
        s = s.replace("•", ". ")
            .replace("·", ", ")
            .replace("|", ", ")
            .replace("—", ", ")
            .replace("–", ", ")
            .replace("→", ", ")
            .replace("↔", ", ")
            .replace("=>", ", ")
            .replace("->", ", ")
            .replace(Regex("""\s+-{1,2}\s+"""), ", ")
            .replace("--", ", ")
        // Expand common time/estimate abbreviations naturally
        s = s.replace(Regex("""\b1\s*min\b""", RegexOption.IGNORE_CASE), "1 minute")
            .replace(Regex("""\bmins?\b""", RegexOption.IGNORE_CASE), "minutes")
            .replace(Regex("""\bhr\b""", RegexOption.IGNORE_CASE), "hour")
            .replace(Regex("""\bhrs\b""", RegexOption.IGNORE_CASE), "hours")
            .replace(Regex("""\bapprox\.?(?=\s|$|[,.;:!?])""", RegexOption.IGNORE_CASE), "approximately")
            .replace(Regex("""\be\.g\.""", RegexOption.IGNORE_CASE), "for example")
            .replace(Regex("""\bi\.e\.""", RegexOption.IGNORE_CASE), "that is")
        // Convert bracketed tags like [Exam] into "Exam:"
        s = s.replace(Regex("""\[([^\]\n]{1,32})\]"""), "$1:")
        // Ensure newline-separated lines without trailing punctuation form clean sentences
        s = s.replace(Regex("""(?<=[^\s।.!?,;:\n])\n+"""), ". ")
            .replace(Regex("""\n+"""), " ")
        // Collapse double or conflicting punctuation without altering decimal numbers or HH:MM times
        s = s.replace(Regex("""\s+([,.;:!?।])"""), "$1")
            .replace(Regex("""[,;:]+\s*([।.!?])"""), "$1")
            .replace(Regex("""([।.!?])\s*[,;:]+"""), "$1")
            .replace(Regex("""([,;:])(?:\s*\1)+"""), "$1")
            .replace(Regex("""([।!?])(?:\s*\1)+"""), "$1")
            .replace(Regex("""\.\s*\.+"""), ".")
            .replace(Regex("""([,;!।?])(?=[\p{L}\p{N}])"""), "$1 ")
            .replace(Regex("""(?<!\d)\.(?=[\p{L}])"""), ". ")
            .replace(multiSpace, " ")
            .trim()
            .trimStart(',', ';', ':', '.', ' ')
            .trimEnd(',', ';', ':', ' ')
        return s
    }

    /**
     * Converts Romanized Hinglish tokens into Devanagari for Hindi TTS/Kokoro pronunciation while
     * preserving English words, numbers, and tech acronyms untouched.
     */
    fun prepareForHindiVoice(raw: String): String {
        val clean = sanitizeForSpeech(raw)
        if (clean.isEmpty()) return ""
        val sb = StringBuilder(clean.length + 16)
        var i = 0
        while (i < clean.length) {
            val ch = clean[i]
            if (ch in 'a'..'z' || ch in 'A'..'Z') {
                var end = i + 1
                while (end < clean.length && (clean[end] in 'a'..'z' || clean[end] in 'A'..'Z')) end++
                val word = clean.substring(i, end)
                val lower = word.lowercase(Locale.ROOT)
                val isAllCapsAcronym = word.length >= 2 && word.all { it.isUpperCase() }
                val mapped = when {
                    isAllCapsAcronym -> null
                    lower in romanToDevanagari -> romanToDevanagari[lower]
                    shouldTransliterateRuleBased(lower) -> transliterateRuleBased(lower)
                    else -> null
                }
                sb.append(mapped ?: word)
                i = end
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString().replace(multiSpace, " ").trim()
    }

    private fun transliterateRuleBased(lower: String): String {
        val out = StringBuilder(lower.length * 2)
        var idx = 0
        var prevConsonant = false
        while (idx < lower.length) {
            if (idx + 2 <= lower.length) {
                val tri = if (idx + 3 <= lower.length) lower.substring(idx, idx + 3) else ""
                val di = lower.substring(idx, idx + 2)
                when {
                    tri == "chh" -> { out.append("छ"); idx += 3; prevConsonant = true; continue }
                    tri == "ksh" -> { out.append("क्ष"); idx += 3; prevConsonant = true; continue }
                    di == "aa" -> { out.append(if (prevConsonant) "ा" else "आ"); idx += 2; prevConsonant = false; continue }
                    di == "ee" -> { out.append(if (prevConsonant) "ी" else "ई"); idx += 2; prevConsonant = false; continue }
                    di == "oo" -> { out.append(if (prevConsonant) "ू" else "ऊ"); idx += 2; prevConsonant = false; continue }
                    di == "ai" -> { out.append(if (prevConsonant) "ै" else "ऐ"); idx += 2; prevConsonant = false; continue }
                    di == "au" -> { out.append(if (prevConsonant) "ौ" else "औ"); idx += 2; prevConsonant = false; continue }
                    di == "sh" -> { out.append("श"); idx += 2; prevConsonant = true; continue }
                    di == "ch" -> { out.append("च"); idx += 2; prevConsonant = true; continue }
                    di == "th" -> { out.append("थ"); idx += 2; prevConsonant = true; continue }
                    di == "dh" -> { out.append("ध"); idx += 2; prevConsonant = true; continue }
                    di == "kh" -> { out.append("ख"); idx += 2; prevConsonant = true; continue }
                    di == "gh" -> { out.append("घ"); idx += 2; prevConsonant = true; continue }
                    di == "bh" -> { out.append("भ"); idx += 2; prevConsonant = true; continue }
                    di == "ph" -> { out.append("फ"); idx += 2; prevConsonant = true; continue }
                    di == "ng" && prevConsonant -> { out.append("ंग"); idx += 2; prevConsonant = false; continue }
                }
            }
            val ch = lower[idx]
            val vMatra = vowelMatra[ch]
            if (vMatra != null) {
                out.append(if (prevConsonant) vMatra else (vowelStandalone[ch] ?: ""))
                prevConsonant = false
            } else {
                out.append(consonantMap[ch] ?: ch)
                prevConsonant = consonantMap.containsKey(ch)
            }
            idx++
        }
        return out.toString()
    }

    /** Splits reply text into natural spoken clauses bounded by [maxChars] for calm TTS phrasing. */
    fun splitSpeechChunks(raw: String, maxChars: Int = 135): List<String> {
        val clean = sanitizeForSpeech(raw)
        if (clean.isEmpty()) return emptyList()
        val rawSentences = clean.split(clauseBreak).map { it.trim() }.filter { it.isNotEmpty() }
        val out = ArrayList<String>()
        for (sentence in rawSentences) {
            if (sentence.length <= maxChars) {
                out.add(sentence)
                continue
            }
            var remaining = sentence
            while (remaining.length > maxChars) {
                val limit = minOf(maxChars, remaining.length - 1)
                var cut = -1
                for (idx in limit downTo maxOf(1, maxChars / 3)) {
                    val c = remaining[idx]
                    if (c == ',' || c == ';') {
                        cut = idx
                        break
                    }
                    if (c == ':' && idx > 0 && idx + 1 < remaining.length &&
                        !(remaining[idx - 1].isDigit() && remaining[idx + 1].isDigit())
                    ) {
                        cut = idx
                        break
                    }
                }
                if (cut < maxChars / 3) cut = remaining.lastIndexOf(' ', limit)
                if (cut <= 0) cut = maxChars
                val piece = remaining.substring(0, cut).trim().trimEnd(',', ';', ':').trim()
                if (piece.isNotEmpty()) out.add(piece)
                remaining = remaining.substring(cut).trim().trimStart(',', ';', ':').trim()
            }
            if (remaining.isNotEmpty()) out.add(remaining)
        }
        return out
    }
}
