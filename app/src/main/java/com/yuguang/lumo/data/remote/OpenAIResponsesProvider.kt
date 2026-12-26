package com.yuguang.lumo.data.remote

import android.content.Context
import com.yuguang.lumo.R
import com.yuguang.lumo.domain.LlmProvider
import com.yuguang.lumo.domain.model.ChatRequest
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.StreamEvent
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** Official OpenAI Responses streaming, through the official origin or the configured Lumo gateway. */
@Singleton
class OpenAIResponsesProvider @Inject constructor(
    @ApplicationContext private val context: Context,
    http: OkHttpClient,
    private val json: Json,
) : LlmProvider {
    override val id: ProviderId = ProviderId.OPENAI
    private val client = http.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    override fun stream(apiKey: String, baseUrl: String, request: ChatRequest): Flow<StreamEvent> = callbackFlow {
        val credential = apiKey.trim()
        if (credential.isBlank()) {
            trySend(StreamEvent.Failed(context.getString(R.string.error_api_key_invalid)))
            close()
            return@callbackFlow
        }
        val payload: Request = try {
            val url = requireNotNull(EndpointUrls.openAiResponses(baseUrl).toHttpUrlOrNull())
            require(url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null)
            require(
                (url.host == "api.openai.com" && url.port == 443 && url.encodedPath == "/v1/responses") ||
                    url.encodedPath == "/providers/openai/v1/responses",
            )
            Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $credential")
                .header("Accept", "text/event-stream")
                .post(OpenAIResponsesProtocol.buildRequestBody(request, json).toString().toRequestBody(JSON_MEDIA))
                .build()
        } catch (_: Exception) {
            trySend(StreamEvent.Failed(context.getString(R.string.openai_responses_invalid_request)))
            close()
            return@callbackFlow
        }

        fun sanitize(message: String): String = message.replace(credential, "[redacted]").take(400)
        val decoder = OpenAIResponsesProtocol.Decoder(
            request = request,
            json = json,
            incompleteMessage = context.getString(R.string.openai_responses_incomplete),
            emptyMessage = context.getString(R.string.openai_responses_empty),
            sanitize = ::sanitize,
        )
        fun publish(events: List<StreamEvent>): Boolean = events.all { trySendBlocking(it).isSuccess }

        val call = client.newCall(payload)
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!call.isCanceled()) trySendBlocking(StreamEvent.Failed(context.getString(R.string.network_failed)))
                close()
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use {
                        if (!it.isSuccessful) {
                            val raw = it.peekBody(MAX_ERROR_BYTES).string()
                            val detail = OpenAIResponsesProtocol.errorMessage(raw, json)?.let(::sanitize)
                            val status = when (it.code) {
                                401, 403 -> context.getString(R.string.error_api_key_invalid)
                                404 -> context.getString(R.string.model_not_available)
                                else -> context.getString(R.string.request_failed_code, it.code)
                            }
                            trySendBlocking(StreamEvent.Failed(if (detail.isNullOrBlank()) status else "$status: $detail"))
                            return
                        }
                        val body = it.body
                        if (body == null || !it.header("Content-Type").orEmpty().contains("text/event-stream", ignoreCase = true)) {
                            publish(decoder.endOfStream())
                            return
                        }
                        OpenAIResponsesProtocol.readSse(body.source(), decoder, call::isCanceled, ::publish)
                    }
                } catch (_: Exception) {
                    if (!call.isCanceled()) publish(decoder.endOfStream())
                } finally {
                    close()
                }
            }
        })
        // This runs on collector cancellation even while OkHttp is blocked reading an SSE event.
        awaitClose { call.cancel() }
    }

    private companion object {
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        const val MAX_ERROR_BYTES = 32_768L
    }
}
