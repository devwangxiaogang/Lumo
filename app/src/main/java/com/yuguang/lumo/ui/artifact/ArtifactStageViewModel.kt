package com.yuguang.lumo.ui.artifact

import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yuguang.lumo.R
import com.yuguang.lumo.data.ArtifactStageBus
import com.yuguang.lumo.domain.ArtifactRepository
import com.yuguang.lumo.domain.ChatRepository
import com.yuguang.lumo.domain.artifact.Artifact
import com.yuguang.lumo.domain.artifact.ArtifactKind
import com.yuguang.lumo.ui.theme.Skin
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class ArtifactStageUiState(
    val title: String = "",
    val kind: ArtifactKind = ArtifactKind.HTML,
    val code: String = "",
    val conversationId: Long = 0L,
    val messageId: Long = 0L,
    val savedId: Long? = null,
    val hasArtifact: Boolean = false,
    val sandboxKey: String = "",
)

sealed interface ArtifactStageNav {
    data class OpenChat(val conversationId: Long) : ArtifactStageNav
}

@HiltViewModel
class ArtifactStageViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val artifactRepository: ArtifactRepository,
    private val artifactStageBus: ArtifactStageBus,
    private val chatRepository: ChatRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val routeArtifactId: Long = savedStateHandle.get<Long>("id")
        ?: savedStateHandle.get<String>("id")?.toLongOrNull()
        ?: 0L

    private val messagesFlow = MutableSharedFlow<String>(extraBufferCapacity = 2)
    val messages = messagesFlow.asSharedFlow()

    private val navFlow = MutableSharedFlow<ArtifactStageNav>(extraBufferCapacity = 1)
    val nav = navFlow.asSharedFlow()

    private val iteratingFlow = MutableStateFlow(false)
    val iterating: StateFlow<Boolean> = iteratingFlow

    val state: StateFlow<ArtifactStageUiState> = if (routeArtifactId > 0L) {
        artifactRepository.observe(routeArtifactId).map { artifact ->
            if (artifact == null) {
                ArtifactStageUiState(hasArtifact = false)
            } else {
                ArtifactStageUiState(
                    title = artifact.title,
                    kind = artifact.kind,
                    code = artifact.code,
                    conversationId = artifact.conversationId,
                    messageId = artifact.messageId,
                    savedId = artifact.id,
                    sandboxKey = "saved-${artifact.id}",
                    hasArtifact = true,
                )
            }
        }
    } else {
        artifactStageBus.current.map { draft ->
            if (draft == null) {
                ArtifactStageUiState(hasArtifact = false)
            } else {
                ArtifactStageUiState(
                    title = draft.title,
                    kind = draft.kind,
                    code = draft.code,
                    conversationId = draft.conversationId,
                    messageId = draft.messageId,
                    savedId = draft.savedId,
                    sandboxKey = draft.sandboxKey,
                    hasArtifact = true,
                )
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ArtifactStageUiState())

    private val saving = mutableSetOf<String>()

    fun saveToWorkshop(overrideTitle: String? = null) {
        val current = state.value
        if (!current.hasArtifact || current.savedId != null || !saving.add(current.sandboxKey)) return
        val title = overrideTitle?.trim()?.takeIf { it.isNotEmpty() }
            ?: current.title.ifBlank { context.getString(R.string.artifact_default_title) }
        viewModelScope.launch {
            try {
                val id = artifactRepository.save(
                    title = title, kind = current.kind, code = current.code,
                    conversationId = current.conversationId, messageId = current.messageId,
                )
                if (routeArtifactId <= 0L) artifactStageBus.updateSavedId(current.sandboxKey, id)
                messagesFlow.tryEmit(context.getString(R.string.artifact_saved_toast))
            } finally {
                saving.remove(current.sandboxKey)
            }
        }
    }

    fun rename(newTitle: String) {
        val clean = newTitle.trim()
        val id = state.value.savedId ?: return
        if (clean.isEmpty()) return
        viewModelScope.launch {
            artifactRepository.rename(id, clean)
        }
    }

    fun pinToHomeScreen(skin: Skin) {
        val current = state.value
        val id = current.savedId
        if (id == null || id <= 0L) {
            messagesFlow.tryEmit(context.getString(R.string.artifact_shortcut_save_first))
            return
        }
        if (!ArtifactShortcut.isSupported(context)) {
            messagesFlow.tryEmit(context.getString(R.string.artifact_shortcut_unsupported))
            return
        }
        val artifact = Artifact(
            id = id,
            title = current.title,
            kind = current.kind,
            code = current.code,
            conversationId = current.conversationId,
            messageId = current.messageId,
        )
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

    fun iterateInChat(instruction: String) {
        val trimmed = instruction.trim()
        val current = state.value
        if (trimmed.isEmpty() || !current.hasArtifact || current.conversationId <= 0L) return
        if (iteratingFlow.value) return
        val promptRes = when (current.kind) {
            ArtifactKind.HTML -> R.string.artifact_iterate_prompt
            ArtifactKind.SVG -> R.string.artifact_iterate_svg_prompt
            ArtifactKind.MERMAID -> R.string.artifact_iterate_mermaid_prompt
        }
        val prompt = context.getString(
            promptRes,
            current.title.ifBlank { context.getString(R.string.artifact_default_title) },
            trimmed,
            current.code,
        )
        iteratingFlow.value = true
        viewModelScope.launch {
            try {
                val reason = chatRepository.send(current.conversationId, prompt)
                if (reason == null) {
                    navFlow.emit(ArtifactStageNav.OpenChat(current.conversationId))
                } else {
                    messagesFlow.tryEmit(reason)
                }
            } finally {
                iteratingFlow.value = false
            }
        }
    }
}
