package dev.taskai

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import dev.taskai.domain.HinglishTtsNormalizer
import dev.taskai.domain.TtsClauseBuffer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Low-latency offline speech wrapper:
 * - Routes through downloaded sherpa-onnx neural packs (Piper Hindi/Hinglish or Kokoro English)
 *   when enabled/available via VoicePackManager's shared cancellable AudioTrack
 * - Falls back seamlessly to Android System TextToSpeech preferring QUALITY_VERY_HIGH local Indian
 *   voices with natural punctuation normalization and inter-sentence pause chunking.
 */
internal class IslandSpeech(private val context: Context) {
    companion object {
        const val VOICE_KEY = "island_tts_voice"
        const val SPEED_KEY = "island_tts_speed"
        const val CLAUSE_PAUSE_MS = 85L

        /**
         * Ranks offline Hindi/English voices, preferring:
         * 1. Explicit user-saved voice name
         * 2. QUALITY_VERY_HIGH (>= 500)
         * 3. Local neural Indian signature (country == "IN" and "-local" or "neural" in name)
         * 4. Indian English / Hindi locale (country == "IN")
         * 5. Highest quality score
         */
        fun selectBestOfflineVoice(
            voices: Collection<Voice>,
            targetLang: String,
            savedVoiceName: String? = null,
        ): Voice? {
            val offline = voices.filter {
                !it.isNetworkConnectionRequired &&
                    it.locale.language in setOf("hi", "en") &&
                    "notInstalled" !in it.features
            }
            if (offline.isEmpty()) return null

            val saved = savedVoiceName?.trim()?.takeIf { it.isNotEmpty() }
            if (saved != null) {
                offline.firstOrNull { it.name == saved && it.locale.language == targetLang }?.let { return it }
                offline.firstOrNull { it.name == saved }?.let { return it }
            }

            val ranking = compareByDescending<Voice> { it.quality >= Voice.QUALITY_VERY_HIGH }
                .thenByDescending {
                    it.locale.country.equals("IN", ignoreCase = true) &&
                        (it.name.contains("-local", ignoreCase = true) ||
                            it.name.contains("neural", ignoreCase = true))
                }
                .thenByDescending { it.locale.country.equals("IN", ignoreCase = true) }
                .thenByDescending { it.quality }
                .thenBy { it.name }

            return offline.filter { it.locale.language == targetLang }.sortedWith(ranking).firstOrNull()
                ?: offline.sortedWith(ranking).firstOrNull()
        }

        /** Soft 60ms listening-to-thinking chime so voice transitions feel snappy. */
        suspend fun playSoftAckChime() = withContext(Dispatchers.IO) {
            runCatching {
                val rate = 16000
                val samples = rate * 60 / 1000
                val pcm = ByteArray(samples * 2)
                val buf = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until samples) {
                    val t = i / rate.toDouble()
                    val env = kotlin.math.sin(Math.PI * i / samples)
                    val tone = 0.13 * env * (0.6 * kotlin.math.sin(2.0 * Math.PI * 540.0 * t) + 0.4 * kotlin.math.sin(2.0 * Math.PI * 680.0 * t))
                    buf.putShort((tone * 32767.0).toInt().toShort())
                }
                val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val player = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .build()
                    )
                    .setBufferSizeInBytes(maxOf(min, pcm.size))
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                player.write(pcm, 0, pcm.size)
                player.play()
                delay(70)
                player.stop()
                player.release()
            }
        }
    }

    private val playbackLock = Any()
    private val initialized = CompletableDeferred<Boolean>()
    private val engine = TextToSpeech(context.applicationContext) { initialized.complete(it == TextToSpeech.SUCCESS) }
    private val stopRequested = AtomicBoolean(false)

    @Volatile
    internal var systemTtsFallbackForTests: ((text: String, allowNeural: Boolean) -> Boolean)? = null

    private var activeUtteranceDone: CompletableDeferred<Boolean>? = null
    private var activeAudioCallback: ((Float) -> Unit)? = null

    suspend fun warmUp(): Boolean = withTimeoutOrNull(4000) { initialized.await() } == true

    suspend fun choices(): List<Voice> {
        if (!warmUp()) return emptyList()
        return engine.voices.orEmpty().filter {
            !it.isNetworkConnectionRequired &&
                it.locale.language in setOf("hi", "en") &&
                "notInstalled" !in it.features
        }.sortedWith(
            compareBy<Voice> { it.locale.language }
                .thenByDescending { it.quality >= Voice.QUALITY_VERY_HIGH }
                .thenByDescending { it.locale.country.equals("IN", ignoreCase = true) }
                .thenByDescending { it.quality }
                .thenBy { it.name }
        )
    }

    private fun prepareTtsVoice(useHindi: Boolean, voiceName: String?): Boolean {
        val targetLang = if (useHindi) "hi" else "en"
        val allVoices = runCatching { engine.voices.orEmpty() }.getOrDefault(emptyList())
        val savedVoice = voiceName ?: IslandAppearance.prefs(context).getString(VOICE_KEY, null)
        val choice = selectBestOfflineVoice(allVoices, targetLang, savedVoice)

        if (choice != null && runCatching { engine.setVoice(choice) == TextToSpeech.SUCCESS }.getOrDefault(false)) {
            return true
        }
        val preferredLocale = if (useHindi) Locale("hi", "IN") else Locale("en", "IN")
        val langRes = runCatching { engine.setLanguage(preferredLocale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        if (langRes >= TextToSpeech.LANG_AVAILABLE) return true
        val fallback = runCatching { engine.setLanguage(Locale.US) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        return fallback >= TextToSpeech.LANG_AVAILABLE ||
            runCatching { engine.setLanguage(Locale.getDefault()) >= TextToSpeech.LANG_AVAILABLE }.getOrDefault(false)
    }

    private fun prepareSpokenText(rawText: String): Pair<List<String>, Boolean> {
        val rawChunks = HinglishTtsNormalizer.splitSpeechChunks(rawText.take(1200), maxChars = 135)
        if (rawChunks.isEmpty()) return emptyList<String>() to false
        val useHindi = HinglishTtsNormalizer.shouldUseHindiVoice(rawText)
        val prepared = rawChunks.mapNotNull { chunk ->
            val chunkHindi = useHindi || HinglishTtsNormalizer.shouldUseHindiVoice(chunk)
            val txt = if (chunkHindi) HinglishTtsNormalizer.prepareForHindiVoice(chunk)
            else HinglishTtsNormalizer.sanitizeForSpeech(chunk)
            txt.takeIf { it.isNotBlank() }
        }
        return prepared to useHindi
    }

    suspend fun say(text: String, voiceName: String? = null, mood: String = "NEUTRAL"): Boolean {
        stopRequested.set(false)
        if (voiceName == null && sayNeural(text, mood)) {
            return true
        }
        if (stopRequested.get() || !warmUp() || stopRequested.get()) return false
        val (chunks, useHindi) = prepareSpokenText(text)
        if (chunks.isEmpty()) return false
        clearPlaybackInternal()
        synchronized(playbackLock) {
            if (stopRequested.get()) return false
            val ok = runCatching {
                prepareTtsVoice(useHindi, voiceName)
                applyTunedProsody(mood)
                chunks.forEachIndexed { idx, clause ->
                    val mode = if (idx == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                    if (engine.speak(clause, mode, null, "island-reply-$idx") == TextToSpeech.ERROR) return false
                    if (idx < chunks.lastIndex) {
                        engine.playSilentUtterance(CLAUSE_PAUSE_MS, TextToSpeech.QUEUE_ADD, "island-reply-$idx-pause")
                    }
                }
                true
            }.getOrDefault(false)
            if (!ok) return false
        }
        return true
    }

    /** Speaks sentence-by-sentence via neural TTS when active, or low-latency Android TextToSpeech. */
    suspend fun sayBlocking(
        text: String,
        voiceName: String? = null,
        mood: String = "NEUTRAL",
        onAudioLevel: ((Float) -> Unit)? = null,
    ): Boolean = sayBlocking(
        text = text,
        voiceName = voiceName,
        mood = mood,
        allowNeural = true,
        onAudioLevel = onAudioLevel,
    )

    suspend fun sayBlocking(
        text: String,
        voiceName: String? = null,
        mood: String = "NEUTRAL",
        allowNeural: Boolean,
        onAudioLevel: ((Float) -> Unit)? = null,
    ): Boolean {
        if (allowNeural) {
            stopRequested.set(false)
            if (voiceName == null && sayNeural(text, mood, onAudioLevel = onAudioLevel)) {
                return true
            }
        }
        if (stopRequested.get()) return false
        systemTtsFallbackForTests?.let { hook ->
            return hook(text, allowNeural)
        }
        if (!warmUp() || stopRequested.get()) return false
        val (chunks, useHindi) = prepareSpokenText(text)
        if (chunks.isEmpty()) return false

        clearPlaybackInternal()
        val done = CompletableDeferred<Boolean>()
        val prefix = "island-live-${System.nanoTime()}"
        val lastId = "$prefix-${chunks.lastIndex}"
        try {
            synchronized(playbackLock) {
                if (stopRequested.get()) return false
                activeUtteranceDone = done
                activeAudioCallback = onAudioLevel
                prepareTtsVoice(useHindi, voiceName)
                applyTunedProsody(mood)
                val queuedOk = runCatching {
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            if (utteranceId?.startsWith(prefix) == true && !utteranceId.endsWith("-pause")) {
                                onAudioLevel?.invoke(0.68f)
                            }
                        }

                        override fun onDone(utteranceId: String?) {
                            if (utteranceId == lastId) {
                                onAudioLevel?.invoke(0f)
                                done.complete(true)
                            }
                        }

                        override fun onStop(utteranceId: String?, interrupted: Boolean) {
                            if (utteranceId == null || utteranceId.startsWith(prefix)) {
                                onAudioLevel?.invoke(0f)
                                done.complete(false)
                            }
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            if (utteranceId?.startsWith(prefix) == true) {
                                onAudioLevel?.invoke(0f)
                                done.complete(false)
                            }
                        }

                        @Deprecated("Deprecated by Android")
                        override fun onError(utteranceId: String?) {
                            if (utteranceId?.startsWith(prefix) == true) {
                                onAudioLevel?.invoke(0f)
                                done.complete(false)
                            }
                        }
                    })
                    chunks.forEachIndexed { idx, clause ->
                        val mode = if (idx == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                        if (engine.speak(clause, mode, null, "$prefix-$idx") == TextToSpeech.ERROR) {
                            return@runCatching false
                        }
                        if (idx < chunks.lastIndex) {
                            engine.playSilentUtterance(CLAUSE_PAUSE_MS, TextToSpeech.QUEUE_ADD, "$prefix-$idx-pause")
                        }
                    }
                    true
                }.getOrDefault(false)
                if (!queuedOk) {
                    done.complete(false)
                    return false
                }
            }
            return withTimeoutOrNull(45_000) { done.await() } ?: false
        } finally {
            onAudioLevel?.invoke(0f)
            clearPlayback()
        }
    }

    /**
     * Streams clauses/tokens directly into Neural/Remote TTS (when active) or Android TextToSpeech
     * for near-instant time-to-first-audio, supporting inter-sentence pauses and barge-in cancellation.
     */
    suspend fun speakStreamed(
        clauses: Flow<String>,
        voiceName: String? = null,
        mood: String = "NEUTRAL",
        onFirstAudio: (() -> Unit)? = null,
        onAudioLevel: ((Float) -> Unit)? = null,
    ): Boolean {
        stopRequested.set(false)
        val selectedPack = VoicePackManager.selectedPackId(context)
        val isRemoteVoice = selectedPack == VoicePackManager.MODE_EDGE_NEURAL ||
            selectedPack == VoicePackManager.MODE_CUSTOM_API
        val neuralAvailable = voiceName == null &&
            selectedPack != VoicePackManager.MODE_SYSTEM &&
            (isRemoteVoice || VoicePackManager.isAnyPackDownloaded(context))

        if (neuralAvailable) {
            val clauseBuffer = TtsClauseBuffer()
            val queueLock = Any()
            val fullCollected = StringBuilder()
            val devanagariTail = StringBuilder()
            val emittedClauses = ArrayList<String>()
            var firstFired = false
            var highestStartedIndex = -1
            var devanagariSeen = false
            val effectiveSpeed = computeEffectiveSpeed(mood)

            val clauseFlow = kotlinx.coroutines.flow.flow {
                suspend fun emitReadyClauses(flushAll: Boolean) {
                    val ready = if (flushAll) {
                        clauseBuffer.flush(neural = true)
                    } else {
                        clauseBuffer.drainReady(neural = true)
                    }
                    for (chunk in ready) {
                        if (!isRemoteVoice && devanagariSeen) {
                            synchronized(queueLock) { devanagariTail.append(chunk.text).append(' ') }
                            continue
                        }
                        if (!isRemoteVoice && HinglishTtsNormalizer.hasDevanagari(chunk.text)) {
                            devanagariSeen = true
                            synchronized(queueLock) { devanagariTail.append(chunk.text).append(' ') }
                            continue
                        }
                        synchronized(queueLock) { emittedClauses.add(chunk.text) }
                        emit(VoicePackManager.StreamClause(chunk.text, chunk.pauseAfterMs))
                    }
                }

                clauses.collect { chunk ->
                    if (chunk.isNotEmpty()) {
                        synchronized(queueLock) { fullCollected.append(chunk) }
                        if (!isRemoteVoice && devanagariSeen) {
                            synchronized(queueLock) { devanagariTail.append(chunk) }
                        } else {
                            clauseBuffer.append(chunk)
                            emitReadyClauses(flushAll = false)
                        }
                    }
                }
                if (isRemoteVoice || !devanagariSeen) {
                    emitReadyClauses(flushAll = true)
                }
            }

            val spokeStream = VoicePackManager.speakNeuralClauseStream(
                context = context,
                clauses = clauseFlow,
                speed = effectiveSpeed,
                onFirstAudio = {
                    if (!firstFired) {
                        firstFired = true
                        onFirstAudio?.invoke()
                    }
                },
                onAudioLevel = onAudioLevel,
                onClauseStarted = { idx ->
                    if (idx > highestStartedIndex) highestStartedIndex = idx
                },
            )

            if (stopRequested.get()) {
                return false
            }

            val devanagariRest = synchronized(queueLock) { devanagariTail.toString().trim() }
            if (spokeStream) {
                if (devanagariRest.isNotBlank()) {
                    sayBlocking(devanagariRest, voiceName, mood, allowNeural = false, onAudioLevel = onAudioLevel)
                }
                return true
            }

            if (firstFired) {
                val unplayedFromQueue = synchronized(queueLock) {
                    val startIdx = (highestStartedIndex + 1).coerceAtLeast(0)
                    if (startIdx < emittedClauses.size) {
                        emittedClauses.subList(startIdx, emittedClauses.size).joinToString(" ")
                    } else {
                        ""
                    }
                }
                val remainingUnplayed = listOf(unplayedFromQueue, devanagariRest)
                    .filter { it.isNotBlank() }
                    .joinToString(" ")
                    .trim()
                return if (remainingUnplayed.isNotBlank()) {
                    sayBlocking(remainingUnplayed, voiceName, mood, allowNeural = false, onAudioLevel = onAudioLevel)
                } else {
                    true
                }
            }

            val fullFallback = synchronized(queueLock) { fullCollected.toString().trim() }
            if (fullFallback.isNotBlank()) {
                return sayBlocking(fullFallback, voiceName, mood, allowNeural = false, onAudioLevel = onAudioLevel)
            }
        }

        if (stopRequested.get()) return false
        systemTtsFallbackForTests?.let { hook ->
            val collected = StringBuilder()
            clauses.collect { collected.append(it) }
            if (stopRequested.get()) return false
            val text = collected.toString().trim()
            return if (text.isNotEmpty()) hook(text, false) else false
        }
        if (!warmUp() || stopRequested.get()) return false
        clearPlaybackInternal()

        val done = CompletableDeferred<Boolean>()
        val prefix = "island-stream-${System.nanoTime()}"
        val clauseBuffer = TtsClauseBuffer()
        var clauseIndex = 0
        var pendingPauseMs = 0L
        var lastQueuedId: String? = null
        var lastCompletedId: String? = null
        var streamEnded = false
        var firstAudioFired = false
        var voicePreparedForHindi: Boolean? = null

        fun queueClause(rawClause: String, pauseAfterMs: Long) {
            val clean = HinglishTtsNormalizer.sanitizeForSpeech(rawClause)
            if (clean.isBlank()) return
            val useHindi = HinglishTtsNormalizer.shouldUseHindiVoice(clean)
            val spoken = if (useHindi) {
                HinglishTtsNormalizer.prepareForHindiVoice(clean)
            } else {
                clean
            }.take(360)
            if (spoken.isBlank()) return

            synchronized(playbackLock) {
                if (done.isCompleted) return
                if (voicePreparedForHindi == null || (voicePreparedForHindi == false && useHindi)) {
                    prepareTtsVoice(useHindi, voiceName)
                    applyTunedProsody(mood)
                    voicePreparedForHindi = useHindi
                }
                val id = "$prefix-$clauseIndex"
                val spokeOk = runCatching {
                    if (clauseIndex > 0 && pendingPauseMs > 0L) {
                        engine.playSilentUtterance(pendingPauseMs, TextToSpeech.QUEUE_ADD, "$prefix-pause-$clauseIndex")
                    }
                    val mode = if (clauseIndex == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                    lastQueuedId = id
                    clauseIndex++
                    pendingPauseMs = pauseAfterMs
                    engine.speak(spoken, mode, null, id) != TextToSpeech.ERROR
                }.getOrDefault(false)
                if (!spokeOk) {
                    done.complete(false)
                }
            }
        }

        fun drainReadyClauses(flushAll: Boolean) {
            val ready = if (flushAll) {
                clauseBuffer.flush(neural = false)
            } else {
                clauseBuffer.drainReady(neural = false)
            }
            for (chunk in ready) {
                if (chunk.text.isNotBlank()) queueClause(chunk.text, chunk.pauseAfterMs)
            }
        }

        try {
            synchronized(playbackLock) {
                activeUtteranceDone = done
                activeAudioCallback = onAudioLevel
                prepareTtsVoice(false, voiceName)
                applyTunedProsody(mood)
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        if (utteranceId?.startsWith(prefix) == true && !utteranceId.contains("-pause-")) {
                            if (!firstAudioFired) {
                                firstAudioFired = true
                                onFirstAudio?.invoke()
                            }
                            onAudioLevel?.invoke(0.68f)
                        }
                    }

                    override fun onDone(utteranceId: String?) {
                        if (utteranceId?.startsWith(prefix) == true && !utteranceId.contains("-pause-")) {
                            val allFinished = synchronized(playbackLock) {
                                lastCompletedId = utteranceId
                                streamEnded && utteranceId == lastQueuedId
                            }
                            if (allFinished) {
                                onAudioLevel?.invoke(0f)
                                done.complete(true)
                            }
                        }
                    }

                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        if (utteranceId == null || utteranceId.startsWith(prefix)) {
                            onAudioLevel?.invoke(0f)
                            done.complete(false)
                        }
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        if (utteranceId?.startsWith(prefix) == true) {
                            onAudioLevel?.invoke(0f)
                            done.complete(false)
                        }
                    }

                    @Deprecated("Deprecated by Android")
                    override fun onError(utteranceId: String?) {
                        if (utteranceId?.startsWith(prefix) == true) {
                            onAudioLevel?.invoke(0f)
                            done.complete(false)
                        }
                    }
                })
            }

            clauses.collect { chunk ->
                if (done.isCompleted) return@collect
                if (chunk.isNotEmpty()) {
                    clauseBuffer.append(chunk)
                    drainReadyClauses(flushAll = false)
                }
            }
            if (!done.isCompleted) {
                drainReadyClauses(flushAll = true)
            }
            val shouldCompleteNow: Boolean? = synchronized(playbackLock) {
                streamEnded = true
                when {
                    done.isCompleted -> null
                    lastQueuedId == null -> false
                    lastCompletedId == lastQueuedId -> true
                    else -> null
                }
            }
            if (shouldCompleteNow != null) {
                done.complete(shouldCompleteNow)
            }
            return withTimeoutOrNull(45_000) { done.await() } ?: false
        } finally {
            onAudioLevel?.invoke(0f)
            clearPlayback()
        }
    }

    private fun computeEffectiveSpeed(mood: String): Float {
        val baseSpeed = IslandAppearance.prefs(context).getFloat(SPEED_KEY, 1.06f).coerceIn(0.82f, 1.40f)
        val moodScale = when (mood) {
            "STRESSED_ANXIOUS" -> 0.93f
            "TIRED_LOW" -> 0.94f
            "FRUSTRATED_STUCK" -> 0.97f
            "HAPPY_WIN" -> 1.05f
            else -> 1.0f
        }
        return (baseSpeed * moodScale).coerceIn(0.80f, 1.45f)
    }

    private fun applyTunedProsody(mood: String) {
        val pitch = when (mood) {
            "STRESSED_ANXIOUS" -> 0.98f
            "TIRED_LOW" -> 0.97f
            "FRUSTRATED_STUCK" -> 0.99f
            "HAPPY_WIN" -> 1.06f
            else -> 1.02f
        }
        runCatching {
            engine.setSpeechRate(computeEffectiveSpeed(mood))
            engine.setPitch(pitch)
        }
    }

    suspend fun sayNeural(
        text: String,
        mood: String = "NEUTRAL",
        onFirstAudio: (() -> Unit)? = null,
        onAudioLevel: ((Float) -> Unit)? = null,
    ): Boolean = VoicePackManager.speakNeural(
        context = context,
        text = text,
        speed = computeEffectiveSpeed(mood),
        onFirstAudio = onFirstAudio,
        onAudioLevel = onAudioLevel,
    )

    fun talking(): Boolean = synchronized(playbackLock) {
        engine.isSpeaking || VoicePackManager.isNeuralPlaying()
    }

    private fun clearPlaybackInternal() {
        VoicePackManager.stopPlayback()
        val pendingDone: CompletableDeferred<Boolean>?
        val cb: ((Float) -> Unit)?
        synchronized(playbackLock) {
            pendingDone = activeUtteranceDone
            activeUtteranceDone = null
            cb = activeAudioCallback
            activeAudioCallback = null
            runCatching { engine.stop() }
        }
        cb?.invoke(0f)
        pendingDone?.complete(false)
    }

    fun clearPlayback() {
        stopRequested.set(true)
        clearPlaybackInternal()
    }

    fun stop() {
        clearPlayback()
    }

    fun close() {
        stop()
        runCatching { engine.shutdown() }
    }
}
