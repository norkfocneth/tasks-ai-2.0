package dev.taskai.domain

data class LocalStyle(
    val casual: Int = 0,
    val total: Int = 0,
    val address: String = "",
    val length: String = "",
    val tone: String = "",
) {
    val friendly get() = tone == "friendly" || (tone.isEmpty() && total >= 3 && casual * 2 > total)

    fun observe(message: String): LocalStyle {
        val normalized = normalize(message)
        if (normalized.isBlank()) return this
        val recentTotal = if (total >= 24) total / 2 else total
        val recentCasual = if (total >= 24) casual / 2 else casual
        val informal = Regex("""\b(hey|yo|yaar|bhai|bro|kya|kaise|haal|theek|sup)\b""").containsMatchIn(normalized)
        return copy(total = recentTotal + 1, casual = recentCasual + if (informal) 1 else 0)
    }

    fun correction(message: String): LocalStyle? = when (normalize(message)) {
        "call me sir", "mujhe sir bulao", "मुझे सर बुलाओ" -> copy(address = "sir")
        "call me arnav", "mujhe arnav bulao" -> copy(address = "Arnav")
        "don't use a nickname", "no nickname" -> copy(address = "")
        "keep replies short", "reply briefly", "short replies", "short jawab do" -> copy(length = "short")
        "give detailed replies", "reply in detail", "detailed replies" -> copy(length = "detailed")
        "be more casual", "use a friendly tone" -> copy(tone = "friendly")
        "be more formal", "use a formal tone" -> copy(tone = "formal")
        else -> null
    }

    fun smallTalk(message: String): String? {
        val text = normalize(message).replace(Regex("""\s+(yaar|bhai|bro)$"""), "")
        val suffix = address.takeIf(String::isNotBlank)?.let { ", $it" }.orEmpty()
        return when {
            Regex("""(?:hi|hello|hey|yo|namaste)(?: (?:hi|hello|hey|yo|namaste))*""").matches(text) ||
                text in setOf("नमस्ते", "हेलो") -> {
                val greeting = if (friendly) "Hey" else "Hello"
                if (length == "short") "$greeting$suffix!" else "$greeting$suffix! How can I help?"
            }
            text in setOf("kya kar rahe ho", "what are you doing", "what's up", "whats up", "sup", "क्या कर रहे हो") ->
                if (length == "short") "I’m ready to help$suffix." else
                    "I’m here$suffix. Want to check what’s next or set a reminder?"
            text in setOf("how are you", "kaise ho", "kaisa hai", "कैसे हो") ->
                if (length == "short") "I’m doing well$suffix." else "I’m doing well$suffix. How’s your day going?"
            text in setOf("thanks", "thank you", "shukriya", "dhanyavaad", "धन्यवाद") -> "You’re welcome$suffix."
            else -> null
        }
    }

    companion object {
        private fun normalize(text: String) = text.trim().lowercase(java.util.Locale.ROOT)
            .trimEnd('.', '!', '?', '।').replace(Regex("""\s+"""), " ")
    }
}
