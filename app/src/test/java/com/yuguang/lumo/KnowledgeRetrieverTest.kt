package com.yuguang.lumo

import com.yuguang.lumo.domain.rag.KnowledgeChunk
import com.yuguang.lumo.domain.rag.KnowledgeRetriever
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import java.util.concurrent.CancellationException
import org.junit.Test

class KnowledgeRetrieverTest {

    @Test
    fun `retrieves chinese and english chunks with bm25 and cjk bigram`() {
        val chunks = listOf(
            KnowledgeChunk(1, 1, "出行指南", 0, "北京故宫周一闭馆，建议提前预约门票。"),
            KnowledgeChunk(2, 1, "出行指南", 1, "上海外滩夜景最佳观赏时间是晚上七点后。"),
            KnowledgeChunk(3, 2, "Arch", 0, "Room migration validates schemas byte-for-byte with MigrationTestHelper."),
        )
        val zhHits = KnowledgeRetriever.search("故宫门票预约", chunks, topK = 2)
        assertTrue(zhHits.isNotEmpty())
        assertEquals(1L, zhHits.first().chunk.id)

        val enHits = KnowledgeRetriever.search("Room migration schema", chunks, topK = 2)
        assertTrue(enHits.isNotEmpty())
        assertEquals(3L, enHits.first().chunk.id)

        val block = KnowledgeRetriever.formatPromptBlock(zhHits)
        assertTrue(block.contains("[1] 《出行指南》#1"))
    }

    @Test
    fun `cancelled search checks activity between chunks`() {
        val chunks = (1..10).map { KnowledgeChunk(it.toLong(), content = "matching phrase") }
        var checks = 0
        assertThrows(CancellationException::class.java) {
            KnowledgeRetriever.search("matching", chunks) {
                if (++checks == 3) throw CancellationException("new query")
            }
        }
        assertEquals(3, checks)
    }
}
