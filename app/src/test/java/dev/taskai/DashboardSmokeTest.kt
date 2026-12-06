package dev.taskai

import android.os.Looper
import android.webkit.WebSettings
import androidx.test.core.app.ActivityScenario
import dev.taskai.domain.AssistantCatalog
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 35], qualifiers = "w393dp-h873dp")
class DashboardSmokeTest {

    private fun idleMainLooper() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun waitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            idleMainLooper()
            if (predicate()) return
            Thread.sleep(20)
        }
        idleMainLooper()
        assertTrue("Condition timed out after ${timeoutMs}ms", predicate())
    }

    @Test
    fun mainActivityHostsHardenedWebViewAndTaskAi2Invariants() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                idleMainLooper()

                // 1. WebView host + TaskWebBridge attached cleanly
                assertNotNull(activity.webView)
                assertNotNull(activity.webBridge)
                assertTrue(activity.webView.webViewClient is OfflineAssetWebViewClient)
                assertEquals(
                    OfflineAssetWebViewClient.ENTRY_URL,
                    Shadows.shadowOf(activity.webView).lastLoadedUrl,
                )

                // 1b. Default OrbStyle is Listening across AssistantVM & ThinkingOrbs
                assertEquals(OrbStyle.Listening, activity.vm.orbStyle.value)

                // 2. Hardened WebView settings
                val settings = activity.webView.settings
                assertTrue("javaScriptEnabled must be true", settings.javaScriptEnabled)
                assertFalse("domStorageEnabled must be false", settings.domStorageEnabled)
                assertFalse("allowFileAccess must be false", settings.allowFileAccess)
                assertFalse("allowContentAccess must be false", settings.allowContentAccess)
                assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, settings.mixedContentMode)

                // 3. Light/Dark theme switching via TaskAiBridge
                activity.webBridge.jsBridge.setNight(true)
            }

            scenario.onActivity { activity ->
                waitUntil { activity.vm.night.value }
                activity.webBridge.jsBridge.setNight(false)
            }

            scenario.onActivity { activity ->
                waitUntil { !activity.vm.night.value }

                // 4. All 9 OrbStyle selections via TaskAiBridge
                for (style in OrbStyle.entries) {
                    activity.webBridge.jsBridge.setOrbStyle(style.name)
                    waitUntil { activity.vm.orbStyle.value == style }
                }

                // 5. WebAppState snapshot serialization
                val snapshot = WebUiStateMapper.buildAppStateJson(
                    context = activity,
                    night = activity.vm.night.value,
                    orbStyle = activity.vm.orbStyle.value,
                    busy = activity.vm.busy.value,
                    items = activity.vm.items.value,
                    latestMood = activity.vm.latestMood.value,
                    latestSentPromptId = activity.vm.latestSentPrompt.value,
                    outgoingPrompt = activity.vm.outgoingPrompt.value,
                    guardianStats = GuardianManager.stats.value,
                    localStyle = activity.vm.localStyle.value,
                    styleLearning = activity.vm.styleLearning.value,
                    universalMemoryPrompt = activity.vm.universalMemoryPrompt,
                    capabilityCatalog = activity.vm.capabilityCatalog,
                    selectedPhotoThumbnails = emptyList(),
                    proposal = activity.vm.proposal.value,
                    sheetRaw = activity.vm.sheet.value,
                    sheetKind = activity.vm.sheetKind.value,
                    activeProactiveAlert = Alerts.activeProactiveAlert.value,
                    rescheduleTargetId = null,
                    exactAlarmNeeded = Alerts.exactAlarmPromptNeeded.value,
                    readingMessageId = null,
                    islandActive = VoiceIslandService.active.value,
                    islandStatus = VoiceIslandService.status.value,
                    whisperDownloading = false,
                    whisperProgress = 0,
                    llmDownloading = false,
                    llmProgress = 0,
                    llmStatus = "",
                    reminderPlaybackResult = ReminderSpeechService.lastResult.value,
                )

                assertEquals(OrbStyle.entries.size, snapshot.getJSONArray("allOrbStyles").length())
                assertEquals(OrbStyle.Shaping.name, snapshot.getString("orbStyle"))
                assertFalse(snapshot.getBoolean("night"))
                assertTrue(snapshot.getString("universalMemoryPrompt").isNotBlank())
                assertEquals(AssistantCatalog.categories.size, snapshot.getJSONArray("capabilityCatalog").length())

                val settingsJson = snapshot.getJSONObject("settings")
                assertTrue(settingsJson.has("batteryOptimizationUnrestricted"))
                assertEquals("qwen3-0.6b", settingsJson.getString("selectedLlmModelId"))
                assertEquals(5, settingsJson.getJSONArray("llmModels").length())
                assertEquals("auto", settingsJson.getString("selectedNeuralTtsId"))
                assertEquals(3, settingsJson.getJSONArray("neuralTtsPacks").length())
                assertEquals(
                    VoicePackManager.PACK_SUPERTONIC,
                    settingsJson.getJSONArray("neuralTtsPacks").getJSONObject(0).getString("id"),
                )
                assertTrue(settingsJson.has("edgeTtsVoice"))
                assertTrue(settingsJson.getJSONArray("edgeTtsVoices").length() >= 8)
                assertTrue(settingsJson.has("customTtsEndpoint"))
                assertTrue(settingsJson.has("customTtsHasApiKey"))

                val voiceJson = WebUiStateMapper.buildVoiceStateJson(
                    VoiceUiState(
                        llmReady = true,
                        activeLlmLabel = "Qwen3 1.7B",
                        activeTtsLabel = "Supertonic",
                    )
                )
                assertEquals("Qwen3 1.7B", voiceJson.getString("activeLlmLabel"))
                assertEquals("Supertonic", voiceJson.getString("activeTtsLabel"))

                // 6. Permanent removal of Focus Mode, Cloud Gemini & legacy constants
                assertTrue(runCatching { Class.forName("dev.taskai.FocusGuardianSheet") }.isFailure)
                assertTrue(runCatching { Class.forName("dev.taskai.domain.FocusGuardianPolicy") }.isFailure)
                val islandFields = IslandAppearance::class.java.declaredFields.map { it.name }.toSet()
                assertFalse("ANSWER_CLOUD" in islandFields)
                assertFalse("CLOUD_INPUT" in islandFields)

                val catalogText = snapshot.getJSONArray("capabilityCatalog").toString()
                assertFalse(catalogText.contains("Focus Loop", ignoreCase = true))
                assertFalse(catalogText.contains("Focus Guardian", ignoreCase = true))
                assertFalse(catalogText.contains("Add Gemini key", ignoreCase = true))

                val assets = activity.assets
                val uiFiles = listOf("ui/index.html", "ui/app.js", "ui/app.css")
                val combinedUi = uiFiles.joinToString("\n") { path ->
                    assets.open(path).bufferedReader().use { it.readText() }
                }
                assertFalse(combinedUi.contains("FocusGuardian", ignoreCase = true))
                assertFalse(combinedUi.contains("Focus Loop", ignoreCase = true))
                assertFalse(combinedUi.contains("Add Gemini key", ignoreCase = true))
                assertFalse(combinedUi.contains("generativelanguage", ignoreCase = true))

                // Voice in Silent Mode + Coming Soon preserved in UI bundle
                val appJs = assets.open("ui/app.js").bufferedReader().use { it.readText() }
                assertTrue(appJs.contains("Voice in Silent Mode"))
                assertTrue(appJs.contains("Coming Soon"))
            }
        }
        runCatching {
            androidx.test.core.app.ApplicationProvider.getApplicationContext<TaskApp>().closeForTests()
        }
    }
}
