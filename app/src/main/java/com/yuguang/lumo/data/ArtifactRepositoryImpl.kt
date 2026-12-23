package com.yuguang.lumo.data

import com.yuguang.lumo.data.local.ArtifactDao
import com.yuguang.lumo.data.local.ArtifactEntity
import com.yuguang.lumo.domain.ArtifactRepository
import com.yuguang.lumo.domain.artifact.Artifact
import com.yuguang.lumo.domain.artifact.ArtifactKind
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ArtifactRepositoryImpl @Inject constructor(
    private val artifactDao: ArtifactDao,
) : ArtifactRepository {

    override fun observeAll(): Flow<List<Artifact>> =
        artifactDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    override fun observe(id: Long): Flow<Artifact?> =
        artifactDao.observe(id).map { it?.toDomain() }

    override suspend fun get(id: Long): Artifact? =
        artifactDao.get(id)?.toDomain()

    override suspend fun save(
        title: String,
        kind: ArtifactKind,
        code: String,
        conversationId: Long,
        messageId: Long,
    ): Long {
        val now = System.currentTimeMillis()
        val cleanTitle = title.trim().ifBlank { kind.wire }
        if (messageId > 0L) {
            val existing = artifactDao.findByMessageAndKind(messageId, kind.wire)
            if (existing != null) {
                artifactDao.update(
                    existing.copy(
                        title = cleanTitle,
                        code = code,
                        conversationId = if (conversationId > 0L) conversationId else existing.conversationId,
                        updatedAt = now,
                    ),
                )
                return existing.id
            }
        }
        return artifactDao.insert(
            ArtifactEntity(
                title = cleanTitle,
                kind = kind.wire,
                code = code,
                conversationId = conversationId,
                messageId = messageId,
                pinned = false,
                createdAt = now,
                updatedAt = now,
            ),
        )
    }

    override suspend fun rename(id: Long, title: String) {
        val clean = title.trim()
        if (clean.isNotEmpty()) {
            artifactDao.rename(id, clean, System.currentTimeMillis())
        }
    }

    override suspend fun setPinned(id: Long, pinned: Boolean) {
        artifactDao.setPinned(id, pinned)
    }

    override suspend fun updateCode(id: Long, code: String) {
        artifactDao.updateCode(id, code, System.currentTimeMillis())
    }

    override suspend fun delete(id: Long) {
        artifactDao.delete(id)
    }

    private fun ArtifactEntity.toDomain(): Artifact = Artifact(
        id = id,
        title = title,
        kind = ArtifactKind.fromWire(kind),
        code = code,
        conversationId = conversationId,
        messageId = messageId,
        pinned = pinned,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )
}
