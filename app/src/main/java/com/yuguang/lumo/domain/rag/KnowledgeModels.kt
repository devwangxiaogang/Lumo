package com.yuguang.lumo.domain.rag

/** 本地知识库中的一份已导入文档。 */
data class KnowledgeDoc(
    val id: Long,
    val title: String,
    val mime: String,
    val charCount: Int,
    val chunkCount: Int,
    val enabled: Boolean,
    val createdAt: Long,
)

/** 切分后的文档语义片段。 */
data class KnowledgeChunk(
    val id: Long = 0L,
    val docId: Long = 0L,
    val docTitle: String = "",
    val index: Int = 0,
    val content: String,
)

/** 检索命中结果及其相关性分数。 */
data class KnowledgeHit(
    val chunk: KnowledgeChunk,
    val score: Float,
)
