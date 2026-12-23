package com.yuguang.lumo.domain

import com.yuguang.lumo.domain.mcp.McpServer
import com.yuguang.lumo.domain.mcp.McpTool
import kotlinx.coroutines.flow.Flow

interface McpRepository {
    fun observeServers(): Flow<List<McpServer>>

    suspend fun addServer(name: String, endpoint: String, authHeader: String): Long

    suspend fun updateServer(id: Long, name: String, endpoint: String, authHeader: String)

    suspend fun setEnabled(id: Long, enabled: Boolean)

    suspend fun deleteServer(id: Long)

    suspend fun refreshTools(serverId: Long): Result<List<McpTool>>

    suspend fun enabledTools(): List<McpTool>

    suspend fun resolveToolMeta(namespacedName: String): McpTool?

    suspend fun callTool(namespacedName: String, argumentsJson: String): String
}
