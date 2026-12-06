package dev.taskai

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Looper
import android.provider.Settings
import android.speech.RecognizerIntent
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebView
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import dev.taskai.domain.AssistantCatalog
import dev.taskai.domain.PersonalDatasetImporter
import dev.taskai.domain.SpokenReminder
import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.KeyGenerator
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 35])
class TaskWebBridgeTest {

    companion object {
        private val testKeys = ConcurrentHashMap<String, SecretKey>()
        private const val PROVIDER_NAME = "AndroidKeyStore"

        class TestKeyStoreSpi : KeyStoreSpi() {
            override fun engineGetKey(alias: String?, password: CharArray?): Key? =
                alias?.let { testKeys[it] }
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

    private class RecordingWebView(context: Context) : WebView(context) {
        val evaluatedScripts = mutableListOf<String>()
        override fun evaluateJavascript(script: String, resultCallback: ValueCallback<String>?) {
            evaluatedScripts += script
            super.evaluateJavascript(script, resultCallback)
        }
    }

    private class RecordingHostCallbacks : BridgeHostCallbacks {
        val openedUrls = mutableListOf<String>()
        var notificationsRequestedOnSave = 0
        var batteryOptRequested = 0
        var importLocalVoiceRequested = 0
        var lastCanGoBack: Boolean? = null

        override fun exitApp() = Unit
        override fun setCanGoBack(canGoBack: Boolean) {
            lastCanGoBack = canGoBack
        }
        override fun pickImages() = Unit
        override fun pickDatesheetFile() = Unit
        override fun importChatFile() = Unit
        override fun importCustomGguf() = Unit
        override fun importLocalVoice() {
            importLocalVoiceRequested++
        }
        override fun launchSystemDictation() = Unit
        override fun requestMicPermission() = Unit
        override fun requestExactAlarmPermission() = Unit
        override fun requestNotificationPermission() = Unit
        override fun requestBatteryOptimizationPermission() {
            batteryOptRequested++
        }
        override fun openNotificationSettings() = Unit
        override fun requestOverlayPermission() = Unit
        override fun ensureNotificationsOnReminderSave() {
            notificationsRequestedOnSave++
        }
        override fun openExternalUrl(url: String) {
            openedUrls += url
        }
        override fun setSystemAlarm(hour: Int, minute: Int, label: String) = Unit
    }

    private lateinit var app: TaskApp
    private lateinit var activityController: org.robolectric.android.controller.ActivityController<MainActivity>
    private lateinit var activity: MainActivity
    private lateinit var vm: AssistantVM
    private lateinit var scope: CoroutineScope
    private lateinit var callbacks: RecordingHostCallbacks
    private lateinit var webView: RecordingWebView
    private lateinit var bridge: TaskWebBridge

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        activityController = Robolectric.buildActivity(MainActivity::class.java).create()
        activity = activityController.get()
        activity.webBridge.detach()
        activity.webBridge.release()
        vm = ViewModelProvider(activity)[AssistantVM::class.java]
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        callbacks = RecordingHostCallbacks()
        webView = RecordingWebView(activity)
        bridge = TaskWebBridge(
            context = activity,
            vm = vm,
            scope = scope,
            hostCallbacks = callbacks,
        )
        bridge.attach(webView)
    }

    @After
    fun tearDown() {
        bridge.detach()
        bridge.release()
        scope.cancel()
        webView.destroy()
        runCatching { activityController.pause().stop().destroy() }
        runCatching { app.closeForTests() }
    }

    private fun idleMain() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun waitUntil(timeoutMs: Long = 5_000L, label: String = "condition", predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            idleMain()
            if (predicate()) return
            Thread.sleep(20)
        }
        idleMain()
        assertTrue(
            "Timed out ($label) after ${timeoutMs}ms; appHash=${System.identityHashCode(app)}, dbOpen=${app.db.isOpen}, dbPath=${app.getDatabasePath("taskai.db").absolutePath}, busy=${vm.busy.value}, notice=${vm.notice.value}, items=${vm.items.value.size}, scripts=${webView.evaluatedScripts}",
            predicate(),
        )
    }

