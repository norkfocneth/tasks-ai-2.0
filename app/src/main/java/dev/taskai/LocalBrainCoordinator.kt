package dev.taskai

import dev.taskai.domain.*
import java.io.File
import java.time.ZonedDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Coordinates the on-device offline AI brain: ML intent classification, continual Hybrid RAG,
 * ONNX Multilingual MiniLM embeddings, encrypted behavioral pattern learning, and offline OCR cleanup.
 */
internal class LocalBrainCoordinator(private val app: TaskApp) {
    private val initMutex = Mutex()
    private val stateMutex = Mutex()
    private val embedder = OnnxSemanticEmbedder(app)
    private val stateFile by lazy { File(app.filesDir, "ai_brain_state.enc") }

    @Volatile private var brain: OfflineBrain? = null
    private val slotToRowId = LinkedHashMap<String, Long>()

    suspend fun ensureReady(): OfflineBrain = withContext(Dispatchers.IO) {
        brain?.let { return@withContext it }
        initMutex.withLock {
            brain?.let { return@withLock it }
            runCatching {
                app.assets.open("ai/lexicon.json").bufferedReader().use {
                    HinglishNormalizer.loadLexicon(it.readText())
                }
            }
            val classifier = runCatching {
                app.assets.open("ai/intent_model.json").bufferedReader().use {
                    OfflineIntentClassifier.fromJson(it.readText())
                }
            }.getOrNull()

            val svd = runCatching {
                val meta = app.assets.open("ai/svd_embedder.json").bufferedReader().use { it.readText() }
                val bin = app.assets.open("ai/svd_embedder.bin").use { it.readBytes() }
                SvdEmbedder.load(meta, bin)
            }.getOrNull()

            val rag = HybridRagEngine(svd = svd) { text -> embedder.embed(text) }
            runCatching {
                val kbJson = app.assets.open("ai/rag_kb.json").bufferedReader().use { it.readText() }
                val miniBin = runCatching {
                    app.assets.open("ai/rag_kb_minilm.bin").use { it.readBytes() }
                }.getOrNull()
                rag.loadKnowledgeBase(kbJson, miniBin)
            }

            val behavior = BehaviorPatternEngine()
            loadEncryptedState(classifier, rag, behavior)
            val created = OfflineBrain(classifier = classifier, rag = rag, behavior = behavior)
            brain = created
            created
        }
    }

    /** Loads the heavy ONNX transformer in background so cold launch stays instant. */
    suspend fun warmUpEmbedder() = withContext(Dispatchers.Default) {
        ensureReady()
        embedder.ensureInitialized()
    }

    suspend fun observeUserMessage(text: String, nowMillis: Long = System.currentTimeMillis()): List<MemoryExtractor.ExtractedFact> {
        val b = ensureReady()
        b.behavior.recordMessage(text, nowMillis)
        val facts = MemoryExtractor.extract(text, fromProfileSetup = false)
        if (facts.isNotEmpty()) {
            persistExtractedMemories(facts, b, nowMillis)
        } else {
            persistState(b)
        }
        return facts
    }

    suspend fun processChat(
        query: String,
        style: LocalStyle,
        entries: List<Entry>,
        appLabels: List<Pair<String, String>>,
        now: ZonedDateTime = ZonedDateTime.now(),
    ): OfflineBrain.BrainResponse {
        val b = ensureReady()
        val liveItems = entries.map { OfflineBrain.LiveItem(it.id, it.kind, it.text, it.due, it.done) }
        val response = withContext(Dispatchers.Default) {
            b.processChat(query, style, liveItems, appLabels, now)
        }
        if (response.extractedMemories.isNotEmpty()) {
            persistExtractedMemories(response.extractedMemories, b, now.toInstant().toEpochMilli())
        } else {
            persistState(b)
        }
        return response
    }

    suspend fun recordItemCreated(id: Long, kind: String, title: String, due: Long?) {
        val b = ensureReady()
        b.behavior.recordItemCreated(id, kind, title, due, System.currentTimeMillis())
        persistState(b)
    }

    suspend fun recordItemCompleted(id: Long, kind: String, title: String, due: Long?, skipped: Boolean) {
        val b = ensureReady()
        b.behavior.recordItemCompleted(id, kind, title, due, System.currentTimeMillis(), skipped = skipped)
        persistState(b)
    }

    suspend fun recordItemSnoozed(kind: String) {
        val b = ensureReady()
        b.behavior.recordItemSnoozed(kind, System.currentTimeMillis())
        persistState(b)
    }

    suspend fun recordAppLaunch(appName: String) {
        val b = ensureReady()
        b.behavior.recordAppLaunch(appName, System.currentTimeMillis())
        persistState(b)
    }

