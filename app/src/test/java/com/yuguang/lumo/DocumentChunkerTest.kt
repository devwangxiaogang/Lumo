package com.yuguang.lumo

import com.yuguang.lumo.domain.rag.DocumentChunker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentChunkerTest {

    @Test
    fun `empty input returns empty list`() {
        assertTrue(DocumentChunker.chunk("   \n\n  ").isEmpty())
    }

    @Test
    fun `splits long single paragraph with overlap and honors max chunks`() {
        val text = "A".repeat(1200)
        val chunks = DocumentChunker.chunk(text, chunkSize = 500, overlap = 80)
        assertTrue(chunks.size >= 3)
        assertTrue(chunks.all { it.length <= 500 })

        val capped = DocumentChunker.chunk("B".repeat(50_000), chunkSize = 200, overlap = 20, maxChunks = 5)
        assertEquals(5, capped.size)
    }

    @Test
    fun `keeps short paragraphs together`() {
        val text = "第一段。\n\n第二段。"
        val chunks = DocumentChunker.chunk(text, chunkSize = 500, overlap = 80)
        assertEquals(1, chunks.size)
        assertTrue(chunks[0].contains("第一段"))
        assertTrue(chunks[0].contains("第二段"))
    }
}
