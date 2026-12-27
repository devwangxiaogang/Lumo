package com.yuguang.lumo.data.local

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RawQuery
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow

/**
 * 消息全文索引。
 *
 * FTS4 的 unicode61 分词器不切分中文，所以中文查询走 LIKE 分支（见 [SearchDao]），
 * 这个索引服务英文/数字等以空格分词的查询。
 */
@Fts4(contentEntity = MessageEntity::class)
@Entity(tableName = "messages_fts")
data class MessageFts(
    @ColumnInfo(name = "content") val content: String,
)

/** 跨会话的长期记忆。默认关闭，开启后由助手在回合结束后提炼。 */
@Entity(tableName = "memories", indices = [Index("enabled")])
data class MemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val content: String,
    val tags: String = "",
    val sourceConversationId: Long = 0,
    val createdAt: Long,
    val enabled: Boolean = true,
)

/** 一条搜索命中：所属会话 + 命中消息 + 高亮片段。 */
data class SearchHitRow(
    val conversationId: Long,
    val messageId: Long,
    val title: String,
    val role: String,
    val createdAt: Long,
    val snippet: String,
)

data class LibraryHit(val area: String, val id: Long, val title: String, val detail: String)

@Dao
interface SearchDao {
    /** Search only titles and short excerpts. Never load artifact code or entire documents into the launcher. */
    @Query(
        """
        SELECT * FROM (
            SELECT 'translation' AS area, id, substr(sourceText,1,135) AS title,
                   substr(targetText,1,190) AS detail
            FROM translations
            WHERE sourceText LIKE :pattern ESCAPE '!' OR targetText LIKE :pattern ESCAPE '!'
            ORDER BY createdAt DESC, id DESC LIMIT 4
        )
        UNION ALL
        SELECT * FROM (
            SELECT 'artifact' AS area, id, substr(title,1,135) AS title, kind AS detail
            FROM artifacts WHERE title LIKE :pattern ESCAPE '!'
            ORDER BY pinned DESC, updatedAt DESC, id DESC LIMIT 4
        )
        UNION ALL
        SELECT * FROM (
            SELECT 'memory' AS area, id, substr(content,1,135) AS title, substr(tags,1,100) AS detail
            FROM memories WHERE enabled = 1 AND (content LIKE :pattern ESCAPE '!' OR tags LIKE :pattern ESCAPE '!')
            ORDER BY createdAt DESC, id DESC LIMIT 4
        )
        UNION ALL
        SELECT * FROM (
            SELECT 'knowledge' AS area, d.id AS id, substr(d.title,1,135) AS title,
                COALESCE((SELECT substr(c.content,1,190) FROM knowledge_chunks c
                          WHERE c.docId = d.id AND c.content LIKE :pattern ESCAPE '!'
                          ORDER BY c.chunkIndex LIMIT 1), '') AS detail
            FROM knowledge_docs d WHERE d.enabled = 1 AND
                (d.title LIKE :pattern ESCAPE '!' OR EXISTS (
                    SELECT 1 FROM knowledge_chunks k WHERE k.docId = d.id AND k.content LIKE :pattern ESCAPE '!'
                ))
            ORDER BY d.createdAt DESC, d.id DESC LIMIT 4
        )
        """,
    )
    fun searchLibrary(pattern: String): Flow<List<LibraryHit>>

    @Query("SELECT * FROM translations WHERE id=:id LIMIT 1")
    fun observeTranslation(id: Long): Flow<TranslationEntity?>

    // Keep a stable id for a repeated phrase. Meetings, images and long paragraphs are excluded.
    @Query(
        """
        SELECT MIN(id) FROM translations
        WHERE kind = 'TEXT' AND length(trim(sourceText)) BETWEEN 1 AND 180
            AND length(trim(targetText)) BETWEEN 1 AND 360
        GROUP BY sourceLang, targetLang, sourceText, targetText
        ORDER BY MAX(createdAt) DESC, MIN(id) DESC
        """,
    )
    suspend fun reviewIds(): List<Long>


    /**
     * 两种检索方式共用一条 RawQuery：含中日韩文字时按 LIKE 子串匹配，
     * 纯拉丁查询走 FTS 的 MATCH + snippet 高亮。
     */
    @RawQuery(observedEntities = [MessageEntity::class, ConversationEntity::class])
    fun search(query: SupportSQLiteQuery): Flow<List<SearchHitRow>>
}

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memories ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<MemoryEntity>>

    @Query("SELECT * FROM memories WHERE enabled = 1 ORDER BY createdAt DESC LIMIT :limit")
    suspend fun active(limit: Int): List<MemoryEntity>

    @Query("SELECT content FROM memories")
    suspend fun allContents(): List<String>

    @Insert
    suspend fun insert(entity: MemoryEntity): Long

    @Query("UPDATE memories SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query("DELETE FROM memories WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM memories WHERE id NOT IN (SELECT id FROM memories ORDER BY createdAt DESC LIMIT :keep)")
    suspend fun trimTo(keep: Int)

    @Query("DELETE FROM memories")
    suspend fun clear()
}
