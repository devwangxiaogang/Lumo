package com.yuguang.lumo

import com.yuguang.lumo.domain.artifact.ArtifactKind
import com.yuguang.lumo.domain.mindmap.MindMapGraph
import com.yuguang.lumo.domain.model.ChatMessage
import com.yuguang.lumo.domain.model.MessageStatus
import com.yuguang.lumo.domain.model.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MindMapGraphTest {

    private fun msg(
        id: Long,
        role: Role,
        content: String,
        parentId: Long = 0L,
        createdAt: Long = id * 10L,
    ) = ChatMessage(
        id = id,
        conversationId = 1L,
        role = role,
        content = content,
        reasoning = "",
        status = MessageStatus.DONE,
        error = "",
        createdAt = createdAt,
        parentId = parentId,
    )

    @Test
    fun `empty conversation produces empty graph`() {
        val res = MindMapGraph.build(emptyList(), 0L)
        assertTrue(res.nodes.isEmpty())
        assertTrue(res.edges.isEmpty())
        assertEquals(0, res.branchCount)
        assertEquals(0, res.artifactNodeCount)
    }

    @Test
    fun `legacy linear chat with zero parentIds chains vertically`() {
        val messages = listOf(
            msg(1, Role.USER, "Hi", parentId = 0),
            msg(2, Role.ASSISTANT, "Hello", parentId = 0),
            msg(3, Role.USER, "More", parentId = 0),
        )
        val res = MindMapGraph.build(messages, leafMessageId = 3)
        assertEquals(3, res.nodes.size)
        assertEquals(2, res.edges.size)
        assertEquals(1, res.branchCount)
        val byId = res.nodes.associateBy { it.message.id }
        assertEquals(0, byId[1]!!.depth)
        assertEquals(1, byId[2]!!.depth)
        assertEquals(2, byId[3]!!.depth)
        assertTrue(res.nodes.all { it.onActivePath })
        assertTrue(byId[3]!!.isActiveLeaf)
    }

    @Test
    fun `branching tree avoids overlapping coordinates and detects artifacts`() {
        val html = "<!DOCTYPE html><html><head><title>Widget</title></head><body><button>Ok</button></body></html>"
        val messages = listOf(
            msg(1, Role.USER, "Root question", parentId = 0),
            msg(2, Role.ASSISTANT, "Reply A", parentId = 1),
            msg(3, Role.ASSISTANT, "Reply B\n```html\n$html\n```", parentId = 1),
            msg(4, Role.USER, "Follow A1", parentId = 2),
            msg(5, Role.USER, "Follow A2", parentId = 2),
            msg(6, Role.ASSISTANT, "Answer B", parentId = 3),
        )
        val res = MindMapGraph.build(messages, leafMessageId = 6)
        assertEquals(6, res.nodes.size)
        assertEquals(3, res.branchCount)
        assertEquals(1, res.artifactNodeCount)

        // No two nodes share the exact same (x, depth) coordinate.
        val coords = res.nodes.map { it.x to it.y }
        assertEquals(coords.size, coords.toSet().size)

        val byId = res.nodes.associateBy { it.message.id }
        assertEquals(ArtifactKind.HTML, byId[3]!!.primaryArtifactKind)
        assertEquals(1, byId[3]!!.artifactCount)
        assertTrue(byId[1]!!.onActivePath)
        assertTrue(byId[3]!!.onActivePath)
        assertTrue(byId[6]!!.isActiveLeaf)
        assertTrue(!byId[2]!!.onActivePath)
        assertTrue(!byId[4]!!.onActivePath)
    }

    @Test
    fun `cycle in parentId exits safely`() {
        val messages = listOf(
            msg(1, Role.USER, "A", parentId = 2),
            msg(2, Role.ASSISTANT, "B", parentId = 1),
        )
        val res = MindMapGraph.build(messages, leafMessageId = 2)
        assertEquals(2, res.nodes.size)
    }
}
