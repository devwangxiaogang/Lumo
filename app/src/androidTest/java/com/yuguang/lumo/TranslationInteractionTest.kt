package com.yuguang.lumo

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.view.WindowManager
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.input.TextFieldValue
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.yuguang.lumo.data.local.TranslationEntity
import com.yuguang.lumo.ui.translate.TranslateUiState
import com.yuguang.lumo.ui.translate.TranslationHistoryList
import com.yuguang.lumo.ui.translate.TranslationWorkbench
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic in-memory examples only. No real account, microphone, clipboard or history database. */
@RunWith(AndroidJUnit4::class)
class TranslationInteractionTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val query = mutableStateOf("bag")
    private var deleted = emptySet<Long>()
    private val rows = listOf(
        TranslationEntity(3, "TEXT", "en", "zh", "Bag two", "第二件", "seed", 300),
        TranslationEntity(2, "TEXT", "en", "zh", "Time", "时间", "seed", 200),
        TranslationEntity(1, "TEXT", "en", "zh", "Bag one", "第一件", "seed", 100),
    )
    private fun text(id: Int, vararg args: Any): String = context.getString(id, *args)
    private fun waitFor(value: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun chooseFilteredHistory() {
        compose.setContent {
            MaterialTheme {
                TranslationHistoryList(
                    records = rows,
                    query = query.value,
                    onQuery = { query.value = it },
                    list = rememberLazyListState(),
                    onOpen = {},
                    onBack = {},
                    onDelete = { deleted = it },
                    deleting = false,
                    notice = null,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        waitFor("第二件")
        compose.onNodeWithText(text(R.string.ux_translation_manage)).performClick()
        compose.onNodeWithText(text(R.string.ux_translation_select_results, 2)).performClick()
        compose.onNodeWithText(text(R.string.ux_translation_selected, 2)).assertIsDisplayed()
    }

    @Test fun deleteOnlyAfterConfirmationAndOnlyWithinCurrentResults() {
        chooseFilteredHistory()
        compose.onNodeWithText(text(R.string.delete)).performClick()
        compose.onNodeWithText(text(R.string.ux_translation_remove_title, 2)).assertIsDisplayed()
        compose.runOnIdle { assertEquals(emptySet<Long>(), deleted) }
        compose.onNode(hasText(text(R.string.delete)) and hasAnyAncestor(isDialog())).performClick()
        compose.runOnIdle { assertEquals(setOf(1L, 3L), deleted) }
    }

    @Test fun editingQueryCannotDeleteTheFormerHiddenSelection() {
        chooseFilteredHistory()
        compose.runOnIdle { query.value = "time" }
        waitFor(text(R.string.ux_translation_select_results, 1))
        compose.onNodeWithText(text(R.string.ux_translation_selected, 0)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.delete)).assertIsNotEnabled()
        compose.runOnIdle { assertEquals(emptySet<Long>(), deleted) }
    }

    private val original = "可以寄存。寄存免费。"
    private val source = "Private source for testing only"
    private var replacement: String? = null

    private fun renderWorkbench() {
        val state = TranslateUiState(
            editor = TextFieldValue(source),
            output = original,
            previewLoaded = true,
            previewEnabled = true,
        )
        compose.setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    TranslationWorkbench(
                        state = state,
                        onEdit = {},
                        onPreview = {},
                        onCancel = {},
                        onReplaceWord = { replacement = it.applyTo(original) },
                        onUndoWord = {},
                        onClear = {},
                        onTranslate = { error("This is a local action") },
                        onCopy = {},
                        onSpeak = {},
                        onPaste = {},
                        onPresent = {},
                        onReply = {},
                    )
                }
            }
        }
    }

    private fun activePhrase(): Activity? {
        var current: Activity? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            current = ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(Stage.RESUMED)
                .firstOrNull { it.javaClass.name == "com.yuguang.lumo.ui.assist.PrivatePhraseActivity" }
        }
        return current
    }

    private fun openPrivatePhrase(): Activity {
        renderWorkbench()
        compose.onNodeWithText(text(R.string.ux_translation_show)).performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 5_000) { activePhrase() != null }
        val activity = requireNotNull(activePhrase())
        compose.onNodeWithTag("phraseText").assertIsDisplayed()
        compose.onNodeWithText(original).assertIsDisplayed()
        compose.onNodeWithText(source).assertDoesNotExist()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            assertTrue((activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0)
        }
        return activity
    }

    @Test fun onlyTheTranslationIsShownUntilExplicitExit() {
        openPrivatePhrase()
        compose.onNodeWithTag("phraseExit").performClick()
        compose.waitUntil(timeoutMillis = 5_000) { activePhrase() == null }
        compose.onNodeWithText(source).assertExists()
    }

    @Test fun flippingAndRotatingDoNotRevealTheSource() {
        val activity = openPrivatePhrase()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        try {
            compose.onNodeWithTag("phraseFlip").performClick()
            compose.onNodeWithTag("phraseFlip").assertIsSelected()
            val landscape = activity.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
            val expected = if (landscape) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
            instrumentation.runOnMainSync {
                activity.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            compose.waitUntil(timeoutMillis = 8_000) {
                activePhrase()?.resources?.configuration?.orientation == expected
            }
            compose.onNodeWithTag("phraseText").assertIsDisplayed()
            compose.onNodeWithText(original).assertIsDisplayed()
            compose.onNodeWithTag("phraseFlip").assertIsSelected()
            compose.onNodeWithText(source).assertDoesNotExist()
        } finally {
            val current = activePhrase()
            instrumentation.runOnMainSync { current?.finish() }
        }
    }

    @Test fun localEditChangesTheSecondOccurrenceOnly() {
        renderWorkbench()
        compose.onNodeWithText(text(R.string.ux_translation_replace)).performScrollTo().performClick()
        val fields = compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog()))
        fields[0].performTextReplacement("寄存")
        compose.onNodeWithContentDescription(text(R.string.ux_translation_next)).performScrollTo().performClick()
        fields[1].performTextReplacement("保管")
        compose.onNodeWithText(text(R.string.ux_translation_apply)).performClick()
        compose.runOnIdle { assertEquals("可以寄存。保管免费。", replacement) }
    }
}
