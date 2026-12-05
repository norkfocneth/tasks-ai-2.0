package dev.taskai

import android.content.Context
import android.net.Uri
import dev.taskai.domain.DialogueState
import java.io.File
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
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

/**
 * Tier-2 On-Device Generative Local LLM Manager (llama.cpp NDK ARM64 + Qwen2.5-0.5B-Instruct Q4_0
 * or custom Hinglish fine-tuned GGUF exported via tools/command_training/finetune_qwen_hinglish.py).
 */
internal object LocalLlmEngine {
    const val PREF_ENABLED = "local_llm_enabled"
    private const val MODEL_FILENAME = "taskai-qwen2.5-0.5b-q4_0.gguf"
    private const val CUSTOM_FILENAME = "taskai-hinglish-custom.gguf"
    const val DEFAULT_URL =
        "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_0.gguf"
    const val DEFAULT_SHA256 = "7671c0c304e6ce5a7fc577bcb12aba01e2c155cc2efd29b2213c95b18edaf6ed"
    const val SIZE_LABEL = "409 MB"

    private val modelLock = Mutex()
    private val genLock = Mutex()
    @Volatile private var loadedPath: String? = null

    private fun rootDir(context: Context) = File(context.filesDir, "llm").apply { mkdirs() }
    private fun activeFile(context: Context): File? {
        val custom = File(rootDir(context), CUSTOM_FILENAME)
        if (custom.isFile && custom.length() > 50_000_000L) return custom
        val base = File(rootDir(context), MODEL_FILENAME)
        return if (base.isFile && base.length() > 50_000_000L) base else null
    }

    fun isDownloaded(context: Context): Boolean = activeFile(context) != null
    fun isCustomImported(context: Context): Boolean = File(rootDir(context), CUSTOM_FILENAME).let {
        it.isFile && it.length() > 50_000_000L
    }
    fun isEnabled(context: Context): Boolean =
        IslandAppearance.prefs(context).getBoolean(PREF_ENABLED, true) && isDownloaded(context)

    fun setEnabled(context: Context, enabled: Boolean) {
        IslandAppearance.prefs(context).edit().putBoolean(PREF_ENABLED, enabled).apply()
        if (!enabled) abortGeneration()
    }

    fun abortGeneration() {
        if (LlamaBridge.isAvailable()) runCatching { LlamaBridge.nativeAbort() }
    }

    suspend fun downloadDefaultModel(context: Context, onProgress: (Int) -> Unit) = modelLock.withLock {
        withContext(Dispatchers.IO) {
            val target = File(rootDir(context), MODEL_FILENAME)
            if (target.isFile && target.length() > 50_000_000L) {
                onProgress(100)
                return@withContext
            }
            val temp = File.createTempFile("qwen-", ".gguf.tmp", rootDir(context))
            val conn = URL(DEFAULT_URL).openConnection() as HttpsURLConnection
            try {
                conn.instanceFollowRedirects = true
                conn.connectTimeout = 20_000
                conn.readTimeout = 35_000
                val digest = MessageDigest.getInstance("SHA-256")
                val expected = conn.contentLengthLong
                var total = 0L
                var lastPct = -1
                conn.inputStream.use { input ->
                    temp.outputStream().buffered(65_536).use { out ->
                        val buf = ByteArray(65_536)
                        while (true) {
                            ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            check(total <= 900_000_000L) { "Model exceeds size guard." }
                            out.write(buf, 0, n)
                            digest.update(buf, 0, n)
                            val pct = if (expected > 0) ((total * 100L) / expected).toInt().coerceIn(0, 99) else 0
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
                val sha = digest.digest().joinToString("") { "%02x".format(it) }
                check(sha == DEFAULT_SHA256) { "Qwen2.5 SHA-256 verification failed. Try again." }
                if (target.exists()) target.delete()
                check(temp.renameTo(target)) { "Could not save Qwen2.5 GGUF." }
                onProgress(100)
            } finally {
                conn.disconnect()
                temp.delete()
            }
        }
    }

    /** Imports user's fine-tuned Hinglish GGUF exported from RTX 5060 script. */
    suspend fun importCustomGguf(context: Context, uri: Uri) = modelLock.withLock {
        withContext(Dispatchers.IO) {
            release()
            val target = File(rootDir(context), CUSTOM_FILENAME)
            val tmp = File(rootDir(context), "$CUSTOM_FILENAME.tmp")
            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    tmp.outputStream().buffered(65_536).use { out -> input.copyTo(out, 65_536) }
                } ?: error("Cannot read selected GGUF file.")
                require(tmp.length() > 50_000_000L) { "File looks too small for a quantized GGUF model." }
                if (target.exists()) target.delete()
                check(tmp.renameTo(target)) { "Failed to save custom GGUF." }
            } finally {
                tmp.delete()
            }
        }
    }

    suspend fun removeAllModels(context: Context) = modelLock.withLock {
        withContext(Dispatchers.IO) {
            release()
            rootDir(context).listFiles()?.forEach { it.delete() }
        }
    }

    fun release() {
        loadedPath = null
        if (LlamaBridge.isAvailable()) runCatching { LlamaBridge.nativeRelease() }
    }

    private data class PromptInputs(
        val systemPrompt: String,
        val roles: Array<String>,
        val contents: Array<String>,
    )

    private fun buildPromptInputs(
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
        val sys = """You are Task AI, a 100% personalized offline friend living inside the user's phone. $langRule $moodHint$styleNote Stay strictly focused on personal tasks, schedule, and friendly conversation (no unsolicited world history or news trivia). Do NOT invent fake alarms or claim you ran device tools unless confirmed. User context: $ctxNote"""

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
        val modelFile = activeFile(context) ?: return null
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

                val raw = runCatching {
                    LlamaBridge.nativeGenerate(
                        prompt.systemPrompt,
                        prompt.roles,
                        prompt.contents,
                        userMessage.take(600),
                        maxTokens,
                    )
                }.getOrNull()?.trim()

                raw?.takeIf { it.length >= 4 }?.take(600)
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
        val modelFile = activeFile(context)
        if (modelFile == null) {
            close()
            return@callbackFlow
        }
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
                runCatching {
                    LlamaBridge.nativeGenerateStream(
                        prompt.systemPrompt,
                        prompt.roles,
                        prompt.contents,
                        userMessage.take(600),
                        maxTokens,
                        LlamaBridge.StreamCallback { chunk ->
                            if (!isActive) return@StreamCallback false
                            if (chunk.isNotEmpty()) {
                                val result = trySend(chunk)
                                if (result.isClosed) return@StreamCallback false
                            }
                            isActive
                        },
                    )
                }
            }
            close()
        }
        awaitClose {
            if (job.isActive) abortGeneration()
            job.cancel()
        }
    }.buffer(Channel.UNLIMITED)

    private suspend fun ensureLoaded(file: File): Boolean = modelLock.withLock {
        if (loadedPath == file.absolutePath) return@withLock true
        val ok = runCatching { LlamaBridge.nativeLoad(file.absolutePath, 4) }.getOrDefault(false)
        if (ok) loadedPath = file.absolutePath
        ok
    }
}
