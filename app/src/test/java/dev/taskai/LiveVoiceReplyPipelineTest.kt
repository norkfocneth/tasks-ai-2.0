package dev.taskai

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Bundle
import android.os.Looper
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import java.io.InputStream
import java.io.OutputStream
import java.lang.reflect.Modifier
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
import java.util.concurrent.atomic.AtomicBoolean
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
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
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
class LiveVoiceReplyPipelineTest {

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

    private fun currentVoicePackPlaybackToken(): AtomicLong {
        val field = VoicePackManager::class.java.getDeclaredField("playbackToken")
        field.isAccessible = true
        return field.get(VoicePackManager) as AtomicLong
    }

    @Test
    fun sherpaTtsSliceCallbackReflectionAndVoicePackManagerWiringContract() {
        // 1. Exact JVM descriptor required by libsherpa-onnx-jni.so: invoke([F)Ljava/lang/Integer;
        val specializedInvoke = SherpaTtsSliceCallback::class.java.getDeclaredMethod("invoke", FloatArray::class.java)
        assertEquals(Int::class.javaObjectType, specializedInvoke.returnType)
        assertNotEquals(Int::class.javaPrimitiveType, specializedInvoke.returnType)
        assertTrue(Modifier.isPublic(specializedInvoke.modifiers))
        assertFalse(specializedInvoke.isBridge)

        // 2. javac must also synthesize the erased Function1 bridge: invoke(Ljava/lang/Object;)Ljava/lang/Object;
        val bridgeInvoke = SherpaTtsSliceCallback::class.java.getDeclaredMethod("invoke", Any::class.java)
        assertEquals(Any::class.java, bridgeInvoke.returnType)
        assertTrue(bridgeInvoke.isBridge)
        assertTrue(Function1::class.java.isAssignableFrom(SherpaTtsSliceCallback::class.java))

        // 3. VoicePackManager.generateClauseWithTts and synthesizeSingleClause wire SherpaTtsSliceCallback directly
        val generateMethod = VoicePackManager::class.java.declaredMethods.firstOrNull {
            it.name.startsWith("generateClauseWithTts")
        }
        assertNotNull("Expected generateClauseWithTts on VoicePackManager", generateMethod)
        assertTrue(
            "generateClauseWithTts must accept SherpaTtsSliceCallback directly, got ${generateMethod!!.parameterTypes.map { it.name }}",
            generateMethod.parameterTypes.any { it == SherpaTtsSliceCallback::class.java },
        )

        val synthSingleMethod = VoicePackManager::class.java.declaredMethods.firstOrNull {
            it.name.startsWith("synthesizeSingleClause")
        }
        assertNotNull("Expected synthesizeSingleClause on VoicePackManager", synthSingleMethod)

        // 4. Exercise real VoicePackManager.createSherpaSliceCallback(...) wiring
        val tokenCounter = currentVoicePackPlaybackToken()
        val myToken = tokenCounter.incrementAndGet()
        val synthActive = AtomicBoolean(true)
        val frameChannel = Channel<VoicePackManager.PcmFrame>(capacity = 16)

        val callback = VoicePackManager.createSherpaSliceCallback(
            clauseIdx = 2,
            myToken = myToken,
            synthActive = synthActive,
            frameChannel = frameChannel,
        )

        // Null and empty slices do not mark hasStreamed() or forward frames, and return 1 (continue)
        assertFalse(callback.hasStreamed())
        assertEquals(1, callback.invoke(null))
        assertFalse(callback.hasStreamed())
        assertTrue(frameChannel.tryReceive().isFailure)

        assertEquals(1, callback.invoke(FloatArray(0)))
        assertFalse(callback.hasStreamed())
        assertTrue(frameChannel.tryReceive().isFailure)

        // Non-empty slice marks hasStreamed(), forwards a defensive copy with clauseIdx, and returns 1
        val original = floatArrayOf(0.25f, -0.5f, 0.75f)
        assertEquals(1, callback.invoke(original))
        original[0] = -99.0f // mutate caller buffer after callback returns
        assertTrue(callback.hasStreamed())

        val frame1 = frameChannel.tryReceive().getOrNull() as? VoicePackManager.PcmFrame.Audio
        assertNotNull("Expected forwarded PcmFrame.Audio", frame1)
        assertEquals(2, frame1!!.clauseIndex)
        assertArrayEquals(floatArrayOf(0.25f, -0.5f, 0.75f), frame1.samples, 0.0001f)

        // Erased Function1 bridge invoke(Any) delegates identically to invoke(float[])
        val asFunction1: Function1<*, *> = callback
        val freshCb = VoicePackManager.createSherpaSliceCallback(
            clauseIdx = 5,
            myToken = myToken,
            synthActive = synthActive,
            frameChannel = frameChannel,
        )
        assertFalse(freshCb.hasStreamed())
        val bridgeRes = bridgeInvoke.invoke(freshCb, floatArrayOf(0.125f, -0.25f))
        assertEquals(1, bridgeRes)
        assertTrue(freshCb.hasStreamed())
        val frame2 = frameChannel.tryReceive().getOrNull() as? VoicePackManager.PcmFrame.Audio
        assertNotNull(frame2)
        assertEquals(5, frame2!!.clauseIndex)
        assertArrayEquals(floatArrayOf(0.125f, -0.25f), frame2.samples, 0.0001f)

        @Suppress("UNCHECKED_CAST")
        val fn1Res = (asFunction1 as Function1<Any?, Any?>).invoke(floatArrayOf(0.5f))
        assertEquals(1, fn1Res)
        assertNotNull(frameChannel.tryReceive().getOrNull())

        // Abort on synthActive == false -> returns 0 and skips forwarding
        synthActive.set(false)
        assertEquals(0, callback.invoke(floatArrayOf(0.3f)))
        assertEquals(0, bridgeInvoke.invoke(callback, floatArrayOf(0.3f)))
        assertTrue(frameChannel.tryReceive().isFailure)

        // Abort on playbackToken mismatch (via VoicePackManager.stopPlayback()) -> returns 0
        synthActive.set(true)
        VoicePackManager.stopPlayback()
        assertEquals(0, callback.invoke(floatArrayOf(0.4f)))
        assertEquals(0, bridgeInvoke.invoke(callback, floatArrayOf(0.4f)))
        assertTrue(frameChannel.tryReceive().isFailure)

        // Closed frameChannel returns 0 cleanly without throwing
        val latestToken = tokenCounter.get()
        val closedCb = VoicePackManager.createSherpaSliceCallback(
            clauseIdx = 7,
            myToken = latestToken,
            synthActive = AtomicBoolean(true),
            frameChannel = frameChannel,
        )
        frameChannel.close()
        assertEquals(0, closedCb.invoke(floatArrayOf(0.6f)))
    }

