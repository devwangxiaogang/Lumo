package com.yuguang.lumo.ui.quick

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yuguang.lumo.data.local.ConversationDao
import com.yuguang.lumo.data.local.ConversationEntity
import com.yuguang.lumo.data.local.MessageDao
import com.yuguang.lumo.data.local.MessageEntity
import com.yuguang.lumo.domain.LlmProvider
import com.yuguang.lumo.domain.SettingsRepository
import com.yuguang.lumo.domain.model.ChatRequest
import com.yuguang.lumo.domain.model.MessageStatus
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.Role
import com.yuguang.lumo.domain.model.StreamEvent
import com.yuguang.lumo.domain.model.WireMessage
import com.yuguang.lumo.domain.model.freeFallbackChain
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import javax.inject.Inject

data class QuickOverlayUiState(
    val query: String = "",
    val lastQuestion: String = "",
    val answer: String = "",
    val running: Boolean = false,
    val error: String? = null,
    val modelLabel: String = "",
)

@HiltViewModel
class QuickOverlayViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val providers: Map<ProviderId, @JvmSuppressWildcards LlmProvider>,
    private val conversationDao: ConversationDao,
    private val messageDao: MessageDao,
) : ViewModel() {
    var state by mutableStateOf(QuickOverlayUiState())
        private set

    private var job: Job? = null

    init {
        viewModelScope.launch {
            val starting = settingsRepository.startingModel()
            state = state.copy(modelLabel = starting.model)
        }
    }

    fun updateQuery(value: String) {
        state = state.copy(query = value)
    }

    fun send() {
        val question = state.query.trim()
        if (question.isEmpty()) return
        job?.cancel()
        state = state.copy(query = "", lastQuestion = question, answer = "", running = true, error = null)
        job = viewModelScope.launch {
            try {
                val selected = settingsRepository.startingModel()
                val config = settingsRepository.get(selected.provider)
                val llm = providers[selected.provider]
                if (llm == null) {
                    state = state.copy(running = false, error = "Provider unavailable")
                    return@launch
                }
                var acc = ""
                llm.stream(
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
                ).catch { err ->
                    state = state.copy(running = false, error = err.message)
                }.collect { event ->
                    when (event) {
                        is StreamEvent.Delta -> {
                            acc += event.text
                            state = state.copy(answer = acc)
                        }
                        is StreamEvent.Failed -> state = state.copy(running = false, error = event.message)
                        is StreamEvent.Completed -> state = state.copy(running = false)
                        else -> Unit
                    }
                }
                state = state.copy(running = false)
            } catch (_: CancellationException) {
                state = state.copy(running = false)
            } catch (t: Throwable) {
                state = state.copy(running = false, error = t.message)
            }
        }
    }

    /** 把当前浮窗问答写入 Room 新会话并返回会话 ID。 */
    suspend fun promoteToFullChat(): Long {
        val selected = settingsRepository.startingModel()
        val now = System.currentTimeMillis()
        val title = state.lastQuestion.take(24)
        val convId = conversationDao.insert(
            ConversationEntity(
                title = title,
                provider = selected.provider.name,
                model = selected.model,
                systemPrompt = "",
                updatedAt = now,
            ),
        )
        var lastId = 0L
        if (state.lastQuestion.isNotBlank()) {
            lastId = messageDao.insert(
                MessageEntity(
                    conversationId = convId,
                    role = Role.USER.name,
                    content = state.lastQuestion,
                    status = MessageStatus.DONE.name,
                    createdAt = now,
                    parentId = 0L,
                ),
            )
        }
        if (state.answer.isNotBlank()) {
            lastId = messageDao.insert(
                MessageEntity(
                    conversationId = convId,
                    role = Role.ASSISTANT.name,
                    content = state.answer,
                    status = MessageStatus.DONE.name,
                    createdAt = now + 1,
                    parentId = lastId,
                ),
            )
        }
        if (lastId > 0L) conversationDao.setLeaf(convId, lastId)
        return convId
    }
}