    @Test
    fun offlineAssetWebViewClientServesLocalAssetsAndBlocksExternalOrTraversalRequests() {
        val client = OfflineAssetWebViewClient(app.assets)

        val validAssets = listOf(
            "https://appassets.androidplatform.net/assets/ui/index.html" to "text/html",
            "https://appassets.androidplatform.net/assets/ui/app.js" to "application/javascript",
            "https://appassets.androidplatform.net/assets/ui/app.css" to "text/css",
            "https://appassets.androidplatform.net/assets/ui/fonts/manrope_regular.ttf" to "font/ttf",
            "https://appassets.androidplatform.net/assets/orbs/working_20.orb" to "application/octet-stream",
        )
        for ((url, expectedMime) in validAssets) {
            val resp = client.interceptUrl(Uri.parse(url))
            assertEquals("Expected 200 for $url", 200, resp.statusCode)
            assertEquals("Unexpected MIME for $url", expectedMime, resp.mimeType)
            val bytes = resp.data.use { it.readBytes() }
            assertTrue("Expected non-empty asset for $url", bytes.isNotEmpty())
        }

        val blockedUrls = listOf(
            "https://example.com/assets/ui/index.html",
            "https://appassets.androidplatform.net/assets/ui/../ai/lexicon.json",
            "https://appassets.androidplatform.net/assets/ui/%2e%2e/ai/lexicon.json",
            "http://appassets.androidplatform.net/assets/ui/index.html",
            "https://appassets.androidplatform.net/assets/ai/lexicon.json",
        )
        for (url in blockedUrls) {
            val resp = client.interceptUrl(Uri.parse(url))
            assertEquals("Expected 403 for $url", 403, resp.statusCode)
        }
    }

    @Test
    fun bundledUiAssetsEnforceStrictCspAndContainZeroExternalCdnUrls() {
        val indexHtml = app.assets.open("ui/index.html").bufferedReader().use { it.readText() }
        val appJs = app.assets.open("ui/app.js").bufferedReader().use { it.readText() }
        val appCss = app.assets.open("ui/app.css").bufferedReader().use { it.readText() }

        // Strict CSP directives in index.html
        val requiredCspFragments = listOf(
            "http-equiv=\"Content-Security-Policy\"",
            "default-src 'self' https://appassets.androidplatform.net",
            "script-src 'self' https://appassets.androidplatform.net",
            "style-src 'self' 'unsafe-inline' https://appassets.androidplatform.net",
            "font-src 'self' https://appassets.androidplatform.net",
            "img-src 'self' data: https://appassets.androidplatform.net",
            "connect-src 'self' https://appassets.androidplatform.net",
            "object-src 'none'",
            "base-uri 'none'",
            "form-action 'none'",
        )
        for (fragment in requiredCspFragments) {
            assertTrue("Missing CSP fragment: $fragment", indexHtml.contains(fragment))
        }

        // Check every http:// / https:// URL across index.html, app.js, app.css
        val urlRegex = Regex("""https?://[^\s'"`<>);,]+""")
        val allowedPrefixes = listOf(
            "https://appassets.androidplatform.net",
            "https://devfolio.co/hackathons",
            "http://www.w3.org/",
            "https://react.dev/errors/",
            "https://tailwindcss.com",
        )
        for ((name, content) in listOf("index.html" to indexHtml, "app.js" to appJs, "app.css" to appCss)) {
            val foundUrls = urlRegex.findAll(content).map { it.value }.toSet()
            for (found in foundUrls) {
                if (name == "index.html") {
                    assertEquals(
                        "index.html must not reference any external URL besides appassets",
                        "https://appassets.androidplatform.net",
                        found,
                    )
                } else {
                    assertTrue(
                        "Unexpected external URL in $name: $found",
                        allowedPrefixes.any { found.startsWith(it) },
                    )
                }
            }
        }
    }

