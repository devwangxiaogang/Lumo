package com.yuguang.lumo

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yuguang.lumo.R
import com.yuguang.lumo.ui.theme.AiTheme
import com.yuguang.lumo.ui.translate.KeepInterpreterAwake
import com.yuguang.lumo.ui.translate.LiveMonitor
import com.yuguang.lumo.ui.translate.LivePhase
import com.yuguang.lumo.ui.translate.LiveStage
import com.yuguang.lumo.ui.translate.TranslateTab
import com.yuguang.lumo.ui.translate.TranslateUiState
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Static UI fixtures. None of these cases may start capture, call a model or use real history. */
@RunWith(AndroidJUnit4::class)
class LiveStageTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private var state by mutableStateOf(TranslateUiState(tab = TranslateTab.Live))
    private var toggles = 0
    private var picks = 0

    private fun show(height: Int = 530) {
        compose.setContent {
            AiTheme {
                Box(Modifier.fillMaxWidth().height(height.dp)) {
                    LiveStage(
                        state, emptyList(), onPickSource = {}, onPickTarget = {}, onPickVoice = {},
                        onPickReply = { picks++ }, onStopAudio = {}, onSwap = {}, onToggle = { toggles++ },
                        onCaptionsOnly = { state = state.copy(liveMonitor = state.liveMonitor.copy(captionsOnly = it)) },
                        onContinuous = { state = state.copy(liveMonitor = state.liveMonitor.copy(continuous = it)) },
                        onCopy = {}, onSpeak = {}, onSpeakRecord = {}, onOpenRecord = {},
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        await("liveMainButton")
    }

    private fun await(tag: String) {
        compose.waitUntil(timeoutMillis = 8_000L) {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes(atLeastOneRootRequired = false)
                .singleOrNull()?.boundsInRoot?.isEmpty == false
        }
    }

    private fun listening(count: Int) = TranslateUiState(
        tab = TranslateTab.Live,
        livePhase = LivePhase.Listening,
        liveMonitor = LiveMonitor(micReady = true, waitingForSpeech = false, inputLevel = 59),
        sourceCaption = (1..count).joinToString("\n") { "source $it" },
        targetCaption = (1..count).joinToString("\n") { "translation $it" },
    )

    @Test fun connectingPreRollAndRecoveryNeverShowFalseListening() {
        state = state.copy(livePhase = LivePhase.Connecting)
        show()
        compose.onNodeWithText(context.getString(R.string.hearing)).assertDoesNotExist()
        compose.onNodeWithTag("liveMeter", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.ux_live_wait_connection)).assertIsDisplayed()
        compose.runOnIdle { state = state.copy(liveMonitor = LiveMonitor(micReady = true, inputLevel = 30)) }
        compose.onNodeWithText(context.getString(R.string.ux_live_connect_buffer)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.hearing)).assertDoesNotExist()
        compose.runOnIdle { state = listening(1) }
        compose.onNodeWithText(context.getString(R.string.hearing)).assertIsDisplayed()
        compose.onNodeWithTag("liveMeter", useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle { state = state.copy(liveMonitor = state.liveMonitor.copy(reconnecting = true, retry = 2)) }
        compose.onNodeWithText(context.getString(R.string.ux_live_reconnect_num, 2)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.hearing)).assertDoesNotExist()
        compose.onNodeWithTag("liveMainButton").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, toggles) }
    }

    @Test fun continuingRequiresConfirmationAndDoesNotStartTheMic() {
        show()
        compose.onNodeWithTag("liveContinuous").assertDoesNotExist()
        compose.runOnIdle { state = state.copy(liveMonitor = LiveMonitor(managed = true)) }
        compose.onNodeWithTag("liveContinuous").performScrollTo().performClick()
        await("liveConfirmContinuous")
        compose.runOnIdle { assertFalse(state.liveMonitor.continuous) }
        compose.onNodeWithText(context.getString(R.string.cancel)).performClick()
        compose.runOnIdle { assertFalse(state.liveMonitor.continuous) }
        compose.onNodeWithTag("liveContinuous").performScrollTo().performClick()
        compose.onNodeWithTag("liveConfirmContinuous").performClick()
        compose.runOnIdle {
            assertEquals(0, toggles)
            assertTrue(state.liveMonitor.continuous)
        }
        compose.onNodeWithTag("liveContinuous").performClick()
        compose.runOnIdle { assertFalse(state.liveMonitor.continuous) }
    }

    @Test fun captionsSwitchWorksBeforeAndDuringCaptureAndRenewalAlwaysHasStop() {
        show(height = 245)
        compose.onNodeWithTag("liveOnly").performScrollTo().performClick()
        compose.runOnIdle {
            assertTrue(state.liveMonitor.captionsOnly)
            state = listening(1).copy(liveMonitor = state.liveMonitor.copy(managed = true, continuous = true, renewing = true))
        }
        compose.onNodeWithText(context.getString(R.string.ux_live_renewing)).assertIsDisplayed()
        compose.onNodeWithTag("liveAudioToggle").performClick()
        compose.runOnIdle { assertFalse(state.liveMonitor.captionsOnly) }
        compose.onNodeWithTag("liveMainButton").assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, toggles) }
    }

    @Test fun originalAndTranslationAppearInTheirOwnPanelsEvenAtDifferentRates() {
        state = listening(1).copy(
            sourceCaption = "source 1\nsource 2",
            targetCaption = "translation 1",
            targetPartial = "pending...",
        )
        show()
        await("liveSourceLine1")
        compose.onNode(hasText("source 2") and hasAnyAncestor(hasTestTag("liveSource"))).assertExists()
        compose.onNode(hasText("translation 1") and hasAnyAncestor(hasTestTag("liveTarget"))).assertExists()
        compose.onNodeWithTag("liveTargetPartial").assertIsDisplayed()
        compose.onNodeWithTag("livePick").performClick()
        compose.runOnIdle { assertEquals(1, picks) }
    }

    @Test fun readingTranslationDoesNotJumpAndSourceKeepsFollowing() {
        state = listening(45)
        show()
        await("liveTargetLine44")
        compose.onNodeWithTag("liveTarget").performTouchInput { swipeDown() }
        await("liveTargetLatest")
        compose.runOnIdle { state = listening(46) }
        await("liveSourceLine45")
        compose.onNodeWithTag("liveSourceLine45").assertIsDisplayed()
        compose.onNodeWithTag("liveTargetLatest").assertIsDisplayed().performClick()
        await("liveTargetLine45")
        compose.onNodeWithTag("liveTargetLine45").assertIsDisplayed()
    }

    @Test fun splitPanelsAreIndependentAndKeepTheDraftSeparate() {
        state = listening(40)
        show()
        await("liveSourceLine39")
        compose.onNodeWithTag("liveSource").performTouchInput { swipeDown() }
        await("liveSourceLatest")
        compose.runOnIdle { state = listening(41).copy(targetPartial = "pending...") }
        await("liveTargetPartial")
        compose.onNodeWithTag("liveSourceLatest").assertIsDisplayed()
        compose.onNodeWithTag("liveTargetLatest").assertDoesNotExist()
        compose.onNodeWithTag("liveEnlarge").performClick()
        compose.onNodeWithTag("liveSource").assertDoesNotExist()
        compose.onNodeWithTag("liveEnlarge").performClick()
        compose.onNodeWithTag("liveSourceLatest").performClick()
        await("liveSourceLine40")
        compose.onNodeWithTag("liveSourceLine40").assertIsDisplayed()
    }

    @Test fun wakeFlagIsScopedToForegroundContentAndPreservesOtherOwners() {
        var active by mutableStateOf(false)
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        val window = compose.activity.window
        fun held() = window.attributes.flags and flag != 0
        val initial = compose.runOnIdle { held() }
        try {
            compose.setContent { if (active) KeepInterpreterAwake() }
            compose.runOnIdle { window.clearFlags(flag); active = true }
            compose.runOnIdle { assertTrue(held()); active = false }
            compose.runOnIdle { assertFalse(held()); window.addFlags(flag); active = true }
            compose.runOnIdle { assertTrue(held()); active = false }
            compose.runOnIdle { assertTrue(held()) }
        } finally {
            compose.runOnIdle {
                if (initial) window.addFlags(flag) else window.clearFlags(flag)
            }
        }
    }
}
