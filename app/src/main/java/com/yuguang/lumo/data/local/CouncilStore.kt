package com.yuguang.lumo.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "council_sessions")
data class CouncilSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val topic: String,
    val seatsJson: String,
    val judgeProvider: String,
    val judgeModel: String,
    val currentRound: Int,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(
    tableName = "council_entries",
    foreignKeys = [
        ForeignKey(
            entity = CouncilSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("sessionId")],
)
data class CouncilEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val round: Int,
    val seatId: String,
    val speakerName: String,
    val roleTitle: String,
    val provider: String,
    val model: String,
    val kind: String,
    val content: String,
    val reasoning: String,
    val status: String,
    val error: String,
    val createdAt: Long,
)

@Dao
interface CouncilDao {
    @Query("SELECT * FROM council_sessions ORDER BY updatedAt DESC, id DESC LIMIT :limit")
    fun observeSessions(limit: Int = 30): Flow<List<CouncilSessionEntity>>

    @Query("SELECT * FROM council_sessions WHERE id = :id")
    fun observeSession(id: Long): Flow<CouncilSessionEntity?>

    @Query("SELECT * FROM council_sessions WHERE id = :id")
    suspend fun getSession(id: Long): CouncilSessionEntity?

    @Query("SELECT * FROM council_entries WHERE sessionId = :sessionId ORDER BY round ASC, id ASC")
    fun observeEntries(sessionId: Long): Flow<List<CouncilEntryEntity>>

    @Query("SELECT * FROM council_entries WHERE sessionId = :sessionId ORDER BY round ASC, id ASC")
    suspend fun getEntries(sessionId: Long): List<CouncilEntryEntity>

    @Insert
    suspend fun insertSession(entity: CouncilSessionEntity): Long

    @Insert
    suspend fun insertEntry(entity: CouncilEntryEntity): Long

    @Query(
        "UPDATE council_entries SET content = :content, reasoning = :reasoning, status = :status, error = :error WHERE id = :id",
    )
    suspend fun updateEntry(id: Long, content: String, reasoning: String, status: String, error: String)

    @Query("UPDATE council_sessions SET currentRound = :round, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateRound(id: Long, round: Int, updatedAt: Long)

    @Query("UPDATE council_sessions SET updatedAt = :updatedAt WHERE id = :id")
    suspend fun touchSession(id: Long, updatedAt: Long)

    @Query("DELETE FROM council_sessions WHERE id = :id")
    suspend fun deleteSession(id: Long)
}
