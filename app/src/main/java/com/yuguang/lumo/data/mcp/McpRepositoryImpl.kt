package com.yuguang.lumo.data.mcp

import com.yuguang.lumo.data.local.McpDao
import com.yuguang.lumo.data.local.McpServerEntity
import com.yuguang.lumo.domain.McpRepository
import com.yuguang.lumo.domain.mcp.McpEndpoint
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
                name = name.trim().ifBlank { McpEndpoint.origin(endpoint) ?: "MCP" },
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
        dao.updateMeta(id, name.trim().ifBlank { McpEndpoint.origin(endpoint) ?: "MCP" }, endpoint.trim(), authHeader.trim())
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
            val tools = client.fetchTools(entity.id, safeName(entity), entity.endpoint, entity.authHeader)
            val updated = dao.updateSyncResult(
                id = entity.id,
                endpoint = entity.endpoint,
                authHeader = entity.authHeader,
                toolsJson = json.encodeToString(tools),
                syncedAt = System.currentTimeMillis(),
                lastError = "",
            )
            check(updated == 1) { "MCP configuration changed during discovery" }
            Result.success(tools)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (t: Exception) {
            dao.updateSyncResult(
                id = entity.id,
                endpoint = entity.endpoint,
                authHeader = entity.authHeader,
                toolsJson = entity.toolsJson,
                syncedAt = System.currentTimeMillis(),
                lastError = t.message.orEmpty().take(240),
            )
            Result.failure(t)
        }
    }

    override suspend fun enabledTools(): List<McpTool> =
        dao.getEnabled().flatMap { entity ->
            decodeTools(entity).groupBy { McpProtocol.namespacedToolName(entity.id, it.name) }
                .values.mapNotNull { it.singleOrNull() }
        }

    override suspend fun callTool(
        namespacedName: String,
        argumentsJson: String,
        approve: suspend (tool: McpTool, approvalKey: String, destination: String) -> Boolean,
    ): String {
        val (id, _) = McpProtocol.parseNamespacedToolName(namespacedName)
            ?: return "Invalid MCP tool name"
        val binding = resolve(id, namespacedName) ?: return "MCP tool unavailable; refresh the server"
        val key = approvalKey(binding.first, binding.second)
        val destination = McpEndpoint.origin(binding.first.endpoint) ?: return "Invalid MCP endpoint"
        if (!approve(binding.second, key, destination)) return "User denied MCP tool execution"
        // Settings and discovery can change while the approval sheet is visible.
        val (entity, tool) = resolve(id, namespacedName) ?: return "MCP tool is no longer available"
        if (approvalKey(entity, tool) != key) return "MCP configuration changed; request approval again"
        return try {
            client.callTool(entity.endpoint, entity.authHeader, tool.name, argumentsJson)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (err: Exception) {
            "MCP call failed: ${err.message.orEmpty()}"
        }
    }

    private suspend fun resolve(id: Long, namespacedName: String): Pair<McpServerEntity, McpTool>? {
        val entity = dao.get(id)?.takeIf { it.enabled } ?: return null
        val tool = decodeTools(entity).singleOrNull {
            McpProtocol.namespacedToolName(id, it.name) == namespacedName
        } ?: return null
        return entity to tool
    }

    // Only the opaque identity is cached in memory; do not log it or show credentials in the UI.
    private fun approvalKey(entity: McpServerEntity, tool: McpTool): String {
        val fields = listOf(entity.id.toString(), entity.endpoint, entity.authHeader,
            tool.name, tool.serverName, tool.description, tool.inputSchemaJson)
        val bytes = json.encodeToString(fields).toByteArray(Charsets.UTF_8)
        return android.util.Base64.encodeToString(java.security.MessageDigest.getInstance("SHA-256")
            .digest(bytes), android.util.Base64.NO_WRAP)
    }

    private fun safeName(entity: McpServerEntity): String =
        if (entity.name == entity.endpoint) McpEndpoint.origin(entity.endpoint) ?: "MCP" else entity.name

    private fun McpServerEntity.toDomain(): McpServer = McpServer(
        id = id,
        name = safeName(this),
        endpoint = endpoint,
        authHeader = authHeader,
        enabled = enabled,
        tools = decodeTools(this),
        lastSyncedAt = lastSyncedAt,
        lastError = lastError,
    )

    private fun decodeTools(entity: McpServerEntity): List<McpTool> = runCatching {
        json.decodeFromString<List<McpTool>>(entity.toolsJson).map {
            it.copy(serverId = entity.id, serverName = safeName(entity))
        }
    }.getOrDefault(emptyList())
}
