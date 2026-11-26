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
    fun androidAssetsLoadTokenizeAndRunFullOfflineRagAndPatterns() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val assets = ctx.assets

        // 1. Verify bundled MiniLM Unigram tokenizer & model files are packaged cleanly in APK assets
        val tokenizer = assets.open("ai/embedder/unigram_vocab.tsv").use { UnigramTokenizer.load(it) }
        val ids = tokenizer.encode("padhai mein mann nahi lag raha yaar")
        assertEquals(0L, ids.first())
        assertEquals(2L, ids.last())
        assertEquals(11, ids.size)

        assets.open("ai/embedder/model_quantized.onnx").use { stream ->
            val header = ByteArray(16)
            assertEquals(16, stream.read(header))
        }

        // 2. Load real exported lexicon, intent model, SVD embedder, and MiniLM-vectorized RAG KB
        HinglishNormalizer.loadLexicon(assets.open("ai/lexicon.json").bufferedReader().readText())
        val clf = OfflineIntentClassifier.fromJson(assets.open("ai/intent_model.json").bufferedReader().readText())
        val svd = SvdEmbedder.load(
            assets.open("ai/svd_embedder.json").bufferedReader().readText(),
            assets.open("ai/svd_embedder.bin").readBytes(),
        )
        val rag = HybridRagEngine(svd = svd).apply {
            loadKnowledgeBase(
                assets.open("ai/rag_kb.json").bufferedReader().readText(),
                assets.open("ai/rag_kb_minilm.bin").readBytes(),
            )
        }
        val brain = OfflineBrain(classifier = clf, rag = rag)
        val now = ZonedDateTime.parse("2026-11-26T22:00:00+05:30[Asia/Kolkata]")

        // 3. Conversational memory + alias learning + continual RAG recall
        val r1 = brain.processChat(
            "Mera naam Arnav hai aur mera goal Google internship crack karna hai. DS matlab Data Structures.",
            LocalStyle(),
            emptyList(),
            emptyList(),
            now,
        )
        assertTrue(r1.extractedMemories.any { it.note.contains("Arnav") })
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
    }
}
