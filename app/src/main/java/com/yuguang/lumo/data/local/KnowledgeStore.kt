package com.yuguang.lumo.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "knowledge_docs")
data class KnowledgeDocEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val mime: String,
    val charCount: Int,
    val chunkCount: Int,
    val enabled: Boolean,
    val createdAt: Long,
)

@Entity(
    tableName = "knowledge_chunks",
    foreignKeys = [
        ForeignKey(
            entity = KnowledgeDocEntity::class,
            parentColumns = ["id"],
            childColumns = ["docId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("docId")],
)
data class KnowledgeChunkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val docId: Long,
    val chunkIndex: Int,
    val content: String,
)

data class EnabledChunkRow(
    val id: Long,
    val docId: Long,
    val docTitle: String,
    val chunkIndex: Int,
    val content: String,
)

@Dao
interface KnowledgeDao {
    @Query("SELECT * FROM knowledge_docs ORDER BY createdAt DESC, id DESC")
    fun observeDocs(): Flow<List<KnowledgeDocEntity>>

    @Query("SELECT COUNT(*) FROM knowledge_docs WHERE enabled = 1")
    suspend fun enabledDocCount(): Int

    @Query(
        """
        SELECT c.id, c.docId, d.title AS docTitle, c.chunkIndex, c.content
        FROM knowledge_chunks c
        INNER JOIN knowledge_docs d ON d.id = c.docId
        WHERE d.enabled = 1
        ORDER BY c.docId ASC, c.chunkIndex ASC
        """,
    )
    suspend fun getEnabledChunks(): List<EnabledChunkRow>

    @Insert
    suspend fun insertDoc(entity: KnowledgeDocEntity): Long

    @Insert
    suspend fun insertChunks(entities: List<KnowledgeChunkEntity>)

    @Transaction
    suspend fun insertDocument(entity: KnowledgeDocEntity, chunks: List<String>): Long {
        val id = insertDoc(entity)
        insertChunks(chunks.mapIndexed { index, content ->
            KnowledgeChunkEntity(docId = id, chunkIndex = index, content = content)
        })
        return id
    }

    @Query("UPDATE knowledge_docs SET enabled = :enabled WHERE id = :id")
    suspend fun setDocEnabled(id: Long, enabled: Boolean)

    @Query("DELETE FROM knowledge_docs WHERE id = :id")
    suspend fun deleteDoc(id: Long)
}
