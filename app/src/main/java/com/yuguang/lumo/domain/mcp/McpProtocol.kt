package com.yuguang.lumo.domain.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * MCP（Model Context Protocol）Streamable HTTP / SSE 协议纯 Kotlin 编解码器。
 */
object McpProtocol {
    const val PROTOCOL_VERSION = "2025-03-26"
    private const val PREFIX = "mcp__"

    fun buildInitializeRequest(id: Int = 1): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("method", "initialize")
        putJsonObject("params") {
            put("protocolVersion", PROTOCOL_VERSION)
            putJsonObject("capabilities") {}
            putJsonObject("clientInfo") {
                put("name", "Lumo")
                put("version", "1.0")
            }
        }
    }

    fun buildToolsListRequest(id: Int = 2): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("method", "tools/list")
        putJsonObject("params") {}
    }

    fun buildToolCallRequest(
        id: Int = 3,
        toolName: String,
        argumentsJson: String,
        json: Json = defaultJson,
    ): JsonObject {
        val argsObj = runCatching {
            json.parseToJsonElement(argumentsJson.ifBlank { "{}" }).jsonObject
        }.getOrElse { JsonObject(emptyMap()) }
        return buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", "tools/call")
            putJsonObject("params") {
                put("name", toolName)
                put("arguments", argsObj)
            }
        }
    }

    /** 兼容纯 JSON 响应与 `text/event-stream` SSE `data:` 帧，提取最后的 JSON-RPC 对象。 */
    fun extractJsonRpcPayload(raw: String, contentType: String?): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val isSse = contentType?.contains("event-stream", ignoreCase = true) == true ||
            trimmed.startsWith("event:") ||
            trimmed.startsWith("data:")
        if (!isSse) return trimmed
        val dataLines = trimmed.lineSequence()
            .filter { it.startsWith("data:") }
            .map { it.removePrefix("data:").trim() }
            .filter { it.isNotEmpty() && it != "[DONE]" }
            .toList()
        return dataLines.lastOrNull() ?: trimmed
    }

    /** 解析 `tools/list` 响应。 */
    fun parseToolsList(
        payload: String,
        serverId: Long,
        serverName: String,
        json: Json = defaultJson,
    ): List<McpTool> {
        val root = runCatching { json.parseToJsonElement(payload).jsonObject }.getOrNull() ?: return emptyList()
        val error = root["error"] as? JsonObject
        if (error != null) {
            val msg = (error["message"] as? JsonPrimitive)?.contentOrNull ?: "MCP error"
            error(msg)
        }
        val result = root["result"] as? JsonObject ?: return emptyList()
        val tools = result["tools"] as? JsonArray ?: return emptyList()
        return tools.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val name = (obj["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (name.isEmpty()) return@mapNotNull null
            val description = (obj["description"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val schema = (obj["inputSchema"] as? JsonObject)?.toString()
                ?: """{"type":"object","properties":{}}"""
            McpTool(
                serverId = serverId,
                serverName = serverName,
                name = name,
                description = description,
                inputSchemaJson = schema,
            )
        }
    }

    /** 解析 `tools/call` 响应为可读文本。 */
    fun parseToolCallResult(payload: String, json: Json = defaultJson): String {
        val root = runCatching { json.parseToJsonElement(payload).jsonObject }.getOrNull()
            ?: return payload.take(4_000)
        val error = root["error"] as? JsonObject
        if (error != null) {
            val msg = (error["message"] as? JsonPrimitive)?.contentOrNull ?: "MCP tool call failed"
            return "MCP error: $msg"
        }
        val result = root["result"] as? JsonObject ?: return payload.take(4_000)
        val contents = result["content"] as? JsonArray
        if (contents != null && contents.isNotEmpty()) {
            val text = contents.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                (obj["text"] as? JsonPrimitive)?.contentOrNull
            }.joinToString("\n").trim()
            if (text.isNotEmpty()) return text.take(8_000)
        }
        return result.toString().take(8_000)
    }

    /** 生成满足 LLM function name 规范的命名空间工具名：`mcp__<serverId>__<sanitized>`。 */
    fun namespacedToolName(serverId: Long, rawToolName: String): String {
        val sanitized = rawToolName.replace(Regex("""[^a-zA-Z0-9_-]"""), "_").take(40)
        return "$PREFIX${serverId}__$sanitized"
    }

    fun isMcpToolName(name: String): Boolean = name.startsWith(PREFIX)

    fun parseNamespacedToolName(name: String): Pair<Long, String>? {
        if (!name.startsWith(PREFIX)) return null
        val rest = name.removePrefix(PREFIX)
        val sep = rest.indexOf("__")
        if (sep <= 0) return null
        val serverId = rest.substring(0, sep).toLongOrNull() ?: return null
        val toolPart = rest.substring(sep + 2)
        if (toolPart.isEmpty()) return null
        return serverId to toolPart
    }

    private val defaultJson = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }
}
