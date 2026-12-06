package dev.taskai

import android.content.Context
import android.net.Uri
import dev.taskai.domain.DialogueState
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal object LlamaBridge {
    fun interface StreamCallback {
        fun onChunk(chunk: String): Boolean
    }

    private val loadOnce by lazy {
        runCatching { System.loadLibrary("taskai_llama"); true }.getOrDefault(false)
    }

    fun isAvailable(): Boolean = loadOnce

    external fun nativeLoad(modelPath: String, threads: Int): Boolean
    external fun nativeGenerate(
        systemPrompt: String,
        roles: Array<String>,
        contents: Array<String>,
        userMessage: String,
        maxTokens: Int,
    ): String
    external fun nativeGenerateStream(
        systemPrompt: String,
        roles: Array<String>,
        contents: Array<String>,
        userMessage: String,
        maxTokens: Int,
        callback: StreamCallback,
    ): Boolean
    external fun nativeAbort()
    external fun nativeRelease()
}

internal data class LlmModelSpec(
    val id: String,
    val displayName: String,
    val tier: String,
    val filename: String,
    val url: String,
    val sizeLabel: String,
    val minBytes: Long,
    val maxBytes: Long,
    val isThinkingModel: Boolean,
    val appendNoThinkSuffix: Boolean = false,
    val sha256: String? = null,
)

internal data class LlmModelStatus(
    val id: String,
    val displayName: String,
    val tier: String,
    val sizeLabel: String,
    val downloaded: Boolean,
    val active: Boolean,
)

/**
 * Tier-2 On-Device Generative Local LLM Manager (llama.cpp NDK ARM64 + switchable
 * Qwen3-0.6B non-thinking default, optional Gemma-3-1B-it high tier, or custom GGUF).
 */
internal object LocalLlmEngine {
    const val PREF_ENABLED = "local_llm_enabled"
    const val PREF_SELECTED_MODEL = "local_llm_selected_model"

    const val DEFAULT_MODEL_ID = "qwen3-0.6b"
    const val QWEN3_1_7B_MODEL_ID = "qwen3-1.7b"
    const val QWEN3_5_2B_MODEL_ID = "qwen3.5-2b"
    const val GEMMA_MODEL_ID = "gemma-3-1b-it"
    const val CUSTOM_MODEL_ID = "custom"

    private const val CUSTOM_FILENAME = "taskai-hinglish-custom.gguf"

    const val DEFAULT_URL =
        "https://huggingface.co/unsloth/Qwen3-0.6B-GGUF/resolve/main/Qwen3-0.6B-Q4_K_M.gguf"
    const val DEFAULT_SHA256 = "7671c0c304e6ce5a7fc577bcb12aba01e2c155cc2efd29b2213c95b18edaf6ed"
    const val SIZE_LABEL = "397 MB"

