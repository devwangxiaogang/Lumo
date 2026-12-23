package com.yuguang.lumo.data.mcp

import com.yuguang.lumo.domain.mcp.McpProtocol
import com.yuguang.lumo.domain.mcp.McpTool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** MCP Streamable HTTP / SSE 客户端（25s 超时）。 */
@Singleton
class McpClient @Inject constructor(
    baseHttp: OkHttpClient,
    private val json: Json,
) {
    private val http: OkHttpClient = baseHttp.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun fetchTools(
        serverId: Long,
        serverName: String,
        endpoint: String,
        authHeader: String,
    ): List<McpTool> = withContext(Dispatchers.IO) {
        val initRes = postJsonRpc(
            endpoint = endpoint,
            authHeader = authHeader,
            sessionId = null,
            body = McpProtocol.buildInitializeRequest(1).toString(),
        )
        val listRes = postJsonRpc(
            endpoint = endpoint,
            authHeader = authHeader,
            sessionId = initRes.sessionId,
            body = McpProtocol.buildToolsListRequest(2).toString(),
        )
        McpProtocol.parseToolsList(listRes.payload, serverId, serverName, json)
    }

    suspend fun callTool(
        endpoint: String,
        authHeader: String,
        rawToolName: String,
        argumentsJson: String,
    ): String = withContext(Dispatchers.IO) {
        val initRes = runCatching {
            postJsonRpc(
                endpoint = endpoint,
                authHeader = authHeader,
                sessionId = null,
                body = McpProtocol.buildInitializeRequest(1).toString(),
            )
        }.getOrNull()
        val callRes = postJsonRpc(
            endpoint = endpoint,
            authHeader = authHeader,
            sessionId = initRes?.sessionId,
            body = McpProtocol.buildToolCallRequest(3, rawToolName, argumentsJson, json).toString(),
        )
        McpProtocol.parseToolCallResult(callRes.payload, json)
    }

    private fun postJsonRpc(
        endpoint: String,
        authHeader: String,
        sessionId: String?,
        body: String,
    ): RpcResult {
        val cleanUrl = endpoint.trim()
        require(cleanUrl.startsWith("http://") || cleanUrl.startsWith("https://")) {
            "MCP endpoint must start with http:// or https://"
        }
        val builder = Request.Builder()
            .url(cleanUrl)
            .header("Accept", "application/json, text/event-stream")
            .header("Content-Type", "application/json")
            .post(body.toRequestBody(JSON_MEDIA))
        if (authHeader.isNotBlank()) {
            val headerVal = authHeader.trim()
            if (headerVal.contains(' ')) builder.header("Authorization", headerVal)
            else builder.header("Authorization", "Bearer $headerVal")
        }
        if (!sessionId.isNullOrBlank()) {
            builder.header("Mcp-Session-Id", sessionId)
        }
        http.newCall(builder.build()).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                error("MCP HTTP ${response.code}: ${raw.take(200)}")
            }
            val payload = McpProtocol.extractJsonRpcPayload(raw, response.header("Content-Type"))
            return RpcResult(
                payload = payload,
                sessionId = response.header("Mcp-Session-Id") ?: sessionId,
            )
        }
    }

    private data class RpcResult(val payload: String, val sessionId: String?)

    private companion object {
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
