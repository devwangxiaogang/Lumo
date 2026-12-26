package com.yuguang.lumo

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yuguang.lumo.ui.chat.ReasoningBlock
import com.yuguang.lumo.ui.theme.AiTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReasoningBlockTest {
    @get:Rule val compose = createComposeRule()

    @Test fun expandedLongReasoningCanBeCollapsedFromTheBottomAndReopened() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val reasoning = (1..70).joinToString("\n") { "Sample reasoning line $it" }
        compose.setContent {
            AiTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    ReasoningBlock(reasoning)
                }
            }
        }
        val toggle = compose.onNodeWithTag("reasoning_toggle")
        val collapse = compose.onNodeWithTag("reasoning_collapse")
        val body = compose.onNodeWithText(reasoning)
        val show = context.getString(R.string.show_reasoning)
        val hide = context.getString(R.string.hide_reasoning)

        toggle.assertTextEquals(show)
        collapse.assertDoesNotExist()
        body.assertDoesNotExist()

        toggle.performClick().assertTextEquals(hide)
        body.assertExists()
        collapse.performScrollTo().assertIsDisplayed().assertTextEquals(hide).performClick()

        collapse.assertDoesNotExist()
        body.assertDoesNotExist()
        toggle.performScrollTo().assertTextEquals(show).performClick()
        collapse.assertExists()
        toggle.performScrollTo().performClick()
        collapse.assertDoesNotExist()
        body.assertDoesNotExist()
    }
}
