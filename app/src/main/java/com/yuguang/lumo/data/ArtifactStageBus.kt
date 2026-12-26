package com.yuguang.lumo.data

import com.yuguang.lumo.domain.artifact.ArtifactKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** 从聊天或思绪画卷进入「活体画卷」实时预览时的内存草稿。 */
data class LiveArtifactDraft(
    val title: String,
    val kind: ArtifactKind,
    val code: String,
    val conversationId: Long = 0L,
    val messageId: Long = 0L,
    val savedId: Long? = null,
    val sandboxKey: String = "draft-${UUID.randomUUID()}",
)

/**
 * 活体画卷状态总线：不在读取时清空，避免屏幕旋转或重组丢失当前正在运行的造物。
 * 每次从外部打开新造物时调用 [openLive] 覆盖。
 */
@Singleton
class ArtifactStageBus @Inject constructor() {
    private val state = MutableStateFlow<LiveArtifactDraft?>(null)
    val current: StateFlow<LiveArtifactDraft?> = state.asStateFlow()

    fun openLive(draft: LiveArtifactDraft) {
        state.value = draft
    }

    fun updateSavedId(sandboxKey: String, id: Long) {
        state.update { draft ->
            if (draft?.sandboxKey == sandboxKey) draft.copy(savedId = id) else draft
        }
    }
}
