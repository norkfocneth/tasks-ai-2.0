package dev.taskai

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import dev.taskai.domain.HinglishTtsNormalizer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Low-latency (<200ms) custom-tuned Android System TextToSpeech wrapper.
 * Streams sentence-by-sentence directly through device TTS hardware without heavy neural packs,
 * supporting mood-adapted Hinglish/English intonation and instant barge-in cancellation.
 */
internal class IslandSpeech(private val context: Context) {
    companion object {
        const val VOICE_KEY = "island_tts_voice"
        const val SPEED_KEY = "island_tts_speed"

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

    private var player: MediaPlayer? = null
    private var clip: File? = null
    private var activeUtteranceDone: CompletableDeferred<Boolean>? = null
    private var activeAudioCallback: ((Float) -> Unit)? = null

    suspend fun warmUp(): Boolean = withTimeoutOrNull(4000) { initialized.await() } == true

    suspend fun choices(): List<Voice> {
        if (!warmUp()) return emptyList()
        return engine.voices.orEmpty().filter {
            !it.isNetworkConnectionRequired &&
                it.locale.language in setOf("hi", "en") &&
                "notInstalled" !in it.features
        }.sortedWith(compareBy<Voice> { it.locale.language }.thenBy { it.name })
    }

    private fun prepareTtsVoice(useHindi: Boolean, voiceName: String?): Boolean {
        val targetLang = if (useHindi) "hi" else "en"
        val allVoices = runCatching { engine.voices.orEmpty() }.getOrDefault(emptyList())
        val offlineVoices = allVoices.filter {
            !it.isNetworkConnectionRequired &&
                it.locale.language in setOf("hi", "en") &&
                "notInstalled" !in it.features
        }.sortedWith(
            compareBy<Voice> { it.locale.language }
                .thenByDescending { it.locale.country == "IN" }
                .thenByDescending { it.quality }
                .thenBy { it.name }
        )

        val savedVoice = voiceName ?: IslandAppearance.prefs(context).getString(VOICE_KEY, null)
        val choice = offlineVoices.firstOrNull { it.name == savedVoice && it.locale.language == targetLang }
            ?: offlineVoices.firstOrNull { it.locale.language == targetLang }
            ?: offlineVoices.firstOrNull { it.name == savedVoice }
            ?: offlineVoices.firstOrNull()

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
        if (!warmUp()) return false
        val (chunks, useHindi) = prepareSpokenText(text)
        if (chunks.isEmpty()) return false
        clearPlayback()
        synchronized(playbackLock) {
            prepareTtsVoice(useHindi, voiceName)
            applyTunedProsody(mood)
            chunks.forEachIndexed { idx, clause ->
                val mode = if (idx == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                if (engine.speak(clause, mode, null, "island-reply-$idx") == TextToSpeech.ERROR) return false
            }
        }
        return true
    }

    /** Speaks sentence-by-sentence via low-latency Android TextToSpeech and awaits completion cleanly. */
    suspend fun sayBlocking(
        text: String,
        voiceName: String? = null,
        mood: String = "NEUTRAL",
        onAudioLevel: ((Float) -> Unit)? = null,
    ): Boolean {
        if (!warmUp()) return false
        val (chunks, useHindi) = prepareSpokenText(text)
        if (chunks.isEmpty()) return false

        clearPlayback()
        val done = CompletableDeferred<Boolean>()
        val prefix = "island-live-${System.nanoTime()}"
        val lastId = "$prefix-${chunks.lastIndex}"
        try {
            synchronized(playbackLock) {
                activeUtteranceDone = done
                activeAudioCallback = onAudioLevel
                prepareTtsVoice(useHindi, voiceName)
                applyTunedProsody(mood)
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        if (utteranceId?.startsWith(prefix) == true) onAudioLevel?.invoke(0.68f)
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
                        done.complete(false)
                        return false
                    }
                }
            }
            return withTimeoutOrNull(45_000) { done.await() } ?: false
        } finally {
            onAudioLevel?.invoke(0f)
            clearPlayback()
        }
    }

