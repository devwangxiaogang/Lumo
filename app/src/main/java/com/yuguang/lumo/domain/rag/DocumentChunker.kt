package com.yuguang.lumo.domain.rag

/**
 * 段落优先的文档切分器（纯 Kotlin）。
 *
 * 目标每块 ~500 字符、相邻重叠 ~80 字符、单文档硬上限 400 块，兼顾召回质量与内存安全。
 */
object DocumentChunker {
    const val DEFAULT_CHUNK_SIZE = 500
    const val DEFAULT_OVERLAP = 80
    const val MAX_CHUNKS_PER_DOC = 400

    fun chunk(
        rawText: String,
        chunkSize: Int = DEFAULT_CHUNK_SIZE,
        overlap: Int = DEFAULT_OVERLAP,
        maxChunks: Int = MAX_CHUNKS_PER_DOC,
    ): List<String> {
        val normalized = rawText
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
        if (normalized.isEmpty()) return emptyList()
        val target = chunkSize.coerceAtLeast(100)
        val safeOverlap = overlap.coerceIn(0, target / 2)

        val paragraphs = normalized.split(Regex("""\n{2,}"""))
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val result = ArrayList<String>()
        val buffer = StringBuilder()

        fun flushBuffer() {
            val text = buffer.toString().trim()
            if (text.isNotEmpty() && result.size < maxChunks) {
                result += text
            }
            buffer.clear()
        }

        for (para in paragraphs) {
            if (result.size >= maxChunks) break
            if (para.length > target) {
                if (buffer.isNotEmpty()) {
                    val tail = buffer.toString().takeLast(safeOverlap)
                    flushBuffer()
                    if (tail.isNotBlank()) buffer.append(tail).append('\n')
                }
                var start = 0
                val step = (target - safeOverlap).coerceAtLeast(50)
                while (start < para.length && result.size < maxChunks) {
                    val end = (start + target).coerceAtMost(para.length)
                    val piece = para.substring(start, end).trim()
                    if (piece.isNotEmpty()) result += piece
                    if (end >= para.length) break
                    start += step
                }
                buffer.clear()
                continue
            }

            if (buffer.isEmpty()) {
                buffer.append(para)
            } else if (buffer.length + para.length + 2 <= target) {
                buffer.append("\n\n").append(para)
            } else {
                val tail = buffer.toString().takeLast(safeOverlap).trim()
                flushBuffer()
                if (tail.isNotEmpty() && tail.length + para.length + 2 <= target) {
                    buffer.append(tail).append("\n\n").append(para)
                } else {
                    buffer.append(para)
                }
            }
        }
        if (buffer.isNotEmpty() && result.size < maxChunks) {
            flushBuffer()
        }
        return result
    }
}
