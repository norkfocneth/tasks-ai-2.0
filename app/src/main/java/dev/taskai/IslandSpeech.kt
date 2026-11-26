package dev.taskai

import android.content.Context
import android.media.MediaPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

internal class IslandSpeech(private val context: Context) {
    companion object { const val VOICE_KEY = "island_tts_voice" }
    private val initialized = CompletableDeferred<Boolean>()
    private val engine = TextToSpeech(context.applicationContext) { initialized.complete(it == TextToSpeech.SUCCESS) }

    suspend fun choices(): List<Voice> {
        if (withTimeoutOrNull(4500) { initialized.await() } != true) return emptyList()
        return engine.voices.orEmpty().filter { !it.isNetworkConnectionRequired &&
            it.locale.language in setOf("hi", "en") && "notInstalled" !in it.features }
            .sortedWith(compareBy<Voice> { it.locale.language }.thenBy { it.name })
    }

    suspend fun say(text: String, voiceName: String? = null): Boolean {
        val voices = choices()
        val choice = voices.firstOrNull { it.name == (voiceName ?: IslandAppearance.prefs(context).getString(VOICE_KEY, null)) }
            ?: voices.sortedByDescending { it.quality }.firstOrNull {
                it.locale.language == if (text.any { c -> c in '\u0900'..'\u097f' }) "hi" else "en"
            } ?: voices.firstOrNull() ?: return false
        clearPlayback()
        return engine.setVoice(choice) == TextToSpeech.SUCCESS &&
            engine.speak(text.take(1200), TextToSpeech.QUEUE_FLUSH, null, "island-reply") != TextToSpeech.ERROR
    }

    private var player: MediaPlayer? = null
    private var clip: File? = null

    suspend fun sayNeural(pcm: ByteArray) {
        require(pcm.isNotEmpty() && pcm.size % 2 == 0 && pcm.size <= 2_880_000) { "Invalid reply audio." }
        stop()
        val wav = File.createTempFile("island-tts-", ".wav", context.cacheDir)
        clip = wav
        try {
            withContext(Dispatchers.IO) {
                val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                header.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVEfmt ".toByteArray())
                    .putInt(16).putShort(1).putShort(1).putInt(24000).putInt(48000)
                    .putShort(2).putShort(16).put("data".toByteArray()).putInt(pcm.size)
                wav.outputStream().use { it.write(header.array()); it.write(pcm) }
            }
            if (clip != wav) return
            val audio = MediaPlayer()
            player = audio
            audio.setDataSource(wav.absolutePath)
            audio.setOnCompletionListener { if (player === it) clearPlayback() }
            audio.setOnErrorListener { source, _, _ ->
                if (player === source) clearPlayback()
                true
            }
            audio.setOnPreparedListener { if (player === it) it.start() }
            audio.prepareAsync()
        } catch (e: Exception) {
            if (clip == wav) clearPlayback()
            wav.delete()
            throw e
        }
    }

    private fun clearPlayback() {
        player?.release()
        player = null
        clip?.delete()
        clip = null
    }

    fun talking() = engine.isSpeaking || player != null
    fun stop() {
        engine.stop()
        clearPlayback()
    }
    fun close() { stop(); engine.shutdown() }
}