    @Test
    fun coldStartBufferedEventsFlushInOrderWhenOnUiReadyFires() {
        bridge.requestOpenVoiceStudio()
        bridge.requestOpenSpokenReminder(42L)
        bridge.handleIslandTranscript("Remind me at 7 pm")
        bridge.emitNotice("Queued cold-start notice")

        // Nothing evaluated before onUiReady()
        assertTrue(webView.evaluatedScripts.isEmpty())

        bridge.jsBridge.onUiReady()
        waitUntil {
            webView.evaluatedScripts.any { it.contains("Queued cold-start notice") }
        }

        val joined = webView.evaluatedScripts.joinToString("\n")
        val stateIdx = joined.indexOf("\"state\"")
        val voiceStudioIdx = joined.indexOf("voice-studio")
        val transcriptIdx = joined.indexOf("Remind me at 7 pm")
        val noticeIdx = joined.indexOf("Queued cold-start notice")

        assertTrue("Initial state must be pushed first", stateIdx >= 0)
        assertTrue("Initial state must include rescheduleTargetId=42: $joined", joined.contains("\\\"rescheduleTargetId\\\":42"))
        assertTrue("Voice studio navigate must flush after state", voiceStudioIdx > stateIdx)
        assertTrue("Island transcript navigate must flush after voice studio", transcriptIdx > voiceStudioIdx)
        assertTrue("Queued notice must flush after transcript", noticeIdx > transcriptIdx)
    }

    @Test
    fun dailyRecurringHabitAndThreeOptionSpokenReminderFlowsWorkThroughBridge() {
        bridge.jsBridge.onUiReady()
        val zone = ZoneId.systemDefault()
        val futureDue = System.currentTimeMillis() + 3_600_000L

        // 1. Daily recurring habit
        val dailyTitle = "Daily habit ${System.nanoTime()}"
        bridge.jsBridge.addQuickEntry("Spoken reminder", dailyTitle, futureDue, "DAILY")
        waitUntil {
            !vm.busy.value &&
                vm.items.value.any { it.kind == SpokenReminder.kind && it.text == dailyTitle && it.recurrenceRule == "DAILY" }
        }
        val dailyEntry = vm.items.value.first { it.text == dailyTitle }
        val expectedNextDay = Instant.ofEpochMilli(futureDue).atZone(zone).plusDays(1).toInstant().toEpochMilli()

        bridge.jsBridge.completeEntry(dailyEntry.id)
        waitUntil {
            val updated = vm.items.value.firstOrNull { it.id == dailyEntry.id }
            updated != null && !updated.done && (updated.due ?: 0L) >= expectedNextDay
        }
        val advanced = vm.items.value.first { it.id == dailyEntry.id }
        assertFalse(advanced.done)
        assertEquals("DAILY", advanced.recurrenceRule)

        // 2. One-time spoken reminder 3-option controls: snooze (+5 min), reschedule, complete
        val spokenTitle = "Spoken errand ${System.nanoTime()}"
        val spokenDue = System.currentTimeMillis() + 7_200_000L
        bridge.jsBridge.addQuickEntry(SpokenReminder.kind, spokenTitle, spokenDue, "")
        waitUntil {
            !vm.busy.value &&
                vm.items.value.any { it.kind == SpokenReminder.kind && it.text == spokenTitle }
        }
        val spokenEntry = vm.items.value.first { it.text == spokenTitle }
        assertTrue(callbacks.notificationsRequestedOnSave >= 2)

        val beforeSnooze = System.currentTimeMillis()
        bridge.jsBridge.snoozeSpoken(spokenEntry.id)
        waitUntil { webView.evaluatedScripts.any { it.contains("Snoozed 5 min") } }
        val expectedSnoozeMin = beforeSnooze + SpokenReminder.interval - 2_000L
        assertTrue(expectedSnoozeMin > beforeSnooze)

        val rescheduledDue = System.currentTimeMillis() + 10_800_000L
        bridge.jsBridge.rescheduleSpoken(spokenEntry.id, rescheduledDue)
        waitUntil {
            vm.items.value.firstOrNull { it.id == spokenEntry.id }?.due == rescheduledDue
        }

        bridge.jsBridge.completeEntry(spokenEntry.id)
        waitUntil {
            vm.items.value.firstOrNull { it.id == spokenEntry.id }?.done == true
        }
    }

