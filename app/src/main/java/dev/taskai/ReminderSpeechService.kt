package dev.taskai

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import dev.taskai.domain.HinglishTtsNormalizer
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow

class ReminderSpeechService : Service() {
    companion object {
        // All service and playback control runs on the main thread.
        internal val lastResult = MutableStateFlow("")
        private const val PREVIEW = "dev.taskai.PREVIEW_SPOKEN_REMINDER"
        const val ACTION_SPEAK_TEXT = "dev.taskai.SPEAK_TEXT"
        const val EXTRA_SPEECH_TEXT = "speech_text"
        internal const val WAKELOCK_TAG = "TaskAI:ReminderSpeech"
        internal const val WAKELOCK_TIMEOUT_MS = 60_000L

        internal fun preview(context: Context) {
            lastResult.value = "Starting voice test…"
            runCatching {
                androidx.core.content.ContextCompat.startForegroundService(
                    context,
                    Intent(context, ReminderSpeechService::class.java).setAction(PREVIEW),
                )
            }.onFailure { lastResult.value = "Android could not start voice playback." }
        }

        internal fun speakText(context: Context, text: String) {
            val clean = text.trim()
            if (clean.isEmpty()) return
            runCatching {
                androidx.core.content.ContextCompat.startForegroundService(
                    context,
                    Intent(context, ReminderSpeechService::class.java)
                        .setAction(ACTION_SPEAK_TEXT)
                        .putExtra(EXTRA_SPEECH_TEXT, clean),
                )
            }
        }

        private var playing: ReminderSpeechService? = null
        internal fun stopReminder(id: Long) {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                playing?.takeIf { it.currentId == id }?.let { svc ->
                    VoicePackManager.stopPlayback()
                    svc.utterance?.cancel()
                }
            }
        }
    }

    private data class SpeechRequest(val id: Long, val due: Long, val explicitText: String? = null)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val queue = Channel<SpeechRequest>(Channel.UNLIMITED)
    private var worker: Job? = null
    private var utterance: Job? = null
    private var currentId: Long? = null
    @Volatile private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val channel = "spoken_playback"
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, "Spoken reminder playback", NotificationManager.IMPORTANCE_LOW)
        )
        val notif = NotificationCompat.Builder(this, channel)
            .setSmallIcon(R.drawable.orb_notification)
            .setContentTitle("Task AI spoken reminder")
            .setSilent(true)
            .build()
        val fgsType = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        runCatching {
            ServiceCompat.startForeground(this, 570, notif, fgsType)
        }

        val action = intent?.action
        val explicitText = if (action == ACTION_SPEAK_TEXT) {
            intent.getStringExtra(EXTRA_SPEECH_TEXT)?.trim()?.takeIf { it.isNotBlank() }
        } else null
        val id = intent?.getLongExtra("id", -1) ?: -1
        val due = intent?.getLongExtra("due", 0) ?: 0

        if (explicitText == null && id < 0 && action != PREVIEW) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        queue.trySend(SpeechRequest(id, due, explicitText))
        if (worker?.isActive != true) {
            worker = scope.launch {
                try {
                    while (true) {
                        val req = queue.tryReceive().getOrNull() ?: break
                        val app = application as TaskApp
                        val text = when {
                            req.explicitText != null -> req.explicitText
                            req.id == -1L -> {
                                val user = GuardianManager.savedUserName(app)
                                if (user != null) "Hey $user, it's time for your workout."
                                else "Hey, it's time for your workout."
                            }
                            else -> runCatching { Alerts.dueSpoken(app, req.id, req.due) }.getOrNull() ?: continue
                        }
                        if (req.id >= 0 && app.rows.get(req.id)?.done != false) continue
                        currentId = req.id
                        playing = this@ReminderSpeechService
                        utterance = launch {
                            try {
                                lastResult.value = speak(text)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                lastResult.value = "Voice playback failed. The reminder is still in Aaj ka Brief."
                            }
                        }
                        utterance?.join()
                        currentId = null
                    }
                } finally {
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    internal suspend fun speak(text: String): String {
        val pm = getSystemService(PowerManager::class.java)
        val wl = runCatching {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKELOCK_TAG)?.apply {
                setReferenceCounted(false)
                acquire(WAKELOCK_TIMEOUT_MS)
            }
        }.getOrNull()
        wakeLock = wl

        try {
            val manager = getSystemService(AudioManager::class.java)
            if (manager.ringerMode != AudioManager.RINGER_MODE_NORMAL) {
                return "Voice skipped because the phone is silent or vibrating."
            }
            val dnd = getSystemService(NotificationManager::class.java).currentInterruptionFilter
            if (dnd != NotificationManager.INTERRUPTION_FILTER_ALL &&
                dnd != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
            ) {
                return "Voice skipped because Do Not Disturb is on."
            }
            if (manager.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) {
                return "Media volume is zero. Turn it up and test again."
            }
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener {
                    if (it < 0) {
                        VoicePackManager.stopPlayback()
                        utterance?.cancel()
                    }
                }
                .build()
            if (manager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                return "Android denied audio focus. Try again when other audio has stopped."
            }
            try {
                val neuralSpoke = try {
                    val speed = IslandAppearance.prefs(applicationContext)
                        .getFloat(IslandSpeech.SPEED_KEY, 1.06f)
                        .coerceIn(0.82f, 1.40f)
                    VoicePackManager.speakNeural(applicationContext, text, speed)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    false
                }
                if (neuralSpoke) {
                    val mode = VoicePackManager.selectedPackId(applicationContext)
                    return if (mode == VoicePackManager.MODE_EDGE_NEURAL || mode == VoicePackManager.MODE_CUSTOM_API) {
                        "Played using the configured remote voice."
                    } else {
                        "Played using the phone's offline voice."
                    }
                }

                val spoke = try {
                    speakWithInstalledVoice(text, attrs)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                if (spoke) return "Played using the phone's offline voice."
                val workout = text.contains("It's time for your workout.", ignoreCase = true) ||
                    text.contains("time for your workout", ignoreCase = true)
                return if (playBackup(attrs, if (workout) R.raw.spoken_workout else R.raw.spoken_generic)) {
                    if (workout) "Played using the bundled workout voice."
                    else "Played the bundled voice. Reminder details are in the notification."
                } else {
                    "Voice playback failed. The text reminder is still available."
                }
            } finally {
                manager.abandonAudioFocusRequest(focus)
            }
        } finally {
            if (wl?.isHeld == true) runCatching { wl.release() }
            if (wakeLock === wl) wakeLock = null
        }
    }

    private suspend fun speakWithInstalledVoice(text: String, attrs: AudioAttributes): Boolean {
        val ready = CompletableDeferred<Boolean>()
        val tts = TextToSpeech(applicationContext) { ready.complete(it == TextToSpeech.SUCCESS) }
        try {
            if (withTimeoutOrNull(4_000) { ready.await() } != true) return false
            val useHindi = HinglishTtsNormalizer.shouldUseHindiVoice(text)
            val rawChunks = HinglishTtsNormalizer.splitSpeechChunks(text.take(450), maxChars = 135)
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
                    HinglishTtsNormalizer.prepareForHindiVoice(text)
                } else {
                    HinglishTtsNormalizer.sanitizeForSpeech(text)
                }.ifBlank { text }.take(450)
                listOf(fallback)
            }

            val targetLang = if (useHindi) "hi" else "en"
            val savedVoice = IslandAppearance.prefs(applicationContext).getString(IslandSpeech.VOICE_KEY, null)
            val voice = IslandSpeech.selectBestOfflineVoice(tts.voices.orEmpty(), targetLang, savedVoice)

            val preferredLocale = if (useHindi) Locale("hi", "IN") else Locale("en", "IN")
            val readyVoice = (voice != null && runCatching { tts.setVoice(voice) == TextToSpeech.SUCCESS }.getOrDefault(false)) ||
                tts.setLanguage(preferredLocale) >= TextToSpeech.LANG_AVAILABLE ||
                tts.setLanguage(Locale.US) >= TextToSpeech.LANG_AVAILABLE
            if (!readyVoice) return false
            tts.setAudioAttributes(attrs)
            val speed = IslandAppearance.prefs(applicationContext)
                .getFloat(IslandSpeech.SPEED_KEY, 1.06f)
                .coerceIn(0.82f, 1.40f)
            runCatching {
                tts.setSpeechRate(speed)
                tts.setPitch(1.02f)
            }
            val ended = CompletableDeferred<Boolean>()
            val lastId = "reminder-${chunks.lastIndex}"
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) = Unit
                override fun onDone(id: String?) {
                    if (id == lastId) ended.complete(true)
                }
                override fun onStop(id: String?, interrupted: Boolean) { ended.complete(false) }
                override fun onError(id: String?, errorCode: Int) { ended.complete(false) }
                @Deprecated("Deprecated in Android")
                override fun onError(id: String?) { ended.complete(false) }
            })
            chunks.forEachIndexed { idx, clause ->
                val mode = if (idx == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                if (tts.speak(clause, mode, null, "reminder-$idx") != TextToSpeech.SUCCESS) {
                    return false
                }
                if (idx < chunks.lastIndex) {
                    tts.playSilentUtterance(
                        IslandSpeech.CLAUSE_PAUSE_MS,
                        TextToSpeech.QUEUE_ADD,
                        "reminder-pause-$idx",
                    )
                }
            }
            return withTimeoutOrNull(18_000) { ended.await() } == true
        } finally {
            tts.stop()
            tts.shutdown()
        }
    }

    private suspend fun playBackup(attrs: AudioAttributes, resource: Int): Boolean {
        val player = MediaPlayer.create(this, resource, attrs, 0) ?: return false
        try {
            val ended = CompletableDeferred<Boolean>()
            player.setOnCompletionListener { ended.complete(true) }
            player.setOnErrorListener { _, _, _ -> ended.complete(false); true }
            player.start()
            return withTimeoutOrNull(10_000) { ended.await() } == true
        } finally {
            player.release()
        }
    }

    override fun onDestroy() {
        if (playing === this) playing = null
        VoicePackManager.stopPlayback()
        wakeLock?.let { wl ->
            if (wl.isHeld) runCatching { wl.release() }
        }
        wakeLock = null
        scope.cancel()
        queue.close()
        super.onDestroy()
    }
}