    @Test
    fun assistantVmStreamAndAwaitVoiceReplyPersistMessagesUpdateMoodAndClearBusy() {
        val vm = createVmViaActivity()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            // 1. Streaming voice reply path (AssistantVM.streamVoiceReply)
            val streamTranscript = "bahut tension ho rahi hai kal exam hai"
            var callbackMood = ""
            var callbackFinalText = ""
            val streamedChunks = mutableListOf<String>()
            var streamDone = false

            scope.launch {
                val flow = vm.streamVoiceReply(
                    raw = streamTranscript,
                    onMood = { callbackMood = it },
                    onFinalText = { callbackFinalText = it },
                )
                assertNotNull("streamVoiceReply must return a Flow for valid speech", flow)
                streamedChunks += flow!!.toList()
                streamDone = true
            }

            waitUntil(label = "streamVoiceReply completion") { streamDone }

            val combinedReply = streamedChunks.joinToString("").trim()
            assertTrue("Expected non-empty streamed reply", combinedReply.isNotEmpty())
            assertTrue("Expected non-empty onFinalText", callbackFinalText.isNotBlank())
            assertEquals("STRESSED_ANXIOUS", callbackMood)
            assertEquals("STRESSED_ANXIOUS", vm.latestMood.value)
            assertFalse("vm.busy must be false after streamVoiceReply finishes", vm.busy.value)

            val rowsAfterStream = runBlocking { app.rows.allRows() }
                .map { it.kind to app.openBodySafe(it.id, it.body) }
            assertTrue(
                "User transcript must be persisted in DB",
                rowsAfterStream.any { it.first == "You" && it.second == streamTranscript },
            )
            assertTrue(
                "Assistant reply must be persisted in DB",
                rowsAfterStream.any { it.first == "Assistant" && it.second == callbackFinalText },
            )

            // 2. Non-streaming voice reply path (AssistantVM.sendAndAwaitVoiceReply)
            val awaitTranscript = "kaise ho yaar"
            var awaitedReply: String? = null
            var awaitDone = false

            scope.launch {
                awaitedReply = vm.sendAndAwaitVoiceReply(awaitTranscript)
                awaitDone = true
            }

            waitUntil(label = "sendAndAwaitVoiceReply completion") { awaitDone }

            assertFalse("Expected non-empty awaited reply", awaitedReply.isNullOrBlank())
            assertFalse("vm.busy must be false after sendAndAwaitVoiceReply finishes", vm.busy.value)

            val rowsAfterAwait = runBlocking { app.rows.allRows() }
                .map { it.kind to app.openBodySafe(it.id, it.body) }
            assertTrue(
                "Awaited user transcript must be persisted in DB",
                rowsAfterAwait.any { it.first == "You" && it.second == awaitTranscript },
            )
            assertTrue(
                "Awaited assistant reply must be persisted in DB",
                rowsAfterAwait.any { it.first == "Assistant" && it.second == awaitedReply },
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun liveVoiceControllerDrainsColdFlowOnEarlyTtsExitAndCompletesHappyPathTurnToIdle() {
        registerSystemSpeechRecognizer()
        VoicePackManager.selectPack(app, VoicePackManager.MODE_SYSTEM)
        app.getSystemService(AudioManager::class.java).ringerMode = AudioManager.RINGER_MODE_SILENT

        val vm = createVmViaActivity()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        // Part A: Early-exit cold-flow drain contract when IslandSpeech.speakStreamed exits before collecting clauses
        val earlyExitSpeech = IslandSpeech(app)
        // Force IslandSpeech.warmUp() to fail immediately (returns false before collecting clauses)
        val initField = IslandSpeech::class.java.getDeclaredField("initialized").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (initField.get(earlyExitSpeech) as CompletableDeferred<Boolean>).complete(false)

        val controllerA = LiveVoiceController(context = app, vm = vm, scope = scope)
        val speechField = LiveVoiceController::class.java.getDeclaredField("speech").apply { isAccessible = true }
        speechField.set(controllerA, earlyExitSpeech)

        try {
            controllerA.setAutoLoop(false)
            controllerA.open("Tester")

            waitUntil(label = "LiveVoiceController A enters LISTENING") {
                controllerA.state.value.phase == LiveVoicePhase.LISTENING &&
                    ShadowSpeechRecognizer.getLatestSpeechRecognizer() != null
            }
            val srA = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
            waitUntil(label = "SpeechRecognizer A startListening") {
                Shadows.shadowOf(srA).lastRecognizerIntent != null
            }

            val earlyTranscript = "kaise ho yaar"
            Shadows.shadowOf(srA).triggerOnResults(
                Bundle().apply {
                    putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(earlyTranscript))
                }
            )

            waitUntil(label = "LiveVoiceController A returns to IDLE after early TTS exit") {
                controllerA.state.value.phase == LiveVoicePhase.IDLE &&
                    controllerA.state.value.lastReplyText.isNotBlank() &&
                    !vm.busy.value
            }

            val finalReplyA = controllerA.state.value.lastReplyText
            assertEquals(earlyTranscript, controllerA.state.value.lastUserText)
            assertTrue("Expected drained finalReply on early TTS exit", finalReplyA.isNotBlank())
            assertFalse("vm.busy must be false after early-exit drain", vm.busy.value)

            val dbRowsA = runBlocking { app.rows.allRows() }
                .map { it.kind to app.openBodySafe(it.id, it.body) }
            assertTrue(dbRowsA.any { it.first == "You" && it.second == earlyTranscript })
            assertTrue(
                "Assistant reply must still be persisted when IslandSpeech exits early without collecting clauses",
                dbRowsA.any { it.first == "Assistant" && it.second == finalReplyA },
            )
        } finally {
            controllerA.release()
        }

        // Part B: Happy-path turn -> streamVoiceReply -> spoken reply via systemTtsFallbackForTests -> IDLE -> next turn
        ShadowSpeechRecognizer.reset()
        val happySpeech = IslandSpeech(app)
        val spokenOutputs = mutableListOf<String>()
        happySpeech.systemTtsFallbackForTests = { text, allowNeural ->
            assertFalse(allowNeural)
            spokenOutputs += text
            true
        }

        val controllerB = LiveVoiceController(context = app, vm = vm, scope = scope)
        speechField.set(controllerB, happySpeech)
        try {
            controllerB.setAutoLoop(false)
            controllerB.open("Aarav")

            // Turn 1
            waitUntil(label = "LiveVoiceController B Turn 1 LISTENING") {
                controllerB.state.value.phase == LiveVoicePhase.LISTENING &&
                    ShadowSpeechRecognizer.getLatestSpeechRecognizer() != null
            }
            val sr1 = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
            waitUntil(label = "SpeechRecognizer B Turn 1 startListening") {
                Shadows.shadowOf(sr1).lastRecognizerIntent != null
            }
            Shadows.shadowOf(sr1).triggerOnResults(
                Bundle().apply {
                    putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("hello dost"))
                }
            )

            waitUntil(label = "LiveVoiceController B Turn 1 IDLE") {
                controllerB.state.value.phase == LiveVoicePhase.IDLE &&
                    spokenOutputs.size == 1 &&
                    !vm.busy.value
            }
            assertEquals("hello dost", controllerB.state.value.lastUserText)
            assertTrue(controllerB.state.value.lastReplyText.isNotBlank())
            assertFalse(vm.busy.value)

            // Turn 2 via primaryAction() after clean IDLE
            ShadowSpeechRecognizer.reset()
            controllerB.primaryAction()
            waitUntil(label = "LiveVoiceController B Turn 2 LISTENING") {
                controllerB.state.value.phase == LiveVoicePhase.LISTENING &&
                    ShadowSpeechRecognizer.getLatestSpeechRecognizer() != null
            }
            val sr2 = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
            waitUntil(label = "SpeechRecognizer B Turn 2 startListening") {
                Shadows.shadowOf(sr2).lastRecognizerIntent != null
            }
            Shadows.shadowOf(sr2).triggerOnResults(
                Bundle().apply {
                    putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("padhai ka plan batao"))
                }
            )

            waitUntil(label = "LiveVoiceController B Turn 2 IDLE") {
                controllerB.state.value.phase == LiveVoicePhase.IDLE &&
                    spokenOutputs.size == 2 &&
                    !vm.busy.value
            }
            assertEquals("padhai ka plan batao", controllerB.state.value.lastUserText)
            assertTrue(controllerB.state.value.lastReplyText.isNotBlank())
            assertFalse(vm.busy.value)

            // Turn 3: systemTtsFallbackForTests throws before returning -> controller recovers cleanly to IDLE with busy=false
            happySpeech.systemTtsFallbackForTests = { _, _ ->
                throw AssertionError("Simulated TTS playback failure")
            }
            ShadowSpeechRecognizer.reset()
            controllerB.primaryAction()
            waitUntil(label = "LiveVoiceController B Turn 3 LISTENING") {
                controllerB.state.value.phase == LiveVoicePhase.LISTENING &&
                    ShadowSpeechRecognizer.getLatestSpeechRecognizer() != null
            }
            val sr3 = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
            waitUntil(label = "SpeechRecognizer B Turn 3 startListening") {
                Shadows.shadowOf(sr3).lastRecognizerIntent != null
            }
            Shadows.shadowOf(sr3).triggerOnResults(
                Bundle().apply {
                    putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("aaj kya karein"))
                }
            )
            waitUntil(label = "LiveVoiceController B Turn 3 IDLE after TTS throw") {
                controllerB.state.value.phase == LiveVoicePhase.IDLE &&
                    controllerB.state.value.lastUserText == "aaj kya karein" &&
                    !vm.busy.value
            }
            assertEquals("Simulated TTS playback failure", controllerB.state.value.statusText)
            assertFalse("vm.busy must be false after TTS Error", vm.busy.value)
        } finally {
            controllerB.release()
            scope.cancel()
        }
    }

    @Test
    fun assistantVmRecoversCleanlyFromNonExceptionThrowableErrorsAndResetsBusy() {
        val vm = createVmViaActivity()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        // Wrap TaskApp's ContextWrapper.mBase so launcherApps(app) -> app.packageManager throws a non-Exception Error
        val baseField = ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }
        val originalBase = baseField.get(app) as Context
        var injectedError: Throwable? = null

        val throwingBase = object : ContextWrapper(originalBase) {
            override fun getPackageManager(): PackageManager {
                injectedError?.let { throw it }
                return super.getPackageManager()
            }
        }

        try {
            baseField.set(app, throwingBase)

            // 1. streamVoiceReply recovers cleanly from LinkageError (non-Exception Error)
            injectedError = LinkageError("Simulated JNI linkage failure")
            var finalErrorText = ""
            val streamedErrors = mutableListOf<String>()
            var streamRecovered = false

            scope.launch {
                val flow = vm.streamVoiceReply(
                    raw = "kya haal hai",
                    onFinalText = { finalErrorText = it },
                )
                assertNotNull(flow)
                streamedErrors += flow!!.toList()
                streamRecovered = true
            }

            waitUntil(label = "streamVoiceReply LinkageError recovery") { streamRecovered }

            assertEquals("Simulated JNI linkage failure", finalErrorText)
            assertEquals(listOf("Simulated JNI linkage failure"), streamedErrors)
            assertEquals("Simulated JNI linkage failure", vm.notice.value)
            assertFalse("vm.busy must reset to false after LinkageError", vm.busy.value)

            // 2. sendAndAwaitVoiceReply recovers cleanly from AssertionError (non-Exception Error)
            injectedError = AssertionError("Simulated assertion failure")
            var awaitedError: String? = null
            var awaitRecovered = false

            scope.launch {
                awaitedError = vm.sendAndAwaitVoiceReply("aaj kya task hai")
                awaitRecovered = true
            }

            waitUntil(label = "sendAndAwaitVoiceReply AssertionError recovery") { awaitRecovered }

            assertEquals("Simulated assertion failure", awaitedError)
            assertEquals("Simulated assertion failure", vm.notice.value)
            assertFalse("vm.busy must reset to false after AssertionError", vm.busy.value)

            // 3. Subsequent normal voice turn succeeds after Error recovery
            injectedError = null
            var recoveredReply = ""
            var normalDone = false

            scope.launch {
                val flow = vm.streamVoiceReply(
                    raw = "hello dost",
                    onFinalText = { recoveredReply = it },
                )
                flow?.toList()
                normalDone = true
            }

            waitUntil(label = "subsequent normal streamVoiceReply after error recovery") { normalDone }

            assertTrue("Expected normal reply after error recovery", recoveredReply.isNotBlank())
            assertFalse(vm.busy.value)
        } finally {
            baseField.set(app, originalBase)
            scope.cancel()
        }
    }
}
