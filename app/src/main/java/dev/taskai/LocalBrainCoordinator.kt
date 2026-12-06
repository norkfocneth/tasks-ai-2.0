package dev.taskai

import dev.taskai.domain.*
import java.io.File
import java.time.ZonedDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Coordinates the on-device offline AI brain: ML intent classification, continual Hybrid RAG
 * (pure-Kotlin SVD + BM25 + precomputed MiniLM vectors), encrypted behavioral pattern learning,
 * Tier-2 llama.cpp streaming, and offline OCR cleanup.
 */
internal class LocalBrainCoordinator(private val app: TaskApp) {
    private val initMutex = Mutex()
    private val stateMutex = Mutex()
    private val stateFile by lazy { File(app.filesDir, "ai_brain_state.enc") }

    @Volatile private var brain: OfflineBrain? = null
    private val slotToRowId = LinkedHashMap<String, Long>()

    data class StreamedBrainSession(
        val response: OfflineBrain.BrainResponse,
        val tokenFlow: Flow<String>,
    )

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

            val moodClassifier = runCatching {
                app.assets.open("ai/mood_model.json").bufferedReader().use {
                    OfflineIntentClassifier.fromJson(it.readText())
                }
            }.getOrNull()

            val svd = runCatching {
                val meta = app.assets.open("ai/svd_embedder.json").bufferedReader().use { it.readText() }
                val bin = app.assets.open("ai/svd_embedder.bin").use { it.readBytes() }
                SvdEmbedder.load(meta, bin)
            }.getOrNull()

            val rag = HybridRagEngine(svd = svd)
            runCatching {
                val kbJson = app.assets.open("ai/rag_kb.json").bufferedReader().use { it.readText() }
                val miniBin = runCatching {
                    app.assets.open("ai/rag_kb_minilm.bin").use { it.readBytes() }
                }.getOrNull()
                rag.loadKnowledgeBase(kbJson, miniBin)
            }
            runCatching {
                val dlgJson = app.assets.open("ai/dialogue_bank.json").bufferedReader().use { it.readText() }
                val dlgBin = runCatching {
                    app.assets.open("ai/dialogue_bank_minilm.bin").use { it.readBytes() }
                }.getOrNull()
                rag.loadDialogueBank(dlgJson, dlgBin)
            }

