package dev.taskai

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.taskai.domain.*
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LocalBrainIntegrationTest {
    @Test
    fun androidAssetsLoadAndRunFullOfflineRagAndPatterns() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val assets = ctx.assets

        // 1. Verify bloated 118 MB ONNX embedder assets were removed
        val embedderAssets = runCatching { assets.list("ai/embedder")?.toList().orEmpty() }.getOrDefault(emptyList())
        assertTrue("Expected ai/embedder assets to be removed, found: $embedderAssets", embedderAssets.isEmpty())

        // 2. Load real exported lexicon, intent model, mood classifier, SVD embedder, and MiniLM-vectorized KB + dialogue bank
        HinglishNormalizer.loadLexicon(assets.open("ai/lexicon.json").bufferedReader().readText())
        val clf = OfflineIntentClassifier.fromJson(assets.open("ai/intent_model.json").bufferedReader().readText())
        val moodClf = OfflineIntentClassifier.fromJson(assets.open("ai/mood_model.json").bufferedReader().readText())
        val svd = SvdEmbedder.load(
            assets.open("ai/svd_embedder.json").bufferedReader().readText(),
            assets.open("ai/svd_embedder.bin").readBytes(),
        )
        val rag = HybridRagEngine(svd = svd).apply {
            loadKnowledgeBase(
                assets.open("ai/rag_kb.json").bufferedReader().readText(),
                assets.open("ai/rag_kb_minilm.bin").readBytes(),
            )
            loadDialogueBank(
                assets.open("ai/dialogue_bank.json").bufferedReader().readText(),
                assets.open("ai/dialogue_bank_minilm.bin").readBytes(),
            )
        }
        val brain = OfflineBrain(classifier = clf, rag = rag, moodClassifier = moodClf)
        val now = ZonedDateTime.parse("2026-11-26T22:00:00+05:30[Asia/Kolkata]")

        // 3. Conversational memory + alias learning + continual RAG recall
        val r1 = brain.processChat(
            "Mera naam Priya hai aur mera goal Google internship crack karna hai. DS matlab Data Structures.",
            LocalStyle(),
            emptyList(),
            emptyList(),
            now,
        )
        assertTrue(r1.extractedMemories.any { it.note.contains("Priya") })
        assertTrue(r1.extractedMemories.any { it.note.contains("Google") })
        assertEquals("Data Structures", rag.aliases()["ds"])

        val r2 = brain.processChat("What did I tell you about my goal?", LocalStyle(), emptyList(), emptyList(), now)
        assertEquals("RECALL_MEMORY", r2.handledIntent)
        assertTrue(r2.reply.orEmpty().contains("Google", ignoreCase = true))

        // 4. Behavioral pattern learning + priority ranking + habit introspection
        brain.behavior.recordItemCreated(501L, "Assignment", "DBMS assignment", now.plusHours(3).toInstant().toEpochMilli(), now.toInstant().toEpochMilli(), now.zone)
        brain.behavior.recordItemCompleted(501L, "Assignment", "DBMS assignment", now.plusHours(3).toInstant().toEpochMilli(), now.toInstant().toEpochMilli(), skipped = false, zone = now.zone)
        brain.behavior.recordItemSnoozed("Reminder", now.toInstant().toEpochMilli(), now.zone)

        val habitResp = brain.processChat("Meri working style kaisi hai?", LocalStyle(), emptyList(), emptyList(), now)
        assertEquals("ASK_HABITS", habitResp.handledIntent)
        assertTrue(habitResp.reply.orEmpty().contains("100%"))

        // 5. Offline Hinglish technical/study RAG answer
        val ragResp = brain.processChat("DBMS normalization quick revise karao", LocalStyle(), emptyList(), emptyList(), now)
        assertTrue(ragResp.reply.orEmpty().contains("BCNF"))

        // 6. Fuzzy app launch & offline profile extraction
        val appResp = brain.processChat("watsapp kholo", LocalStyle(), emptyList(), listOf("WhatsApp" to "com.whatsapp"), now)
        assertEquals("OPEN_APP", appResp.handledIntent)
        assertEquals("WhatsApp", appResp.plan?.title)

        val profileNotes = MemoryExtractor.extract("I am studying BTech CSE. I prefer studying late at night.", fromProfileSetup = true)
        assertTrue(profileNotes.isNotEmpty())

        // 7. Human dialogue bank + SVD/MiniLM vectors + empathetic mood + offer acceptance
        val hi1 = brain.processChat("kaise ho", LocalStyle(), emptyList(), emptyList(), now).reply.orEmpty()
        val hi2 = brain.processChat("kaise ho", LocalStyle(), emptyList(), emptyList(), now).reply.orEmpty()
        assertTrue(hi1.contains("Priya"))
        assertNotEquals(hi1, hi2)

        brain.processChat("padhai mein mann nahi lag raha yaar", LocalStyle(), emptyList(), emptyList(), now)
        val offerPlan = brain.processChat("haan laga do", LocalStyle(), emptyList(), emptyList(), now)
        assertNotNull(offerPlan.plan)
        assertEquals(SpokenReminder.kind, offerPlan.plan!!.kind)

        // 8. Verify bundled Silero VAD & fast voice configuration assets
        val sileroBytes = assets.open("ai/silero_vad.onnx").use { it.readBytes() }
        assertTrue(sileroBytes.size > 100_000)
        assertEquals("hinglish-swift-q5_1", OfflineVoice.models.first().id)

        // 9. Verify detectedMood propagation + DialogueState serialization + LocalLlmEngine safe defaults
        val stressTurn = brain.processChat("bahut tension ho rahi hai kal exam hai", LocalStyle(), emptyList(), emptyList(), now)
        assertEquals("STRESSED_ANXIOUS", stressTurn.detectedMood)
        assertFalse(LocalLlmEngine.DEFAULT_SHA256.isBlank())
        assertEquals("397 MB", LocalLlmEngine.SIZE_LABEL)
        assertEquals(false, LocalLlmEngine.isDownloaded(ctx))
        assertEquals(LocalLlmEngine.DEFAULT_MODEL_ID, LocalLlmEngine.selectedModelId(ctx))
        assertEquals("Qwen3 0.6B", LocalLlmEngine.activeLlmLabel(ctx))

        // 10. Verify stale "Focus complete" episode purge & non-thinking prompt/sanitization
        rag.learnEpisode("Focus complete · 25 min", "Episode", listOf("focus"), now.toInstant().toEpochMilli())
        assertTrue(rag.episodeTexts().any { it.contains("Focus complete") })
        assertEquals(1, rag.removeEpisodeMatching("Focus complete"))
        assertFalse(rag.episodeTexts().any { it.contains("Focus complete") })
        assertEquals("kal kya plan hai? /no_think", LocalLlmEngine.prepareNativeUserMessage("kal kya plan hai?", true))
        assertEquals("kal kya plan hai?", LocalLlmEngine.prepareNativeUserMessage("kal kya plan hai?", false))
        assertEquals("Kal 10 baje OS exam hai.", LocalLlmEngine.sanitizeLlmOutput("<think>hmm</think>\nKal 10 baje OS exam hai.<end_of_turn>"))
    }
}
