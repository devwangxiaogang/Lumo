package com.yuguang.lumo.data.rag

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.yuguang.lumo.R
import com.yuguang.lumo.data.local.KnowledgeChunkEntity
import com.yuguang.lumo.data.local.KnowledgeDao
import com.yuguang.lumo.data.local.KnowledgeDocEntity
import com.yuguang.lumo.domain.KnowledgeRepository
import com.yuguang.lumo.domain.rag.DocumentChunker
import com.yuguang.lumo.domain.rag.KnowledgeChunk
import com.yuguang.lumo.domain.rag.KnowledgeDoc
import com.yuguang.lumo.domain.rag.KnowledgeHit
import com.yuguang.lumo.domain.rag.KnowledgeRetriever
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class KnowledgeRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: KnowledgeDao,
) : KnowledgeRepository {

    override fun observeDocs(): Flow<List<KnowledgeDoc>> =
        dao.observeDocs().map { rows -> rows.map { it.toDomain() } }

    override suspend fun importDocument(uri: Uri): Result<KnowledgeDoc> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val fileName = queryDisplayName(uri) ?: "Document"
            val mime = resolver.getType(uri).orEmpty()
            val text = resolver.openInputStream(uri)?.use { stream ->
                DocumentTextExtractor.extract(fileName, mime, stream)
            } ?: error(context.getString(R.string.rag_read_failed))
            if (text.isBlank()) {
                error(context.getString(R.string.rag_empty_text))
            }
            val chunks = DocumentChunker.chunk(text)
            if (chunks.isEmpty()) {
                error(context.getString(R.string.rag_empty_text))
            }
            val now = System.currentTimeMillis()
            val entity = KnowledgeDocEntity(
                title = fileName,
                mime = mime.ifBlank { "text/plain" },
                charCount = text.length,
                chunkCount = chunks.size,
                enabled = true,
                createdAt = now,
            )
            val docId = dao.insertDoc(entity)
            dao.insertChunks(
                chunks.mapIndexed { idx, content ->
                    KnowledgeChunkEntity(
                        docId = docId,
                        chunkIndex = idx,
                        content = content,
                    )
                },
            )
            entity.copy(id = docId).toDomain()
        }
    }

    override suspend fun setDocEnabled(id: Long, enabled: Boolean) {
        dao.setDocEnabled(id, enabled)
    }

    override suspend fun deleteDoc(id: Long) {
        dao.deleteDoc(id)
    }

    override suspend fun search(query: String, limit: Int): List<KnowledgeHit> = withContext(Dispatchers.IO) {
        if (query.isBlank() || dao.enabledDocCount() == 0) return@withContext emptyList()
        val rows = dao.getEnabledChunks().map { row ->
            KnowledgeChunk(
                id = row.id,
                docId = row.docId,
                docTitle = row.docTitle,
                index = row.chunkIndex,
                content = row.content,
            )
        }
        KnowledgeRetriever.search(query, rows, topK = limit)
    }

    override suspend fun retrievePromptBlock(query: String, limit: Int, maxChars: Int): String {
        val hits = search(query, limit)
        return KnowledgeRetriever.formatPromptBlock(hits, maxChars)
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun KnowledgeDocEntity.toDomain(): KnowledgeDoc = KnowledgeDoc(
        id = id,
        title = title,
        mime = mime,
        charCount = charCount,
        chunkCount = chunkCount,
        enabled = enabled,
        createdAt = createdAt,
    )
}
