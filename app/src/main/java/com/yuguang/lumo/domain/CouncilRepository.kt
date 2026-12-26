package com.yuguang.lumo.domain

import com.yuguang.lumo.domain.council.CouncilSeat
import com.yuguang.lumo.domain.council.CouncilSession
import com.yuguang.lumo.domain.model.ProviderId
import kotlinx.coroutines.flow.Flow

interface CouncilRepository {
    fun observeSessions(limit: Int = 30): Flow<List<CouncilSession>>

    fun observeSession(sessionId: Long): Flow<CouncilSession?>

    /** Includes setup-to-cleanup lifetime, even before a STREAMING entry reaches Room. */
    fun observeRunningSessions(): Flow<Set<Long>>

    suspend fun startSession(
        topic: String,
        seats: List<CouncilSeat>,
        judgeProvider: ProviderId,
        judgeModel: String,
    ): Long

    suspend fun nextRebuttalRound(sessionId: Long, interjection: String = ""): String?

    suspend fun runVerdict(sessionId: Long): String?

    suspend fun generateDecisionArtifact(sessionId: Long): Result<String>

    fun stop(sessionId: Long)

    suspend fun delete(sessionId: Long)
}
