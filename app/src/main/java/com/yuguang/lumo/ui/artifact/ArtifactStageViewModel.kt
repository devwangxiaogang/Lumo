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
import com.yuguang.lumo.domain.artifact.ArtifactKind
import com.yuguang.lumo.ui.theme.Skin
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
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
    val createdAt: Long = 0L,
    val missing: Boolean = false,
    val hasArtifact: Boolean = false,
    val sandboxKey: String = "",
    val loaded: Boolean = false,
    val sourceAvailable: Boolean = false,
    val saving: Boolean = false,
)

sealed interface ArtifactStageNav {
    data class OpenChat(val conversationId: Long) : ArtifactStageNav
}

@HiltViewModel
class ArtifactStageViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val artifactRepository: ArtifactRepository,
    internal val progress: ArtifactProgressStore,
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

    private val savingKeys = MutableStateFlow<Set<String>>(emptySet())
    private var pendingExport: String? = null

    private fun savedState(id: Long, key: String): Flow<ArtifactStageUiState> =
        artifactRepository.observe(id).map { artifact ->
            if (artifact == null) {
                ArtifactStageUiState(loaded = true, missing = true)
            } else {
                ArtifactStageUiState(
                    title = artifact.title,
                    kind = artifact.kind,
                    code = artifact.code,
                    conversationId = artifact.conversationId,
                    messageId = artifact.messageId,
                    savedId = artifact.id,
                    createdAt = artifact.createdAt,
                    sandboxKey = key,
                    loaded = true,
                    hasArtifact = true,
                )
            }
        }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val rawState = if (routeArtifactId > 0L) {
        savedState(routeArtifactId, "saved-$routeArtifactId")
    } else {
        artifactStageBus.current.flatMapLatest { draft ->
            when {
                draft == null -> flowOf(ArtifactStageUiState(loaded = true, hasArtifact = false))
                draft.savedId != null -> savedState(draft.savedId, draft.sandboxKey)
                else -> flowOf(
                    ArtifactStageUiState(
                        title = draft.title,
                        kind = draft.kind,
                        code = draft.code,
                        conversationId = draft.conversationId,
                        messageId = draft.messageId,
                        sandboxKey = draft.sandboxKey,
                        loaded = true,
                        hasArtifact = true,
                    ),
                )
            }
        }
    }

    val state: StateFlow<ArtifactStageUiState> = combine(rawState, savingKeys, chatRepository.observeConversations()) { artifact, keys, chats ->
        artifact.copy(
            saving = artifact.sandboxKey in keys,
            sourceAvailable = artifact.conversationId > 0L && chats.any { it.id == artifact.conversationId },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ArtifactStageUiState())

    private fun stillCurrent(current: ArtifactStageUiState): Boolean =
        state.value.hasArtifact && state.value.sandboxKey == current.sandboxKey &&
            (routeArtifactId > 0L || artifactStageBus.current.value?.sandboxKey == current.sandboxKey)

    fun saveToWorkshop(overrideTitle: String? = null) {
        val current = state.value
        if (!current.hasArtifact || current.savedId != null || !stillCurrent(current) || current.sandboxKey in savingKeys.value) return
        savingKeys.update { it + current.sandboxKey }
        val title = overrideTitle?.trim()?.takeIf { it.isNotEmpty() }
            ?: current.title.ifBlank { context.getString(R.string.artifact_default_title) }
        viewModelScope.launch {
            try {
                val id = artifactRepository.save(
                    title = title, kind = current.kind, code = current.code,
                    conversationId = current.conversationId, messageId = current.messageId,
                )
                if (routeArtifactId <= 0L) artifactStageBus.updateSavedId(current.sandboxKey, id)
                if (stillCurrent(current)) messagesFlow.tryEmit(context.getString(R.string.artifact_saved_toast))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (stillCurrent(current)) messagesFlow.tryEmit(context.getString(R.string.workflow_artifact_save_failed))
            } finally {
                savingKeys.update { it - current.sandboxKey }
            }
        }
    }

    fun rename(newTitle: String, skin: Skin) {
        val clean = newTitle.trim()
        val id = state.value.savedId ?: return
        if (clean.isEmpty()) return
        viewModelScope.launch {
            try {
                artifactRepository.rename(id, clean)
                ArtifactShortcut.refresh(context, artifactRepository, id, skin)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                messagesFlow.tryEmit(context.getString(R.string.workflow_artifact_save_failed))
            }
        }
    }

    fun pinToHomeScreen(skin: Skin) {
        val current = state.value
        val id = current.savedId
        if (id == null || id <= 0L) {
            messagesFlow.tryEmit(context.getString(R.string.artifact_shortcut_save_first))
            return
        }
        viewModelScope.launch {
            val message = ArtifactShortcut.request(context, artifactRepository, id, skin)
            if (stillCurrent(current)) messagesFlow.tryEmit(context.getString(message))
        }
    }

    fun showProgressNotice(message: Int) {
        messagesFlow.tryEmit(context.getString(message))
    }

    fun prepareExport(wrappedHtml: String) {
        pendingExport = wrappedHtml
    }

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

    fun iterateInChat(instruction: String) {
        val trimmed = instruction.trim()
        val current = state.value
        if (trimmed.isEmpty() || !current.hasArtifact || !current.sourceAvailable || !stillCurrent(current)) return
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
                if (!stillCurrent(current)) return@launch
                if (reason == null) {
                    navFlow.emit(ArtifactStageNav.OpenChat(current.conversationId))
                } else {
                    messagesFlow.tryEmit(reason)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (stillCurrent(current)) messagesFlow.tryEmit(context.getString(R.string.request_failed))
            } finally {
                iteratingFlow.value = false
            }
        }
    }
}
