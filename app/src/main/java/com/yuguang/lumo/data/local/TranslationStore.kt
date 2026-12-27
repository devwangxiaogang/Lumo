package com.yuguang.lumo.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/** 翻译记录和聊天会话分开。kind 为 TEXT、LIVE、PHOTO 或 FACE。 */
@Entity(tableName = "translations")
data class TranslationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    val sourceLang: String,
    val targetLang: String,
    val sourceText: String,
    val targetText: String,
    val option: String,
    val createdAt: Long,
)

@Dao
interface TranslationDao {
    @Query("SELECT * FROM translations ORDER BY createdAt DESC, id DESC")
    fun observeAll(): Flow<List<TranslationEntity>>

    @Insert
    suspend fun insert(entity: TranslationEntity)

    @Query("DELETE FROM translations WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM translations WHERE kind = :kind AND id IN (:ids)")
    suspend fun deleteChunk(kind: String, ids: List<Long>): Int

    /** Keep older SQLite bind limits and all-or-nothing deletion for large selections. */
    @Transaction
    suspend fun deleteSelected(kind: String, ids: List<Long>): Int {
        var removed = 0
        for (chunk in ids.chunked(500)) removed += deleteChunk(kind, chunk)
        return removed
    }
}
