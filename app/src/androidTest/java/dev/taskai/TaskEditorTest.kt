package dev.taskai

import android.webkit.WebSettings
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TaskEditorTest {
    @get:Rule
    val activityRule = ActivityScenarioRule(MainActivity::class.java)

    @Test
    fun webViewHostLaunchesAndSavesDatesheetDeadlineThroughBridge() {
        val title = "Practical revision " + System.nanoTime()
        val futureDate = ZonedDateTime.now().plusDays(14)
        val dateStr = "%02d/%02d/%04d".format(futureDate.dayOfMonth, futureDate.monthValue, futureDate.year)

        activityRule.scenario.onActivity { activity ->
            assertTrue(activity.webView.webViewClient is OfflineAssetWebViewClient)
            assertTrue(activity.webView.settings.javaScriptEnabled)
            assertFalse(activity.webView.settings.domStorageEnabled)
            assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, activity.webView.settings.mixedContentMode)

            activity.webBridge.jsBridge.openDatesheet("Exam", "$title $dateStr")
            activity.webBridge.jsBridge.saveSheet()
        }

        val deadline = System.currentTimeMillis() + 5_000L
        var saved = false
        while (System.currentTimeMillis() < deadline && !saved) {
            activityRule.scenario.onActivity { activity ->
                saved = activity.vm.items.value.any { it.kind == "Exam" && it.text.contains(title) }
            }
            if (!saved) Thread.sleep(50)
        }
        assertTrue("Expected datesheet item '$title' to be saved via TaskAiBridge", saved)
    }
}
