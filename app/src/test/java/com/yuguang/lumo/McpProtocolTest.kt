package com.yuguang.lumo

import com.yuguang.lumo.domain.mcp.McpProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpProtocolTest {

    @Test
    fun `extracts sse data payload and parses tools list`() {
        val sse = """
            event: message
            data: {"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"list.issues","description":"List issues","inputSchema":{"type":"object"}}]}}
        """.trimIndent()
        val payload = McpProtocol.extractJsonRpcPayload(sse, "text/event-stream")
        val tools = McpProtocol.parseToolsList(payload, serverId = 7L, serverName = "GitHub")
        assertEquals(1, tools.size)
        assertEquals("list.issues", tools[0].name)
        assertEquals(7L, tools[0].serverId)
        assertEquals("GitHub", tools[0].serverName)
    }

    @Test
    fun `namespaces and parses mcp tool names`() {
        val ns = McpProtocol.namespacedToolName(12L, "repo.search")
        assertTrue(McpProtocol.isMcpToolName(ns))
        assertEquals("mcp__12__repo_search", ns)
        val parsed = McpProtocol.parseNamespacedToolName(ns)
        assertNotNull(parsed)
        assertEquals(12L, parsed!!.first)
        assertEquals("repo_search", parsed.second)
    }

    @Test
    fun `parses tool call text content`() {
        val raw = """{"jsonrpc":"2.0","id":3,"result":{"content":[{"type":"text","text":"OK 42"}]}}"""
        assertEquals("OK 42", McpProtocol.parseToolCallResult(raw))
    }
}
