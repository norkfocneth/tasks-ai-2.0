package dev.taskai

import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@Config(sdk = [34, 35], qualifiers = "w393dp-h873dp")
class DashboardSmokeTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test
    fun dashboardOpensModelSettingsAndOfflineUi() {
        ui.onNodeWithText("Aaj ka Brief").assertIsDisplayed()
        ui.onAllNodesWithText("Arnav", substring = true, ignoreCase = true).assertCountEquals(0)
        System.getenv("TASKAI_HOME_PREVIEW")?.let { output ->
            java.io.File(output).outputStream().use { stream ->
                ui.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream)
            }
        }
        ui.onAllNodesWithText("Chat").onFirst().assertIsDisplayed()
        ui.onAllNodesWithText("Memory").onFirst().assertIsDisplayed()
        ui.onNodeWithContentDescription("Live voice conversation").assertIsDisplayed()

        ui.onNodeWithContentDescription("Switch to night theme").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithContentDescription("Switch to light theme").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("Switch to light theme").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithContentDescription("Switch to night theme").fetchSemanticsNodes().isNotEmpty() }

        ui.onNodeWithContentDescription("Menu").performClick()
        ui.onNodeWithText("Offline voice, reminders and appearance").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("Spoken reminders").fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodesWithText("Add Gemini key").assertCountEquals(0)
        ui.onAllNodesWithText("Focus Loop").assertCountEquals(0)
        ui.onNodeWithText("Voice in Silent Mode").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Coming Soon").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Working ▾").performScrollTo().performClick()
        ui.onNodeWithText("Weaving").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("Weaving ▾").fetchSemanticsNodes().isNotEmpty() }

        ui.onAllNodesWithText("Memory").onLast().performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("To get the prompt, click here").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("To get the prompt, click here").assertIsDisplayed()

        ui.onNodeWithText("Island").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("Voice Studio").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Voice in Silent Mode").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Coming Soon").performScrollTo().assertIsDisplayed()

        ui.onNodeWithText("Home").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("Aaj ka Brief").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Aaj ka Brief").assertIsDisplayed()
    }
}
