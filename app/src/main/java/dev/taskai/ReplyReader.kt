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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class ReplyReader(context: Context, private val vm: AssistantVM, private val scope: CoroutineScope) {
    private val app = context.applicationContext as TaskApp
    @Volatile private var ttsReady = false
    @Volatile private var expectedFinalUtteranceId: String? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val engine: TextToSpeech

    init {
        engine = TextToSpeech(context.applicationContext) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (status == TextToSpeech.SUCCESS) {
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) {
                        val expected = expectedFinalUtteranceId
                        if (expected == null || utteranceId == expected) {
                            mainHandler.post { setActiveId(null) }
                        }
                    }

                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        mainHandler.post { setActiveId(null) }
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        mainHandler.post { setActiveId(null) }
                    }

                    @Deprecated("Deprecated by Android")
                    override fun onError(utteranceId: String?) {
                        mainHandler.post { setActiveId(null) }
                    }
                })
            }
        }
    }

    val active = mutableStateOf<Long?>(null)
    private val _activeMessageId = MutableStateFlow<Long?>(null)
    val activeMessageId: StateFlow<Long?> = _activeMessageId.asStateFlow()
    private var job: Job? = null

    private fun setActiveId(id: Long?) {
        if (id == null) expectedFinalUtteranceId = null
        active.value = id
        _activeMessageId.value = id
    }

    fun read(message: Entry) {
        if (_activeMessageId.value == message.id || active.value == message.id) {
            stop()
            return
        }
        stop()
        setActiveId(message.id)
        job = scope.launch {
            try {
                val speed = IslandAppearance.prefs(app).getFloat(IslandSpeech.SPEED_KEY, 1.06f).coerceIn(0.82f, 1.40f)
                if (VoicePackManager.speakNeural(app, message.text, speed)) {
                    setActiveId(null)
                    return@launch
                }

                if (!ttsReady) {
                    kotlinx.coroutines.withTimeout(5000) {
                        while (!ttsReady) kotlinx.coroutines.delay(50)
                    }
                }
                val useHindi = HinglishTtsNormalizer.shouldUseHindiVoice(message.text)
                val rawChunks = HinglishTtsNormalizer.splitSpeechChunks(message.text.take(1600), maxChars = 135)
                val chunks = rawChunks.mapNotNull { chunk ->
                    val chunkHindi = useHindi || HinglishTtsNormalizer.shouldUseHindiVoice(chunk)
                    val spoken = if (chunkHindi) {
                        HinglishTtsNormalizer.prepareForHindiVoice(chunk)
                    } else {
                        HinglishTtsNormalizer.sanitizeForSpeech(chunk)
                    }
                    spoken.takeIf { it.isNotBlank() }
                }.ifEmpty {
                    val fallback = if (useHindi) {
                        HinglishTtsNormalizer.prepareForHindiVoice(message.text)
                    } else {
                        HinglishTtsNormalizer.sanitizeForSpeech(message.text)
                    }
                    listOfNotNull(fallback.takeIf { it.isNotBlank() })
                }
                check(chunks.isNotEmpty()) { "Nothing to read aloud." }

                val locale = if (useHindi) Locale("hi", "IN") else Locale("en", "IN")
                val savedVoice = IslandAppearance.prefs(app).getString(IslandSpeech.VOICE_KEY, null)
                val offline = IslandSpeech.selectBestOfflineVoice(
                    voices = engine.voices.orEmpty(),
                    targetLang = locale.language,
                    savedVoiceName = savedVoice,
                )
                val voiceOk = (offline != null && engine.setVoice(offline) == TextToSpeech.SUCCESS) ||
                    engine.setLanguage(locale) >= TextToSpeech.LANG_AVAILABLE ||
                    engine.setLanguage(Locale.US) >= TextToSpeech.LANG_AVAILABLE
                check(voiceOk) {
                    "Enable or download a Hindi/English voice in Android Text-to-Speech settings."
                }
                runCatching {
                    engine.setSpeechRate(speed)
                    engine.setPitch(1.02f)
                }
                expectedFinalUtteranceId = "taskai-${message.id}-${chunks.lastIndex}"
                chunks.forEachIndexed { idx, clause ->
                    val mode = if (idx == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                    check(engine.speak(clause, mode, null, "taskai-${message.id}-$idx") != TextToSpeech.ERROR) {
                        "No compatible phone voice is installed."
                    }
                    if (idx < chunks.lastIndex) {
                        engine.playSilentUtterance(
                            IslandSpeech.CLAUSE_PAUSE_MS,
                            TextToSpeech.QUEUE_ADD,
                            "taskai-${message.id}-pause-$idx",
                        )
                    }
                }
            } catch (e: CancellationException) {
                setActiveId(null)
                throw e
            } catch (e: Exception) {
                vm.notice.value = e.localizedMessage?.take(160) ?: "Voice playback failed. Try again."
                setActiveId(null)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        VoicePackManager.stopPlayback()
        runCatching { engine.stop() }
        setActiveId(null)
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