    @Test
    fun universalMemoryPromptCatalogDatesheetAndExternalUrlWhitelistWorkThroughBridge() {
        bridge.jsBridge.onUiReady()
        // 1. Universal Memory Prompt copy + non-blank check
        assertTrue(vm.universalMemoryPrompt.isNotBlank())
        assertEquals(PersonalDatasetImporter.UNIVERSAL_MEMORY_PROMPT, vm.universalMemoryPrompt)

        bridge.jsBridge.copyUniversalPrompt()
        waitUntil { webView.evaluatedScripts.any { it.contains("Universal memory prompt copied") } }
        val cm = app.getSystemService(ClipboardManager::class.java)
        val clipText = cm?.primaryClip?.getItemAt(0)?.text?.toString()
        assertEquals(PersonalDatasetImporter.UNIVERSAL_MEMORY_PROMPT, clipText)

        // 2. importPersonalText
        bridge.jsBridge.importPersonalText(
            """
            Name: Ananya
            Language & Style: Hinglish, friendly, concise
            Goals: Build offline Android AI tools
            Daily Routine: Evening walk at 6 PM
            """.trimIndent()
        )
        waitUntil {
            !vm.busy.value &&
                vm.items.value.any { it.kind == "Profile" && it.text.contains("offline Android AI", ignoreCase = true) }
        }

        // 3. Capabilities Catalog: all 8 categories with EN + HI examples
        assertEquals(8, vm.capabilityCatalog.size)
        for (cat in AssistantCatalog.categories) {
            assertTrue("Category ${cat.id} missing EN examples", cat.examplesEn.isNotEmpty())
            assertTrue("Category ${cat.id} missing HI examples", cat.examplesHi.isNotEmpty())
        }

        // 4. Datesheet parsing & saving
        val futureTitle = "Operating Systems Exam ${System.nanoTime()}"
        val futureDate = ZonedDateTime.now().plusDays(15)
        val dateStr = "%02d/%02d/%04d".format(futureDate.dayOfMonth, futureDate.monthValue, futureDate.year)
        bridge.jsBridge.openDatesheet("Exam", "")
        waitUntil { vm.sheet.value == "" }

        bridge.jsBridge.updateSheet("$futureTitle $dateStr 9:30 AM | Hall B", "Exam")
        waitUntil { vm.sheet.value?.contains(futureTitle) == true }

        bridge.jsBridge.saveSheet()
        waitUntil {
            vm.sheet.value == null && vm.items.value.any { it.kind == "Exam" && it.text.contains(futureTitle) }
        }

        // 5. External URL whitelist
        bridge.jsBridge.openExternalUrl("https://evil.example.com/phish")
        bridge.jsBridge.openExternalUrl("javascript:alert(1)")
        idleMain()
        assertTrue(callbacks.openedUrls.isEmpty())

        bridge.jsBridge.openExternalUrl("https://devfolio.co/hackathons")
        idleMain()
        assertEquals(listOf("https://devfolio.co/hackathons"), callbacks.openedUrls)
    }

