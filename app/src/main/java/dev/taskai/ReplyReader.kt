package dev.taskai

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

class ReplyReader(context: Context, private val vm: AssistantVM, private val scope: CoroutineScope) {
    private val app = context.applicationContext as TaskApp
    private val ttsReady = mutableStateOf(false)
    private val engine: TextToSpeech
    init {
        engine = TextToSpeech(context.applicationContext) { status ->
            ttsReady.value = status == TextToSpeech.SUCCESS
            if(status == TextToSpeech.SUCCESS) engine.setOnUtteranceProgressListener(object:UtteranceProgressListener() {
                override fun onStart(utteranceId:String?) = Unit
                override fun onDone(utteranceId:String?) { Handler(Looper.getMainLooper()).post { active.value=null } }
                @Deprecated("Deprecated by Android")
                override fun onError(utteranceId:String?) { Handler(Looper.getMainLooper()).post { active.value=null } }
            })
        }
    }
    val active = mutableStateOf<Long?>(null)
    private var job: Job? = null
    private var track: AudioTrack? = null

    fun read(message: Entry) {
        if(active.value == message.id) { stop(); return }
        stop()
        active.value = message.id
        job = scope.launch {
            try {
                if(vm.cloudVoice.value) {
                    val pcm = vm.voice(message.text)
                    withContext(Dispatchers.IO) { play(pcm) }
                    active.value = null
                } else {
                    if(!ttsReady.value) {
                        kotlinx.coroutines.withTimeout(5000) { while(!ttsReady.value) kotlinx.coroutines.delay(50) }
                    }
                    val locale = if (message.text.any { it in '\u0900'..'\u097f' }) Locale("hi", "IN") else Locale("en", "IN")
                    val offline = engine.voices.orEmpty()
                        .filter { !it.isNetworkConnectionRequired && it.locale.language == locale.language }
                        .sortedWith(compareByDescending<android.speech.tts.Voice> { it.locale.country == locale.country }
                            .thenByDescending { it.quality })
                        .firstOrNull() ?: error("Install an offline ${locale.displayLanguage} voice in Android text-to-speech settings.")
                    check(engine.setVoice(offline) == TextToSpeech.SUCCESS) { "Offline voice is unavailable." }
                    check(engine.speak(message.text,TextToSpeech.QUEUE_FLUSH,null,"taskai-${message.id}") != TextToSpeech.ERROR) { "No compatible phone voice is installed." }
                }
            } catch(e:CancellationException) {
                throw e
            } catch(e:Exception) {
                vm.notice.value = e.localizedMessage?.take(160) ?: "Voice playback failed. Try again."
                active.value = null
            }
        }
    }

    private fun play(pcm: ByteArray) {
        require(pcm.isNotEmpty() && pcm.size <= 24_000 * 2 * 60) { "Audio response is empty or too long." }
        val min = AudioTrack.getMinBufferSize(24000,AudioFormat.CHANNEL_OUT_MONO,AudioFormat.ENCODING_PCM_16BIT)
        val player = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(24000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(min,pcm.size.coerceAtMost(192000)))
            .setTransferMode(AudioTrack.MODE_STREAM).build()
        track=player
        player.play()
        val samples=ShortArray(minOf(8192,pcm.size/2))
        var offset=0
        while(offset+1<pcm.size && !Thread.currentThread().isInterrupted) {
            val count=minOf(samples.size,(pcm.size-offset)/2)
            ByteBuffer.wrap(pcm,offset,count*2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples,0,count)
            var written=0
            while(written<count) {
                val n=player.write(samples,written,count-written,AudioTrack.WRITE_BLOCKING)
                if(n<0) error("Audio playback failed.")
                written+=n
            }
            offset+=count*2
        }
        player.stop()
        player.release()
        track=null
    }

    fun stop() {
        job?.cancel(); job=null
        runCatching { track?.pause(); track?.flush(); track?.stop(); track?.release() }
        track=null
        engine.stop()
        active.value=null
    }

    fun release() { stop(); engine.shutdown() }
}

@Composable
fun rememberReader(vm: AssistantVM): ReplyReader {
    val context= LocalContext.current
    val scope= rememberCoroutineScope()
    val reader= remember(vm) { ReplyReader(context,vm,scope) }
    DisposableEffect(reader) { onDispose { reader.release() } }
    return reader
}
