package com.example

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.example.ui.validation.ExternalMidiControlPanel

@RunWith(AndroidJUnit4::class)
class ExtMidiTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun testExtMidiPanel() {
        composeTestRule.setContent {
            ExternalMidiControlPanel(onOpenRhythmCreator = {})
        }
        composeTestRule.waitForIdle()
        assertEquals(0, composeTestRule.onAllNodesWithText("Left Hold", substring = true).fetchSemanticsNodes().size)
        assertEquals(0, composeTestRule.onAllNodesWithText("Oitava:", substring = true).fetchSemanticsNodes().size)
        assertEquals(0, composeTestRule.onAllNodesWithText("Transp:", substring = true).fetchSemanticsNodes().size)
    }
}
