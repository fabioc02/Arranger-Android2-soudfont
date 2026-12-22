package com.example

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.ui.arranger.NordReaderTabScreen
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(instrumentedPackages = ["androidx.loader.content"])
class ArrangerStudioScreenTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun testRhythmCreatorRenders() {
        composeTestRule.setContent {
            MidiRhythmCreatorDialog(visible = true, onDismiss = {})
        }
        
        composeTestRule.onNodeWithText("REC").assertIsDisplayed()
        assertEquals(0, composeTestRule.onAllNodesWithText("🎛️ Synth", substring = true).fetchSemanticsNodes().size)
    }

    @Test
    fun testNordReaderTabRendersWithoutSynthSf2() {
        composeTestRule.setContent {
            NordReaderTabScreen()
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("🎹 Leitor Nord Stage 4").assertIsDisplayed()
        composeTestRule.onNodeWithTag("nord_stage_reader_panel").assertIsDisplayed()
        composeTestRule.onNodeWithTag("nord_channel_chip_0").assertIsDisplayed()
        assertEquals(0, composeTestRule.onAllNodesWithText("Sintetizador & Efeitos SF2", substring = true).fetchSemanticsNodes().size)
        assertEquals(0, composeTestRule.onAllNodesWithText("BYPASS (SF2)", substring = true).fetchSemanticsNodes().size)
    }
}
