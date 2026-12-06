package dev.taskai

import android.Manifest
import android.content.ComponentName
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Bundle
import android.os.Looper
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.KeyGenerator
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.*
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSpeechRecognizer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveVoiceAdversarialProbeTest {

    companion object {
        private val testKeys = ConcurrentHashMap<String, SecretKey>()
        private const val PROVIDER_NAME = "AndroidKeyStore"

        class TestKeyStoreSpi : KeyStoreSpi() {
            override fun engineGetKey(alias: String?, password: CharArray?): Key? = alias?.let { testKeys[it] }
            override fun engineGetCertificateChain(alias: String?): Array<Certificate>? = null
            override fun engineGetCertificate(alias: String?): Certificate? = null
            override fun engineGetCreationDate(alias: String?): Date? = null
            override fun engineSetKeyEntry(alias: String?, key: Key?, password: CharArray?, chain: Array<out Certificate>?) {
                if (alias != null && key is SecretKey) testKeys[alias] = key
            }
            override fun engineSetKeyEntry(alias: String?, key: ByteArray?, chain: Array<out Certificate>?) = Unit
            override fun engineSetCertificateEntry(alias: String?, cert: Certificate?) = Unit
            override fun engineDeleteEntry(alias: String?) { alias?.let { testKeys.remove(it) } }
            override fun engineAliases(): Enumeration<String> = Collections.enumeration(testKeys.keys)
            override fun engineContainsAlias(alias: String?): Boolean = alias != null && testKeys.containsKey(alias)
            override fun engineSize(): Int = testKeys.size
            override fun engineIsKeyEntry(alias: String?): Boolean = alias != null && testKeys.containsKey(alias)
            override fun engineIsCertificateEntry(alias: String?): Boolean = false
            override fun engineGetCertificateAlias(cert: Certificate?): String? = null
            override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
            override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
        }

        class TestAesKeyGeneratorSpi : KeyGeneratorSpi() {
            private var alias: String? = null
            override fun engineInit(random: SecureRandom?) = Unit
            override fun engineInit(params: AlgorithmParameterSpec?, random: SecureRandom?) {
                alias = params?.let {
                    runCatching { it.javaClass.getMethod("getKeystoreAlias").invoke(it) as? String }.getOrNull()
                }
            }
            override fun engineInit(keysize: Int, random: SecureRandom?) = Unit
            override fun engineGenerateKey(): SecretKey {
                val gen = KeyGenerator.getInstance("AES")
                gen.init(256)
                val key = gen.generateKey()
                alias?.let { testKeys[it] = key }
                return key
            }
        }

        @BeforeClass
        @JvmStatic
        fun installTestAndroidKeyStore() {
            if (Security.getProvider(PROVIDER_NAME) == null) {
                val provider = object : Provider(PROVIDER_NAME, 1.0, "Robolectric AES KeyStore") {
                    init {
                        put("KeyStore.$PROVIDER_NAME", TestKeyStoreSpi::class.java.name)
                        put("KeyGenerator.AES", TestAesKeyGeneratorSpi::class.java.name)
                    }
                }
                Security.insertProviderAt(provider, 1)
            }
        }

        @AfterClass
        @JvmStatic
        fun removeTestAndroidKeyStore() {
            Security.removeProvider(PROVIDER_NAME)
            testKeys.clear()
        }
    }

    private lateinit var app: TaskApp
    private var activityController: ActivityController<MainActivity>? = null

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        ShadowSpeechRecognizer.reset()
        VoicePackManager.audioSinkFactoryForTests = null
        LocalLlmEngine.minBytesOverrideForTests = null
        IslandAppearance.prefs(app).edit().clear().commit()
    }

    @After
    fun tearDown() {
        VoicePackManager.stopPlayback()
        VoicePackManager.audioSinkFactoryForTests = null
        LocalLlmEngine.minBytesOverrideForTests = null
        ShadowSpeechRecognizer.reset()
        activityController?.let { ctrl ->
            runCatching {
                val act = ctrl.get()
                act.webBridge.detach()
                act.webBridge.release()
            }
            runCatching { ctrl.pause().stop().destroy() }
        }
        activityController = null
        IslandAppearance.prefs(app).edit().clear().commit()
        runCatching { app.closeForTests() }
    }

    private fun createVmViaActivity(): AssistantVM {
        val ctrl = Robolectric.buildActivity(MainActivity::class.java).create()
        activityController = ctrl
        val act = ctrl.get()
        act.webBridge.detach()
        act.webBridge.release()
        return ViewModelProvider(act)[AssistantVM::class.java]
    }

    private fun idleMain() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun waitUntil(timeoutMs: Long = 6_000L, label: String = "condition", predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            idleMain()
            if (predicate()) return
            Thread.sleep(15)
        }
        idleMain()
        assertTrue("Timed out waiting for $label after ${timeoutMs}ms", predicate())
    }

    private fun registerSystemSpeechRecognizer() {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val recComponent = ComponentName("com.test.speech", "com.test.speech.FakeRecognitionService")
        val shadowPm = Shadows.shadowOf(app.packageManager)
        shadowPm.addServiceIfNotPresent(recComponent)
        shadowPm.addIntentFilterForService(recComponent, IntentFilter(RecognitionService.SERVICE_INTERFACE))
    }

    @Test
    fun sherpaTtsSliceCallbackHandlesHugeSliceThrowingForwarderAndConcurrentTokenChange() {
        val token = AtomicLong(10L)
        val active = AtomicBoolean(true)

        // 1. Throwing SliceForwarder returns 0 without propagating Throwable
        val throwingCb = SherpaTtsSliceCallback(token, 10L, active) {
            throw RuntimeException("simulated forwarder error")
        }
        assertEquals(0, throwingCb.invoke(floatArrayOf(0.1f, 0.2f)))

        // 2. Huge slice defensive copy & forwarding
        val received = mutableListOf<FloatArray>()
        val hugeCb = SherpaTtsSliceCallback(token, 10L, active) { copy ->
            received += copy
            true
        }
        val huge = FloatArray(131072) { (it % 100) / 100f }
        assertEquals(1, hugeCb.invoke(huge))
        huge[0] = -999f
        assertEquals(1, received.size)
        assertEquals(0.0f, received[0][0], 0.0001f)
        assertEquals(131072, received[0].size)

        // 3. Token change inside forwarder aborts and returns 0
        val midChangeCb = SherpaTtsSliceCallback(token, 10L, active) {
            token.incrementAndGet()
            true
        }
        assertEquals(0, midChangeCb.invoke(floatArrayOf(0.5f)))
    }

    @Test
    fun webUiStateMapperSanitizesNonFiniteFloatsInVoiceStateAndAppState() {
        val voiceState = VoiceUiState(
            open = true,
            phase = LiveVoicePhase.SPEAKING,
            statusText = "Testing \"quotes\"\nand <tags>",
            audioLevel = Float.NaN,
            lastUserText = "",
            lastReplyText = "",
            partialText = "",
        )
        val voiceJson = WebUiStateMapper.buildVoiceStateJson(voiceState)
        assertEquals(0.0, voiceJson.getDouble("audioLevel"), 0.0001)
        assertEquals("SPEAKING", voiceJson.getString("phase"))

        val infState = voiceState.copy(audioLevel = Float.POSITIVE_INFINITY)
        assertEquals(0.0, WebUiStateMapper.buildVoiceStateJson(infState).getDouble("audioLevel"), 0.0001)

        val negInfState = voiceState.copy(audioLevel = Float.NEGATIVE_INFINITY)
        assertEquals(0.0, WebUiStateMapper.buildVoiceStateJson(negInfState).getDouble("audioLevel"), 0.0001)

        // Also check NaN stored in ttsSpeed preference
        IslandAppearance.prefs(app).edit().putFloat(IslandSpeech.SPEED_KEY, Float.NaN).commit()
        val appState = WebUiStateMapper.buildAppStateJson(
            context = app,
            night = false,
            orbStyle = OrbStyle.Listening,
            busy = false,
            items = emptyList(),
            latestMood = "NEUTRAL",
            latestSentPromptId = null,
            outgoingPrompt = null,
            guardianStats = GuardianManager.GuardianStats(0, 0),
            localStyle = dev.taskai.domain.LocalStyle(),
            styleLearning = true,
            universalMemoryPrompt = "",
            capabilityCatalog = emptyList(),
            selectedPhotoThumbnails = emptyList(),
            proposal = null,
            sheetRaw = null,
            sheetKind = "Exam",
            activeProactiveAlert = null,
            rescheduleTargetId = null,
            exactAlarmNeeded = false,
            readingMessageId = null,
            islandActive = false,
            islandStatus = "",
            whisperDownloading = false,
            whisperProgress = 0,
            llmDownloading = false,
            llmProgress = 0,
            llmStatus = "",
            reminderPlaybackResult = "",
        )
        val speed = appState.getJSONObject("settings").getDouble("ttsSpeed")
        assertTrue("ttsSpeed must be finite", speed.isFinite())
        assertEquals(1.06, speed, 0.001)
    }

    @Test
    fun liveVoiceControllerHandlesEmptySpeechAndSystemMicErrorsCleanly() {
        registerSystemSpeechRecognizer()
        VoicePackManager.selectPack(app, VoicePackManager.MODE_SYSTEM)
        app.getSystemService(AudioManager::class.java).ringerMode = AudioManager.RINGER_MODE_SILENT

        val vm = createVmViaActivity()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val speech = IslandSpeech(app)
        val controller = LiveVoiceController(context = app, vm = vm, scope = scope)
        val speechField = LiveVoiceController::class.java.getDeclaredField("speech").apply { isAccessible = true }
        speechField.set(controller, speech)

        try {
            controller.setAutoLoop(false)
            controller.open("Tester")

            waitUntil(label = "LISTENING turn 1") {
                controller.state.value.phase == LiveVoicePhase.LISTENING &&
                    ShadowSpeechRecognizer.getLatestSpeechRecognizer() != null
            }
            val sr1 = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
            waitUntil(label = "startListening 1") {
                Shadows.shadowOf(sr1).lastRecognizerIntent != null
            }

            // Empty speech with autoLoop=false -> returns cleanly to IDLE
            Shadows.shadowOf(sr1).triggerOnError(SpeechRecognizer.ERROR_NO_MATCH)
            waitUntil(label = "IDLE after empty speech") {
                controller.state.value.phase == LiveVoicePhase.IDLE
            }
            assertTrue(controller.state.value.statusText.contains("No speech heard"))

            // SpeechRecognizer hard error (ERROR_AUDIO) with no Whisper fallback -> returns cleanly to IDLE
            ShadowSpeechRecognizer.reset()
            controller.primaryAction()
            waitUntil(label = "LISTENING turn 2") {
                controller.state.value.phase == LiveVoicePhase.LISTENING &&
                    ShadowSpeechRecognizer.getLatestSpeechRecognizer() != null
            }
            val sr2 = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
            waitUntil(label = "startListening 2") {
                Shadows.shadowOf(sr2).lastRecognizerIntent != null
            }
            Shadows.shadowOf(sr2).triggerOnError(SpeechRecognizer.ERROR_AUDIO)
            waitUntil(label = "IDLE after SpeechRecognizer ERROR_AUDIO") {
                controller.state.value.phase == LiveVoicePhase.IDLE
            }
            assertTrue(controller.state.value.statusText.contains("System speech error"))
            assertFalse(vm.busy.value)
        } finally {
            controller.release()
            scope.cancel()
        }
    }

    @Test
    fun probeLiveVoiceControllerCloseAndImmediateReopenWhileIoJobUnwinds() {
        registerSystemSpeechRecognizer()
        VoicePackManager.selectPack(app, VoicePackManager.MODE_SYSTEM)
        // Normal ringer so greeting runs, OR use systemTtsFallbackForTests on an IO-blocking call
        app.getSystemService(AudioManager::class.java).ringerMode = AudioManager.RINGER_MODE_NORMAL

        val vm = createVmViaActivity()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val speech = IslandSpeech(app)

        val ioEntered = CountDownLatch(1)
        val allowIoReturn = CountDownLatch(1)
        val callCount = AtomicInteger(0)

        // Simulate greeting/TTS taking time in IO/blocking thread on call 1, and succeeding on call 2
        speech.systemTtsFallbackForTests = { _, _ ->
            val n = callCount.incrementAndGet()
            if (n == 1) {
                ioEntered.countDown()
                allowIoReturn.await(3, TimeUnit.SECONDS)
            }
            true
        }

        // Wait: sayBlocking runs systemTtsFallbackForTests on caller thread (Main.immediate) unless we test via captureAndTranscribe or speakNeural!
        // Instead, test with speakNeural via a fake downloaded Kokoro pack? No, OfflineTts needs native .so.
        // Better: trigger a Turn where streamVoiceReply -> speakStreamed -> sayBlocking -> or open() -> close() -> open()!
        // Wait: in VoicePackManager, speakNeuralClauseStream runs withContext(Dispatchers.IO) if MODE_CUSTOM_API is selected!
        VoicePackManager.selectPack(app, VoicePackManager.MODE_CUSTOM_API)
        CustomTtsClient.saveConfig(app, "http://127.0.0.1:1/v1", "k", "m", "v", "wav")
        // Actually during greeting, sayBlocking calls VoicePackManager.speakNeural -> speakRemoteClauses -> withContext(Dispatchers.IO).
        // Let's keep this test focused on whether close()+open() while loopJob1 is unwinding on Dispatchers.IO clobbers loopJob2!
        val controller = LiveVoiceController(context = app, vm = vm, scope = scope)
        val speechField = LiveVoiceController::class.java.getDeclaredField("speech").apply { isAccessible = true }
        speechField.set(controller, speech)

        try {
            // 1. Rapid close() + open() from LISTENING
            VoicePackManager.selectPack(app, VoicePackManager.MODE_SYSTEM)
            app.getSystemService(AudioManager::class.java).ringerMode = AudioManager.RINGER_MODE_SILENT
            controller.setAutoLoop(false)
            controller.open("Tester")
            waitUntil(label = "session 1 listening") {
                controller.state.value.phase == LiveVoicePhase.LISTENING
            }
            controller.close()
            controller.open("Tester")
            waitUntil(label = "session 2 listening") {
                controller.state.value.open && controller.state.value.phase == LiveVoicePhase.LISTENING
            }
            idleMain()
            Thread.sleep(100)
            idleMain()
            assertEquals(LiveVoicePhase.LISTENING, controller.state.value.phase)
        } finally {
            allowIoReturn.countDown()
            controller.release()
            scope.cancel()
        }
    }

    @Test
    fun probeLiveVoiceControllerCloseAndReopenWhileIoSynthesizing() {
        registerSystemSpeechRecognizer()
        app.getSystemService(AudioManager::class.java).ringerMode = AudioManager.RINGER_MODE_NORMAL

        // Set up Custom TTS API hitting a local ServerSocket that stalls inside Dispatchers.IO
        val requestStarted = CountDownLatch(1)
        val allowServerClose = CountDownLatch(1)
        val server = java.net.ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))
        val serverThread = kotlin.concurrent.thread(isDaemon = true) {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                kotlin.concurrent.thread(isDaemon = true) {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        requestStarted.countDown()
                        // Hold connection open briefly even after client cancels, or respond slowly
                        allowServerClose.await(2, TimeUnit.SECONDS)
                        runCatching {
                            val wav = ByteArray(44)
                            s.getOutputStream().write("HTTP/1.1 500 Err\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                            s.getOutputStream().flush()
                        }
                    }
                }
            }
        }

        val vm = createVmViaActivity()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val speech = IslandSpeech(app)
        val controller = LiveVoiceController(context = app, vm = vm, scope = scope)
        val speechField = LiveVoiceController::class.java.getDeclaredField("speech").apply { isAccessible = true }
        speechField.set(controller, speech)

        try {
            VoicePackManager.selectPack(app, VoicePackManager.MODE_CUSTOM_API)
            CustomTtsClient.saveConfig(app, "http://127.0.0.1:${server.localPort}/v1", "k", "m", "v", "wav")
            controller.setAutoLoop(false)

            // Session 1 enters SPEAKING (greeting) -> suspends on Dispatchers.IO inside VoicePackManager.speakNeural
            controller.open("Tester")
            assertTrue("Expected greeting TTS request to start on IO", requestStarted.await(3, TimeUnit.SECONDS))

            // Now switch to System TTS (silent) for session 2, then close() and immediately reopen() while session 1 is unwinding from IO!
            VoicePackManager.selectPack(app, VoicePackManager.MODE_SYSTEM)
            app.getSystemService(AudioManager::class.java).ringerMode = AudioManager.RINGER_MODE_SILENT
            controller.close()
            controller.open("Tester")

            // Prove Session 2 entered LISTENING immediately before Session 1's IO finally ran:
            waitUntil(label = "Session 2 enters LISTENING") {
                controller.state.value.open && controller.state.value.phase == LiveVoicePhase.LISTENING
            }

            // Let session 1's IO coroutine finish cancelling and dispatch its finally back to Main
            allowServerClose.countDown()
            Thread.sleep(200)
            idleMain()

            // Session 2 MUST still be open and LISTENING (not clobbered back to IDLE by session 1's finally!)
            assertTrue("Session 2 must still be open", controller.state.value.open)
            assertEquals(
                "Session 1 finally must not clobber Session 2 phase to IDLE",
                LiveVoicePhase.LISTENING,
                controller.state.value.phase,
            )
        } finally {
            allowServerClose.countDown()
            runCatching { server.close() }
            serverThread.interrupt()
            controller.release()
            scope.cancel()
        }
    }

    @Test
    fun voicePackManagerSpeakNeuralStreamAndClauseStreamWithAudioSinkFactory() = runBlocking {
        // Test speakNeuralStream / speakNeuralClauseStream through Custom API + audioSinkFactoryForTests
        val wavSamples = shortArrayOf(1000, -1000, 2000, -2000, 3000, -3000)
        val dataSize = wavSamples.size * 2
        val wav = ByteArray(44 + dataSize).also { out ->
            val bb = java.nio.ByteBuffer.wrap(out).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            bb.put("RIFF".toByteArray(Charsets.US_ASCII))
            bb.putInt(36 + dataSize)
            bb.put("WAVE".toByteArray(Charsets.US_ASCII))
            bb.put("fmt ".toByteArray(Charsets.US_ASCII))
            bb.putInt(16)
            bb.putShort(1)
            bb.putShort(1)
            bb.putInt(16_000)
            bb.putInt(32_000)
            bb.putShort(2)
            bb.putShort(16)
            bb.put("data".toByteArray(Charsets.US_ASCII))
            bb.putInt(dataSize)
            for (s in wavSamples) bb.putShort(s)
        }
        val server = java.net.ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))
        val serverThread = kotlin.concurrent.thread(isDaemon = true) {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                kotlin.concurrent.thread(isDaemon = true) {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        var contentLen = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLen = line.substringAfter(":").trim().toIntOrNull() ?: 0
                            }
                        }
                        if (contentLen > 0) reader.read(CharArray(contentLen), 0, contentLen)
                        val out = s.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\nContent-Length: ${wav.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        out.write(wav)
                        out.flush()
                    }
                }
            }
        }
        try {
            val bytesWritten = AtomicInteger(0)
            val released = AtomicBoolean(false)
            VoicePackManager.audioSinkFactoryForTests = { _, _ ->
                object : VoicePackManager.AudioSink {
                    override fun writeBlocking(pcm: ByteArray, offset: Int, size: Int): Int {
                        bytesWritten.addAndGet(size)
                        return size
                    }
                    override fun playbackHeadFrames(fallback: Long): Long = fallback
                    override fun interruptAndStop() = Unit
                    override fun release() { released.set(true) }
                    override fun isPlaying(): Boolean = false
                }
            }
            VoicePackManager.selectPack(app, VoicePackManager.MODE_CUSTOM_API)
            CustomTtsClient.saveConfig(app, "http://127.0.0.1:${server.localPort}/v1", "k", "m", "v", "wav")

            val firstAudioFired = AtomicBoolean(false)
            val ok = VoicePackManager.speakNeuralStream(
                context = app,
                clauses = flow {
                    emit("Hello Task AI.")
                    emit("Second clause.")
                },
                onFirstAudio = { firstAudioFired.set(true) },
            )
            assertTrue("speakNeuralStream should return true when AudioSink writes audio", ok)
            assertTrue("onFirstAudio must fire", firstAudioFired.get())
            assertTrue("AudioSink must receive PCM bytes", bytesWritten.get() >= dataSize)
            assertTrue("AudioSink must be released cleanly", released.get())
        } finally {
            VoicePackManager.audioSinkFactoryForTests = null
            runCatching { server.close() }
            serverThread.interrupt()
        }
    }
}
