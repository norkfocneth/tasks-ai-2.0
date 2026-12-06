package dev.taskai

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.taskai.domain.*
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 35], application = Application::class)
class ProactiveReminderAndLatencyTest {
    @Test
    fun dailyRecurringAndErrandRoomLifecycleAndNoFocusNoCloudVerifyCleanly() = runBlocking {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val db = Room.inMemoryDatabaseBuilder(ctx, TaskDb::class.java).build()
        try {
            val rows = db.rows()
            val zone = ZoneId.of("Asia/Kolkata")
            val dueAt = ZonedDateTime.parse("2026-12-05T14:00:00+05:30[Asia/Kolkata]").toInstant().toEpochMilli()

            // 1. Daily recurring habit ("medicine")
            val medId = rows.insert(
                RowData(
                    kind = SpokenReminder.kind,
                    body = "medicine",
                    due = dueAt,
                    recurrenceRule = "DAILY",
                )
            )
            val triggerAt = dueAt
            val repeatAt = triggerAt + SpokenReminder.interval
            assertEquals(1, rows.markSpokenTriggered(medId, dueAt, repeatAt, triggerAt))
            val fired = rows.get(medId)!!
            assertEquals(triggerAt, fired.lastTriggeredAt)
            assertEquals(repeatAt, fired.nextAlert)

            // Snooze clears lastTriggeredAt and shifts nextAlert +5 min
            val snoozedTo = repeatAt + SpokenReminder.interval
            assertEquals(1, rows.snoozeSpoken(medId, snoozedTo))
            val snoozed = rows.get(medId)!!
            assertNull(snoozed.lastTriggeredAt)
            assertEquals(snoozedTo, snoozed.nextAlert)

            // Fire again -> Done advances DAILY recurring row +1 day cleanly and clears active repeat state
            assertEquals(1, rows.markSpokenTriggered(medId, snoozedTo, snoozedTo + SpokenReminder.interval, snoozedTo))
            val nextDayDue = Instant.ofEpochMilli(dueAt).atZone(zone).plusDays(1).toInstant().toEpochMilli()
            assertEquals(1, rows.advanceRecurringSpoken(medId, nextDayDue))
            val advanced = rows.get(medId)!!
            assertFalse(advanced.done)
            assertEquals(nextDayDue, advanced.due)
            assertNull(advanced.nextAlert)
            assertNull(advanced.lastTriggeredAt)

            // 2. One-time errand ("spiral binding") completes permanently on Done
            val errandDue = ZonedDateTime.parse("2026-12-05T16:00:00+05:30[Asia/Kolkata]").toInstant().toEpochMilli()
            val errandId = rows.insert(RowData(kind = SpokenReminder.kind, body = "spiral binding", due = errandDue))
            assertEquals(1, rows.markSpokenTriggered(errandId, errandDue, errandDue + SpokenReminder.interval, errandDue))
            rows.finish(errandId, "Done")
            val finishedErrand = rows.get(errandId)!!
            assertTrue(finishedErrand.done)
            assertEquals("Done", finishedErrand.outcome)

            // 3. Offline-only & Focus Mode removal guarantees
            assertTrue(runCatching { Class.forName("dev.taskai.FocusGuardianSheet") }.isFailure)
            assertTrue(runCatching { Class.forName("dev.taskai.domain.FocusGuardianPolicy") }.isFailure)
            assertTrue(Gemini::class.java.declaredMethods.any { it.name == "answer" })

            // 4. Universal Memory Prompt & Capability Catalog
            assertTrue(PersonalDatasetImporter.UNIVERSAL_MEMORY_PROMPT.contains("Name:"))
            assertTrue(PersonalDatasetImporter.UNIVERSAL_MEMORY_PROMPT.contains("Daily Routine:"))
            val imported = PersonalDatasetImporter.importRaw(
                """
                Name: Kabir
                Language & Style: Hinglish, friendly, short replies
                Goals: Crack GATE CS
                Daily Routine: Medicine at 2 PM daily
                """.trimIndent()
            )
            assertEquals("Kabir", imported.extractedName)
            assertTrue(imported.extractedMemories.isNotEmpty())
            assertTrue(AssistantCatalog.categories.size >= 8)
        } finally {
            db.close()
        }
    }

    @Test
    fun measureLocalOfflineBrainWarmupAndTurnLatency() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val assets = ctx.assets

        val warmStartNs = System.nanoTime()
        HinglishNormalizer.loadLexicon(assets.open("ai/lexicon.json").bufferedReader().readText())
        val clf = OfflineIntentClassifier.fromJson(assets.open("ai/intent_model.json").bufferedReader().readText())
        val moodClf = OfflineIntentClassifier.fromJson(assets.open("ai/mood_model.json").bufferedReader().readText())
        val svd = SvdEmbedder.load(
            assets.open("ai/svd_embedder.json").bufferedReader().readText(),
            assets.open("ai/svd_embedder.bin").readBytes(),
        )
        val rag = HybridRagEngine(svd = svd).apply {
            loadKnowledgeBase(assets.open("ai/rag_kb.json").bufferedReader().readText())
            loadDialogueBank(assets.open("ai/dialogue_bank.json").bufferedReader().readText())
        }
        val bandit = ContextualBanditEngine().apply {
            loadPriorJson(assets.open("ai/rl_prior.json").bufferedReader().readText())
        }
        val brain = OfflineBrain(classifier = clf, rag = rag, moodClassifier = moodClf, bandit = bandit)
        val warmMs = (System.nanoTime() - warmStartNs) / 1_000_000.0

        val now = ZonedDateTime.parse("2026-12-05T10:00:00+05:30[Asia/Kolkata]")
        val style = LocalStyle()
        val sampleQueries = listOf(
            "Roz dopahar 2 baje medicine khani hai",
            "4:00 PM spiral binding",
            "My GATE exam is 1 month away at IIT Delhi",
            "Aaj weight 73.5 hai",
            "DBMS normalization quick revise karao",
            "kaise ho yaar",
            "Task AI kya seekha hai mere baare mein",
            "what do you remember about me",
            "le li thank you",
        )
        // Warm JIT caches on one initial turn before timing
        brain.processChat("hello", style, emptyList(), emptyList(), now)

        val latenciesMs = sampleQueries.map { q ->
            val t0 = System.nanoTime()
            val resp = brain.processChat(q, style, emptyList(), emptyList(), now)
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
            assertNotNull(resp.reply)
            assertFalse("Response must never contain Jarvis branding: ${resp.reply}", resp.reply!!.contains("Jarvis", ignoreCase = true))
            elapsedMs
        }
        val avgMs = latenciesMs.average()
        val maxMs = latenciesMs.maxOrNull() ?: 0.0
        println("TASKAI_BENCHMARK warmUpMs=${"%.2f".format(warmMs)} avgTurnMs=${"%.2f".format(avgMs)} maxTurnMs=${"%.2f".format(maxMs)}")
        assertTrue("Expected fast local Tier-1/RAG turns (< 500ms avg), got $avgMs ms", avgMs < 500.0)
    }
}