    val catalog: List<LlmModelSpec> = listOf(
        LlmModelSpec(
            id = DEFAULT_MODEL_ID,
            displayName = "Qwen3 0.6B (Fast · Non-Thinking)",
            tier = "Standard",
            filename = "taskai-qwen3-0.6b-q4_k_m.gguf",
            url = DEFAULT_URL,
            sizeLabel = "397 MB",
            minBytes = 250_000_000L,
            maxBytes = 750_000_000L,
            isThinkingModel = true,
            appendNoThinkSuffix = true,
        ),
        LlmModelSpec(
            id = QWEN3_1_7B_MODEL_ID,
            displayName = "Qwen3 1.7B (Balanced · Fast)",
            tier = "Balanced",
            filename = "taskai-qwen3-1.7b-q4_k_m.gguf",
            url = "https://huggingface.co/unsloth/Qwen3-1.7B-GGUF/resolve/main/Qwen3-1.7B-Q4_K_M.gguf",
            sizeLabel = "1.11 GB",
            minBytes = 900_000_000L,
            maxBytes = 1_450_000_000L,
            isThinkingModel = true,
            appendNoThinkSuffix = true,
            sha256 = "b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897",
        ),
        LlmModelSpec(
            id = QWEN3_5_2B_MODEL_ID,
            displayName = "Qwen3.5 2B (Smart · Non-Thinking)",
            tier = "Pro",
            filename = "taskai-qwen3.5-2b-q4_k_m.gguf",
            url = "https://huggingface.co/unsloth/Qwen3.5-2B-GGUF/resolve/main/Qwen3.5-2B-Q4_K_M.gguf",
            sizeLabel = "1.28 GB",
            minBytes = 1_050_000_000L,
            maxBytes = 1_650_000_000L,
            isThinkingModel = true,
            appendNoThinkSuffix = false,
            sha256 = "aaf42c8b7c3cab2bf3d69c355048d4a0ee9973d48f16c731c0520ee914699223",
        ),
        LlmModelSpec(
            id = GEMMA_MODEL_ID,
            displayName = "Gemma 3 1B-it (High Quality)",
            tier = "High",
            filename = "taskai-gemma-3-1b-it-q4_k_m.gguf",
            url = "https://huggingface.co/unsloth/gemma-3-1b-it-GGUF/resolve/main/gemma-3-1b-it-Q4_K_M.gguf",
            sizeLabel = "806 MB",
            minBytes = 500_000_000L,
            maxBytes = 1_300_000_000L,
            isThinkingModel = false,
            appendNoThinkSuffix = false,
        ),
        LlmModelSpec(
            id = CUSTOM_MODEL_ID,
            displayName = "Custom Hinglish GGUF",
            tier = "Custom",
            filename = CUSTOM_FILENAME,
            url = "",
            sizeLabel = "Local file",
            minBytes = 50_000_000L,
            maxBytes = 2_500_000_000L,
            isThinkingModel = false,
            appendNoThinkSuffix = false,
        ),
    )

    private val modelLock = Mutex()
    private val genLock = Mutex()
    private val generating = AtomicBoolean(false)
    @Volatile private var loadedPath: String? = null
    @Volatile private var activeDownloadModelId: String = ""
    @Volatile internal var minBytesOverrideForTests: Long? = null

    private fun rootDir(context: Context) = File(context.filesDir, "llm").apply { mkdirs() }

    internal fun specFor(modelId: String): LlmModelSpec? = catalog.firstOrNull { it.id == modelId }

    private fun modelFile(context: Context, spec: LlmModelSpec): File = File(rootDir(context), spec.filename)

    private fun isSpecDownloaded(context: Context, spec: LlmModelSpec, minBytesOverride: Long? = null): Boolean {
        val file = modelFile(context, spec)
        val threshold = minBytesOverride ?: minBytesOverrideForTests ?: spec.minBytes
        return file.isFile && file.length() >= threshold
    }

    internal fun activeModelPathForTests(context: Context): String? = activeSpecAndFile(context)?.second?.absolutePath

    internal fun loadedModelPathForTests(): String? = loadedPath

    private fun activeSpecAndFile(context: Context): Pair<LlmModelSpec, File>? {
        val selected = specFor(selectedModelId(context))
        if (selected != null && isSpecDownloaded(context, selected)) {
            return selected to modelFile(context, selected)
        }
        for (spec in catalog) {
            if (isSpecDownloaded(context, spec)) {
                return spec to modelFile(context, spec)
            }
        }
        return null
    }

    fun selectedModelId(context: Context): String {
        val raw = IslandAppearance.prefs(context).getString(PREF_SELECTED_MODEL, DEFAULT_MODEL_ID)
        return if (raw != null && specFor(raw) != null) raw else DEFAULT_MODEL_ID
    }

    fun activeLlmLabel(context: Context): String {
        val activeId = activeSpecAndFile(context)?.first?.id ?: selectedModelId(context)
        return when (activeId) {
            QWEN3_1_7B_MODEL_ID -> "Qwen3 1.7B"
            QWEN3_5_2B_MODEL_ID -> "Qwen3.5 2B"
            GEMMA_MODEL_ID -> "Gemma 3 1B"
            CUSTOM_MODEL_ID -> "Custom GGUF"
            else -> "Qwen3 0.6B"
        }
    }

