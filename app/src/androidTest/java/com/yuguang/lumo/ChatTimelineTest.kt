package com.yuguang.lumo

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.yuguang.lumo.domain.model.ChatMessage
import com.yuguang.lumo.domain.model.MessageStatus
import com.yuguang.lumo.domain.model.Role
import com.yuguang.lumo.ui.chat.ChatTimeline
import com.yuguang.lumo.ui.chat.ChatPathProjection
import com.yuguang.lumo.ui.chat.MarkdownText
import com.yuguang.lumo.domain.model.overlayStreaming
import com.yuguang.lumo.ui.theme.AiTheme
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatTimelineTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val sent = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private var messages by mutableStateOf((1L..40L).map(::row))
    private var focus by mutableLongStateOf(0L)

    private fun row(id: Long) = ChatMessage(
        id, 2, Role.ASSISTANT, "line $id", "", MessageStatus.DONE, "", id,
    )

    // The test-manifest ComponentActivity has no UI of its own. Android can recreate it
    // between assertions, so attach the same fixture to the replacement host as well.
    private var task = -1
    private val hostChanges = ActivityLifecycleCallback { activity, stage ->
        if (stage == Stage.CREATED && task >= 0 && activity.taskId == task &&
            activity.javaClass == ComponentActivity::class.java
        ) {
            (activity as ComponentActivity).mountTimeline()
        }
    }

    @After fun detachFixture() {
        compose.runOnUiThread {
            ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(hostChanges)
            task = -1
        }
    }

    private fun showTimeline() {
        compose.activityRule.scenario.onActivity { activity ->
            task = activity.taskId
            ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(hostChanges)
            activity.mountTimeline()
        }
        compose.waitForIdle()
    }

    private fun ComponentActivity.mountTimeline() {
        setContent {
            AiTheme {
                ChatTimeline(
                    messages = messages,
                    searchFocus = focus,
                    sent = sent,
                    onSearchLocated = { focus = 0L },
                    onMissing = { error("Reading position unexpectedly lost") },
                    modifier = Modifier.fillMaxWidth().height(320.dp),
                ) { message, _ ->
                    Box(Modifier.fillMaxWidth().height(70.dp).testTag("row_" + message.id)) {
                        if (message.id == 4L && message.parentId == 3L) {
                            MarkdownText(message.content, streaming = message.status == MessageStatus.STREAMING)
                        }
                    }
                }
            }
        }
    }

    private fun assertRowVisible(id: Int) {
        val tag = "row_$id"
        // Root registration and lazy placement occur in separate frames on a cold emulator.
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes(atLeastOneRootRequired = false)
                .singleOrNull()?.boundsInRoot?.isEmpty == false
        }
        compose.onNodeWithTag(tag).assertIsDisplayed()
    }

    @Test fun searchStaysAnchoredOnAppendAndCanReturnAfterCheckingNewContent() {
        focus = 6L
        showTimeline()
        assertRowVisible(6)
        compose.runOnIdle { messages = messages + row(41) }
        assertRowVisible(6)
        compose.onNodeWithTag("chat_latest").performClick()
        assertRowVisible(41)
        compose.onNodeWithTag("chat_back_to_reading").performClick()
        assertRowVisible(6)
        compose.runOnIdle {
            messages = messages + row(42)
            sent.tryEmit(Unit)
        }
        assertRowVisible(42)
    }

    @Test fun recreationRestoresReadingPositionAndNextSendFollowsLatest() {
        focus = 6L
        showTimeline()
        assertRowVisible(6)
        compose.runOnIdle { check(focus == 0L) } // Restoring cannot rely on a second search.
        compose.activityRule.scenario.recreate()
        assertRowVisible(6)
        compose.runOnIdle { messages = messages + row(41) }
        assertRowVisible(6)
        compose.runOnIdle {
            messages = messages + row(42)
            check(sent.tryEmit(Unit))
        }
        assertRowVisible(42)
    }

    @Test fun followUpRendersBothPrefixesBeforeRowIsMarkedDone() {
        val branch = ChatPathProjection()
        val original = listOf(row(1).copy(role = Role.USER), row(2).copy(parentId = 1))
        val pending = original + row(3).copy(parentId = 2, role = Role.USER) +
            row(4).copy(parentId = 3, content = "", status = MessageStatus.STREAMING)
        messages = branch.projectObserved(original, 2).messages
        showTimeline()
        assertRowVisible(2)
        for (piece in listOf("first words", "first words and next part")) {
            compose.runOnIdle {
                messages = branch.projectObserved(pending.overlayStreaming(4, piece, ""), 4).messages
            }
            assertRowVisible(4)
            compose.onNodeWithText(piece).assertIsDisplayed()
            compose.runOnIdle { check(messages.last().status == MessageStatus.STREAMING) }
        }
        compose.runOnIdle {
            val done = pending.dropLast(1) + pending.last().copy(content = "final words", status = MessageStatus.DONE)
            messages = branch.projectObserved(done, 4).messages
        }
        compose.onNodeWithText("final words").assertIsDisplayed()
    }

    @Test fun scrollingBackPausesEvenIfAWholeNewMessageArrives() {
        showTimeline()
        assertRowVisible(40)
        compose.onNodeWithTag("chat_timeline").performTouchInput { swipeDown() }
        compose.onNodeWithTag("chat_latest").assertIsDisplayed()
        compose.runOnIdle { messages = messages + row(41) }
        compose.onNodeWithTag("chat_latest").assertIsDisplayed().performClick()
        assertRowVisible(41)
    }
}