            val behavior = BehaviorPatternEngine()
            val dialogue = DialogueState()
            val metrics = PersonalMetricGraph()
            val habitPredictor = HabitSequencePredictor()
            val bandit = ContextualBanditEngine()
            runCatching {
                app.assets.open("ai/rl_prior.json").bufferedReader().use {
                    bandit.loadPriorJson(it.readText())
                }
            }
            loadEncryptedState(classifier, rag, behavior, dialogue, metrics, habitPredictor, bandit)
            val created = OfflineBrain(
                classifier = classifier,
                rag = rag,
                behavior = behavior,
                moodClassifier = moodClassifier,
                dialogue = dialogue,
                metrics = metrics,
                habitPredictor = habitPredictor,
                bandit = bandit,
            )
            brain = created
            created
        }
    }

    /** Pre-loads offline models and encrypted state in background. */
    suspend fun warmUp() = withContext(Dispatchers.Default) {
        ensureReady()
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

    suspend fun forgetMemory(text: String, remainingEntries: List<Entry> = emptyList()) {
        val b = ensureReady()
        val remainingLive = remainingEntries.map { OfflineBrain.LiveItem(it.id, it.kind, it.text, it.due, it.done) }
        stateMutex.withLock {
            val remainingIds = remainingEntries.mapTo(HashSet()) { it.id }
            val iter = slotToRowId.entries.iterator()
            while (iter.hasNext()) {
                val (_, rowId) = iter.next()
                if (rowId !in remainingIds) iter.remove()
            }
            val remainingName = remainingEntries
                .asSequence()
                .filter { it.kind == "Profile" || it.kind == "Memory" }
                .mapNotNull { entry ->
                    Regex("""(?i)\bName\s*:\s*([A-Za-z][A-Za-z .'-]{1,28})""")
                        .find(entry.text)?.groupValues?.getOrNull(1)?.trim()
                }
                .lastOrNull()
            val currentSaved = GuardianManager.savedUserName(app)
            if (remainingName != null) {
                GuardianManager.setUserName(app, remainingName)
            } else if (
                currentSaved != null &&
                (text.contains("Name:", ignoreCase = true) ||
                    text.contains(currentSaved, ignoreCase = true) ||
                    remainingEntries.isEmpty())
            ) {
                GuardianManager.clearUserName(app)
            }
        }
        b.forgetMemoryFromItems(text, remainingLive)
        persistState(b)
    }

    suspend fun processChat(
        query: String,
        style: LocalStyle,
        entries: List<Entry>,
        appLabels: List<Pair<String, String>>,
        now: ZonedDateTime = ZonedDateTime.now(),
    ): OfflineBrain.BrainResponse {
        val b = ensureReady()
        val liveItems = entries
            .filter { !it.text.contains("Focus complete", ignoreCase = true) }
            .map { OfflineBrain.LiveItem(it.id, it.kind, it.text, it.due, it.done) }
        var response = withContext(Dispatchers.Default) {
            b.processChat(query, style, liveItems, appLabels, now)
        }
        val nowMillis = now.toInstant().toEpochMilli()
        if (response.openEndedFallback && response.plan == null && LocalLlmEngine.isEnabled(app)) {
            val useHinglish = HinglishNormalizer.detectLanguage(query) in setOf("hi", "hinglish") ||
                b.behavior.preferredLanguage() == "hinglish"
            val personalCtx = buildPersonalContextInternal(query, b, entries)
            val customHint = listOf(style.customPrompt, style.styleSignature).filter { it.isNotBlank() }.joinToString(" | ")
            val llmReply = LocalLlmEngine.generateHumanReply(
                context = app,
                userMessage = query,
                detectedMood = response.detectedMood,
                useHinglish = useHinglish,
                turns = b.dialogue.turns(),
                personalContextSummary = personalCtx,
                customStylePrompt = customHint,
            )
            if (!llmReply.isNullOrBlank()) {
                response = response.copy(reply = llmReply)
                b.dialogue.replaceLastAssistantTurn(llmReply, response.handledIntent, response.detectedMood, nowMillis)
            }
        }
        if (response.extractedMemories.isNotEmpty()) {
            persistExtractedMemories(response.extractedMemories, b, nowMillis)
        } else {
            persistState(b)
        }
        return response
    }

    /**
     * Streams Tier-2 LLM tokens directly for low-latency voice conversation, or emits the
     * instant Tier-1 reply immediately while maintaining DialogueState & encrypted persistence.
     */
    suspend fun processChatStream(
        query: String,
        style: LocalStyle,
        entries: List<Entry>,
        appLabels: List<Pair<String, String>>,
        now: ZonedDateTime = ZonedDateTime.now(),
    ): StreamedBrainSession {
        val b = ensureReady()
        val liveItems = entries
            .filter { !it.text.contains("Focus complete", ignoreCase = true) }
            .map { OfflineBrain.LiveItem(it.id, it.kind, it.text, it.due, it.done) }
        val response = withContext(Dispatchers.Default) {
            b.processChat(query, style, liveItems, appLabels, now)
        }
        val nowMillis = now.toInstant().toEpochMilli()
        if (response.extractedMemories.isNotEmpty()) {
            persistExtractedMemories(response.extractedMemories, b, nowMillis)
        }
        if (response.openEndedFallback && response.plan == null && LocalLlmEngine.isEnabled(app)) {
            val useHinglish = HinglishNormalizer.detectLanguage(query) in setOf("hi", "hinglish") ||
                b.behavior.preferredLanguage() == "hinglish"
            val personalCtx = buildPersonalContextInternal(query, b, entries)
            val customHint = listOf(style.customPrompt, style.styleSignature).filter { it.isNotBlank() }.joinToString(" | ")
            val turns = b.dialogue.turns()
            val tokenFlow = flow {
                val collected = StringBuilder()
                LocalLlmEngine.generateHumanReplyStream(
                    context = app,
                    userMessage = query,
                    detectedMood = response.detectedMood,
                    useHinglish = useHinglish,
                    turns = turns,
                    personalContextSummary = personalCtx,
                    customStylePrompt = customHint,
                ).collect { chunk ->
                    if (chunk.isNotEmpty()) {
                        collected.append(chunk)
                        emit(chunk)
                    }
                }
                val finalLlm = collected.toString().trim()
                if (finalLlm.length >= 4) {
                    b.dialogue.replaceLastAssistantTurn(finalLlm, response.handledIntent, response.detectedMood, nowMillis)
                } else {
                    val fallback = response.reply.orEmpty()
                    if (fallback.isNotBlank()) emit(fallback)
                }
                persistState(b)
            }
            return StreamedBrainSession(response, tokenFlow)
        }

        if (response.extractedMemories.isEmpty()) {
            persistState(b)
        }
        return StreamedBrainSession(response, flowOf(response.reply.orEmpty()))
    }

    suspend fun buildProactiveCheckIn(
        entries: List<Entry>,
        style: LocalStyle,
        now: ZonedDateTime = ZonedDateTime.now(),
    ): String? {
        val b = ensureReady()
        val liveItems = entries
            .filter { !it.text.contains("Focus complete", ignoreCase = true) }
            .map { OfflineBrain.LiveItem(it.id, it.kind, it.text, it.due, it.done) }
        val greeting = withContext(Dispatchers.Default) {
            b.buildProactiveCheckIn(liveItems, style, now, respectOncePerDay = true)
        }
        if (greeting != null) persistState(b)
        return greeting
    }

    suspend fun recordItemCreated(id: Long, kind: String, title: String, due: Long?) {
        val b = ensureReady()
        b.behavior.recordItemCreated(id, kind, title, due, System.currentTimeMillis())
        persistState(b)
    }

    suspend fun recordItemCompleted(id: Long, kind: String, title: String, due: Long?, skipped: Boolean) {
        val b = ensureReady()
        val nowMs = System.currentTimeMillis()
        b.behavior.recordItemCompleted(id, kind, title, due, nowMs, skipped = skipped)
        b.bandit.recordReward(if (skipped) -0.6 else 1.0, if (skipped) "item_skipped" else "item_completed")
        b.habitPredictor.observeTurn(if (skipped) "SKIP_ITEM" else "COMPLETE_ITEM", title, nowMs)
        persistState(b)
    }

    suspend fun recordItemSnoozed(kind: String) {
        val b = ensureReady()
        val nowMs = System.currentTimeMillis()
        b.behavior.recordItemSnoozed(kind, nowMs)
        b.bandit.recordReward(-0.6, "item_snoozed")
        b.habitPredictor.observeTurn("SNOOZE_ITEM", kind, nowMs)
        persistState(b)
    }

    suspend fun recordVoiceInterrupt() {
        val b = ensureReady()
        b.bandit.recordReward(-0.6, "voice_barge_in")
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

    /** Retrieves concise RAG + behavior context string to ground Tier-2 local LLM replies. */
    suspend fun buildPersonalContextSummary(query: String, entries: List<Entry>): String {
        val b = ensureReady()
        return buildPersonalContextInternal(query, b, entries)
    }

    private fun buildPersonalContextInternal(query: String, b: OfflineBrain, entries: List<Entry>): String {
        val live = entries
            .filter {
                it.kind != "You" &&
                    it.kind != "Assistant" &&
                    !it.text.contains("Focus complete", ignoreCase = true)
            }
            .takeLast(40)
            .map { Triple("${it.kind}:${it.id}", it.text, it.due) }
        val hits = b.rag.retrieve(query, live, System.currentTimeMillis(), topK = 4)
            .filter {
                it.source != "kb" &&
                    it.score >= 0.22 &&
                    !it.text.contains("Focus complete", ignoreCase = true)
            }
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
                slotToRowId[fact.slotKey]?.let { oldId ->
                    runCatching { app.rows.forget(oldId) }
                }
                val newId = app.add(fact.kind, fact.note)
                slotToRowId[fact.slotKey] = newId
                if (fact.slotKey == "identity.name") {
                    GuardianManager.setUserName(app, fact.note.removePrefix("Name:"))
                }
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
                    .put("dialogue", b.dialogue.exportJson())
                    .put("metrics", b.metrics.toJson())
                    .put("predictor", b.habitPredictor.toJson())
                    .put("bandit", b.bandit.toJson())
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
        dialogue: DialogueState,
        metrics: PersonalMetricGraph,
        habitPredictor: HabitSequencePredictor,
        bandit: ContextualBanditEngine,
    ) {
        if (!stateFile.isFile) return
        runCatching {
            val plain = app.vault.open(stateFile.readText(Charsets.UTF_8))
            val obj = JSONObject(plain)
            behavior.loadJson(obj.optString("behavior"))
            rag.importStateJson(obj.optString("rag"))
            rag.removeEpisodeMatching("Focus complete")
            val dlgJson = obj.optString("dialogue")
            if (dlgJson.isNotBlank()) dialogue.importJson(dlgJson)
            val metricsJson = obj.optString("metrics")
            if (metricsJson.isNotBlank()) metrics.loadJson(metricsJson)
            val predJson = obj.optString("predictor")
            if (predJson.isNotBlank()) habitPredictor.loadJson(predJson)
            val banditJson = obj.optString("bandit")
            if (banditJson.isNotBlank()) bandit.loadStateJson(banditJson)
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
