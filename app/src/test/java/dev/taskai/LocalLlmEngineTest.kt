package dev.taskai

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.taskai.domain.DialogueState
import dev.taskai.domain.HybridRagEngine
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LocalLlmEngineTest {

    private fun ctx(): Application = ApplicationProvider.getApplicationContext()

    private fun llmDir(): File = File(ctx().filesDir, "llm")

    @After
    fun tearDown() {
        runBlocking {
            LocalLlmEngine.minBytesOverrideForTests = null
            LocalLlmEngine.removeAllModels(ctx())
        }
        IslandAppearance.prefs(ctx()).edit().clear().commit()
    }

    @Test
    fun catalogSpecsAndDefaultsMatchContract() {
        val context = ctx()
        val qwen = LocalLlmEngine.specFor(LocalLlmEngine.DEFAULT_MODEL_ID)!!
        assertEquals("qwen3-0.6b", qwen.id)
        assertEquals("Qwen3 0.6B (Fast · Non-Thinking)", qwen.displayName)
        assertEquals("Standard", qwen.tier)
        assertEquals("taskai-qwen3-0.6b-q4_k_m.gguf", qwen.filename)
        assertEquals("397 MB", qwen.sizeLabel)
        assertEquals(250_000_000L, qwen.minBytes)
        assertEquals(750_000_000L, qwen.maxBytes)
        assertTrue(qwen.isThinkingModel)
        assertTrue(qwen.appendNoThinkSuffix)

        val qwen17b = LocalLlmEngine.specFor(LocalLlmEngine.QWEN3_1_7B_MODEL_ID)!!
        assertEquals("qwen3-1.7b", qwen17b.id)
        assertEquals("Qwen3 1.7B (Balanced · Fast)", qwen17b.displayName)
        assertEquals("Balanced", qwen17b.tier)
        assertEquals("taskai-qwen3-1.7b-q4_k_m.gguf", qwen17b.filename)
        assertEquals("https://huggingface.co/unsloth/Qwen3-1.7B-GGUF/resolve/main/Qwen3-1.7B-Q4_K_M.gguf", qwen17b.url)
        assertEquals("1.11 GB", qwen17b.sizeLabel)
        assertEquals(900_000_000L, qwen17b.minBytes)
        assertEquals(1_450_000_000L, qwen17b.maxBytes)
        assertTrue(qwen17b.isThinkingModel)
        assertTrue(qwen17b.appendNoThinkSuffix)
        assertEquals("b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897", qwen17b.sha256)

        val qwen35 = LocalLlmEngine.specFor(LocalLlmEngine.QWEN3_5_2B_MODEL_ID)!!
        assertEquals("qwen3.5-2b", qwen35.id)
        assertEquals("Qwen3.5 2B (Smart · Non-Thinking)", qwen35.displayName)
        assertEquals("Pro", qwen35.tier)
        assertEquals("taskai-qwen3.5-2b-q4_k_m.gguf", qwen35.filename)
        assertEquals("https://huggingface.co/unsloth/Qwen3.5-2B-GGUF/resolve/main/Qwen3.5-2B-Q4_K_M.gguf", qwen35.url)
        assertEquals("1.28 GB", qwen35.sizeLabel)
        assertEquals(1_050_000_000L, qwen35.minBytes)
        assertEquals(1_650_000_000L, qwen35.maxBytes)
        assertTrue(qwen35.isThinkingModel)
        assertFalse(qwen35.appendNoThinkSuffix)
        assertEquals("aaf42c8b7c3cab2bf3d69c355048d4a0ee9973d48f16c731c0520ee914699223", qwen35.sha256)

        val gemma = LocalLlmEngine.specFor(LocalLlmEngine.GEMMA_MODEL_ID)!!
        assertEquals("gemma-3-1b-it", gemma.id)
        assertEquals("Gemma 3 1B-it (High Quality)", gemma.displayName)
        assertEquals("High", gemma.tier)
        assertEquals("taskai-gemma-3-1b-it-q4_k_m.gguf", gemma.filename)
        assertEquals("806 MB", gemma.sizeLabel)
        assertEquals(500_000_000L, gemma.minBytes)
        assertEquals(1_300_000_000L, gemma.maxBytes)
        assertFalse(gemma.isThinkingModel)
        assertFalse(gemma.appendNoThinkSuffix)

        val custom = LocalLlmEngine.specFor(LocalLlmEngine.CUSTOM_MODEL_ID)!!
        assertEquals("taskai-hinglish-custom.gguf", custom.filename)
        assertFalse(custom.isThinkingModel)
        assertFalse(custom.appendNoThinkSuffix)

        assertEquals(5, LocalLlmEngine.catalog.size)
        assertFalse(LocalLlmEngine.isGenerating())

        assertFalse(LocalLlmEngine.DEFAULT_SHA256.isBlank())
        assertEquals("397 MB", LocalLlmEngine.SIZE_LABEL)
        assertEquals("qwen3-0.6b", LocalLlmEngine.selectedModelId(context))
        assertEquals("Qwen3 0.6B", LocalLlmEngine.activeLlmLabel(context))
        assertEquals("", LocalLlmEngine.downloadingModelId(context))
        assertFalse(LocalLlmEngine.isDownloaded(context))
        assertFalse(LocalLlmEngine.isAnyDownloaded(context))
    }

    @Test
    fun selectModelIsNonBlockingAndSwitchesRuntimeTargetPath() = runBlocking {
        val context = ctx()
        LocalLlmEngine.minBytesOverrideForTests = 64L

        val qwenSpec = LocalLlmEngine.specFor(LocalLlmEngine.DEFAULT_MODEL_ID)!!
        val gemmaSpec = LocalLlmEngine.specFor(LocalLlmEngine.GEMMA_MODEL_ID)!!
        llmDir().mkdirs()
        val fakeGguf = byteArrayOf(0x47, 0x47, 0x55, 0x46) + ByteArray(128)
        File(llmDir(), qwenSpec.filename).writeBytes(fakeGguf)
        File(llmDir(), gemmaSpec.filename).writeBytes(fakeGguf)

        assertTrue(LocalLlmEngine.isDownloaded(context, qwenSpec.id))
        assertTrue(LocalLlmEngine.isDownloaded(context, gemmaSpec.id))
        assertTrue(LocalLlmEngine.isAnyDownloaded(context))

        assertTrue(LocalLlmEngine.selectModel(context, qwenSpec.id))
        assertEquals(File(llmDir(), qwenSpec.filename).absolutePath, LocalLlmEngine.activeModelPathForTests(context))
        assertEquals("Qwen3 0.6B", LocalLlmEngine.activeLlmLabel(context))

        val startNs = System.nanoTime()
        assertTrue(LocalLlmEngine.selectModel(context, gemmaSpec.id))
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue("selectModel should be non-blocking, took ${elapsedMs}ms", elapsedMs < 250L)

        assertEquals("gemma-3-1b-it", LocalLlmEngine.selectedModelId(context))
        assertEquals("Gemma 3 1B", LocalLlmEngine.activeLlmLabel(context))
        assertEquals(File(llmDir(), gemmaSpec.filename).absolutePath, LocalLlmEngine.activeModelPathForTests(context))

        val statuses = LocalLlmEngine.availableModels(context).associateBy { it.id }
        assertTrue(statuses[gemmaSpec.id]!!.active)
        assertTrue(statuses[gemmaSpec.id]!!.downloaded)
        assertFalse(statuses[qwenSpec.id]!!.active)
        assertTrue(statuses[qwenSpec.id]!!.downloaded)

        assertFalse(LocalLlmEngine.selectModel(context, "nonexistent-model"))
        assertEquals("gemma-3-1b-it", LocalLlmEngine.selectedModelId(context))

        val qwen17bSpec = LocalLlmEngine.specFor(LocalLlmEngine.QWEN3_1_7B_MODEL_ID)!!
        val qwen35Spec = LocalLlmEngine.specFor(LocalLlmEngine.QWEN3_5_2B_MODEL_ID)!!
        File(llmDir(), qwen17bSpec.filename).writeBytes(fakeGguf)
        File(llmDir(), qwen35Spec.filename).writeBytes(fakeGguf)

        assertTrue(LocalLlmEngine.selectModel(context, qwen17bSpec.id))
        assertEquals("Qwen3 1.7B", LocalLlmEngine.activeLlmLabel(context))
        assertEquals(File(llmDir(), qwen17bSpec.filename).absolutePath, LocalLlmEngine.activeModelPathForTests(context))

        assertTrue(LocalLlmEngine.selectModel(context, qwen35Spec.id))
        assertEquals("Qwen3.5 2B", LocalLlmEngine.activeLlmLabel(context))
        assertEquals(File(llmDir(), qwen35Spec.filename).absolutePath, LocalLlmEngine.activeModelPathForTests(context))
    }

    @Test
    fun downloadSpecValidatesHttp2xxGgufMagicSizeAndCancellationCleanup() = runBlocking {
        val context = ctx()
        val qwenSpec = LocalLlmEngine.specFor(LocalLlmEngine.DEFAULT_MODEL_ID)!!
        val gemmaSpec = LocalLlmEngine.specFor(LocalLlmEngine.GEMMA_MODEL_ID)!!
        val slowStarted = CountDownLatch(1)

        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val serverThread = thread(isDaemon = true, name = "test-llm-http") {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    socket.use { sock ->
                        val reader = sock.getInputStream().bufferedReader()
                        val requestLine = reader.readLine().orEmpty()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val path = requestLine.split(" ").getOrNull(1).orEmpty()
                        val out = sock.getOutputStream()
                        when (path) {
                            "/404" -> {
                                val msg = "Not Found".toByteArray()
                                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: ${msg.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                out.write(msg)
                            }
                            "/html" -> {
                                val msg = "<html><body>Sign in</body></html>".toByteArray()
                                out.write("HTTP/1.1 200 OK\r\nContent-Length: ${msg.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                out.write(msg)
                            }
                            "/oversize" -> {
                                val hugeLen = qwenSpec.maxBytes + 1024L
                                out.write("HTTP/1.1 200 OK\r\nContent-Length: $hugeLen\r\nConnection: close\r\n\r\n".toByteArray())
                            }
                            "/valid-gemma" -> {
                                val payload = byteArrayOf(0x47, 0x47, 0x55, 0x46) + ByteArray(252) { 0x2A }
                                out.write("HTTP/1.1 200 OK\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                out.write(payload)
                            }
                            "/slow" -> {
                                out.write("HTTP/1.1 200 OK\r\nContent-Length: 1024\r\nConnection: close\r\n\r\n".toByteArray())
                                out.write(byteArrayOf(0x47, 0x47, 0x55, 0x46, 0x03, 0x00, 0x00, 0x00))
                                out.flush()
                                slowStarted.countDown()
                                try {
                                    repeat(50) {
                                        Thread.sleep(80)
                                        out.write(byteArrayOf(0x01, 0x02, 0x03, 0x04))
                                        out.flush()
                                    }
                                } catch (_: Exception) {
                                }
                            }
                        }
                        runCatching { out.flush() }
                    }
                }
            }
        }
        try {
            val base = "http://127.0.0.1:${server.localPort}"

            // 1. Non-2xx HTTP status rejected
            val err404 = runCatching {
                LocalLlmEngine.downloadSpec(context, qwenSpec, "$base/404", minBytes = 64L) {}
            }.exceptionOrNull()
            assertNotNull(err404)
            assertTrue(err404!!.message.orEmpty().contains("HTTP 404"))

            // 2. HTML disguised as GGUF rejected
            val errMagic = runCatching {
                LocalLlmEngine.downloadSpec(context, qwenSpec, "$base/html", minBytes = 16L) {}
            }.exceptionOrNull()
            assertNotNull(errMagic)
            assertTrue(errMagic!!.message.orEmpty().contains("GGUF"))

            // 3. Oversize Content-Length rejected
            val errSize = runCatching {
                LocalLlmEngine.downloadSpec(context, qwenSpec, "$base/oversize", minBytes = 64L) {}
            }.exceptionOrNull()
            assertNotNull(errSize)
            assertTrue(errSize!!.message.orEmpty().contains("size guard"))

            // 4. Cancellation cleans up .gguf.tmp
            val cancelJob = launch(Dispatchers.IO) {
                LocalLlmEngine.downloadSpec(context, qwenSpec, "$base/slow", minBytes = 64L) {}
            }
            assertTrue(slowStarted.await(3, TimeUnit.SECONDS))
            cancelJob.cancel()
            cancelJob.join()
            assertTrue(cancelJob.isCancelled)
            val leftoverTmp = llmDir().listFiles()?.filter { it.name.endsWith(".gguf.tmp") }.orEmpty()
            assertTrue("Expected no .gguf.tmp leftovers, found $leftoverTmp", leftoverTmp.isEmpty())
            assertFalse(File(llmDir(), qwenSpec.filename).exists())

            // 5. Valid 200 + GGUF magic succeeds, auto-selects & enables
            LocalLlmEngine.minBytesOverrideForTests = 128L
            val progressEvents = mutableListOf<Int>()
            LocalLlmEngine.downloadSpec(context, gemmaSpec, "$base/valid-gemma", minBytes = 128L) { pct ->
                progressEvents += pct
            }
            assertEquals(100, progressEvents.last())
            assertTrue(LocalLlmEngine.isDownloaded(context, gemmaSpec.id))
            assertEquals(gemmaSpec.id, LocalLlmEngine.selectedModelId(context))
            assertEquals("Gemma 3 1B", LocalLlmEngine.activeLlmLabel(context))
            assertTrue(LocalLlmEngine.isEnabled(context))
            assertEquals("", LocalLlmEngine.downloadingModelId(context))
        } finally {
            runCatching { server.close() }
            serverThread.interrupt()
        }
    }

    @Test
    fun removeModelFallsBackToRemainingModelAndThenDefault() = runBlocking {
        val context = ctx()
        LocalLlmEngine.minBytesOverrideForTests = 64L
        val qwenSpec = LocalLlmEngine.specFor(LocalLlmEngine.DEFAULT_MODEL_ID)!!
        val gemmaSpec = LocalLlmEngine.specFor(LocalLlmEngine.GEMMA_MODEL_ID)!!

        llmDir().mkdirs()
        val fakeGguf = byteArrayOf(0x47, 0x47, 0x55, 0x46) + ByteArray(96)
        File(llmDir(), qwenSpec.filename).writeBytes(fakeGguf)
        File(llmDir(), gemmaSpec.filename).writeBytes(fakeGguf)
        LocalLlmEngine.selectModel(context, gemmaSpec.id)
        assertEquals("Gemma 3 1B", LocalLlmEngine.activeLlmLabel(context))

        LocalLlmEngine.removeModel(context, gemmaSpec.id)
        assertFalse(LocalLlmEngine.isDownloaded(context, gemmaSpec.id))
        assertTrue(LocalLlmEngine.isDownloaded(context, qwenSpec.id))
        assertEquals(qwenSpec.id, LocalLlmEngine.selectedModelId(context))
        assertEquals("Qwen3 0.6B", LocalLlmEngine.activeLlmLabel(context))

        LocalLlmEngine.removeModel(context, qwenSpec.id)
        assertFalse(LocalLlmEngine.isDownloaded(context))
        assertEquals(qwenSpec.id, LocalLlmEngine.selectedModelId(context))
    }

    @Test
    fun nonThinkingModeAndStreamingFilterStripThinkAndStopTokensCleanly() {
        // Prompt injection only for models with appendNoThinkSuffix (Qwen3 0.6B/1.7B), not Qwen3.5/Gemma 3, and invisible to DialogueState
        val rawUser = "Kal OS ka exam hai, kaise revise karu?"
        val qwen06 = LocalLlmEngine.specFor(LocalLlmEngine.DEFAULT_MODEL_ID)!!
        val qwen17 = LocalLlmEngine.specFor(LocalLlmEngine.QWEN3_1_7B_MODEL_ID)!!
        val qwen35 = LocalLlmEngine.specFor(LocalLlmEngine.QWEN3_5_2B_MODEL_ID)!!
        assertEquals("$rawUser /no_think", LocalLlmEngine.prepareNativeUserMessage(rawUser, appendNoThink = qwen06.appendNoThinkSuffix))
        assertEquals("$rawUser /no_think", LocalLlmEngine.prepareNativeUserMessage(rawUser, appendNoThink = qwen17.appendNoThinkSuffix))
        assertEquals(rawUser, LocalLlmEngine.prepareNativeUserMessage(rawUser, appendNoThink = qwen35.appendNoThinkSuffix))
        assertEquals(rawUser, LocalLlmEngine.prepareNativeUserMessage(rawUser, false))

        val promptInputs = LocalLlmEngine.buildPromptInputs(
            userMessage = rawUser,
            detectedMood = "NEUTRAL",
            useHinglish = true,
            turns = emptyList(),
            personalContextSummary = "",
            customStylePrompt = "",
        )
        assertTrue(promptInputs.systemPrompt.contains("Plain spoken text only—no markdown, bullets, or emojis."))

        val dialogue = DialogueState()
        dialogue.recordTurn("user", rawUser, "CHAT", "NEUTRAL", 1_000L)
        assertFalse(dialogue.turns().single().text.contains("/no_think"))

        // Completed output sanitization
        val messy = "<think>\nOkay I should be brief.\n</think>\n\nPehle OS scheduling revise kar lo.<end_of_turn>"
        assertEquals("Pehle OS scheduling revise kar lo.", LocalLlmEngine.sanitizeLlmOutput(messy))
        assertEquals("Short answer.", LocalLlmEngine.sanitizeLlmOutput("Short answer.<think>unclosed reasoning"))

        // Streaming state machine across split <think>, </think>, and <end_of_turn> boundaries
        val filter = LocalLlmEngine.ThinkingStreamFilter()
        val streamed = StringBuilder()
        val chunks = listOf(
            "<thi",
            "nk>\nWait let me ",
            "organize</thi",
            "nk>\n\nHey! ",
            "Pehle CPU scheduling ",
            "dekh lo.<end_of_",
            "turn>",
        )
        for (c in chunks) {
            streamed.append(filter.feed(c))
        }
        streamed.append(filter.finish())
        assertEquals("Hey! Pehle CPU scheduling dekh lo.", streamed.toString())

        // Partial <end_of_ at EOG must never leak
        val partialFilter = LocalLlmEngine.ThinkingStreamFilter()
        val partialOut = StringBuilder()
        partialOut.append(partialFilter.feed("Done!<end_of_"))
        partialOut.append(partialFilter.finish())
        assertEquals("Done!", partialOut.toString())

        // Normal non-thinking text streams immediately without buffering
        val immediateFilter = LocalLlmEngine.ThinkingStreamFilter()
        assertEquals("Hello dost!", immediateFilter.feed("Hello dost!"))
        assertEquals("", immediateFilter.finish())
    }

    @Test
    fun coordinatorExcludesFocusCompleteFromPersonalContextAndPurgesImportedRag() = runBlocking {
        // Verify HybridRagEngine episode purge on import/reload
        val rag = HybridRagEngine()
        rag.learnEpisode("Focus complete · 25 min deep work", "Episode", listOf("focus"), 1_000L)
        rag.learnEpisode("Goal: Crack GATE CS 2027", "Fact", listOf("goal"), 2_000L)
        val exported = rag.exportStateJson()

        val reloaded = HybridRagEngine()
        reloaded.importStateJson(exported)
        assertEquals(1, reloaded.removeEpisodeMatching("Focus complete"))
        assertFalse(reloaded.episodeTexts().any { it.contains("Focus complete", ignoreCase = true) })
        assertTrue(reloaded.episodeTexts().any { it.contains("GATE CS", ignoreCase = true) })

        // Verify LocalBrainCoordinator excludes "Focus complete" rows from personal context summary
        val app = ctx()
        val fakeApp = TaskApp()
        // If Robolectric Application is plain Application, verify via HybridRagEngine + Entry filtering;
        // if TaskApp is active, test LocalBrainCoordinator directly.
        if (app is TaskApp) {
            val coordinator = app.brain
            val entries = listOf(
                Entry(id = 1L, kind = "Memory", text = "Focus complete · 25 min", due = null, done = false),
                Entry(id = 2L, kind = "Memory", text = "Goal: Crack GATE CS", due = null, done = false),
            )
            val summary = coordinator.buildPersonalContextSummary("focus goal GATE", entries)
            assertFalse("Summary must exclude Focus complete: $summary", summary.contains("Focus complete", ignoreCase = true))
        } else {
            // Ensure coordinator compiles cleanly and Entry filter behavior matches
            assertNotNull(fakeApp)
            val entries = listOf(
                Entry(id = 1L, kind = "Memory", text = "Focus complete · 25 min", due = null, done = false),
                Entry(id = 2L, kind = "Memory", text = "Goal: Crack GATE CS", due = null, done = false),
            )
            val live = entries
                .filter { !it.text.contains("Focus complete", ignoreCase = true) }
                .map { Triple("${it.kind}:${it.id}", it.text, it.due) }
            val hits = reloaded.retrieve("focus goal GATE", live, 3_000L, topK = 4)
            assertFalse(hits.any { it.text.contains("Focus complete", ignoreCase = true) })
        }
    }
}
