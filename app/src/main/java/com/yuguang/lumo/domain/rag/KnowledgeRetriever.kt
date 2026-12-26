package com.yuguang.lumo.domain.rag

import kotlin.math.ln

/**
 * 纯 Kotlin 离线混合检索器：BM25（英文词元 + CJK 2-gram）+ 短语命中加分。
 *
 * 零原生依赖、零联网、零向量库开销，在中英文混排文档上都能稳定召回。
 */
object KnowledgeRetriever {
    private val LATIN_TOKEN_REGEX = Regex("""[a-zA-Z0-9_]+""")
    private val STOP_WORDS = setOf(
        "the", "and", "for", "that", "this", "with", "from", "are", "was", "were",
        "have", "has", "had", "not", "but", "what", "when", "where", "how", "why",
        "can", "will", "would", "about", "into", "your", "you", "our", "is", "in", "on", "of", "to", "a",
    )

    fun tokenize(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val lower = text.lowercase()
        val tokens = ArrayList<String>()
        LATIN_TOKEN_REGEX.findAll(lower).forEach { match ->
            val word = match.value
            if (word.length >= 2 && word !in STOP_WORDS) tokens += word
        }
        // CJK 连续段切分 2-gram（单字段保留单字）。
        val cjkRun = StringBuilder()
        fun flushCjk() {
            val s = cjkRun.toString()
            cjkRun.clear()
            when {
                s.isEmpty() -> Unit
                s.length == 1 -> tokens += s
                else -> {
                    for (i in 0 until s.length - 1) {
                        tokens += s.substring(i, i + 2)
                    }
                }
            }
        }
        for (ch in lower) {
            if (isCjk(ch)) {
                cjkRun.append(ch)
            } else if (cjkRun.isNotEmpty()) {
                flushCjk()
            }
        }
        flushCjk()
        return tokens
    }

    fun search(
        query: String,
        chunks: List<KnowledgeChunk>,
        topK: Int = 5,
        checkActive: () -> Unit = {},
    ): List<KnowledgeHit> {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty() || chunks.isEmpty() || topK <= 0) return emptyList()
        val qTokens = tokenize(cleanQuery)
        if (qTokens.isEmpty()) return emptyList()
        val qUnique = qTokens.toSet()

        val tokenizedDocs = chunks.map { chunk -> checkActive(); tokenize(chunk.content) }
        val docCount = chunks.size
        val avgLen = tokenizedDocs.sumOf { it.size }.toDouble() / docCount.coerceAtLeast(1)
        val df = HashMap<String, Int>()
        tokenizedDocs.forEach { docTokens ->
            checkActive()
            val seen = docTokens.toSet()
            for (term in qUnique) {
                if (term in seen) df[term] = (df[term] ?: 0) + 1
            }
        }

        val k1 = 1.5
        val b = 0.75
        val lowerQuery = cleanQuery.lowercase()
        val hits = ArrayList<KnowledgeHit>()

        chunks.forEachIndexed { idx, chunk ->
            checkActive()
            val docTokens = tokenizedDocs[idx]
            if (docTokens.isEmpty()) return@forEachIndexed
            val tf = HashMap<String, Int>()
            for (t in docTokens) {
                if (t in qUnique) tf[t] = (tf[t] ?: 0) + 1
            }
            if (tf.isEmpty()) return@forEachIndexed
            var score = 0.0
            val lenNorm = k1 * (1.0 - b + b * (docTokens.size / avgLen.coerceAtLeast(1.0)))
            for (term in qUnique) {
                val freq = tf[term] ?: continue
                val nDoc = df[term] ?: 0
                val idf = ln(1.0 + (docCount - nDoc + 0.5) / (nDoc + 0.5))
                score += idf * (freq * (k1 + 1.0)) / (freq + lenNorm)
            }
            // 短语直接命中加分，强化专有名词排序。
            if (lowerQuery.length >= 2 && chunk.content.lowercase().contains(lowerQuery)) {
                score += 1.5
            }
            if (score > 0.0) {
                hits += KnowledgeHit(chunk = chunk, score = score.toFloat())
            }
        }
        return hits.sortedByDescending { it.score }.take(topK)
    }

    /** 将命中片段拼装为带引用标号的系统上下文块，受 [maxChars] 独立预算约束。 */
    fun formatPromptBlock(hits: List<KnowledgeHit>, maxChars: Int = 2_400): String {
        if (hits.isEmpty()) return ""
        val sb = StringBuilder()
        sb.append("以下是用户本机知识库中与当前提问最相关的离线参考片段，请优先基于事实引用作答，并尽量标注引用编号（如 [1]）：\n")
        var count = 0
        for (hit in hits) {
            val header = "[${count + 1}] 《${hit.chunk.docTitle}》#${hit.chunk.index + 1}\n"
            val body = hit.chunk.content.trim()
            val entry = "$header$body\n\n"
            if (sb.length + entry.length > maxChars && count > 0) break
            sb.append(entry)
            count++
        }
        return if (count == 0) "" else sb.toString().trim()
    }

    private fun isCjk(ch: Char): Boolean {
        val code = ch.code
        return code in 0x4E00..0x9FFF ||
            code in 0x3400..0x4DBF ||
            code in 0x3040..0x30FF ||
            code in 0xAC00..0xD7AF
    }
}
