package com.yuguang.lumo.domain

import android.net.Uri
import com.yuguang.lumo.domain.mindmap.MergeMode
import com.yuguang.lumo.domain.model.ChatMessage
import com.yuguang.lumo.domain.model.Conversation
import com.yuguang.lumo.domain.model.ImageGenerationRoute
import com.yuguang.lumo.domain.model.ProviderId
import kotlinx.coroutines.flow.Flow

/** 分享进来、还没被发送的草稿。只在内存里存活，进程重启即丢弃。 */
data class ChatDraft(
    val text: String = "",
    val uris: List<Uri> = emptyList(),
)

interface ChatRepository {
    fun observeConversations(): Flow<List<Conversation>>

    /** 整理入口专用；普通列表、工作台和备份不展示最近删除。 */
    fun observeLibrary(): Flow<List<Conversation>> = observeConversations()

    /** 正在生成或仍有待接收草稿的会话不允许批量移动。 */
    fun protectedConversationIds(): Set<Long> = emptySet()

    fun observeConversation(id: Long): Flow<Conversation?>

    fun observeMessages(conversationId: Long): Flow<List<ChatMessage>>

    /**
     * Only when the observed cursor is absent from the observed rows.
     * Empty: conversation gone, zero: Room deliveries crossed, positive: verified replacement.
     */
    suspend fun missingLeafFallback(conversationId: Long, cursor: Long): Long?

    fun isGenerating(conversationId: Long): Flow<Boolean>

    suspend fun createConversation(provider: ProviderId, model: String): Long

    /** Only an explicit tap on New chat can reuse the immediately previous untouched placeholder. */
    suspend fun openBlank(provider: ProviderId, model: String): Long = createConversation(provider, model)

    suspend fun updateModel(conversationId: Long, model: String): String?

    suspend fun updateSystemPrompt(conversationId: Long, prompt: String): String?

    suspend fun deleteConversation(id: Long)

    suspend fun setPinned(id: Long, pinned: Boolean)

    /** 切换深度思考；只影响后续消息。 */
    suspend fun setThinking(id: Long, thinking: Boolean)

    /** 分享进来的文字先作为草稿，界面预填但不自动发送。 */
    suspend fun setDraft(conversationId: Long, text: String)

    /** 分享进来的图片先挂到会话上，界面预填但不自动发送。 */
    suspend fun setDraftImages(conversationId: Long, uris: List<Uri>)

    /** 取出并清空草稿；没有草稿时返回 null。 */
    fun takeDraft(conversationId: Long): ChatDraft?

    suspend fun renameConversation(id: Long, title: String)

    /** 问题和回复占位成功落库后返回 null。否则保留草稿并展示原因，不等待模型回包。 */
    suspend fun send(
        conversationId: Long,
        text: String,
        imageUris: List<Uri> = emptyList(),
        drawMode: Boolean = false,
        expectedImageRoute: ImageGenerationRoute? = null,
    ): String?

    suspend fun retry(conversationId: Long): String?

    /**
     * 编辑并分支：在 [messageId] 的父节点下插入新的用户消息并生成。
     * 返回 null 表示已开始，否则是需要展示给用户的原因。
     */
    suspend fun editAndSend(conversationId: Long, messageId: Long, newText: String): String?

    /**
     * 切分支：把会话叶子指向 [messageId] 子树里最深的那条，再沿此路径显示历史。
     * 返回 null 表示成功。
     */
    suspend fun switchBranch(conversationId: Long, messageId: Long): String?

    /**
     * 从指定节点裂变出一条新分支（USER 节点同级分叉，ASSISTANT 节点向下追问）。
     * 可选覆盖模型，返回 null 表示已开始生成。
     */
    suspend fun forkFromNode(
        conversationId: Long,
        nodeId: Long,
        text: String,
        modelOverride: String? = null,
    ): String?

    /**
     * 将两条平行分支进行融合或对比，在安全祖先节点下长出新分支。
     * 返回 null 表示已开始生成。
     */
    suspend fun mergeBranches(
        conversationId: Long,
        branchALeafId: Long,
        branchBLeafId: Long,
        mode: MergeMode,
        userInstruction: String = "",
    ): String?

    fun stop(conversationId: Long)
}
