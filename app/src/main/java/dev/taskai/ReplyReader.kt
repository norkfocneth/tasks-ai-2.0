package dev.taskai

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import dev.taskai.domain.HinglishTtsNormalizer
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class ReplyReader(context: Context, private val vm: AssistantVM, private val scope: CoroutineScope) {
    private val app = context.applicationContext as TaskApp
    private val ttsReady = mutableStateOf(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val engine: TextToSpeech

    init {
        engine = TextToSpeech(context.applicationContext) { status ->
            ttsReady.value = status == TextToSpeech.SUCCESS
            if (status == TextToSpeech.SUCCESS) {
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) {
                        mainHandler.post { active.value = null }
                    }

                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        mainHandler.post { active.value = null }
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        mainHandler.post { active.value = null }
                    }

                    @Deprecated("Deprecated by Android")
                    override fun onError(utteranceId: String?) {
                        mainHandler.post { active.value = null }
                    }
                })
            }
        }
    }

    val active = mutableStateOf<Long?>(null)
    private var job: Job? = null

    fun read(message: Entry) {
        if (active.value == message.id) {
            stop()
            return
        }
        stop()
        active.value = message.id
        job = scope.launch {
            try {
                if (!ttsReady.value) {
                    kotlinx.coroutines.withTimeout(5000) {
                        while (!ttsReady.value) kotlinx.coroutines.delay(50)
                    }
                }
                val useHindi = HinglishTtsNormalizer.shouldUseHindiVoice(message.text)
                val spoken = if (useHindi) {
                    HinglishTtsNormalizer.prepareForHindiVoice(message.text)
                } else {
                    HinglishTtsNormalizer.sanitizeForSpeech(message.text)
                }
                val locale = if (useHindi) Locale("hi", "IN") else Locale("en", "IN")
                val offline = engine.voices.orEmpty()
                    .filter { !it.isNetworkConnectionRequired && it.locale.language == locale.language }
                    .sortedWith(
                        compareByDescending<android.speech.tts.Voice> { it.locale.country == locale.country }
                            .thenByDescending { it.quality }
                    )
                    .firstOrNull() ?: engine.voices.orEmpty()
                    .firstOrNull { !it.isNetworkConnectionRequired && it.locale.language in setOf("hi", "en") }
                val voiceOk = (offline != null && engine.setVoice(offline) == TextToSpeech.SUCCESS) ||
                    engine.setLanguage(locale) >= TextToSpeech.LANG_AVAILABLE ||
                    engine.setLanguage(Locale.US) >= TextToSpeech.LANG_AVAILABLE
                check(voiceOk) {
                    "Enable or download a Hindi/English voice in Android Text-to-Speech settings."
                }
                val speed = IslandAppearance.prefs(app).getFloat(IslandSpeech.SPEED_KEY, 1.06f).coerceIn(0.82f, 1.40f)
                runCatching {
                    engine.setSpeechRate(speed)
                    engine.setPitch(1.02f)
                }
                check(engine.speak(spoken, TextToSpeech.QUEUE_FLUSH, null, "taskai-${message.id}") != TextToSpeech.ERROR) {
                    "No compatible phone voice is installed."
                }
            } catch (e: CancellationException) {
                active.value = null
                throw e
            } catch (e: Exception) {
                vm.notice.value = e.localizedMessage?.take(160) ?: "Voice playback failed. Try again."
                active.value = null
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        runCatching { engine.stop() }
        active.value = null
    }

    fun release() {
        stop()
        runCatching { engine.shutdown() }
    }
}

@Composable
fun rememberReader(vm: AssistantVM): ReplyReader {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val reader = remember(vm) { ReplyReader(context, vm, scope) }
    DisposableEffect(reader) { onDispose { reader.release() } }
    return reader
}
