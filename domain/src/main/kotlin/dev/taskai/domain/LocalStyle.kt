package dev.taskai.domain

import java.util.Locale

data class LocalStyle(
    val casual: Int = 0,
    val total: Int = 0,
    val address: String = "",
    val length: String = "",
    val tone: String = "",
    val customPrompt: String = "",
    val styleSignature: String = "",
) {
    val friendly get() = tone == "friendly" || (tone.isEmpty() && total >= 3 && casual * 2 > total)

    val effectiveShort: Boolean
        get() = length == "short" || Regex("""(?i)\b(short|brief|1 line|one line|two line|crisp|chhota|seedha)\b""").containsMatchIn(customPrompt)

    val preferredSlang: String?
        get() = Regex("""(?i)\b(bhai|bro|yaar|boss|sir|buddy)\b""").find("$customPrompt $styleSignature")?.groupValues?.get(1)?.lowercase(Locale.ROOT)

    fun observe(message: String): LocalStyle {
        val normalized = normalize(message)
        if (normalized.isBlank()) return this
        val recentTotal = if (total >= 24) total / 2 else total
        val recentCasual = if (total >= 24) casual / 2 else casual
        val informal = Regex("""\b(hey|yo|yaar|bhai|bro|kya|kaise|haal|theek|sup)\b""").containsMatchIn(normalized)
        return copy(total = recentTotal + 1, casual = recentCasual + if (informal) 1 else 0)
    }

    fun correction(message: String): LocalStyle? {
        val norm = normalize(message)
        return when (norm) {
            "don't use a nickname", "dont use a nickname", "no nickname" -> copy(address = "")
            "keep replies short", "reply briefly", "short replies", "short jawab do" -> copy(length = "short")
            "give detailed replies", "reply in detail", "detailed replies" -> copy(length = "detailed")
            "be more casual", "use a friendly tone" -> copy(tone = "friendly")
            "be more formal", "use a formal tone" -> copy(tone = "formal")
            else -> parseDynamicAddressCorrection(message, norm)?.let { copy(address = it) }
        }
    }

    private fun parseDynamicAddressCorrection(raw: String, norm: String): String? {
        val enMatch = Regex("""^call me\s+([^\d]{1,28})$""").matchEntire(norm)
        val hiMatch = Regex("""^(?:mujhe|मुझे)\s+([^\d]{1,28}?)\s+(?:bulao|बुलाओ)$""").matchEntire(norm)
        val candidateLower = (enMatch ?: hiMatch)?.groupValues?.getOrNull(1)?.trim() ?: return null
        if (candidateLower.isBlank() || candidateLower.split(' ').size > 3) return null
        if (candidateLower in rejectedAddressTokens) return null
        val firstWord = candidateLower.substringBefore(' ')
        if (firstWord in rejectedAddressLeading) return null
        if (candidateLower == "सर") return "sir"
        if (candidateLower in lowercaseHonorifics) return candidateLower
        // Preserve user-provided casing if capitalized in raw, otherwise title-case words cleanly
        val rawIdx = raw.indexOf(candidateLower, ignoreCase = true)
        val rawSlice = if (rawIdx >= 0) raw.substring(rawIdx, rawIdx + candidateLower.length).trim() else candidateLower
        return if (rawSlice.any { it.isUpperCase() }) {
            rawSlice
        } else {
            candidateLower.split(' ').joinToString(" ") { w ->
                w.replaceFirstChar { ch -> ch.uppercase(Locale.ROOT) }
            }
        }
    }

    fun smallTalk(message: String): String? {
        val text = normalize(message).replace(Regex("""\s+(yaar|bhai|bro)$"""), "")
        val suffix = address.takeIf(String::isNotBlank)?.let { ", $it" }.orEmpty()
        return when {
            Regex("""(?:hi|hello|hey|yo|namaste)(?: (?:hi|hello|hey|yo|namaste))*""").matches(text) ||
                text in setOf("नमस्ते", "हेलो") -> {
                val greeting = if (friendly) "Hey" else "Hello"
                if (effectiveShort) "$greeting$suffix!" else "$greeting$suffix! How can I help?"
            }
            text in setOf("kya kar rahe ho", "what are you doing", "what's up", "whats up", "sup", "क्या कर रहे हो") ->
                if (effectiveShort) "I’m ready to help$suffix." else
                    "I’m here$suffix. Want to check what’s next or set a reminder?"
            text in setOf("how are you", "kaise ho", "kaisa hai", "कैसे हो") ->
                if (effectiveShort) "I’m doing well$suffix." else "I’m doing well$suffix. How’s your day going?"
            text in setOf("thanks", "thank you", "shukriya", "dhanyavaad", "धन्यवाद") -> "You’re welcome$suffix."
            else -> null
        }
    }

    companion object {
        private val lowercaseHonorifics = setOf("sir", "bhai", "bro", "boss", "yaar", "dost", "buddy", "madam")
        private val rejectedAddressTokens = setOf(
            "later", "back", "tomorrow", "today", "tonight", "now", "soon", "again", "anytime",
            "maybe", "please", "home", "there", "here", "bored", "stuck", "tired", "sleepy",
        )
        private val rejectedAddressLeading = setOf("at", "on", "in", "when", "if", "after", "before", "for", "by")

        private fun normalize(text: String) = text.trim().lowercase(Locale.ROOT)
            .trimEnd('.', '!', '?', '।').replace(Regex("""\s+"""), " ")
    }
}
