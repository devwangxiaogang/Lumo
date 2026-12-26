package com.yuguang.lumo.data.remote

import android.content.Context
import com.yuguang.lumo.R
import com.yuguang.lumo.domain.LlmProvider
import com.yuguang.lumo.domain.model.ChatRequest
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.StreamEvent
import com.yuguang.lumo.domain.model.ToolCallRequest
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Google Gemini 原生服务商（Interactions REST API v1 + SSE 流式）。
 *
 * 使用 `x-goog-api-key` 鉴权（由用户在设置页配置并经 Keystore 加密存储）。
 */
@Singleton
class GeminiProvider @Inject constructor(
    @ApplicationContext private val context: Context,
    private val http: OkHttpClient,
    private val json: Json,
) : LlmProvider {
    override val id: ProviderId = ProviderId.GEMINI

    override fun stream(apiKey: String, baseUrl: String, request: ChatRequest): Flow<StreamEvent> = flow {
        val url = "${EndpointUrls.geminiInteractions(baseUrl)}?alt=sse"
        val body = GeminiInteractionsProtocol.buildRequestBody(request, json)
        val httpRequest = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey.trim())
            .header("Accept", "text/event-stream")
            .header("Content-Type", "application/json")
            .post(body.toString().toRequestBody(JSON_MEDIA))
            .build()

        val call = http.newCall(httpRequest)
        currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }

        try {
            call.execute().use { response ->
                val payload = response.body
                if (payload == null) {
                    emit(StreamEvent.Failed(context.getString(R.string.empty_server)))
                    return@flow
                }
                if (!response.isSuccessful) {
                    val raw = payload.string()
                    val detail = GeminiInteractionsProtocol.parseErrorMessage(raw, json)
                    val friendly = when (response.code) {
                        401, 403 -> detail ?: context.getString(R.string.error_api_key_invalid)
                        404 -> detail ?: context.getString(R.string.model_not_available)
                        else -> detail ?: context.getString(R.string.request_failed_code, response.code)
                    }
                    emit(StreamEvent.Failed(friendly, retryable = response.code == 429 || response.code in 500..599))
                    return@flow
                }

                val source = payload.source()
                var promptTokens: Int? = null
                var completionTokens: Int? = null
                var terminalStatus: String? = null
                var thoughtSignature = ""
                val toolBuffers = sortedMapOf<Int, ToolBuffer>()

                while (currentCoroutineContext().isActive && !source.exhausted()) {
                    val line = source.readUtf8Line() ?: break
                    if (!line.startsWith("data:")) continue
                    val dataJson = line.removePrefix("data:").trim()
                    val event = GeminiInteractionsProtocol.decodeSseDataLine(dataJson, json) ?: continue
                    when (event) {
                        is GeminiSseEvent.TextDelta -> emit(StreamEvent.Delta(event.text))
                        is GeminiSseEvent.ThoughtSummary -> emit(StreamEvent.Reasoning(event.text))
                        is GeminiSseEvent.ThoughtSignature -> thoughtSignature = event.signature
                        is GeminiSseEvent.FunctionCallStart -> {
                            val buf = toolBuffers.getOrPut(event.index) { ToolBuffer() }
                            if (event.id.isNotBlank()) buf.id = event.id
                            if (event.name.isNotBlank()) buf.name = event.name
                            if (event.argumentsJson.isNotBlank()) buf.arguments = event.argumentsJson
                        }
                        is GeminiSseEvent.FunctionCallArgsDelta -> {
                            val buf = toolBuffers.getOrPut(event.index) { ToolBuffer() }
                            buf.arguments += event.argumentsDelta
                        }
                        is GeminiSseEvent.Completed -> {
                            promptTokens = event.promptTokens ?: promptTokens
                            completionTokens = event.completionTokens ?: completionTokens
                            terminalStatus = event.status
                            break
                        }
                        is GeminiSseEvent.Failed -> {
                            emit(StreamEvent.Failed(event.message))
                            return@flow
                        }
                    }
                }

                // A partial stream is not authority to execute a partially received function call.
                val complete = terminalStatus == "completed" ||
                    (terminalStatus == "requires_action" && toolBuffers.isNotEmpty())
                if (!complete || toolBuffers.values.any { it.id.isBlank() || it.name.isBlank() ||
                        runCatching { json.parseToJsonElement(it.arguments.ifBlank { "{}" }) }
                            .getOrNull() !is kotlinx.serialization.json.JsonObject
                    }
                ) {
                    emit(StreamEvent.Failed(context.getString(R.string.gemini_incomplete_stream)))
                    return@flow
                }
                val calls = toolBuffers.values.mapNotNull { buf ->
                    val name = buf.name.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    ToolCallRequest(
                        id = buf.id.ifBlank { "call_${name}" },
                        name = name,
                        argumentsJson = buf.arguments.ifBlank { "{}" },
                    )
                }
                if (calls.isNotEmpty()) {
                    emit(StreamEvent.ToolCalls(calls, thoughtSignature = thoughtSignature))
                }
                emit(StreamEvent.Completed(promptTokens, completionTokens))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (!currentCoroutineContext().isActive) {
                throw CancellationException("cancelled", error)
            }
            emit(StreamEvent.Failed(error.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.network_failed)))
        }
    }.flowOn(Dispatchers.IO)

    private data class ToolBuffer(
        var id: String = "",
        var name: String = "",
        var arguments: String = "",
    )

    private companion object {
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
