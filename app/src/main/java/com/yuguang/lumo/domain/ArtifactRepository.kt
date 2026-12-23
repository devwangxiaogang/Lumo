package com.yuguang.lumo.domain

import com.yuguang.lumo.domain.artifact.Artifact
import com.yuguang.lumo.domain.artifact.ArtifactKind
import kotlinx.coroutines.flow.Flow

interface ArtifactRepository {
    fun observeAll(): Flow<List<Artifact>>

    fun observe(id: Long): Flow<Artifact?>

    suspend fun get(id: Long): Artifact?

    suspend fun save(
        title: String,
        kind: ArtifactKind,
        code: String,
        conversationId: Long = 0L,
        messageId: Long = 0L,
    ): Long

    suspend fun rename(id: Long, title: String)

    suspend fun setPinned(id: Long, pinned: Boolean)

    suspend fun updateCode(id: Long, code: String)

    suspend fun delete(id: Long)
}
