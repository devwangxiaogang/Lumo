package com.yuguang.lumo

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yuguang.lumo.data.PhotoLine
import com.yuguang.lumo.domain.model.FaceDirection
import com.yuguang.lumo.domain.model.FaceTurn
import com.yuguang.lumo.ui.meeting.MeetingNotesDialog
import com.yuguang.lumo.ui.theme.AiTheme
import com.yuguang.lumo.ui.translate.FaceToFaceStage
import com.yuguang.lumo.ui.translate.LiveSelection
import com.yuguang.lumo.ui.translate.LiveSelectionDialog
import com.yuguang.lumo.ui.translate.PhotoSelectionDialog
import com.yuguang.lumo.ui.translate.TranslateUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** All fixtures are synthetic. No live interpreter, recording, disk, model or clipboard writes. */
@RunWith(AndroidJUnit4::class)
class MeetingInteractionTest {
    @get:Rule val compose = createComposeRule()
    private fun text(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)
    private fun await(tag: String) {
        compose.waitUntil(timeoutMillis = 8_000) {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
    }

    @Test fun facingControlsOnlyAffectPresentation() {
        val turns = listOf(
            FaceTurn(FaceDirection.ME, "寄存行李", "Leave my bags", "zh", "en", 1),
            FaceTurn(FaceDirection.OTHER, "Welcome", "欢迎", "en", "zh", 2),
        )
        compose.setContent {
            AiTheme {
                var flipped by rememberSaveable { mutableStateOf(true) }
                var large by rememberSaveable { mutableStateOf(false) }
                FaceToFaceStage(
                    state = TranslateUiState(faceTurns = turns),
                    onStart = { error("Unexpected recording") }, onStop = {}, onSwap = { error("Changed direction") },
                    onToggleLock = {}, onSpeak = { error("Unexpected playback") }, onCopy = {}, onClear = {},
                    upperFlipped = flipped, largeText = large, onFlip = { flipped = !flipped },
                    onTextSize = { large = !large }, modifier = Modifier.fillMaxSize(),
                )
            }
        }
        await("faceFlip")
        compose.onNodeWithTag("faceFlip").assertIsSelected().performClick().assertIsNotSelected()
        compose.onNode(hasText("Leave my bags") and hasAnyAncestor(hasTestTag("faceGuest"))).assertExists()
        compose.onNode(hasText("欢迎") and hasAnyAncestor(hasTestTag("faceOwner"))).assertExists()
        compose.onNodeWithTag("faceTextSize").performClick().assertIsSelected()
        compose.onNodeWithText("寄存行李").assertDoesNotExist()
        compose.onNodeWithText("Welcome").assertDoesNotExist()
        compose.onNodeWithTag("faceTextSize").performClick()
        compose.onNodeWithText("寄存行李").assertExists()
    }

    @Test fun liveReplyDoesNotSelectOtherSentencesForMe() {
        val selected = LiveSelection.latest("older\none\ntwo\nthree", "en")!!
        var accepted = ""
        compose.setContent {
            AiTheme { LiveSelectionDialog(selected, onApply = { accepted = selected.source(it) }, onDismiss = {}) }
        }
        await("liveFinal1")
        compose.onNodeWithText("older").assertDoesNotExist()
        compose.onNodeWithText(text(R.string.assist_title)).assertIsNotEnabled()
        compose.onNodeWithTag("liveFinal1").performClick()
        compose.onNodeWithText(text(R.string.assist_title)).assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals("two", accepted) }
    }

    @Test fun photoIntentIsExplicitAndEditable() {
        var intent = ""
        compose.setContent {
            AiTheme {
                PhotoSelectionDialog(
                    PhotoLine("Vegetable curry", "蔬菜咖喱"), onCopy = {},
                    onReply = { intent = it }, onDismiss = {},
                )
            }
        }
        await("photoAskIngredients")
        compose.runOnIdle { assertEquals("", intent) }
        compose.onNodeWithTag("photoAskIngredients").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(text(R.string.meeting_photo_ingredients_intent), intent) }
        compose.onNodeWithTag("photoAskRoute").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(text(R.string.meeting_photo_route_intent), intent) }
    }

    @Test fun mapOpensExactSourceAndRetainsOtherLines() {
        val original = "已确认周五演示。\n请发送明细。\n是否需要回复？"
        compose.setContent { AiTheme { MeetingNotesDialog(original) {} } }
        await("meetingTab1")
        compose.onNodeWithTag("meetingTab1").performClick()
        await("meetingNode10")
        compose.onNodeWithTag("meetingNode10").performScrollTo().performClick()
        await("meetingSource1")
        compose.onNodeWithTag("meetingSource1").assertIsDisplayed()
        compose.onNodeWithText("已确认周五演示。").assertExists()
        compose.onNodeWithText("请发送明细。").assertExists()
    }
}
