package com.yuguang.lumo.data.mcp

import com.yuguang.lumo.data.local.McpDao
import com.yuguang.lumo.data.local.McpServerEntity
import com.yuguang.lumo.domain.McpRepository
import com.yuguang.lumo.domain.mcp.McpProtocol
import com.yuguang.lumo.domain.mcp.McpServer
import com.yuguang.lumo.domain.mcp.McpTool
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class McpRepositoryImpl @Inject constructor(
    private val dao: McpDao,
    private val client: McpClient,
    private val json: Json,
) : McpRepository {

    override fun observeServers(): Flow<List<McpServer>> =
        dao.observeAll().map { rows -> rows.map { it.toDomain() } }

    override suspend fun addServer(name: String, endpoint: String, authHeader: String): Long =
        dao.insert(
            McpServerEntity(
                name = name.trim().ifBlank { endpoint.trim() },
                endpoint = endpoint.trim(),
                authHeader = authHeader.trim(),
                enabled = false, // 安全默认：新添加服务默认关闭
                toolsJson = "[]",
                lastSyncedAt = 0L,
                lastError = "",
                createdAt = System.currentTimeMillis(),
            ),
        )

    override suspend fun updateServer(id: Long, name: String, endpoint: String, authHeader: String) {
        dao.updateMeta(id, name.trim().ifBlank { endpoint.trim() }, endpoint.trim(), authHeader.trim())
    }

    override suspend fun setEnabled(id: Long, enabled: Boolean) {
        dao.setEnabled(id, enabled)
    }

    override suspend fun deleteServer(id: Long) {
        dao.delete(id)
    }

    override suspend fun refreshTools(serverId: Long): Result<List<McpTool>> {
        val entity = dao.get(serverId) ?: return Result.failure(IllegalStateException("MCP server not found"))
        return try {
            val tools = client.fetchTools(entity.id, entity.name, entity.endpoint, entity.authHeader)
            dao.updateSyncResult(
                id = entity.id,
                toolsJson = json.encodeToString(tools),
                syncedAt = System.currentTimeMillis(),
                lastError = "",
            )
            Result.success(tools)
        } catch (t: Throwable) {
            dao.updateSyncResult(
                id = entity.id,
                toolsJson = entity.toolsJson,
                syncedAt = System.currentTimeMillis(),
                lastError = t.message.orEmpty().take(240),
            )
            Result.failure(t)
        }
    }

    override suspend fun enabledTools(): List<McpTool> =
        dao.getEnabled().flatMap { decodeTools(it) }

    override suspend fun resolveToolMeta(namespacedName: String): McpTool? {
        val (serverId, _) = McpProtocol.parseNamespacedToolName(namespacedName) ?: return null
        val entity = dao.get(serverId) ?: return null
        return decodeTools(entity).firstOrNull {
            McpProtocol.namespacedToolName(entity.id, it.name) == namespacedName
        }
    }

    override suspend fun callTool(namespacedName: String, argumentsJson: String): String {
        val (serverId, rawFallback) = McpProtocol.parseNamespacedToolName(namespacedName)
            ?: return "Invalid MCP tool name: $namespacedName"
        val entity = dao.get(serverId) ?: return "MCP server #$serverId not found"
        if (!entity.enabled) return "MCP server '${entity.name}' is disabled"
        val exact = decodeTools(entity).firstOrNull {
            McpProtocol.namespacedToolName(entity.id, it.name) == namespacedName
        }?.name ?: rawFallback
        return runCatching {
            client.callTool(entity.endpoint, entity.authHeader, exact, argumentsJson)
        }.getOrElse { err ->
            "MCP call failed: ${err.message.orEmpty()}"
        }
    }

    private fun McpServerEntity.toDomain(): McpServer = McpServer(
        id = id,
        name = name,
        endpoint = endpoint,
        authHeader = authHeader,
        enabled = enabled,
        tools = decodeTools(this),
        lastSyncedAt = lastSyncedAt,
        lastError = lastError,
    )

    private fun decodeTools(entity: McpServerEntity): List<McpTool> = runCatching {
        json.decodeFromString<List<McpTool>>(entity.toolsJson).map {
            it.copy(serverId = entity.id, serverName = entity.name)
        }
    }.getOrDefault(emptyList())
}
