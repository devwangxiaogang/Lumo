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

    init {
        viewModelScope.launch {
            val starting = settingsRepository.startingModel()
            if (state.lastQuestion.isEmpty()) state = state.copy(modelLabel = starting.model)
        }
    }

    fun updateQuery(value: String) {
        state = state.copy(query = value)
    }

    fun send() {
        val question = state.query.trim()
        if (question.isEmpty() || state.running || state.promoting || state.promotedId != null) return
        handoff.reset()
        state = state.copy(
            query = "", lastQuestion = question, answer = "", running = true,
            canPromote = false, error = null, errorRes = null,
        )
        viewModelScope.launch {
            try {
                val selected = settingsRepository.startingModel()
                state = state.copy(modelLabel = selected.model)
                val config = settingsRepository.get(selected.provider)
                val llm = providers[selected.provider]
                if (llm == null) {
                    state = state.copy(running = false, error = "Provider unavailable")
                    return@launch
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
                    state = state.copy(answer = it)
                }
                state = state.copy(
                    running = false, canPromote = handoff.canClaim, error = error,
                    errorRes = if (!handoff.canClaim) R.string.quick_reply_incomplete else null,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                state = state.copy(running = false, error = e.message, errorRes = R.string.quick_reply_incomplete)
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
