package dev.taskai.domain

import org.junit.Assert.*
import org.junit.Test

class CapabilityAndImporterTest {
    @Test
    fun universalMemoryPromptContainsAllStructuredHeaders() {
        val prompt = PersonalDatasetImporter.UNIVERSAL_MEMORY_PROMPT
        listOf(
            "Name:",
            "Language & Style:",
            "Studies/Work:",
            "Goals:",
            "Daily Routine:",
            "Preferences:",
            "Challenges:",
        ).forEach { header ->
            assertTrue("Prompt missing header '$header'", prompt.contains(header))
        }
    }

    @Test
    fun importsStructuredUniversalMemorySummaryWithShortNameAndStyle() {
        val summary = """
            Name: Om
            Language & Style: Casual Hinglish, short replies
            Studies/Work: BTech CSE 3rd year, building TaskAI
            Goals: Crack GATE CS 2027
            Daily Routine: Wake up at 6:30 AM, gym at 6 PM
            Preferences: Pomodoro 25 min, CN matlab Computer Networks
            Challenges: DBMS normalization and OS deadlocks
        """.trimIndent()

        val result = PersonalDatasetImporter.importRaw(summary)
        assertEquals("Universal Memory Summary", result.detectedFormat)
        assertEquals("Om", result.extractedName)
        assertTrue(result.extractedMemories.contains("Name: Om"))
        assertTrue(result.extractedMemories.any { it.contains("Goal: Crack GATE CS 2027") })
        assertTrue(result.extractedMemories.any { it.contains("Daily Routine:") })
        assertTrue(result.extractedMemories.any { it.contains("Challenges: DBMS normalization") })
        assertTrue(result.extractedMemories.any { it.contains("CN means Computer Networks") })
        assertEquals("friendly", result.suggestedTone)
        assertEquals("short", result.suggestedLength)
        assertTrue(result.suggestedCasual)
        assertTrue(result.parsedUserMessages >= 6)
    }

    @Test
    fun assistantCatalogProvidesAllCategoriesWithEnglishAndHinglishExamples() {
        assertEquals(8, AssistantCatalog.categories.size)
        val ids = AssistantCatalog.categories.map { it.id }.toSet()
        assertTrue("daily_recurring" in ids)
        assertTrue("one_time_errands" in ids)
        assertTrue("advance_events" in ids)
        assertTrue("voice_alarms_followups" in ids)
        assertTrue("offline_ocr" in ids)
        assertTrue("app_launch_share" in ids)
        assertTrue("local_memory_import" in ids)
        assertTrue("offline_voice" in ids)

        for (cat in AssistantCatalog.categories) {
            assertTrue(cat.title.isNotBlank())
            assertTrue(cat.summary.isNotBlank())
            assertTrue("${cat.id} missing English examples", cat.examplesEn.isNotEmpty())
            assertTrue("${cat.id} missing Hinglish examples", cat.examplesHi.isNotEmpty())
        }
        assertTrue(AssistantCatalog.allSupportedExamples().size >= 16)
    }

    @Test
    fun planRecurrenceRuleDefaultsToNullForBackwardCompatibility() {
        val plain = Plan("Task", "Read book")
        assertNull(plain.recurrenceRule)
        val daily = Plan(SpokenReminder.kind, "medicine", 123456L, recurrenceRule = "DAILY")
        assertEquals("DAILY", daily.recurrenceRule)
    }
}
