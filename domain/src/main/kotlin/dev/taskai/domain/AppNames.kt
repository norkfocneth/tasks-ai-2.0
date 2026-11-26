package dev.taskai.domain

import java.text.Normalizer
import java.util.Locale

object AppNames {
    private val trailingCommand = Regex(
        """^(.+?)\s+(?:(?:ko|को)\s+)?(?:kholo|khol\s*do|खोलो|खोल\s*दो|open\s+(?:karo|kar\s*do|करो|कर\s*दो))$""",
        RegexOption.IGNORE_CASE
    )
    private val leadingCommand = Regex("""^(?:please\s+)?(?:open|launch|start)\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val ignored = Regex("""[\p{Z}\p{P}\s]+""")
    fun key(s: String): String {
        val compact = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace(ignored, "")
        return when (compact) {
            "yt", "यूट्यूब", "युट्यूब" -> "youtube"
            "चैटजीपीटी", "चैटजिपिटी" -> "chatgpt"
            else -> compact
        }
    }
    fun requestedApp(input: String): String? {
        val s = input.trim().trimEnd('.', '!', '?', '।').trim()
        val match = trailingCommand.matchEntire(s) ?: leadingCommand.matchEntire(s)
        return match?.groupValues?.get(1)?.trim()?.takeIf { key(it).isNotEmpty() }?.take(250)
    }
    fun rank(label: String, packageName: String, query: String): Int {
        val q = key(query)
        val name = key(label)
        if (q.isEmpty()) return if (query.isBlank()) 0 else 99
        return when {
            name == q || (q == "chatgpt" && packageName == "com.openai.chatgpt") -> 0
            name.startsWith(q) -> 1
            name.contains(q) -> 2
            else -> 99
        }
    }

    /** Typo- and voice-transcript-tolerant ranking layered cleanly on top of exact [rank]. */
    fun fuzzyRank(label: String, packageName: String, query: String): Int {
        val base = rank(label, packageName, query)
        if (base < 99) return base
        val q = key(HinglishNormalizer.normalize(query))
        val name = key(label)
        if (q.length < 3 || name.isEmpty()) return 99
        val sim = HinglishNormalizer.similarity(q, name)
        return when {
            sim >= 0.80 -> 3
            sim >= 0.68 -> 4
            else -> 99
        }
    }
}
