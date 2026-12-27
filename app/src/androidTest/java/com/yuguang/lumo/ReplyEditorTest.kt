package com.yuguang.lumo

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yuguang.lumo.data.FocusedTextGenerator
import com.yuguang.lumo.data.SettingsRepositoryImpl
import com.yuguang.lumo.data.prefs.InMemorySharedPreferences
import com.yuguang.lumo.data.remote.MemberClient
import com.yuguang.lumo.domain.LlmProvider
import com.yuguang.lumo.domain.model.ChatRequest
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.StreamEvent
import com.yuguang.lumo.ui.assist.ReplyEditor
import com.yuguang.lumo.ui.assist.ReplyServices
import com.yuguang.lumo.ui.theme.AiTheme
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the real editor and request builder without real services, app preferences or clipboard writes. */
@RunWith(AndroidJUnit4::class)
class ReplyEditorTest {
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val settings = SettingsRepositoryImpl(InMemorySharedPreferences())
    private val http = OkHttpClient.Builder().addInterceptor { error("Unexpected account request") }.build()
    private val member = MemberClient(settings, InMemorySharedPreferences(), http, Json)
    private val sentSources = CopyOnWriteArrayList<String>()
    private val inserted = mutableListOf<String>()
    private var open by mutableStateOf(true)
    private var dismissed = 0

    private val original = "Friday at 4 pm? The estimate is 2,400 USD."
    private val correction = "Correction: Friday at 5 pm. The estimate is 2,040 USD."
    private val draft = "4 pm works. I will review the 2,400 USD estimate."
    private val review = "下午四点可以，2,400 美元的报价待审核。"
    private val correctedDraft = "5 pm works. I will review the 2,040 USD estimate."
    private val correctedReview = "下午五点可以，2,040 美元的报价待审核。"
    private val manualDraft = "I need to review the estimate first."

    private val provider = object : LlmProvider {
        override val id = ProviderId.DEEPSEEK
        override fun stream(apiKey: String, baseUrl: String, request: ChatRequest): Flow<StreamEvent> = flow {
            val input = Json.parseToJsonElement(request.messages.last().text).jsonObject
            val source = input.getValue("source").jsonPrimitive.content
            sentSources.add(source)
            val changed = source == correction
            val reply = buildJsonObject {
                put("reply", if (changed) correctedDraft else draft)
                put("review", if (changed) correctedReview else review)
            }
            emit(StreamEvent.Delta(reply.toString()))
            emit(StreamEvent.Completed(5, 2))
        }
    }
    private val owner = ReplyServices(
        FocusedTextGenerator(context, settings, member, mapOf(provider.id to provider)),
    )

    @After fun closeLocalFixture() {
        owner.viewModelScope.cancel()
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    private fun label(id: Int) = compose.onNodeWithText(context.getString(id))

    private fun waitForText(text: String) {
        compose.waitUntil(timeoutMillis = 8_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun openAndGenerate() {
        runBlocking {
            settings.save(
                settings.getDirect(provider.id).copy(
                    apiKey = "offline-only",
                    baseUrl = "https://reply-editor.invalid/v1",
                ),
            )
        }
        compose.setContent {
            AiTheme {
                if (open) {
                    ReplyEditor(
                        source = original,
                        onDismiss = { dismissed++; open = false },
                        languageHint = "English",
                        provider = provider.id,
                        model = "test-model",
                        onInsertDraft = { inserted.add(it) },
                        owner = owner,
                    )
                }
            }
        }
        label(R.string.assist_generate).assertIsNotEnabled()
        label(R.string.assist_time).performScrollTo().performClick()
        label(R.string.assist_generate).assertIsEnabled()
        compose.runOnIdle {
            assertTrue("Opening and choosing intent must not call the model", sentSources.isEmpty())
            assertTrue(inserted.isEmpty())
        }
        label(R.string.assist_generate).performClick()
        waitForText(draft)
        compose.onNodeWithText(review).assertExists()
        assertEquals(listOf(original), sentSources.toList())
        assertNeedsReview()
    }

    private fun assertNeedsReview() {
        compose.onNode(isToggleable()).assertIsOff()
        label(R.string.assist_copy).assertIsNotEnabled()
        label(R.string.assist_show).assertIsNotEnabled()
        label(R.string.assist_insert).assertIsNotEnabled()
    }

    private fun verify() {
        compose.onNode(isToggleable()).performScrollTo().performClick().assertIsOn()
        label(R.string.assist_copy).assertIsEnabled()
        label(R.string.assist_show).assertIsEnabled()
        label(R.string.assist_insert).assertIsEnabled()
    }

    @Test fun moneyRequiresReviewAndOnlyAnExplicitInsertReturnsTheDraft() {
        openAndGenerate()
        verify()
        compose.runOnIdle {
            assertTrue(inserted.isEmpty())
            assertEquals(0, dismissed)
        }
        // Inspect copy and show as disabled/enabled above, never press either.
        label(R.string.assist_insert).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf(draft), inserted)
            assertEquals(1, dismissed)
            assertEquals(listOf(original), sentSources.toList())
        }
        label(R.string.assist_insert).assertDoesNotExist()
    }

    @Test fun correctionRevokesThePreviousApprovalUntilExplicitRegenerationAndReview() {
        openAndGenerate()
        verify()
        compose.onNodeWithText(original).performScrollTo().performClick()
        compose.onNode(hasSetTextAction() and hasText(original)).performTextReplacement(correction)
        label(R.string.assist_expired).assertExists()
        label(R.string.assist_old).assertExists()
        compose.onNodeWithText(draft).assertExists()
        label(R.string.assist_insert).assertDoesNotExist()
        label(R.string.assist_copy).assertDoesNotExist()
        label(R.string.assist_show).assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(inserted.isEmpty())
            assertEquals(listOf(original), sentSources.toList())
        }
        label(R.string.assist_regenerate).performClick()
        waitForText(correctedDraft)
        compose.onNodeWithText(correctedReview).assertExists()
        compose.onNodeWithText(review).assertDoesNotExist()
        assertNeedsReview()
        verify()
        label(R.string.assist_insert).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf(correctedDraft), inserted)
            assertEquals(listOf(original, correction), sentSources.toList())
        }
    }

    @Test fun editingEnglishDropsThePreviousReviewAndRequiresManualVerificationAgain() {
        openAndGenerate()
        verify()
        label(R.string.assist_edit).performScrollTo().performClick()
        compose.onNode(hasSetTextAction() and hasText(draft)).performTextReplacement(manualDraft)
        compose.onNodeWithText(review).assertDoesNotExist()
        label(R.string.assist_edited).assertExists()
        label(R.string.assist_insert).assertIsNotEnabled()
        // The editor has a card action and a footer action with the same label.
        compose.onNode(
            hasText(context.getString(R.string.assist_final)) and hasAnyAncestor(hasScrollAction()),
        ).performScrollTo().performClick()
        compose.onNodeWithText(manualDraft).assertExists()
        compose.onNodeWithText(review).assertDoesNotExist()
        assertNeedsReview()
        verify()
        label(R.string.assist_insert).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf(manualDraft), inserted)
            assertEquals(listOf(original), sentSources.toList())
            assertEquals(1, dismissed)
        }
    }
}
