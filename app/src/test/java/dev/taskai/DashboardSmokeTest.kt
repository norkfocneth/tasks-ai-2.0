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
@Config(sdk = [34], qualifiers = "w393dp-h873dp")
class DashboardSmokeTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun dashboardOpensModelSettings() {
        ui.onNodeWithText("Aaj ka Brief").assertIsDisplayed()
        System.getenv("TASKAI_HOME_PREVIEW")?.let { output ->
            java.io.File(output).outputStream().use { stream ->
                ui.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG,100,stream)
            }
        }
        ui.onAllNodesWithText("Chat").onFirst().assertIsDisplayed()
        ui.onAllNodesWithText("Memory").onFirst().assertIsDisplayed()
        ui.onNodeWithContentDescription("Dictate message").assertIsDisplayed()
        ui.onNodeWithContentDescription("Switch to night theme").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithContentDescription("Switch to light theme").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("Switch to light theme").performClick()
        ui.onNodeWithContentDescription("Menu").performClick()
        ui.onNodeWithText("Gemini, voice and appearance").performClick()
        ui.onNodeWithText("Add Gemini key").assertIsDisplayed()
        ui.onNodeWithText("Working ▾").performClick()
        ui.onNodeWithText("Weaving").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("Weaving ▾").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Home").performClick()
        ui.onNodeWithText("Aaj ka Brief").assertIsDisplayed()
    }
}
