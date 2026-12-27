package com.yuguang.lumo.data.local

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/** provider、model 存在会话上。换模型只改这一行，不改已经发出的消息。 */
@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val provider: String,
    val model: String,
    val systemPrompt: String,
    val updatedAt: Long,
    /** 置顶会话排在列表最前。 */
    val pinned: Boolean = false,
    /** 是否请求深度思考。免费车道的思考与正文共享输出额度，默认关闭。 */
    val thinking: Boolean = false,
    /**
     * 当前激活分支的叶子消息。0 表示未初始化（老数据迁移前的默认值）。
     * 会话历史按 leaf 沿 parentId 回溯，切分支只改这一列。
     */
    val leafMessageId: Long = 0,
    @ColumnInfo(defaultValue = "0") val archived: Boolean = false,
    /** 仅用户明确永久删除才清理。还原时保留原先的归档和置顶状态。 */
    @ColumnInfo(defaultValue = "0") val trashedAt: Long = 0L,
)

@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversationId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("conversationId"), Index("parentId"), Index(value = ["conversationId", "createdAt", "id"])],
)
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val conversationId: Long,
    val role: String,
    val content: String,
    val reasoning: String = "",
    val status: String,
    val error: String = "",
    val createdAt: Long,
    /** 本轮请求的输入/输出 token，用量面板用；0 表示上游没给。 */
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    /** 本轮工具调用的轨迹（JSON 行），界面折叠展示。 */
    val toolTrace: String = "",
    /**
     * 消息树的父节点；0 表示一条链的起点。
     * 分支由「同一 parentId 下多条子消息」表达，老数据迁移后是一条单链。
     */
    val parentId: Long = 0,
)

