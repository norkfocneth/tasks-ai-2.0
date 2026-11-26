package dev.taskai

import android.app.*
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import android.os.IBinder
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

class ReminderSpeechService : Service() {
    companion object {
        // All service and playback control runs on the main thread.
        internal val lastResult = MutableStateFlow("")
        private const val PREVIEW = "dev.taskai.PREVIEW_SPOKEN_REMINDER"

        internal fun preview(context: Context) {
            lastResult.value = "Starting voice test…"
            runCatching {
                androidx.core.content.ContextCompat.startForegroundService(context,
                    Intent(context, ReminderSpeechService::class.java).setAction(PREVIEW))
            }.onFailure { lastResult.value = "Android could not start voice playback." }
        }

        private var playing: ReminderSpeechService? = null
        internal fun stopReminder(id: Long) {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                playing?.takeIf { it.currentId == id }?.utterance?.cancel()
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val queue = Channel<Pair<Long, Long>>(Channel.UNLIMITED)
    private var worker: Job? = null
    private var utterance: Job? = null
    private var currentId: Long? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val channel = "spoken_playback"
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, "Spoken reminder playback", NotificationManager.IMPORTANCE_LOW))
        startForeground(570, NotificationCompat.Builder(this, channel)
            .setSmallIcon(R.drawable.orb_notification).setContentTitle("Task AI spoken reminder")
            .setSilent(true).build())
        val id = intent?.getLongExtra("id", -1) ?: -1
        val due = intent?.getLongExtra("due", 0) ?: 0
        if (id < 0 && intent?.action != PREVIEW) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        queue.trySend(id to due)
        if (worker?.isActive != true) worker = scope.launch {
            try {
                while (true) {
                    val (nextId, at) = queue.tryReceive().getOrNull() ?: break
                    val app = application as TaskApp
                    val text = if (nextId == -1L) "Hello sir. It's time for your workout."
                    else runCatching { Alerts.dueSpoken(app, nextId, at) }.getOrNull() ?: continue
                    if (nextId >= 0 && app.rows.get(nextId)?.done != false) continue
                    currentId = nextId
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
            } finally { stopSelf() }
        }
        return START_NOT_STICKY
    }

    private suspend fun speak(text: String): String {
        val manager = getSystemService(AudioManager::class.java)
        if (manager.ringerMode != AudioManager.RINGER_MODE_NORMAL) return "Voice skipped because the phone is silent or vibrating."
        val dnd = getSystemService(NotificationManager::class.java).currentInterruptionFilter
        if (dnd != NotificationManager.INTERRUPTION_FILTER_ALL &&
            dnd != NotificationManager.INTERRUPTION_FILTER_UNKNOWN) return "Voice skipped because Do Not Disturb is on."
        if (manager.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) return "Media volume is zero. Turn it up and test again."
        val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs).setOnAudioFocusChangeListener {
                if (it < 0) utterance?.cancel()
            }.build()
        if (manager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            return "Android denied audio focus. Try again when other audio has stopped."
        try {
            val spoke = try {
                speakWithInstalledVoice(text, attrs)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (spoke) return "Played using the phone's offline voice."
            val workout = text.contains("It's time for your workout.", ignoreCase = true)
            return if (playBackup(attrs, if (workout) R.raw.spoken_workout else R.raw.spoken_generic))
                if (workout) "Played using the bundled workout voice." else "Played the bundled voice. Reminder details are in the notification."
            else "Voice playback failed. The text reminder is still available."
        } finally {
            manager.abandonAudioFocusRequest(focus)
        }
    }

    private suspend fun speakWithInstalledVoice(text: String, attrs: AudioAttributes): Boolean {
        val ready = CompletableDeferred<Boolean>()
        val tts = TextToSpeech(applicationContext) { ready.complete(it == TextToSpeech.SUCCESS) }
        try {
            if (withTimeoutOrNull(4_000) { ready.await() } != true) return false
            val voice = tts.voices.orEmpty().filter { !it.isNetworkConnectionRequired &&
                it.locale.language == "en" && "notInstalled" !in it.features }
                .maxByOrNull { it.quality } ?: return false
            if (tts.setVoice(voice) != TextToSpeech.SUCCESS) return false
            tts.setAudioAttributes(attrs)
            val ended = CompletableDeferred<Boolean>()
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) = Unit
                override fun onDone(id: String?) { ended.complete(true) }
                @Deprecated("Deprecated in Android")
                override fun onError(id: String?) { ended.complete(false) }
            })
            return tts.speak(text.take(450), TextToSpeech.QUEUE_FLUSH, null, "reminder") == TextToSpeech.SUCCESS &&
                withTimeoutOrNull(18_000) { ended.await() } == true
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
        scope.cancel()
        queue.close()
        super.onDestroy()
    }
}
