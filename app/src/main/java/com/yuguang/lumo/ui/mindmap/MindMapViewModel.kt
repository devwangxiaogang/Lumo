package com.yuguang.lumo.ui.mindmap

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yuguang.lumo.R
import com.yuguang.lumo.data.ArtifactStageBus
import com.yuguang.lumo.data.LiveArtifactDraft
import com.yuguang.lumo.domain.ChatRepository
import com.yuguang.lumo.domain.ModelCatalogRepository
import com.yuguang.lumo.domain.artifact.ArtifactExtractor
import com.yuguang.lumo.domain.mindmap.BranchMerge
import com.yuguang.lumo.domain.mindmap.MergeMode
import com.yuguang.lumo.domain.mindmap.MindMapGraph
import com.yuguang.lumo.domain.mindmap.MindMapLayoutResult
import com.yuguang.lumo.domain.mindmap.MindMapNode
import com.yuguang.lumo.domain.model.ChatMessage
import com.yuguang.lumo.domain.model.Conversation
import com.yuguang.lumo.domain.model.ModelChoice
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class MindMapUiState(
    val conversation: Conversation? = null,
    val messages: List<ChatMessage> = emptyList(),
    val layout: MindMapLayoutResult = MindMapLayoutResult(
        nodes = emptyList(),
        edges = emptyList(),
        bounds = com.yuguang.lumo.domain.mindmap.MindMapBounds(0f, 0f, 0f, 0f),
        activeLeafId = 0L,
        branchCount = 0,
        artifactNodeCount = 0,
    ),
    val catalog: List<ModelChoice> = emptyList(),
    val generating: Boolean = false,
)

sealed interface MindMapNav {
    data object BackToChat : MindMapNav
    data object ArtifactLive : MindMapNav
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class MindMapViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val chatRepository: ChatRepository,
    private val modelCatalog: ModelCatalogRepository,
    private val artifactStageBus: ArtifactStageBus,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val conversationId: Long = savedStateHandle.get<Long>("id")
        ?: savedStateHandle.get<String>("id")?.toLongOrNull()
        ?: error(context.getString(R.string.missing_conversation_id))

    private val errorsFlow = MutableSharedFlow<String>(extraBufferCapacity = 2)
    val errors = errorsFlow.asSharedFlow()

    private val navFlow = MutableSharedFlow<MindMapNav>(extraBufferCapacity = 1)
    val nav = navFlow.asSharedFlow()

    private val conversationFlow = chatRepository.observeConversation(conversationId)
    private val catalogFlow = conversationFlow.flatMapLatest { conversation ->
        if (conversation == null) flowOf(emptyList())
        else modelCatalog.observe(conversation.provider)
    }

    val state: StateFlow<MindMapUiState> = combine(
        conversationFlow,
        chatRepository.observeMessages(conversationId),
        catalogFlow,
        chatRepository.isGenerating(conversationId),
    ) { conversation, messages, catalog, generating ->
        val layout = MindMapGraph.build(messages, conversation?.leafMessageId ?: 0L)
        MindMapUiState(
            conversation = conversation,
            messages = messages,
            layout = layout,
            catalog = catalog,
            generating = generating,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MindMapUiState())

    fun canMerge(idA: Long, idB: Long): Boolean =
        BranchMerge.canMerge(state.value.messages, idA, idB)

    fun switchTo(nodeId: Long) {
        if (state.value.generating) {
            errorsFlow.tryEmit(context.getString(R.string.mindmap_busy))
            return
        }
        viewModelScope.launch {
            val reason = chatRepository.switchBranch(conversationId, nodeId)
            if (reason == null) {
                navFlow.emit(MindMapNav.BackToChat)
            } else {
                errorsFlow.tryEmit(reason)
            }
        }
    }

    fun forkFrom(nodeId: Long, prompt: String, modelOverride: String?) {
        if (state.value.generating) {
            errorsFlow.tryEmit(context.getString(R.string.mindmap_busy))
            return
        }
        viewModelScope.launch {
            val reason = chatRepository.forkFromNode(
                conversationId = conversationId,
                nodeId = nodeId,
                text = prompt,
                modelOverride = modelOverride,
            )
            if (reason == null) {
                navFlow.emit(MindMapNav.BackToChat)
            } else {
                errorsFlow.tryEmit(reason)
            }
        }
    }

    fun merge(
        branchALeafId: Long,
        branchBLeafId: Long,
        mode: MergeMode,
        instruction: String,
    ) {
        if (state.value.generating) {
            errorsFlow.tryEmit(context.getString(R.string.mindmap_busy))
            return
        }
        viewModelScope.launch {
            val reason = chatRepository.mergeBranches(
                conversationId = conversationId,
                branchALeafId = branchALeafId,
                branchBLeafId = branchBLeafId,
                mode = mode,
                userInstruction = instruction,
            )
            if (reason == null) {
                navFlow.emit(MindMapNav.BackToChat)
            } else {
                errorsFlow.tryEmit(reason)
            }
        }
    }

    fun openNodeArtifact(node: MindMapNode) {
        val fallback = context.getString(R.string.artifact_default_title)
        val extracted = ArtifactExtractor.firstArtifact(node.message.content, fallback) ?: return
        artifactStageBus.openLive(
            LiveArtifactDraft(
                title = extracted.title,
                kind = extracted.kind,
                code = extracted.code,
                conversationId = conversationId,
                messageId = node.message.id,
            ),
        )
        navFlow.tryEmit(MindMapNav.ArtifactLive)
    }

    fun branchHasArtifacts(leafId: Long): Boolean {
        val all = state.value.messages
        return BranchMerge.ancestors(all, leafId).any { ArtifactExtractor.hasArtifact(it.content) }
    }
}
