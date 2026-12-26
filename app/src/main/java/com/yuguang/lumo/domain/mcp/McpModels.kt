package com.yuguang.lumo.domain.mcp

import kotlinx.serialization.Serializable

/** 已发现的 MCP 远端工具。 */
@Serializable
data class McpTool(
    val serverId: Long = 0,
    val serverName: String = "",
    val name: String,
    val description: String = "",
    val inputSchemaJson: String = """{"type":"object","properties":{}}""",
)

/** 一个已配置的 MCP Streamable HTTP / SSE 服务端。 */
data class McpServer(
    val id: Long,
    val name: String,
    val endpoint: String,
    val authHeader: String = "",
    val enabled: Boolean = false,
    val tools: List<McpTool> = emptyList(),
    val lastSyncedAt: Long = 0L,
    val lastError: String = "",
)

/** MCP 工具执行前的用户审批决策。 */
enum class ToolApprovalDecision {
    ALLOW_ONCE,
    TRUST_CONVERSATION,
    DENY,
}

/** 待审批的 MCP 工具调用请求。 */
data class ToolApprovalRequest(
    val id: String,
    val conversationId: Long,
    val toolName: String,
    val serverName: String,
    val argumentsJson: String,
    val destination: String,
)
