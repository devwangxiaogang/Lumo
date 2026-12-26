package com.yuguang.lumo.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "mcp_servers")
data class McpServerEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val endpoint: String,
    val authHeader: String,
    val enabled: Boolean,
    val toolsJson: String,
    val lastSyncedAt: Long,
    val lastError: String,
    val createdAt: Long,
)

@Dao
interface McpDao {
    @Query("SELECT * FROM mcp_servers ORDER BY createdAt DESC, id DESC")
    fun observeAll(): Flow<List<McpServerEntity>>

    @Query("SELECT * FROM mcp_servers WHERE enabled = 1")
    suspend fun getEnabled(): List<McpServerEntity>

    @Query("SELECT * FROM mcp_servers WHERE id = :id")
    suspend fun get(id: Long): McpServerEntity?

    @Insert
    suspend fun insert(entity: McpServerEntity): Long

    @Query("""
        UPDATE mcp_servers SET
            enabled = CASE WHEN endpoint != :endpoint OR authHeader != :authHeader THEN 0 ELSE enabled END,
            toolsJson = CASE WHEN endpoint != :endpoint OR authHeader != :authHeader THEN '[]' ELSE toolsJson END,
            lastError = CASE WHEN endpoint != :endpoint OR authHeader != :authHeader THEN '' ELSE lastError END,
            lastSyncedAt = CASE WHEN endpoint != :endpoint OR authHeader != :authHeader THEN 0 ELSE lastSyncedAt END,
            name = :name, endpoint = :endpoint, authHeader = :authHeader WHERE id = :id
    """)
    suspend fun updateMeta(id: Long, name: String, endpoint: String, authHeader: String)

    @Query("UPDATE mcp_servers SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query("UPDATE mcp_servers SET toolsJson = :toolsJson, lastSyncedAt = :syncedAt, lastError = :lastError WHERE id = :id AND endpoint = :endpoint AND authHeader = :authHeader")
    suspend fun updateSyncResult(id: Long, endpoint: String, authHeader: String, toolsJson: String, syncedAt: Long, lastError: String): Int

    @Query("DELETE FROM mcp_servers WHERE id = :id")
    suspend fun delete(id: Long)
}