    /**
     * Streams clauses/tokens directly into Android TextToSpeech for near-instant time-to-first-audio.
     * Buffers token fragments into natural clauses, queues clause #0 immediately with QUEUE_FLUSH,
     * and aborts cleanly on barge-in or coroutine cancellation.
     */
    suspend fun speakStreamed(
        clauses: Flow<String>,
        voiceName: String? = null,
        mood: String = "NEUTRAL",
        onFirstAudio: (() -> Unit)? = null,
        onAudioLevel: ((Float) -> Unit)? = null,
    ): Boolean {
        if (!warmUp()) return false
        clearPlayback()

        val done = CompletableDeferred<Boolean>()
        val prefix = "island-stream-${System.nanoTime()}"
        val buffer = StringBuilder()
        var clauseIndex = 0
        var lastQueuedId: String? = null
        var lastCompletedId: String? = null
        var streamEnded = false
        var firstAudioFired = false
        var voicePreparedForHindi: Boolean? = null

        fun queueClause(rawClause: String) {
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
                val mode = if (clauseIndex == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                lastQueuedId = id
                clauseIndex++
                if (engine.speak(spoken, mode, null, id) == TextToSpeech.ERROR) {
                    done.complete(false)
                }
            }
        }

        fun drainReadyClauses(flushAll: Boolean) {
            while (buffer.isNotEmpty()) {
                val text = buffer.toString()
                val splitIdx = findClauseCut(text, flushAll)
                if (splitIdx < 0) break
                val head = text.substring(0, splitIdx).trim()
                buffer.delete(0, splitIdx)
                if (head.isNotBlank()) queueClause(head)
                while (buffer.isNotEmpty() && buffer[0].isWhitespace()) buffer.deleteCharAt(0)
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
                        if (utteranceId?.startsWith(prefix) == true) {
                            if (!firstAudioFired) {
                                firstAudioFired = true
                                onFirstAudio?.invoke()
                            }
                            onAudioLevel?.invoke(0.68f)
                        }
                    }

                    override fun onDone(utteranceId: String?) {
                        if (utteranceId?.startsWith(prefix) == true) {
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
                    buffer.append(chunk)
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

    private fun findClauseCut(text: String, flushAll: Boolean): Int {
        for (i in text.indices) {
            val ch = text[i]
            if (ch == '.' || ch == '!' || ch == '?' || ch == '\n' || ch == '।') {
                return i + 1
            }
            if (i >= 45 && (ch == ',' || ch == ';' || ch == ':')) {
                return i + 1
            }
        }
        if (text.length >= 135) {
            val space = text.lastIndexOf(' ', 135)
            return if (space > 20) space + 1 else 135
        }
        return if (flushAll && text.isNotBlank()) text.length else -1
    }

    private fun applyTunedProsody(mood: String) {
        val baseSpeed = IslandAppearance.prefs(context).getFloat(SPEED_KEY, 1.06f).coerceIn(0.82f, 1.40f)
        val (moodScale, pitch) = when (mood) {
            "STRESSED_ANXIOUS" -> 0.93f to 0.98f
            "TIRED_LOW" -> 0.94f to 0.97f
            "FRUSTRATED_STUCK" -> 0.97f to 0.99f
            "HAPPY_WIN" -> 1.05f to 1.06f
            else -> 1.0f to 1.02f
        }
        runCatching {
            engine.setSpeechRate((baseSpeed * moodScale).coerceIn(0.80f, 1.45f))
            engine.setPitch(pitch)
        }
    }

    suspend fun sayNeural(pcm: ByteArray) {
        require(pcm.isNotEmpty() && pcm.size % 2 == 0 && pcm.size <= 2_880_000) { "Invalid reply audio." }
        stop()
        val wav = File.createTempFile("island-tts-", ".wav", context.cacheDir)
        synchronized(playbackLock) { clip = wav }
        try {
            withContext(Dispatchers.IO) {
                val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                header.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVEfmt ".toByteArray())
                    .putInt(16).putShort(1).putShort(1).putInt(24000).putInt(48000)
                    .putShort(2).putShort(16).put("data".toByteArray()).putInt(pcm.size)
                wav.outputStream().use { it.write(header.array()); it.write(pcm) }
            }
            val audio = MediaPlayer()
            synchronized(playbackLock) {
                if (clip != wav) {
                    audio.release()
                    return
                }
                player = audio
            }
            audio.setDataSource(wav.absolutePath)
            audio.setOnCompletionListener { if (synchronized(playbackLock) { player === it }) clearPlayback() }
            audio.setOnErrorListener { source, _, _ ->
                if (synchronized(playbackLock) { player === source }) clearPlayback()
                true
            }
            audio.setOnPreparedListener { if (synchronized(playbackLock) { player === it }) it.start() }
            audio.prepareAsync()
        } catch (e: Exception) {
            if (synchronized(playbackLock) { clip == wav }) clearPlayback()
            wav.delete()
            throw e
        }
    }

    fun talking(): Boolean = synchronized(playbackLock) {
        engine.isSpeaking || player != null
    }

    fun clearPlayback() {
        val pendingDone: CompletableDeferred<Boolean>?
        val cb: ((Float) -> Unit)?
        synchronized(playbackLock) {
            pendingDone = activeUtteranceDone
            activeUtteranceDone = null
            cb = activeAudioCallback
            activeAudioCallback = null
            runCatching { engine.stop() }
            runCatching { player?.stop() }
            runCatching { player?.release() }
            player = null
            runCatching { clip?.delete() }
            clip = null
        }
        cb?.invoke(0f)
        pendingDone?.complete(false)
    }

    fun stop() {
        clearPlayback()
    }

    fun close() {
        stop()
        runCatching { engine.shutdown() }
    }
}
