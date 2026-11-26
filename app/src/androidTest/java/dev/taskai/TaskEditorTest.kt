package dev.taskai

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TaskEditorTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun saveTaskFromHomeAndReadItBack() {
        val title = "Practical revision " + System.nanoTime()
        ui.onNodeWithText("＋  Add datesheet or deadline").performClick()
        ui.onNodeWithText("Dates and details").performTextInput(title + " 12/12/2099")
        ui.onNodeWithText("Save 1").performClick()
        
        ui.waitUntil(5000) {
            ui.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
