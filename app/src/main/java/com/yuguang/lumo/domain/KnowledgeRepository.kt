package com.yuguang.lumo.domain

import android.net.Uri
import com.yuguang.lumo.domain.rag.KnowledgeDoc
import com.yuguang.lumo.domain.rag.KnowledgeHit
import kotlinx.coroutines.flow.Flow

interface KnowledgeRepository {
    fun observeDocs(): Flow<List<KnowledgeDoc>>

    suspend fun importDocument(uri: Uri): Result<KnowledgeDoc>

    suspend fun setDocEnabled(id: Long, enabled: Boolean)

    suspend fun deleteDoc(id: Long)

    suspend fun search(query: String, limit: Int = 5): List<KnowledgeHit>

    suspend fun retrievePromptBlock(query: String, limit: Int = 4, maxChars: Int = 2_400): String
}
