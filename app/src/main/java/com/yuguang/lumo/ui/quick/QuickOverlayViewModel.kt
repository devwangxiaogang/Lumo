package com.yuguang.lumo.ui.quick

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yuguang.lumo.R
import com.yuguang.lumo.data.local.AppDatabase
import com.yuguang.lumo.domain.LlmProvider
import com.yuguang.lumo.domain.SettingsRepository
import com.yuguang.lumo.domain.model.ChatRequest
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.Role
import com.yuguang.lumo.domain.model.WireMessage
import com.yuguang.lumo.domain.model.freeFallbackChain
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.launch
import javax.inject.Inject

data class QuickOverlayUiState(
    val query: String = "",
    val lastQuestion: String = "",
    val answer: String = "",
    val running: Boolean = false,
    val error: String? = null,
    val modelLabel: String = "",
    val errorRes: Int? = null,
    val canPromote: Boolean = false,
    val promoting: Boolean = false,
    val promotedId: Long? = null,
)

@HiltViewModel
class QuickOverlayViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val providers: Map<ProviderId, @JvmSuppressWildcards LlmProvider>,
    private val database: AppDatabase,
) : ViewModel() {
    var state by mutableStateOf(QuickOverlayUiState())
        private set

    private val handoff = QuickReplyHandoff()
    private var replyJob: Job? = null
    private var replyGeneration = 0L

    init {
        viewModelScope.launch {
            val starting = settingsRepository.startingModel()
            if (state.lastQuestion.isEmpty()) state = state.copy(modelLabel = starting.model)
        }
    }

    fun updateQuery(value: String) {
        state = state.copy(query = value)
    }

    fun send() = ask(state.query.trim(), clearDraft = true)

    fun retryReply() {
        if (state.canPromote) return // save retry is a separate action; do not run the model again.
        ask(state.lastQuestion, clearDraft = false)
    }

    fun stopReply() {
        if (!state.running) return
        replyGeneration++
        handoff.reset()
        replyJob?.cancel()
        replyJob = null
        state = state.copy(running = false, canPromote = false, error = null, errorRes = R.string.quick_reply_stopped)
    }

    private fun ask(question: String, clearDraft: Boolean) {
        if (question.isEmpty() || state.running || state.promoting || state.promotedId != null) return
        val token = ++replyGeneration
        handoff.reset()
        state = state.copy(
            query = if (clearDraft) "" else state.query, lastQuestion = question, answer = "", running = true,
            canPromote = false, error = null, errorRes = null,
        )
        replyJob = viewModelScope.launch {
            try {
                withTimeout(60_000) {
                    val selected = settingsRepository.startingModel()
                    if (token != replyGeneration) return@withTimeout
                    state = state.copy(modelLabel = selected.model)
                    val config = settingsRepository.get(selected.provider)
                    if (token != replyGeneration) return@withTimeout
                    val llm = providers[selected.provider]
                    if (llm == null) {
                        state = state.copy(running = false, errorRes = R.string.quick_reply_unavailable)
                        return@withTimeout
                    }
                    val events = llm.stream(
                        apiKey = config.apiKey,
                        baseUrl = config.baseUrl,
                        request = ChatRequest(
                            model = selected.model,
                            messages = listOf(WireMessage(Role.USER, question)),
                            fallbackModels = if (selected.provider == ProviderId.FREE) {
                                freeFallbackChain.filter { it != selected.model }
                            } else {
                                emptyList()
                            },
                            maxOutputTokens = 1_024,
                        ),
                    )
                    val error = handoff.receive(events, question, selected.provider.name, selected.model) {
                        if (token == replyGeneration) state = state.copy(answer = it)
                    }
                    if (token != replyGeneration) return@withTimeout
                    state = state.copy(
                        running = false, canPromote = handoff.canClaim, error = error,
                        errorRes = if (!handoff.canClaim) R.string.quick_reply_incomplete else null,
                    )
                }
            } catch (_: TimeoutCancellationException) {
                if (token == replyGeneration) {
                    handoff.reset()
                    state = state.copy(running = false, canPromote = false, errorRes = R.string.quick_reply_timeout)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                if (token == replyGeneration) {
                    handoff.reset()
                    state = state.copy(running = false, error = e.message, errorRes = R.string.quick_reply_incomplete)
                }
            }
        }
    }

    /** Reserve the completed turn before launching a save. Rotation does not cancel the write. */
    fun promoteToFullChat() {
        val turn = handoff.claim() ?: return
        state = state.copy(canPromote = false, promoting = true, error = null, errorRes = null)
        viewModelScope.launch {
            try {
                val id = database.persistQuickTurn(turn)
                state = state.copy(promoting = false, promotedId = id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                handoff.retry(turn)
                state = state.copy(promoting = false, canPromote = true, errorRes = R.string.quick_reply_save_failed)
            }
        }
    }
}
