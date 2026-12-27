package com.yuguang.lumo.ui.artifact

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yuguang.lumo.R
import com.yuguang.lumo.domain.ArtifactRepository
import com.yuguang.lumo.domain.ChatRepository
import com.yuguang.lumo.domain.SettingsRepository
import com.yuguang.lumo.domain.artifact.Artifact
import com.yuguang.lumo.domain.artifact.ArtifactKind
import com.yuguang.lumo.domain.model.SelectedModel
import com.yuguang.lumo.ui.theme.Skin
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

sealed interface WorkshopNav {
    data class OpenChat(val conversationId: Long) : WorkshopNav
}

@HiltViewModel
class WorkshopViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val artifactRepository: ArtifactRepository,
    private val progress: ArtifactProgressStore,
    private val chatRepository: ChatRepository,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    val artifacts: StateFlow<List<Artifact>?> = combine(
        artifactRepository.observeAll(), chatRepository.observeConversations(),
    ) { items, chats ->
        val available = chats.mapTo(hashSetOf()) { it.id }
        // Remove broken links from the presentation, never modify archived metadata.
        items.map { if (it.conversationId > 0L && it.conversationId !in available) it.copy(conversationId = 0L) else it }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val startingTemplateFlow = MutableStateFlow(false)
    val startingTemplate: StateFlow<Boolean> = startingTemplateFlow
    private var pendingExport: String? = null
    private var pendingConversation: Pair<SelectedModel, Long>? = null

    private val messagesFlow = MutableSharedFlow<String>(extraBufferCapacity = 2)
    val messages = messagesFlow.asSharedFlow()

    private val navFlow = MutableSharedFlow<WorkshopNav>(extraBufferCapacity = 1)
    val nav = navFlow.asSharedFlow()

    private fun mutate(action: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                messagesFlow.tryEmit(context.getString(R.string.request_failed))
            }
        }
    }

    fun togglePinned(artifact: Artifact) = mutate { artifactRepository.setPinned(artifact.id, !artifact.pinned) }

    fun rename(id: Long, title: String, skin: Skin) = mutate {
        artifactRepository.rename(id, title)
        ArtifactShortcut.refresh(context, artifactRepository, id, skin)
    }

    fun delete(id: Long) = mutate { progress.deleteArtifact(id) }

    fun clearAllMarks() = mutate {
        progress.clearAll()
        messagesFlow.tryEmit(context.getString(R.string.ux_artifact_mark_cleared))
    }

    fun pinToHomeScreen(artifact: Artifact, skin: Skin) = mutate {
        val message = ArtifactShortcut.request(context, artifactRepository, artifact.id, skin)
        messagesFlow.tryEmit(context.getString(message))
    }

    fun prepareExport(wrappedHtml: String) { pendingExport = wrappedHtml }

    fun finishExport(uri: Uri?) {
        val html = pendingExport
        pendingExport = null
        if (uri != null && html != null) exportHtml(uri, html)
    }

    private fun exportHtml(uri: Uri, wrappedHtml: String) {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val out = context.contentResolver.openOutputStream(uri)
                        ?: error("Cannot open output stream")
                    out.use { it.write(wrappedHtml.toByteArray(Charsets.UTF_8)) }
                }
            }.fold(
                onSuccess = { messagesFlow.tryEmit(context.getString(R.string.artifact_export_done)) },
                onFailure = { error ->
                    messagesFlow.tryEmit(
                        context.getString(R.string.artifact_export_failed) + "：" + error.message.orEmpty(),
                    )
                },
            )
        }
    }

    fun startFromTemplate(description: String) {
        if (startingTemplateFlow.value) return
        startingTemplateFlow.value = true
        viewModelScope.launch {
            try {
                val selected = settingsRepository.startingModel()
                val config = settingsRepository.get(selected.provider)
                if (selected.provider.requiresKey && config.apiKey.isBlank()) {
                    messagesFlow.tryEmit(context.getString(R.string.need_provider_key, context.getString(selected.provider.nameRes)))
                    return@launch
                }
                val pending = pendingConversation?.takeIf { it.first == selected }?.second
                val conversationId = pending?.takeIf { id ->
                    val chat = chatRepository.observeConversation(id).first()
                    chat != null && chat.provider == selected.provider && chat.model == selected.model &&
                        chatRepository.observeMessages(id).first().isEmpty()
                } ?: chatRepository.createConversation(selected.provider, selected.model).also { pendingConversation = selected to it }
                val prompt = context.getString(R.string.artifact_build_prompt, description) +
                    "\n" + context.getString(R.string.ux_artifact_storage_prompt)
                val reason = chatRepository.send(conversationId, prompt)
                if (reason != null) {
                    messagesFlow.tryEmit(reason)
                } else {
                    pendingConversation = null
                    navFlow.emit(WorkshopNav.OpenChat(conversationId))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                messagesFlow.tryEmit(context.getString(R.string.request_failed))
            } finally {
                startingTemplateFlow.value = false
            }
        }
    }

    companion object {
        fun filter(items: List<Artifact>, kind: ArtifactKind?, query: String): List<Artifact> {
            val needle = query.trim()
            return items.filter { item ->
                (kind == null || item.kind == kind) &&
                    (needle.isEmpty() ||
                        item.title.contains(needle, ignoreCase = true) ||
                        item.code.contains(needle, ignoreCase = true))
            }
        }
    }
}
