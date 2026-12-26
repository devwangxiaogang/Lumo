package com.yuguang.lumo.data.mcp

import com.yuguang.lumo.domain.mcp.McpEndpoint
import com.yuguang.lumo.domain.mcp.McpProtocol
import com.yuguang.lumo.domain.mcp.McpTool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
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
        .callTimeout(35, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    suspend fun fetchTools(
        serverId: Long,
        serverName: String,
        endpoint: String,
        authHeader: String,
    ): List<McpTool> = withContext(Dispatchers.IO) {
        val sessionId = initialize(endpoint, authHeader)
        val listRes = postJsonRpc(
            endpoint = endpoint,
            authHeader = authHeader,
            sessionId = sessionId,
            body = McpProtocol.buildToolsListRequest(2).toString(),
        )
        val envelope = json.parseToJsonElement(listRes.payload) as? JsonObject
            ?: error("Invalid MCP tools/list response")
        check(envelope["jsonrpc"] == JsonPrimitive("2.0") && envelope["id"] == JsonPrimitive(2)) {
            "Invalid MCP tools/list response"
        }
        // Missing or malformed results are errors, not an empty but successful discovery.
        if (envelope["error"] == null) {
            check((envelope["result"] as? JsonObject)?.get("tools") is JsonArray) {
                "Missing MCP tool list"
            }
        }
        McpProtocol.parseToolsList(listRes.payload, serverId, serverName, json)
    }

    suspend fun callTool(
        endpoint: String,
        authHeader: String,
        rawToolName: String,
        argumentsJson: String,
    ): String = withContext(Dispatchers.IO) {
        val sessionId = initialize(endpoint, authHeader)
        val callRes = postJsonRpc(
            endpoint = endpoint,
            authHeader = authHeader,
            sessionId = sessionId,
            body = McpProtocol.buildToolCallRequest(3, rawToolName, argumentsJson, json).toString(),
        )
        McpProtocol.parseToolCallResult(callRes.payload, json)
    }

    /** MCP 2025-03-26 lifecycle: initialize → initialized notification → operation. */
    private suspend fun initialize(endpoint: String, authHeader: String): String? {
        val ack = postJsonRpc(endpoint, authHeader, null, McpProtocol.buildInitializeRequest(1).toString())
        val envelope = json.parseToJsonElement(ack.payload) as? JsonObject
            ?: error("Invalid MCP initialize response")
        check(envelope["jsonrpc"] == JsonPrimitive("2.0") && envelope["id"] == JsonPrimitive(1) &&
            envelope["error"] == null) { "MCP initialization failed" }
        val result = envelope["result"] as? JsonObject ?: error("Missing MCP initialize result")
        check(result["protocolVersion"] == JsonPrimitive(McpProtocol.PROTOCOL_VERSION)) {
            "Unsupported MCP protocol version"
        }
        postJsonRpc(endpoint, authHeader, ack.sessionId,
            """{"jsonrpc":"2.0","method":"notifications/initialized"}""")
        return ack.sessionId
    }

    private suspend fun postJsonRpc(
        endpoint: String,
        authHeader: String,
        sessionId: String?,
        body: String,
    ): RpcResult {
        val cleanUrl = requireNotNull(McpEndpoint.parse(endpoint)) { "Invalid MCP endpoint" }
        val builder = Request.Builder()
            .tag(com.yuguang.lumo.data.remote.GatewayExternalRequest::class.java,
                com.yuguang.lumo.data.remote.GatewayExternalRequest.MCP)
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
        return suspendCancellableCoroutine { continuation ->
            val call = http.newCall(builder.build())
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWith(Result.failure(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    continuation.resumeWith(runCatching {
                        response.use {
                            if (!it.isSuccessful) error("MCP HTTP ${it.code}")
                            val raw = it.body?.string().orEmpty()
                            RpcResult(
                                payload = McpProtocol.extractJsonRpcPayload(raw, it.header("Content-Type")),
                                sessionId = it.header("Mcp-Session-Id") ?: sessionId,
                            )
                        }
                    })
                }
            })
        }
    }

    private data class RpcResult(val payload: String, val sessionId: String?)

    private companion object {
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
