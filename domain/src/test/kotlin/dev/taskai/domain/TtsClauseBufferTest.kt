package dev.taskai.domain

import org.junit.Assert.*
import org.junit.Test

class TtsClauseBufferTest {

    @Test
    fun protectsDecimalsTimesAndAbbreviationsAcrossStreamingTokens() {
        val buffer = TtsClauseBuffer()
        val tokens = listOf(
            "Meet ", "Dr. ", "Sharma ", "at ", "9:", "30 ", "a.m. ",
            "for ", "Room ", "No. ", "4 ", "at ", "St. ", "Jude, ",
            "e.g. ", "bring ", "3.", "5 ", "liters ", "i.e. ", "water ",
            "vs. ", "juice.", " Mr. ", "and ", "Mrs. ", "Ms. ", "wait ", "at ", "p.m. ", "gate."
        )
        val emitted = mutableListOf<ClauseChunk>()
        for (tok in tokens) {
            buffer.append(tok)
            emitted += buffer.drainReady(neural = true)
        }
        emitted += buffer.flush(neural = true)

        assertTrue(emitted.isNotEmpty())
        val first = emitted.first()
        assertTrue("Expected Dr. Sharma intact, got: ${first.text}", first.text.contains("Dr. Sharma"))
        assertTrue("Expected 9:30 intact, got: ${first.text}", first.text.contains("9:30"))
        assertTrue("Expected a.m. intact, got: ${first.text}", first.text.contains("a.m."))
        assertTrue("Expected No. 4 intact, got: ${first.text}", first.text.contains("No. 4"))
        assertTrue("Expected St. Jude intact, got: ${first.text}", first.text.contains("St. Jude"))

        val joined = emitted.joinToString(" ") { it.text }
        assertTrue("Expected 3.5 intact, got: $joined", joined.contains("3.5"))
        assertTrue("Expected e.g. intact, got: $joined", joined.contains("e.g."))
        assertTrue("Expected i.e. intact, got: $joined", joined.contains("i.e."))
        assertTrue("Expected vs. intact, got: $joined", joined.contains("vs."))
        assertTrue("Expected Mr. intact, got: $joined", joined.contains("Mr."))
        assertTrue("Expected Mrs. intact, got: $joined", joined.contains("Mrs."))
        assertTrue("Expected Ms. intact, got: $joined", joined.contains("Ms."))
        assertTrue("Expected p.m. intact, got: $joined", joined.contains("p.m."))
        // Must NOT split inside 3.5 or Dr. or 9:30
        assertFalse(emitted.any { it.text.endsWith("3.") || it.text.endsWith("Dr.") || it.text.endsWith("9:") })
    }

    @Test
    fun enforcesFirstClauseThresholdAndFlushesShortRepliesOnFlush() {
        val buffer = TtsClauseBuffer()
        buffer.append("Hi!")
        // Too short (< 18 chars) while still streaming
        assertTrue(buffer.drainReady(neural = true).isEmpty())

        // Flush emits remaining even if < 18 chars, with sentence terminator pause
        val flushed = buffer.flush(neural = true)
        assertEquals(listOf(ClauseChunk("Hi!", TtsClauseBuffer.NEURAL_PAUSE_MS)), flushed)

        // System TTS uses 85L pause on sentence terminators
        val sysBuffer = TtsClauseBuffer()
        sysBuffer.append("Okay")
        assertEquals(listOf(ClauseChunk("Okay", 0L)), sysBuffer.flush(neural = false))

        val sysSent = TtsClauseBuffer()
        sysSent.append("Okay.")
        assertEquals(listOf(ClauseChunk("Okay.", TtsClauseBuffer.SYSTEM_PAUSE_MS)), sysSent.flush(neural = false))
    }

    @Test
    fun firstClauseCutsOnSentenceAt18OrCommaAt48OrSpaceAt90() {
        // 1. Comma cut >= 48 on first clause has 0L pause
        val commaBuf = TtsClauseBuffer()
        commaBuf.append("Today we should start with your operating systems exam, and then review lab notes.")
        val commaOut = commaBuf.drainReady(neural = true)
        assertEquals(1, commaOut.size)
        assertEquals("Today we should start with your operating systems exam,", commaOut[0].text)
        assertEquals(0L, commaOut[0].pauseAfterMs)

        // 2. Unpunctuated text >= 90 cuts at whitespace <= 90 with 0L pause
        val spaceBuf = TtsClauseBuffer()
        spaceBuf.append(
            "This is a very long opening clause without any punctuation at all so we can verify " +
                "whitespace splitting near ninety characters cleanly."
        )
        val spaceOut = spaceBuf.drainReady(neural = true)
        assertTrue(spaceOut.isNotEmpty())
        assertTrue("First clause length=${spaceOut[0].text.length}", spaceOut[0].text.length <= 90)
        assertEquals(0L, spaceOut[0].pauseAfterMs)
    }

    @Test
    fun subsequentClausesCoalesceShortSentencesUpTo180Chars() {
        val buffer = TtsClauseBuffer()
        buffer.append("First reply is ready. ")
        val first = buffer.drainReady(neural = true)
        assertEquals(1, first.size)
        assertEquals("First reply is ready.", first[0].text)
        assertEquals(TtsClauseBuffer.NEURAL_PAUSE_MS, first[0].pauseAfterMs)

        // Short sentences < 48 chars are coalesced into one subsequent chunk
        buffer.append("Done. ")
        assertTrue(buffer.drainReady(neural = true).isEmpty())
        buffer.append("Alarm set. ")
        assertTrue(buffer.drainReady(neural = true).isEmpty())
        buffer.append("Sleep well tonight and wake up fresh.")
        val second = buffer.drainReady(neural = true)
        assertEquals(1, second.size)
        assertEquals("Done. Alarm set. Sleep well tonight and wake up fresh.", second[0].text)
        assertTrue(second[0].text.length in 48..180)
        assertEquals(TtsClauseBuffer.NEURAL_PAUSE_MS, second[0].pauseAfterMs)
    }

    @Test
    fun wordEndingInStLikeLastOr1stStillSplitsAsSentenceEnd() {
        val buffer = TtsClauseBuffer()
        buffer.append("This is the very last. Now start the next part of the plan.")
        val chunks = buffer.drainReady(neural = true) + buffer.flush(neural = true)
        assertEquals(2, chunks.size)
        assertEquals("This is the very last.", chunks[0].text)
        assertEquals(TtsClauseBuffer.NEURAL_PAUSE_MS, chunks[0].pauseAfterMs)
        assertEquals("Now start the next part of the plan.", chunks[1].text)
    }

    @Test
    fun hinglishNormalizerStripsResidualEmojisAndPictographsCleanly() {
        val dirty = "📅 Kal 9:30 AM exam hai! 🔥✅ Let's revise OS notes 💻✨"
        val clean = HinglishTtsNormalizer.sanitizeForSpeech(dirty)
        assertEquals("Kal 9:30 AM exam hai! Let's revise OS notes", clean)
        assertFalse(clean.contains("📅"))
        assertFalse(clean.contains("🔥"))
        assertFalse(clean.contains("✅"))
        assertFalse(clean.contains("💻"))
        assertFalse(clean.contains("✨"))
        assertFalse(clean.contains("\uFE0F"))
    }
}
