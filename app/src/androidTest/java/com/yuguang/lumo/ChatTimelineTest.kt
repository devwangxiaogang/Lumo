package com.yuguang.lumo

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
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.yuguang.lumo.domain.model.ChatMessage
import com.yuguang.lumo.domain.model.MessageStatus
import com.yuguang.lumo.domain.model.Role
import com.yuguang.lumo.ui.chat.ChatTimeline
import com.yuguang.lumo.ui.theme.AiTheme
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatTimelineTest {
    @get:Rule val compose = createComposeRule()

    private val sent = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private var messages by mutableStateOf((1L..40L).map(::row))
    private var focus by mutableLongStateOf(0L)

    private fun row(id: Long) = ChatMessage(
        id, 2, Role.ASSISTANT, "line $id", "", MessageStatus.DONE, "", id,
    )

    private fun showTimeline() {
        compose.setContent {
            AiTheme {
                ChatTimeline(
                    messages = messages,
                    searchFocus = focus,
                    sent = sent,
                    onSearchLocated = { focus = 0L },
                    onMissing = { error("Reading position unexpectedly lost") },
                    modifier = Modifier.fillMaxWidth().height(320.dp),
                ) { message, _ ->
                    Box(Modifier.fillMaxWidth().height(70.dp).testTag("row_" + message.id))
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun searchStaysAnchoredOnAppendAndCanReturnAfterCheckingNewContent() {
        focus = 6L
        showTimeline()
        compose.onNodeWithTag("row_6").assertIsDisplayed()
        compose.runOnIdle { messages = messages + row(41) }
        compose.onNodeWithTag("row_6").assertIsDisplayed()
        compose.onNodeWithTag("chat_latest").performClick()
        compose.onNodeWithTag("row_41").assertIsDisplayed()
        compose.onNodeWithTag("chat_back_to_reading").performClick()
        compose.onNodeWithTag("row_6").assertIsDisplayed()
        compose.runOnIdle {
            messages = messages + row(42)
            sent.tryEmit(Unit)
        }
        compose.onNodeWithTag("row_42").assertIsDisplayed()
    }

    @Test fun scrollingBackPausesEvenIfAWholeNewMessageArrives() {
        showTimeline()
        compose.onNodeWithTag("row_40").assertIsDisplayed()
        compose.onNodeWithTag("chat_timeline").performTouchInput { swipeDown() }
        compose.onNodeWithTag("chat_latest").assertIsDisplayed()
        compose.runOnIdle { messages = messages + row(41) }
        compose.onNodeWithTag("chat_latest").assertIsDisplayed().performClick()
        compose.onNodeWithTag("row_41").assertIsDisplayed()
    }
}
