package dev.taskai.domain

import java.util.Locale

data class ClauseChunk(
    val text: String,
    val pauseAfterMs: Long,
)

/**
 * Adaptive streaming clause coalescer for low-TTFA, smooth TTS synthesis:
 * - Stage 1 (emittedCount == 0): minChars = 18, targetMaxChars = 90.
 *   Emits on true sentence end once >= 18, comma/semicolon/colon once >= 48, or whitespace at 90.
 * - Stage 2 (emittedCount > 0): minChars = 48, targetMaxChars = 180.
 *   Coalesces short sentences/phrases up to 180 chars to eliminate ONNX/network micro-fragmentation.
 * - Protects decimals (3.5), times (9:30), and common abbreviations (Dr., Mr., Mrs., Ms., e.g., i.e., a.m., p.m., vs., No., St.).
 * - Sets pauseAfterMs (55L neural / 85L system) ONLY on true sentence terminators (., !, ?, ।, \n).
 */
class TtsClauseBuffer {
    companion object {
        const val FIRST_MIN_CHARS = 18
        const val FIRST_COMMA_MIN_CHARS = 48
        const val FIRST_TARGET_MAX_CHARS = 90

        const val NEXT_MIN_CHARS = 48
        const val NEXT_TARGET_MAX_CHARS = 180

        const val NEURAL_PAUSE_MS = 55L
        const val SYSTEM_PAUSE_MS = 85L

        private val TITLE_ABBREVIATIONS = setOf("dr", "mr", "mrs", "ms", "st")
        private val DOTTED_ABBREVIATIONS = setOf("e.g", "i.e", "a.m", "p.m", "vs")
        private val MULTI_DOT_STARTERS = setOf('e', 'i', 'a', 'p')
    }

    private data class CutDecision(
        val endExclusive: Int,
        val isSentenceTerminator: Boolean,
    )

    private val buffer = StringBuilder()
    private var emittedCount = 0

    fun append(token: String) {
        if (token.isNotEmpty()) {
            buffer.append(token)
        }
    }

    fun drainReady(neural: Boolean = true): List<ClauseChunk> = drainInternal(neural = neural, flushAll = false)

    fun flush(neural: Boolean = true): List<ClauseChunk> = drainInternal(neural = neural, flushAll = true)

    fun reset() {
        buffer.setLength(0)
        emittedCount = 0
    }

    private fun drainInternal(neural: Boolean, flushAll: Boolean): List<ClauseChunk> {
        trimLeadingWhitespace()
        if (buffer.isEmpty()) return emptyList()

        val out = ArrayList<ClauseChunk>()
        while (buffer.isNotEmpty()) {
            val text = buffer.toString()
            val cut = findNextCut(text, flushAll = flushAll) ?: break
            val rawSlice = text.substring(0, cut.endExclusive)
            buffer.delete(0, cut.endExclusive)
            trimLeadingWhitespace()

            val cleaned = rawSlice.trim()
            if (cleaned.isNotEmpty()) {
                val pause = if (cut.isSentenceTerminator) {
                    if (neural) NEURAL_PAUSE_MS else SYSTEM_PAUSE_MS
                } else {
                    0L
                }
                out.add(ClauseChunk(text = cleaned, pauseAfterMs = pause))
                emittedCount++
            }
        }
        return out
    }

    private fun trimLeadingWhitespace() {
        while (buffer.isNotEmpty() && buffer[0].isWhitespace()) {
            buffer.deleteCharAt(0)
        }
    }

    private fun findNextCut(text: String, flushAll: Boolean): CutDecision? {
        val isFirst = emittedCount == 0
        val minChars = if (isFirst) FIRST_MIN_CHARS else NEXT_MIN_CHARS
        val targetMax = if (isFirst) FIRST_TARGET_MAX_CHARS else NEXT_TARGET_MAX_CHARS
        val scanLimit = minOf(text.length, targetMax)

        for (i in 0 until scanLimit) {
            val ch = text[i]
            val lenAfter = i + 1
            if (isSentenceChar(ch)) {
                if (!flushAll && isPotentiallyIncompleteBoundary(text, i)) {
                    continue
                }
                if (isTrueSentenceBoundary(text, i) && lenAfter >= minChars) {
                    return CutDecision(endExclusive = lenAfter, isSentenceTerminator = true)
                }
            } else if (isFirst && lenAfter >= FIRST_COMMA_MIN_CHARS && isSoftClauseBoundary(text, i, flushAll)) {
                return CutDecision(endExclusive = lenAfter, isSentenceTerminator = false)
            }
        }

        if (text.length >= targetMax) {
            // Check for any comma/semicolon/colon in [minChars .. targetMax) for subsequent clauses
            if (!isFirst) {
                for (i in (targetMax - 1) downTo minChars) {
                    if (isSoftClauseBoundary(text, i, flushAll)) {
                        return CutDecision(endExclusive = i + 1, isSentenceTerminator = false)
                    }
                }
            }
            // Fall back to whitespace <= targetMax
            val minSpaceIdx = minOf(minChars / 2, targetMax - 1)
            for (i in (targetMax - 1) downTo minSpaceIdx) {
                if (text[i].isWhitespace()) {
                    return CutDecision(endExclusive = i + 1, isSentenceTerminator = false)
                }
            }
            for (i in minSpaceIdx - 1 downTo 1) {
                if (text[i].isWhitespace()) {
                    return CutDecision(endExclusive = i + 1, isSentenceTerminator = false)
                }
            }
            return CutDecision(endExclusive = targetMax, isSentenceTerminator = false)
        }

        if (flushAll && text.isNotBlank()) {
            val trimmedEnd = text.trimEnd { it.isWhitespace() && it != '\n' }
            val endedWithSentence = if (trimmedEnd.isEmpty()) {
                false
            } else {
                val lastIdx = trimmedEnd.length - 1
                isSentenceChar(trimmedEnd[lastIdx]) && isTrueSentenceBoundary(trimmedEnd, lastIdx)
            }
            return CutDecision(endExclusive = text.length, isSentenceTerminator = endedWithSentence)
        }

        return null
    }