    @Suppress("UNUSED_PARAMETER")
    fun downloadingModelId(context: Context): String = activeDownloadModelId

    fun isDownloaded(context: Context, modelId: String): Boolean {
        val spec = specFor(modelId) ?: return false
        return isSpecDownloaded(context, spec)
    }

    fun isAnyDownloaded(context: Context): Boolean = catalog.any { isSpecDownloaded(context, it) }

    fun isDownloaded(context: Context): Boolean = activeSpecAndFile(context) != null

    fun isCustomImported(context: Context): Boolean = isDownloaded(context, CUSTOM_MODEL_ID)

    fun availableModels(context: Context): List<LlmModelStatus> {
        val activeId = activeSpecAndFile(context)?.first?.id
        return catalog.map { spec ->
            val downloaded = isSpecDownloaded(context, spec)
            LlmModelStatus(
                id = spec.id,
                displayName = spec.displayName,
                tier = spec.tier,
                sizeLabel = spec.sizeLabel,
                downloaded = downloaded,
                active = downloaded && spec.id == activeId,
            )
        }
    }

    fun isEnabled(context: Context): Boolean =
        IslandAppearance.prefs(context).getBoolean(PREF_ENABLED, true) && isDownloaded(context)

    fun setEnabled(context: Context, enabled: Boolean) {
        IslandAppearance.prefs(context).edit().putBoolean(PREF_ENABLED, enabled).apply()
        if (!enabled) abortGeneration()
    }

    /**
     * Non-blocking model switch safe for Main thread: validates and persists selection and
     * aborts any in-flight generation atomically without calling blocking nativeRelease().
     */
    fun selectModel(context: Context, modelId: String): Boolean {
        if (specFor(modelId) == null) return false
        IslandAppearance.prefs(context).edit().putString(PREF_SELECTED_MODEL, modelId).apply()
        abortGeneration()
        return true
    }

    fun abortGeneration() {
        if (LlamaBridge.isAvailable()) runCatching { LlamaBridge.nativeAbort() }
    }

    fun isGenerating(): Boolean = generating.get()

    suspend fun downloadDefaultModel(context: Context, onProgress: (Int) -> Unit) =
        downloadModel(context, DEFAULT_MODEL_ID, onProgress)

    suspend fun downloadModel(context: Context, modelId: String, onProgress: (Int) -> Unit) {
        val spec = specFor(modelId)
            ?.takeIf { it.url.isNotBlank() }
            ?: throw IllegalArgumentException("Unknown downloadable LLM model: $modelId")
        downloadSpec(context, spec, spec.url, spec.minBytes, onProgress)
    }