@Entity(
    tableName = "message_attachments",
    foreignKeys = [
        ForeignKey(
            entity = MessageEntity::class,
            parentColumns = ["id"],
            childColumns = ["messageId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("messageId"), Index("conversationId"), Index("localPath")],
)
data class AttachmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val messageId: Long,
    val conversationId: Long,
    val localPath: String,
    val mime: String,
    val source: String,
    val remoteUrl: String = "",
    val sortOrder: Int = 0,
)

/** 列表页用的会话摘要：带最后一条消息预览与累计 token。 */
data class ConversationSummaryRow(
    val id: Long,
    val title: String,
    val provider: String,
    val model: String,
    val systemPrompt: String,
    val updatedAt: Long,
    val pinned: Boolean,
    val thinking: Boolean,
    val preview: String?,
    /** 会话累计 token；上游没给 usage 时为 0，界面不显示。 */
    val totalTokens: Int,
    val archived: Boolean,
    val trashedAt: Long,
    val hasAttachments: Boolean,
)

data class LibraryRow(
    val id: Long,
    val title: String,
    val provider: String,
    val model: String,
    val updatedAt: Long,
    val pinned: Boolean,
    val archived: Boolean,
    val trashedAt: Long,
    val hasAttachments: Boolean,
    val preview: String?,
)

data class ConversationStamp(
    val id: Long,
    val title: String,
    val archived: Boolean,
    val pinned: Boolean,
    val trashedAt: Long,
    val updatedAt: Long,
    val hasMessages: Boolean,
    val streaming: Boolean,
)

@Dao
interface ConversationDao {
    @Query("SELECT * FROM conversations WHERE trashedAt = 0 ORDER BY pinned DESC, updatedAt DESC")
    fun observeAll(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE id = :id AND trashedAt = 0")
    fun observe(id: Long): Flow<ConversationEntity?>

    @Query("SELECT * FROM conversations WHERE id = :id AND trashedAt = 0")
    suspend fun get(id: Long): ConversationEntity?

    /** 列表页：会话 + 最后一条消息预览 + 累计 token，置顶优先。 */
    @Query(
        "SELECT c.id AS id, c.title AS title, c.provider AS provider, c.model AS model, " +
            "c.systemPrompt AS systemPrompt, c.updatedAt AS updatedAt, c.pinned AS pinned, " +
            "c.thinking AS thinking, c.archived AS archived, c.trashedAt AS trashedAt, " +
            "EXISTS(SELECT 1 FROM message_attachments a WHERE a.conversationId = c.id) AS hasAttachments, " +
            "(SELECT substr(m.content, 1, 192) FROM messages m WHERE m.conversationId = c.id " +
            "ORDER BY m.createdAt DESC, m.id DESC LIMIT 1) AS preview, " +
            "(SELECT COALESCE(SUM(m2.promptTokens + m2.completionTokens), 0) FROM messages m2 " +
            "WHERE m2.conversationId = c.id) AS totalTokens " +
            "FROM conversations c WHERE (:includeTrash OR c.trashedAt = 0) ORDER BY c.pinned DESC, c.updatedAt DESC, c.id DESC",
    )
    fun observeSummaries(includeTrash: Boolean = false): Flow<List<ConversationSummaryRow>>

    /** Home does not render a system prompt or aggregate usage. Load only the visible fields. */
    @Query(
        """
        SELECT c.id AS id, c.title AS title, c.provider AS provider, c.model AS model,
               c.updatedAt AS updatedAt, c.pinned AS pinned, c.archived AS archived, c.trashedAt AS trashedAt,
               c.id IN (SELECT a.conversationId FROM message_attachments a) AS hasAttachments,
               (SELECT substr(m.content, 1, 192) FROM messages m WHERE m.conversationId = c.id
                ORDER BY m.createdAt DESC, m.id DESC LIMIT 1) AS preview
        FROM conversations c ORDER BY c.pinned DESC, c.updatedAt DESC, c.id DESC
        """,
    )
    fun observeLibraryRows(): Flow<List<LibraryRow>>

    /** Reuse only the ephemeral, untouched placeholder created by this process. */
    @Query(
        "SELECT EXISTS(SELECT 1 FROM conversations c WHERE c.id=:id AND c.title='' " +
            "AND c.trashedAt=0 AND c.archived=0 AND c.pinned=0 AND c.thinking=0 AND c.leafMessageId=0 " +
            "AND c.provider=:provider AND c.model=:model AND c.systemPrompt=:prompt " +
            "AND NOT EXISTS(SELECT 1 FROM messages m WHERE m.conversationId=c.id) " +
            "AND NOT EXISTS(SELECT 1 FROM message_attachments a WHERE a.conversationId=c.id))",
    )
    suspend fun isBlankPlaceholder(id: Long, provider: String, model: String, prompt: String): Boolean

    @Query("UPDATE conversations SET pinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: Long, pinned: Boolean)

    @Query("UPDATE conversations SET thinking = :thinking WHERE id = :id")
    suspend fun setThinking(id: Long, thinking: Boolean)

    /** 分支游标：当前激活路径的叶子消息。0 表示未初始化。 */
    @Query("UPDATE conversations SET leafMessageId = :messageId WHERE id = :id")
    suspend fun setLeaf(id: Long, messageId: Long)

    /**
     * 只更新会话的标题/模型/更新时间。
     *
     * 生成过程中会先插入新消息再改会话；若用整行 update(entity)，
     * 会用旧快照里的 leafMessageId 覆盖刚推进的游标，分支立刻回退。
     */
    @Query("UPDATE conversations SET title = :title, model = :model, updatedAt = :updatedAt WHERE id = :id")
    suspend fun touch(id: Long, title: String, model: String, updatedAt: Long)

    @Query("SELECT leafMessageId FROM conversations WHERE id = :id")
    suspend fun leaf(id: Long): Long?

    @Query("UPDATE conversations SET title = :title WHERE id = :id")
    suspend fun rename(id: Long, title: String)

    @Query(
        "SELECT id, title, archived, pinned, trashedAt, updatedAt, " +
            "EXISTS(SELECT 1 FROM messages m WHERE m.conversationId = conversations.id) AS hasMessages, " +
            "EXISTS(SELECT 1 FROM messages s WHERE s.conversationId = conversations.id AND s.status = 'STREAMING') AS streaming " +
            "FROM conversations WHERE id IN (:ids)",
    )
    suspend fun selectionState(ids: List<Long>): List<ConversationStamp>

    // 整理时按会话去重，不能拿首页最多 60 条的消息预览当作全部匹配项。
    @Query(
        "SELECT c.id FROM conversations c WHERE (:trash OR c.archived = :archived) AND (c.trashedAt > 0) = :trash " +
            "AND EXISTS (SELECT 1 FROM messages m WHERE m.conversationId=c.id " +
            "AND m.content LIKE :pattern ESCAPE '!')",
    )
    suspend fun containingMessages(pattern: String, archived: Boolean, trash: Boolean): List<Long>

    @Query("UPDATE conversations SET archived = :value WHERE id IN (:ids) AND trashedAt = 0")
    suspend fun archiveAll(ids: List<Long>, value: Boolean): Int

    @Query("UPDATE conversations SET pinned = :value WHERE id IN (:ids) AND trashedAt = 0")
    suspend fun pinAll(ids: List<Long>, value: Boolean): Int

    @Query("UPDATE conversations SET trashedAt = :now WHERE id IN (:ids) AND trashedAt = 0")
    suspend fun trash(ids: List<Long>, now: Long): Int

    @Query("UPDATE conversations SET trashedAt = 0 WHERE id IN (:ids) AND trashedAt > 0")
    suspend fun restore(ids: List<Long>): Int

    @Query("DELETE FROM conversations WHERE id IN (:ids) AND trashedAt > 0")
    suspend fun purgeTrash(ids: List<Long>): Int

    /** 备份保留归档，不导出最近删除。 */
    @Query("SELECT * FROM conversations WHERE trashedAt = 0 ORDER BY updatedAt DESC")
    suspend fun all(): List<ConversationEntity>

    @Insert
    suspend fun insert(entity: ConversationEntity): Long

    @Update
    suspend fun update(entity: ConversationEntity)

    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface MessageDao {
    /**
     * One indexed statement disambiguates a dangling cursor from two Room flows arriving
     * out of order. A live cursor (or a newer one in the DB) means wait for the other flow.
     */
    @Query(
        """
        SELECT CASE
            WHEN c.leafMessageId != :cursor OR EXISTS (
                SELECT 1 FROM messages m WHERE m.id = :cursor AND m.conversationId = c.id
            ) THEN 0
            ELSE (
                SELECT m.id FROM messages m WHERE m.conversationId = c.id
                ORDER BY m.createdAt DESC, m.id DESC LIMIT 1
            )
        END FROM conversations c WHERE c.id = :conversationId AND c.trashedAt = 0
        """,
    )
    suspend fun missingLeafFallback(conversationId: Long, cursor: Long): Long?

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY createdAt ASC, id ASC")
    fun observe(conversationId: Long): Flow<List<MessageEntity>>

    /** 导出备份时按时间顺序取整个会话的消息。 */
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY createdAt ASC, id ASC")
    suspend fun list(conversationId: Long): List<MessageEntity>

    /** 分支：同一父节点下的所有子消息，按时间升序（兄弟切换器用）。 */
    @Query(
        "SELECT * FROM messages WHERE conversationId = :conversationId AND parentId = :parentId " +
            "ORDER BY createdAt ASC, id ASC",
    )
    suspend fun children(conversationId: Long, parentId: Long): List<MessageEntity>

    @Query(
        "SELECT * FROM messages WHERE conversationId = :conversationId AND status = 'DONE' " +
            "ORDER BY createdAt DESC, id DESC LIMIT :limit",
    )
    suspend fun recentDone(conversationId: Long, limit: Int): List<MessageEntity>

    @Query(
        "SELECT * FROM messages WHERE conversationId = :conversationId AND status = 'DONE' " +
            "AND role = 'USER' ORDER BY createdAt DESC, id DESC LIMIT 1",
    )
    suspend fun lastDoneUser(conversationId: Long): MessageEntity?

    @Query(
        "SELECT * FROM messages WHERE conversationId = :conversationId " +
            "ORDER BY createdAt DESC, id DESC LIMIT 1",
    )
    suspend fun latest(conversationId: Long): MessageEntity?

    @Insert
    suspend fun insert(entity: MessageEntity): Long

    @Insert
    suspend fun insertTurnAttachments(rows: List<AttachmentEntity>)

    @Query("SELECT leafMessageId FROM conversations WHERE id = :id AND trashedAt = 0")
    suspend fun activeCursor(id: Long): Long?

    @Query("SELECT EXISTS(SELECT 1 FROM messages WHERE conversationId = :id AND id = :node)")
    suspend fun containsMessage(id: Long, node: Long): Boolean

    @Query(
        "UPDATE conversations SET leafMessageId = :leaf, model = :model, updatedAt = :time, " +
            "title = CASE WHEN title = :expectedTitle THEN :title ELSE title END " +
            "WHERE id = :id AND trashedAt = 0 AND leafMessageId = :expectedLeaf",
    )
    suspend fun commitTurn(
        id: Long, leaf: Long, model: String, time: Long, expectedTitle: String, title: String, expectedLeaf: Long,
    ): Int

    // Do not acknowledge a send before both the question and its active reply exist.
    // A disappearing conversation, stale branch or attachment error rolls everything back.
    @Transaction
    suspend fun beginTurn(
        conversation: ConversationEntity,
        user: MessageEntity?,
        attachments: List<AttachmentEntity>,
        pending: MessageEntity,
        title: String,
    ): StartedTurn {
        val id = conversation.id
        val cursor = activeCursor(id) ?: throw ConversationUnavailable()
        if (cursor != conversation.leafMessageId) throw BranchChanged()
        val previous = if (cursor > 0 && !containsMessage(id, cursor)) missingLeafFallback(id, cursor) ?: 0L else cursor
        val parent = if (pending.parentId == cursor) previous else pending.parentId
        if (parent != 0L && parent != previous && !containsMessage(id, parent)) throw BranchChanged()
        val userId = user?.let { insert(it.copy(parentId = parent)) } ?: 0L
        if (attachments.isNotEmpty()) {
            check(userId != 0L)
            insertTurnAttachments(attachments.map { it.copy(messageId = userId) })
        }
        val historyLeaf = userId.takeIf { it != 0L } ?: parent
        val assistant = insert(pending.copy(parentId = historyLeaf))
        if (commitTurn(id, assistant, conversation.model, pending.createdAt, conversation.title, title, cursor) != 1) {
            throw ConversationUnavailable()
        }
        return StartedTurn(assistant, historyLeaf, userId.takeIf { it != 0L } ?: previous)
    }

    @Transaction
    suspend fun discardPending(conversationId: Long, assistantId: Long, fallbackLeaf: Long) {
        if (removePending(conversationId, assistantId) == 1) {
            restoreLeafIfSelected(conversationId, assistantId, fallbackLeaf)
        }
    }

    @Query(
        "DELETE FROM messages WHERE conversationId = :conversationId AND id = :assistantId " +
            "AND role = 'ASSISTANT' AND status = 'STREAMING'",
    )
    suspend fun removePending(conversationId: Long, assistantId: Long): Int

    @Query(
        "UPDATE conversations SET leafMessageId = :fallbackLeaf " +
            "WHERE id = :conversationId AND leafMessageId = :assistantId",
    )
    suspend fun restoreLeafIfSelected(conversationId: Long, assistantId: Long, fallbackLeaf: Long)

    /** 编辑并分支：按 id 取目标消息，用它定位同级的父节点。 */
    @Query("SELECT * FROM messages WHERE id = :id")
    suspend fun byId(id: Long): MessageEntity?

    @Query("DELETE FROM messages WHERE id = :id")
    suspend fun delete(id: Long)

    @Query(
        "UPDATE messages SET content = :content, reasoning = :reasoning, status = :status, error = :error " +
            "WHERE id = :id",
    )
    suspend fun updateBody(id: Long, content: String, reasoning: String, status: String, error: String)

    @Query(
        "UPDATE messages SET promptTokens = :prompt, completionTokens = :completion WHERE id = :id",
    )
    suspend fun updateUsage(id: Long, prompt: Int, completion: Int)

    @Query("UPDATE messages SET toolTrace = :trace WHERE id = :id")
    suspend fun updateToolTrace(id: Long, trace: String)

}

data class StartedTurn(val assistantId: Long, val historyLeaf: Long, val fallbackLeaf: Long)
class ConversationUnavailable : IllegalStateException()
class BranchChanged : IllegalStateException()

@Dao
interface AttachmentDao {
    @Query("SELECT DISTINCT localPath FROM message_attachments WHERE conversationId IN (:ids)")
    suspend fun pathsForConversations(ids: List<Long>): List<String>

    @Query("SELECT DISTINCT localPath FROM message_attachments WHERE localPath IN (:paths)")
    suspend fun referencedPaths(paths: List<String>): List<String>

    @Query("SELECT * FROM message_attachments WHERE conversationId = :conversationId ORDER BY sortOrder ASC, id ASC")
    fun observeForConversation(conversationId: Long): Flow<List<AttachmentEntity>>

    @Query("SELECT * FROM message_attachments WHERE messageId = :messageId ORDER BY sortOrder ASC, id ASC")
    suspend fun forMessage(messageId: Long): List<AttachmentEntity>

    /** 一次取回多条消息的用户附图，避免按消息逐条查询。 */
    @Query(
        "SELECT * FROM message_attachments WHERE messageId IN (:messageIds) " +
            "AND source = 'USER' ORDER BY sortOrder ASC, id ASC",
    )
    suspend fun forUserMessages(messageIds: List<Long>): List<AttachmentEntity>

    @Query("SELECT * FROM message_attachments WHERE conversationId = :conversationId")
    suspend fun forConversation(conversationId: Long): List<AttachmentEntity>

    @Insert
    suspend fun insert(entity: AttachmentEntity): Long

    @Insert
    suspend fun insertAll(entities: List<AttachmentEntity>)
}
