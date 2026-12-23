package com.yuguang.lumo.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * 收藏到「造物阁」的离线交互微应用（HTML / SVG / Mermaid）。
 *
 * 刻意不建外键到 conversations/messages：用户删除源会话后，
 * 自己珍藏的离线小工具仍能长期保留、零联网离线运行。
 */
@Entity(
    tableName = "artifacts",
    indices = [
        Index("conversationId"),
        Index("pinned"),
        Index("updatedAt"),
    ],
)
data class ArtifactEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val kind: String,
    val code: String,
    val conversationId: Long = 0,
    val messageId: Long = 0,
    val pinned: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long,
)

@Dao
interface ArtifactDao {
    @Query("SELECT * FROM artifacts ORDER BY pinned DESC, updatedAt DESC, id DESC")
    fun observeAll(): Flow<List<ArtifactEntity>>

    @Query("SELECT * FROM artifacts WHERE id = :id")
    fun observe(id: Long): Flow<ArtifactEntity?>

    @Query("SELECT * FROM artifacts WHERE id = :id")
    suspend fun get(id: Long): ArtifactEntity?

    @Query("SELECT * FROM artifacts ORDER BY pinned DESC, updatedAt DESC, id DESC")
    suspend fun all(): List<ArtifactEntity>

    @Query("SELECT * FROM artifacts WHERE messageId = :messageId AND kind = :kind LIMIT 1")
    suspend fun findByMessageAndKind(messageId: Long, kind: String): ArtifactEntity?

    @Insert
    suspend fun insert(entity: ArtifactEntity): Long

    @Update
    suspend fun update(entity: ArtifactEntity)

    @Query("UPDATE artifacts SET pinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: Long, pinned: Boolean)

    @Query("UPDATE artifacts SET title = :title, updatedAt = :updatedAt WHERE id = :id")
    suspend fun rename(id: Long, title: String, updatedAt: Long)

    @Query("UPDATE artifacts SET code = :code, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateCode(id: Long, code: String, updatedAt: Long)

    @Query("DELETE FROM artifacts WHERE id = :id")
    suspend fun delete(id: Long)
}