    internal suspend fun downloadSpec(
        context: Context,
        spec: LlmModelSpec,
        sourceUrl: String,
        minBytes: Long = spec.minBytes,
        onProgress: (Int) -> Unit,
    ) = modelLock.withLock {
        withContext(Dispatchers.IO) {
            val target = modelFile(context, spec)
            if (target.isFile && target.length() >= minBytes) {
                selectModel(context, spec.id)
                setEnabled(context, true)
                onProgress(100)
                return@withContext
            }
            activeDownloadModelId = spec.id
            val temp = File.createTempFile("${spec.id}-", ".gguf.tmp", rootDir(context))
            val conn = URL(sourceUrl).openConnection() as HttpURLConnection
            val cancelHook = coroutineContext[Job]?.invokeOnCompletion { cause ->
                if (cause != null) runCatching { conn.disconnect() }
            }
            try {
                conn.instanceFollowRedirects = true
                conn.connectTimeout = 20_000
                conn.readTimeout = 35_000
                val code = conn.responseCode
                check(code in 200..299) { "Download failed (HTTP $code)." }
                val expected = conn.contentLengthLong
                check(expected <= 0L || expected <= spec.maxBytes) { "Model exceeds size guard." }

                val digest = spec.sha256?.takeIf { it.isNotBlank() }?.let {
                    MessageDigest.getInstance("SHA-256")
                }
                val header = ByteArray(4)
                var headerLen = 0
                var total = 0L
                var lastPct = -1

                conn.inputStream.use { input ->
                    temp.outputStream().buffered(65_536).use { out ->
                        val buf = ByteArray(65_536)
                        while (true) {
                            ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            if (n == 0) continue

                            if (headerLen < 4) {
                                val take = minOf(4 - headerLen, n)
                                System.arraycopy(buf, 0, header, headerLen, take)
                                headerLen += take
                                if (headerLen == 4) {
                                    check(isValidGgufMagic(header)) {
                                        "Downloaded file is not a valid GGUF model."
                                    }
                                }
                            }

                            total += n
                            check(total <= spec.maxBytes) { "Model exceeds size guard." }
                            out.write(buf, 0, n)
                            digest?.update(buf, 0, n)
                            val pct = if (expected > 0) ((total * 100L) / expected).toInt().coerceIn(0, 99) else 0
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
                check(headerLen == 4 && isValidGgufMagic(header)) {
                    "Downloaded file is not a valid GGUF model."
                }
                check(total >= minBytes) { "Downloaded model is incomplete ($total bytes)." }
                val expectedSha = spec.sha256?.takeIf { it.isNotBlank() }
                if (expectedSha != null && digest != null) {
                    val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                    check(actualSha.equals(expectedSha, ignoreCase = true)) {
                        "${spec.displayName} SHA-256 verification failed. Try again."
                    }
                }
                if (target.exists()) target.delete()
                check(temp.renameTo(target)) { "Could not save ${spec.displayName}." }
                selectModel(context, spec.id)
                setEnabled(context, true)
                onProgress(100)
            } finally {
                cancelHook?.dispose()
                activeDownloadModelId = ""
                conn.disconnect()
                temp.delete()
            }
        }
    }

    internal fun isValidGgufMagic(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x47.toByte() &&
            bytes[1] == 0x47.toByte() &&
            bytes[2] == 0x55.toByte() &&
            bytes[3] == 0x46.toByte()

    /** Imports user's fine-tuned Hinglish GGUF exported from RTX 5060 script. */
    suspend fun importCustomGguf(context: Context, uri: Uri) = modelLock.withLock {
        withContext(Dispatchers.IO) {
            release()
            val target = File(rootDir(context), CUSTOM_FILENAME)
            val tmp = File(rootDir(context), "$CUSTOM_FILENAME.tmp")
            try {
                val header = ByteArray(4)
                var headerLen = 0
                context.contentResolver.openInputStream(uri)?.use { input ->
                    tmp.outputStream().buffered(65_536).use { out ->
                        val buf = ByteArray(65_536)
                        while (true) {
                            ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            if (n == 0) continue
                            if (headerLen < 4) {
                                val take = minOf(4 - headerLen, n)
                                System.arraycopy(buf, 0, header, headerLen, take)
                                headerLen += take
                            }
                            out.write(buf, 0, n)
                        }
                    }
                } ?: error("Cannot read selected GGUF file.")
                require(headerLen == 4 && isValidGgufMagic(header)) {
                    "Selected file is not a valid GGUF model."
                }
                require(tmp.length() > 50_000_000L) {
                    "File looks too small for a quantized GGUF model."
                }
                if (target.exists()) target.delete()
                check(tmp.renameTo(target)) { "Failed to save custom GGUF." }
                selectModel(context, CUSTOM_MODEL_ID)
                setEnabled(context, true)
            } finally {
                tmp.delete()
            }
        }
    }

    suspend fun removeModel(context: Context, modelId: String) = modelLock.withLock {
        withContext(Dispatchers.IO) {
            val spec = specFor(modelId) ?: return@withContext
            val target = modelFile(context, spec)
            if (loadedPath == target.absolutePath) {
                release()
            }
            if (target.exists()) target.delete()
            rootDir(context).listFiles()?.forEach { file ->
                if (file.name.startsWith("${spec.id}-") && file.name.endsWith(".gguf.tmp")) {
                    file.delete()
                }
            }
            if (selectedModelId(context) == modelId) {
                val fallback = catalog.firstOrNull { it.id != modelId && isSpecDownloaded(context, it) }?.id
                    ?: DEFAULT_MODEL_ID
                IslandAppearance.prefs(context).edit().putString(PREF_SELECTED_MODEL, fallback).apply()
            }
        }
    }

    suspend fun removeAllModels(context: Context) = modelLock.withLock {
        withContext(Dispatchers.IO) {
            release()
            rootDir(context).listFiles()?.forEach { it.delete() }
            IslandAppearance.prefs(context).edit().putString(PREF_SELECTED_MODEL, DEFAULT_MODEL_ID).apply()
        }
    }

    fun release() {
        loadedPath = null
        if (LlamaBridge.isAvailable()) runCatching { LlamaBridge.nativeRelease() }
    }

    internal data class PromptInputs(
        val systemPrompt: String,
        val roles: Array<String>,
        val contents: Array<String>,
    )

    internal fun prepareNativeUserMessage(userMessage: String, appendNoThink: Boolean): String {
        val bounded = userMessage.trim().take(580)
        return if (appendNoThink && bounded.isNotEmpty() && !bounded.endsWith("/no_think")) {
            "$bounded /no_think"
        } else {
            bounded
        }
    }

    internal fun sanitizeLlmOutput(raw: String): String {
        if (raw.isEmpty()) return ""
        var cleaned = raw
            .replace(THINK_BLOCK_REGEX, "")
            .replace(UNCLOSED_THINK_REGEX, "")
            .replace(STRAY_THINK_TAG_REGEX, "")
        for (stop in STOP_MARKERS) {
            cleaned = cleaned.replace(stop, "")
        }
        return cleaned.trim()
    }

    private val THINK_BLOCK_REGEX = Regex("(?is)<think>.*?</think>")
    private val UNCLOSED_THINK_REGEX = Regex("(?is)<think>.*$")
    private val STRAY_THINK_TAG_REGEX = Regex("(?i)</?think>")
    private val STOP_MARKERS = listOf(
        "<end_of_turn>",
        "<start_of_turn>",
        "<|im_end|>",
        "<|im_start|>",
        "<|endoftext|>",
        "<|eot_id|>",
    )

    internal class ThinkingStreamFilter {
        private val buf = StringBuilder()
        private var inThink = false
        private var trimLeadingAfterThink = false

        private val openTag = "<think>"
        private val closeTag = "</think>"
        private val allTags = listOf(openTag) + STOP_MARKERS

        fun feed(chunk: String): String {
            if (chunk.isEmpty()) return ""
            buf.append(chunk)
            val out = StringBuilder()

            while (buf.isNotEmpty()) {
                if (inThink) {
                    val closeIdx = buf.indexOf(closeTag, ignoreCase = true)
                    if (closeIdx >= 0) {
                        buf.delete(0, closeIdx + closeTag.length)
                        inThink = false
                        trimLeadingAfterThink = true
                    } else {
                        val keep = closeTag.length - 1
                        if (buf.length > keep) {
                            buf.delete(0, buf.length - keep)
                        }
                        break
                    }
                } else {
                    if (trimLeadingAfterThink) {
                        while (buf.isNotEmpty() && buf[0].isWhitespace()) {
                            buf.deleteCharAt(0)
                        }
                        if (buf.isEmpty()) break
                        trimLeadingAfterThink = false
                    }

                    var earliestIdx = -1
                    var matchedTag = ""
                    for (tag in allTags) {
                        val idx = buf.indexOf(tag, ignoreCase = (tag == openTag))
                        if (idx >= 0 && (earliestIdx < 0 || idx < earliestIdx)) {
                            earliestIdx = idx
                            matchedTag = tag
                        }
                    }

                    if (earliestIdx >= 0) {
                        if (earliestIdx > 0) {
                            out.append(buf, 0, earliestIdx)
                        }
                        buf.delete(0, earliestIdx + matchedTag.length)
                        if (matchedTag == openTag) {
                            inThink = true
                        }
                    } else {
                        val hold = partialTagSuffixLen(buf)
                        val emitLen = buf.length - hold
                        if (emitLen > 0) {
                            out.append(buf, 0, emitLen)
                            buf.delete(0, emitLen)
                        }
                        break
                    }
                }
            }
            return out.toString()
        }

        fun finish(): String {
            if (inThink) {
                buf.setLength(0)
                return ""
            }
            if (trimLeadingAfterThink) {
                while (buf.isNotEmpty() && buf[0].isWhitespace()) {
                    buf.deleteCharAt(0)
                }
            }
            if (buf.isEmpty()) return ""
            val hold = partialTagSuffixLen(buf)
            val emitLen = buf.length - hold
            val result = if (emitLen > 0) buf.substring(0, emitLen) else ""
            buf.setLength(0)
            return result
        }

        private fun partialTagSuffixLen(sb: CharSequence): Int {
            val maxTagLen = allTags.maxOf { it.length }
            val maxCheck = minOf(sb.length, maxTagLen - 1)
            for (len in maxCheck downTo 1) {
                val suffix = sb.subSequence(sb.length - len, sb.length)
                for (tag in allTags) {
                    if (len < tag.length && tag.substring(0, len).equals(suffix.toString(), ignoreCase = (tag == openTag))) {
                        return len
                    }
                }
            }
            return 0
        }
    }

    internal fun buildPromptInputs(
        userMessage: String,
        detectedMood: String,
        useHinglish: Boolean,
        turns: List<DialogueState.TurnRecord>,
        personalContextSummary: String,
        customStylePrompt: String,
    ): PromptInputs {
        val langRule = if (useHinglish) {
            "Speak naturally in warm Roman Hinglish like a smart, caring Indian friend (never Devanagari script, concise 1-2 short sentences, zero robotic formalities)."
        } else {
            "Speak naturally in warm, casual, concise English (1-2 short sentences, zero corporate phrasing)."
        }
        val moodHint = when (detectedMood) {
            "STRESSED_ANXIOUS" -> "The user feels stressed/anxious—be calming and suggest one tiny step."
            "TIRED_LOW" -> "The user feels tired/low—be gentle and encourage rest or hydration."
            "FRUSTRATED_STUCK" -> "The user feels stuck/frustrated—validate briefly and encourage a short reset."
            "HAPPY_WIN" -> "The user is celebrating—match their hype warmly!"
            else -> "Match a friendly companion vibe."
        }
        val styleNote = customStylePrompt.trim().take(240).takeIf { it.isNotBlank() }?.let { " User style rules: $it." }.orEmpty()
        val ctxNote = personalContextSummary.take(400).ifBlank { "No saved notes yet." }
        val sys = """You are Task AI, a 100% personalized offline friend living inside the user's phone. $langRule $moodHint$styleNote Plain spoken text only—no markdown, bullets, or emojis. Stay strictly focused on personal tasks, schedule, and friendly conversation (no unsolicited world history or news trivia). Do NOT invent fake alarms or claim you ran device tools unless confirmed. User context: $ctxNote"""

        val trimmedHist = turns.filter { it.text != userMessage }.takeLast(6)
        val roles = trimmedHist.map { if (it.role == "assistant") "assistant" else "user" }.toTypedArray()
        val contents = trimmedHist.map { it.text.take(220) }.toTypedArray()
        return PromptInputs(sys, roles, contents)
    }

    /**
     * Generates a warm, grounded Hinglish/English conversational response using Tier-2 local LLM
     * only when enabled, downloaded, and native library loads safely.
     */
    suspend fun generateHumanReply(
        context: Context,
        userMessage: String,
        detectedMood: String,
        useHinglish: Boolean,
        turns: List<DialogueState.TurnRecord>,
        personalContextSummary: String,
        customStylePrompt: String = "",
        maxTokens: Int = 68,
    ): String? {
        if (!isEnabled(context) || !LlamaBridge.isAvailable()) return null
        val (spec, modelFile) = activeSpecAndFile(context) ?: return null
        return withContext(Dispatchers.Default) {
            genLock.withLock {
                if (!ensureLoaded(modelFile)) return@withLock null
                val prompt = buildPromptInputs(
                    userMessage = userMessage,
                    detectedMood = detectedMood,
                    useHinglish = useHinglish,
                    turns = turns,
                    personalContextSummary = personalContextSummary,
                    customStylePrompt = customStylePrompt,
                )
                val nativeUserMsg = prepareNativeUserMessage(userMessage, spec.appendNoThinkSuffix)

                generating.set(true)
                try {
                    val raw = runCatching {
                        LlamaBridge.nativeGenerate(
                            prompt.systemPrompt,
                            prompt.roles,
                            prompt.contents,
                            nativeUserMsg,
                            maxTokens,
                        )
                    }.getOrNull()

                    val cleaned = raw?.let(::sanitizeLlmOutput)
                    cleaned?.takeIf { it.length >= 4 }?.take(600)
                } finally {
                    generating.set(false)
                }
            }
        }
    }

    /**
     * Streams valid UTF-8 text chunks token-by-token from the on-device Tier-2 LLM.
     * Cancelling collection immediately aborts native generation for low-latency barge-in.
     */
    fun generateHumanReplyStream(
        context: Context,
        userMessage: String,
        detectedMood: String,
        useHinglish: Boolean,
        turns: List<DialogueState.TurnRecord>,
        personalContextSummary: String,
        customStylePrompt: String = "",
        maxTokens: Int = 68,
    ): Flow<String> = callbackFlow {
        if (!isEnabled(context) || !LlamaBridge.isAvailable()) {
            close()
            return@callbackFlow
        }
        val active = activeSpecAndFile(context)
        if (active == null) {
            close()
            return@callbackFlow
        }
        val (spec, modelFile) = active
        val job = launch(Dispatchers.Default) {
            genLock.withLock {
                if (!isActive || !ensureLoaded(modelFile)) return@withLock
                val prompt = buildPromptInputs(
                    userMessage = userMessage,
                    detectedMood = detectedMood,
                    useHinglish = useHinglish,
                    turns = turns,
                    personalContextSummary = personalContextSummary,
                    customStylePrompt = customStylePrompt,
                )
                val nativeUserMsg = prepareNativeUserMessage(userMessage, spec.appendNoThinkSuffix)
                val streamFilter = ThinkingStreamFilter()
                var streamFailed = false
                generating.set(true)
                try {
                    runCatching {
                        LlamaBridge.nativeGenerateStream(
                            prompt.systemPrompt,
                            prompt.roles,
                            prompt.contents,
                            nativeUserMsg,
                            maxTokens,
                            LlamaBridge.StreamCallback { chunk ->
                                if (!isActive) return@StreamCallback false
                                val filtered = streamFilter.feed(chunk)
                                if (filtered.isNotEmpty()) {
                                    val result = trySend(filtered)
                                    if (result.isClosed) return@StreamCallback false
                                }
                                isActive
                            },
                        )
                    }.onFailure { streamFailed = true }
                    if (!streamFailed && isActive) {
                        val tail = streamFilter.finish()
                        if (tail.isNotEmpty()) {
                            trySend(tail)
                        }
                    }
                } finally {
                    generating.set(false)
                }
            }
            close()
        }
        awaitClose {
            if (job.isActive) abortGeneration()
            job.cancel()
        }
    }.buffer(Channel.UNLIMITED)

    internal suspend fun ensureLoaded(file: File): Boolean = withContext(Dispatchers.IO) {
        modelLock.withLock {
            if (loadedPath == file.absolutePath) return@withLock true
            if (loadedPath != null) release()
            val ok = runCatching { LlamaBridge.nativeLoad(file.absolutePath, 4) }.getOrDefault(false)
            if (ok) loadedPath = file.absolutePath
            ok
        }
    }
}