    private fun isSentenceChar(ch: Char): Boolean =
        ch == '.' || ch == '!' || ch == '?' || ch == '।' || ch == '\n'

    private fun isPotentiallyIncompleteBoundary(text: String, idx: Int): Boolean {
        if (idx != text.length - 1) return false
        val ch = text[idx]
        if (ch == '.') {
            if (idx > 0 && text[idx - 1].isDigit()) return true
            if (idx > 0 && text[idx - 1].lowercaseChar() in MULTI_DOT_STARTERS) {
                if (idx == 1 || !text[idx - 2].isLetterOrDigit()) return true
            }
        } else if ((ch == ':' || ch == ',') && idx > 0 && text[idx - 1].isDigit()) {
            return true
        }
        return false
    }

    private fun isTrueSentenceBoundary(text: String, idx: Int): Boolean {
        val ch = text[idx]
        if (ch == '!' || ch == '?' || ch == '।' || ch == '\n') return true
        if (ch != '.') return false

        // Do not split inside ellipsis ("...") before the final dot
        if (idx + 1 < text.length && text[idx + 1] == '.') return false

        // Protect decimal numbers like 3.5 or 73.2%
        if (idx > 0 && idx + 1 < text.length && text[idx - 1].isDigit() && text[idx + 1].isDigit()) {
            return false
        }

        // Protect internal period of multi-dot abbreviations like e.g., i.e., a.m., p.m.
        if (idx > 0 && idx + 2 < text.length && text[idx + 2] == '.') {
            val cBefore = text[idx - 1].lowercaseChar()
            val cAfter = text[idx + 1].lowercaseChar()
            val hasWordBoundaryBefore = idx == 1 || !text[idx - 2].isLetterOrDigit()
            if (hasWordBoundaryBefore && (
                    (cBefore == 'e' && cAfter == 'g') ||
                        (cBefore == 'i' && cAfter == 'e') ||
                        (cBefore == 'a' && cAfter == 'm') ||
                        (cBefore == 'p' && cAfter == 'm')
                    )
            ) {
                return false
            }
        }

        // Protect abbreviations ending at idx: Dr., Mr., Mrs., Ms., St., e.g., i.e., a.m., p.m., vs., No.
        if (endsWithProtectedAbbreviation(text, idx)) {
            return false
        }

        return true
    }

    private fun endsWithProtectedAbbreviation(text: String, dotIdx: Int): Boolean {
        if (dotIdx <= 0) return false

        // Check multi-dot abbreviations ending at dotIdx (e.g., i.e., a.m., p.m.)
        if (dotIdx >= 3) {
            val sub3 = text.substring(dotIdx - 3, dotIdx).lowercase(Locale.ROOT)
            val beforeIdx = dotIdx - 4
            if ((beforeIdx < 0 || !text[beforeIdx].isLetterOrDigit()) && sub3 in DOTTED_ABBREVIATIONS) {
                return true
            }
        }

        // Extract preceding ASCII word before dotIdx
        var start = dotIdx
        while (start > 0 && text[start - 1].isLetter()) {
            start--
        }
        if (start == dotIdx) return false
        if (start > 0 && text[start - 1].isDigit()) return false

        val token = text.substring(start, dotIdx)
        val lower = token.lowercase(Locale.ROOT)
        if (lower in TITLE_ABBREVIATIONS || lower == "vs") {
            return true
        }
        // Protect "No." (title-case) or "no." when followed by whitespace + digit (e.g. "room no. 5")
        if (token == "No") {
            return true
        }
        if (lower == "no") {
            var k = dotIdx + 1
            while (k < text.length && text[k] == ' ') k++
            if (k < text.length && text[k].isDigit()) return true
        }
        return false
    }

    private fun isSoftClauseBoundary(text: String, idx: Int, flushAll: Boolean): Boolean {
        val ch = text[idx]
        if (ch == ';') return true
        if (ch == ',') {
            if (!flushAll && idx == text.length - 1 && idx > 0 && text[idx - 1].isDigit()) return false
            if (idx > 0 && idx + 1 < text.length && text[idx - 1].isDigit() && text[idx + 1].isDigit()) return false
            return true
        }
        if (ch == ':') {
            if (!flushAll && idx == text.length - 1 && idx > 0 && text[idx - 1].isDigit()) return false
            if (idx > 0 && idx + 1 < text.length && text[idx - 1].isDigit() && text[idx + 1].isDigit()) return false
            return true
        }
        return false
    }
}
