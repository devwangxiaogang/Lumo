package com.yuguang.lumo

import com.yuguang.lumo.data.local.MemoryEntity
import com.yuguang.lumo.domain.mindmap.MemoryConstellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryConstellationTest {

    @Test
    fun `empty memories produce empty constellation`() {
        val map = MemoryConstellation.build(emptyList(), emptyMap(), "General")
        assertTrue(map.hubs.isEmpty())
        assertTrue(map.stars.isEmpty())
        assertTrue(map.links.isEmpty())
    }

    @Test
    fun `groups memories by source conversation and handles unlinked entries`() {
        val items = listOf(
            MemoryEntity(id = 1, content = "Prefers Kotlin", sourceConversationId = 10L, createdAt = 1L, enabled = true),
            MemoryEntity(id = 2, content = "Likes dark mode", sourceConversationId = 10L, createdAt = 2L, enabled = false),
            MemoryEntity(id = 3, content = "Lives in Singapore", sourceConversationId = 0L, createdAt = 3L, enabled = true),
        )
        val map = MemoryConstellation.build(
            memories = items,
            conversationTitles = mapOf(10L to "Android Dev"),
            unlinkedTitle = "General",
        )
        assertEquals(2, map.hubs.size)
        assertEquals(3, map.stars.size)
        assertEquals(5, map.links.size)
        assertEquals("General", map.hubs.first { it.conversationId == 0L }.title)
        assertEquals("Android Dev", map.hubs.first { it.conversationId == 10L }.title)
        // Stars have distinct coordinates.
        val coords = map.stars.map { it.x to it.y }
        assertEquals(coords.size, coords.toSet().size)
    }

    @Test
    fun `deleted source is unlinked without removing its memory`() {
        val memory = MemoryEntity(id = 41, content = "Example", sourceConversationId = 22, createdAt = 1, enabled = true)
        val map = MemoryConstellation.build(listOf(memory), emptyMap(), "Unlinked")
        assertEquals(41L, map.stars.single().memoryId)
        assertTrue(map.stars.single().enabled)
        assertEquals(0L, map.stars.single().sourceConversationId)
        assertEquals("Unlinked", map.hubs.single().title)
    }

    @Test
    fun `large hub expands onto outer ring deterministically`() {
        val items = (1L..12L).map { idx ->
            MemoryEntity(id = idx, content = "Fact $idx", sourceConversationId = 5L, createdAt = idx, enabled = true)
        }
        val first = MemoryConstellation.build(items, mapOf(5L to "Chat"), "General")
        val second = MemoryConstellation.build(items, mapOf(5L to "Chat"), "General")
        assertEquals(first, second)
        val starCoords = first.stars.map { it.x to it.y }
        assertEquals(12, starCoords.toSet().size)
    }
}