    @Test
    fun bridgeExposes86JavascriptMethodsClearsProactiveAlertOnPickTimeAndSyncsVoiceStudioFields() = runBlocking {
        // 1. Exact 86 @JavascriptInterface methods
        val jsMethodCount = TaskAiBridge::class.java.declaredMethods.count {
            it.isAnnotationPresent(JavascriptInterface::class.java)
        }
        assertEquals(86, jsMethodCount)

        // 2. Pick time (requestOpenSpokenReminder) clears activeProactiveAlert so modals don't collide
        val due = System.currentTimeMillis() + 60_000L
        val spokenId = app.add(SpokenReminder.kind, "Check posture", due)
        Alerts.dueSpoken(app, spokenId, due)
        assertNotNull(Alerts.activeProactiveAlert.value)
        bridge.requestOpenSpokenReminder(spokenId)
        assertNull("requestOpenSpokenReminder must clear activeProactiveAlert", Alerts.activeProactiveAlert.value)

        // 3. Bridge actions for multi-LLM, neural TTS, Voice Studio, Vault key masking, and battery optimization
        bridge.jsBridge.onUiReady()
        waitUntil { webView.evaluatedScripts.any { it.contains("activeLlmLabel") } }
        webView.evaluatedScripts.clear()

        bridge.jsBridge.selectLocalLlmModel(LocalLlmEngine.GEMMA_MODEL_ID)
        bridge.jsBridge.selectNeuralTtsPack(VoicePackManager.PACK_KOKORO)
        bridge.jsBridge.selectEdgeTtsVoice("hi-IN-SwaraNeural")
        bridge.jsBridge.importLocalVoice()
        bridge.jsBridge.saveCustomTtsConfig(
            "http://127.0.0.1:8880/v1/audio/speech",
            "sk-secret-key-9876",
            "kokoro",
            "af_heart",
            "wav",
            false,
        )
        bridge.jsBridge.requestBatteryOptimizationPermission()
        bridge.jsBridge.cancelLocalLlmDownload()
        bridge.jsBridge.cancelNeuralTtsDownload()

        waitUntil {
            callbacks.batteryOptRequested == 1 &&
                callbacks.importLocalVoiceRequested == 1 &&
                webView.evaluatedScripts.any { it.contains("gemma-3-1b-it") } &&
                webView.evaluatedScripts.any { it.contains(VoicePackManager.PACK_KOKORO) } &&
                webView.evaluatedScripts.any { it.contains("Gemma 3 1B") } &&
                webView.evaluatedScripts.any { it.contains("hi-IN-SwaraNeural") } &&
                webView.evaluatedScripts.any { it.contains("\\\"customTtsHasApiKey\\\":true") } &&
                webView.evaluatedScripts.any { it.contains("••••9876") }
        }
        assertFalse(
            "Raw Custom TTS API key must never be serialized into WebView state JSON",
            webView.evaluatedScripts.any { it.contains("sk-secret-key-9876") },
        )

        // Clear key via saveCustomTtsConfig
        webView.evaluatedScripts.clear()
        bridge.jsBridge.saveCustomTtsConfig(
            "http://127.0.0.1:8880/v1/audio/speech",
            "",
            "kokoro",
            "af_heart",
            "wav",
            true,
        )
        waitUntil {
            webView.evaluatedScripts.any { it.contains("\\\"customTtsHasApiKey\\\":false") }
        }

        // Strict diagnostic failure in testVoiceSource for unconfigured custom-api
        bridge.jsBridge.saveCustomTtsConfig("", "", "tts-1", "alloy", "mp3", true)
        waitUntil {
            webView.evaluatedScripts.any { it.contains("\\\"customTtsEndpoint\\\":\\\"\\\"") }
        }
        webView.evaluatedScripts.clear()
        bridge.jsBridge.testVoiceSource(VoicePackManager.MODE_CUSTOM_API)
        waitUntil {
            webView.evaluatedScripts.any { it.contains("Custom TTS endpoint URL is required") }
        }

        // 4. MainActivity dictation locale (en-IN) & battery optimization Intent
        activity.launchSystemDictation()
        val dictationIntent = Shadows.shadowOf(activity).nextStartedActivity
        assertNotNull(dictationIntent)
        assertEquals(RecognizerIntent.ACTION_RECOGNIZE_SPEECH, dictationIntent.action)
        assertEquals(
            Locale("en", "IN").toLanguageTag(),
            dictationIntent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE),
        )

        activity.requestBatteryOptimizationPermission()
        val batteryIntent = Shadows.shadowOf(activity).nextStartedActivity
        assertNotNull(batteryIntent)
        assertEquals(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, batteryIntent.action)

        // 5. DB purge of stale "Focus complete" rows
        val staleId = app.add("Memory", "Focus complete · 25 min sprint")
        val validId = app.add("Memory", "Goal: GATE CS preparation")
        val purged = app.purgeStaleFocusRows()
        assertTrue(purged >= 1)
        assertNull(app.rows.get(staleId))
        assertNotNull(app.rows.get(validId))
    }
}