    suspend fun extractOfflineProfileNotes(response: String): List<String> {
        val b = ensureReady()
        val facts = MemoryExtractor.extract(response, fromProfileSetup = true)
        if (facts.isEmpty()) return emptyList()
        val nowMillis = System.currentTimeMillis()
        facts.forEach { fact ->
            b.rag.learnEpisode(
                text = fact.note,
                kind = if (fact.aliasPair != null) "Alias" else "Fact",
                tags = fact.tags,
                nowMillis = nowMillis,
                salience = fact.salience,
                aliasPair = fact.aliasPair,
            )
        }
        persistState(b)
        return facts.map { it.note }.distinct().take(12)
    }

    /** Retrieves concise RAG + behavior context string to ground optional Gemini replies too. */
    suspend fun buildPersonalContextSummary(query: String, entries: List<Entry>): String {
        val b = ensureReady()
        val live = entries.filter { it.kind != "You" && it.kind != "Assistant" }
            .takeLast(40).map { Triple("${it.kind}:${it.id}", it.text, it.due) }
        val hits = b.rag.retrieve(query, live, System.currentTimeMillis(), topK = 4)
            .filter { it.source != "kb" && it.score >= 0.22 }
        val (chrono, peaks) = b.behavior.chronotypeSummary()
        val memStr = hits.joinToString(" • ") { it.text.take(120) }
        return "User pattern: $chrono (peak hours ${peaks.joinToString(",")}). $memStr".trim()
    }

    /** Post-processes raw ML Kit OCR text for offline photo/PDF datesheet extraction. */
    fun cleanOcrDeadlineLines(rawOcr: String, fallbackKind: String, now: ZonedDateTime): List<String> {
        val cleaned = rawOcr.lines()
            .map { line ->
                line.trim()
                    .replace(Regex("""\s+"""), " ")
                    .replace(Regex("""(?<=\d)[oO](?=\d)"""), "0")
                    .replace(Regex("""(?<=\d)[lI](?=\d)"""), "1")
            }
            .filter { it.isNotBlank() }

        val joined = ArrayList<String>(cleaned.size)
        for (line in cleaned) {
            if (Deadlines.parse(line, fallbackKind, now) != null) {
                joined.add(line)
            } else if (joined.isNotEmpty()) {
                val merged = "${joined.last()} $line"
                if (Deadlines.parse(merged, fallbackKind, now) != null) {
                    joined[joined.lastIndex] = merged
                } else {
                    joined.add(line)
                }
            } else {
                joined.add(line)
            }
        }
        return joined.distinct()
    }

    private suspend fun persistExtractedMemories(
        facts: List<MemoryExtractor.ExtractedFact>,
        b: OfflineBrain,
        nowMillis: Long,
    ) {
        stateMutex.withLock {
            for (fact in facts) {
                // Replace prior RowData row if the same semantic slot was updated (e.g., study time or name)
                slotToRowId[fact.slotKey]?.let { oldId ->
                    runCatching { app.rows.forget(oldId) }
                }
                val newId = app.add(fact.kind, fact.note)
                slotToRowId[fact.slotKey] = newId
                b.rag.learnEpisode(
                    text = fact.note,
                    kind = if (fact.aliasPair != null) "Alias" else "Fact",
                    tags = fact.tags,
                    nowMillis = nowMillis,
                    salience = fact.salience,
                    aliasPair = fact.aliasPair,
                )
            }
        }
        persistState(b)
    }

    private suspend fun persistState(b: OfflineBrain) = withContext(Dispatchers.IO) {
        stateMutex.withLock {
            runCatching {
                val obj = JSONObject()
                    .put("behavior", b.behavior.toJson())
                    .put("rag", b.rag.exportStateJson())
                    .put("classifier", b.classifier?.exportOnlineStateJson() ?: "{}")
                    .put("slots", JSONObject().apply { slotToRowId.forEach { (k, v) -> put(k, v) } })
                val sealed = app.vault.seal(obj.toString())
                stateFile.writeText(sealed, Charsets.UTF_8)
            }
        }
    }

    private fun loadEncryptedState(
        classifier: OfflineIntentClassifier?,
        rag: HybridRagEngine,
        behavior: BehaviorPatternEngine,
    ) {
        if (!stateFile.isFile) return
        runCatching {
            val plain = app.vault.open(stateFile.readText(Charsets.UTF_8))
            val obj = JSONObject(plain)
            behavior.loadJson(obj.optString("behavior"))
            rag.importStateJson(obj.optString("rag"))
            val clfJson = obj.optString("classifier")
            if (clfJson.isNotBlank() && classifier != null) {
                classifier.importOnlineStateJson(clfJson)
            }
            obj.optJSONObject("slots")?.let { slots ->
                slots.keys().forEach { k -> slotToRowId[k] = slots.optLong(k) }
            }
        }
    }
}
