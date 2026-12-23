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
import com.yuguang.lumo.ui.theme.Skin
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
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
    private val chatRepository: ChatRepository,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    val artifacts: StateFlow<List<Artifact>> = artifactRepository.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val messagesFlow = MutableSharedFlow<String>(extraBufferCapacity = 2)
    val messages = messagesFlow.asSharedFlow()

    private val navFlow = MutableSharedFlow<WorkshopNav>(extraBufferCapacity = 1)
    val nav = navFlow.asSharedFlow()

    fun togglePinned(artifact: Artifact) {
        viewModelScope.launch {
            artifactRepository.setPinned(artifact.id, !artifact.pinned)
        }
    }

    fun rename(id: Long, title: String) {
        viewModelScope.launch { artifactRepository.rename(id, title) }
    }

    fun delete(id: Long) {
        viewModelScope.launch { artifactRepository.delete(id) }
    }

    fun pinToHomeScreen(artifact: Artifact, skin: Skin) {
        if (!ArtifactShortcut.isSupported(context)) {
            messagesFlow.tryEmit(context.getString(R.string.artifact_shortcut_unsupported))
            return
        }
        val ok = ArtifactShortcut.pinArtifactToHomeScreen(context, artifact, skin)
        messagesFlow.tryEmit(
            context.getString(
                if (ok) R.string.artifact_shortcut_requested else R.string.artifact_shortcut_unsupported,
            ),
        )
    }

    fun exportHtml(uri: Uri, wrappedHtml: String) {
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
        viewModelScope.launch {
            val selected = settingsRepository.startingModel()
            val conversationId = chatRepository.createConversation(selected.provider, selected.model)
            val prompt = context.getString(R.string.artifact_build_prompt, description)
            val reason = chatRepository.send(conversationId, prompt)
            if (reason != null) messagesFlow.tryEmit(reason)
            navFlow.emit(WorkshopNav.OpenChat(conversationId))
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
