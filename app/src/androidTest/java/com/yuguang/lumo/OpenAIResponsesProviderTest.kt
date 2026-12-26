package com.yuguang.lumo

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yuguang.lumo.data.remote.OpenAIResponsesProvider
import com.yuguang.lumo.domain.model.ChatRequest
import com.yuguang.lumo.domain.model.Role
import com.yuguang.lumo.domain.model.StreamEvent
import com.yuguang.lumo.domain.model.WireMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class OpenAIResponsesProviderTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val request = ChatRequest("gpt-6-luna", listOf(WireMessage(Role.USER, "fixture")))
    private val terminal = """{"type":"response.completed","response":{"id":"resp_1","status":"completed","output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"hello"}]}],"usage":{"input_tokens":4,"output_tokens":2}}}"""

    @Test fun nativeDirectAndGatewayRequestsUseOnePostAndParseCompleteSse() = runBlocking {
        val urls = CopyOnWriteArrayList<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            urls += req.url.toString()
            assertEquals("Bearer fixture-token", req.header("Authorization"))
            val buffer = Buffer()
            req.body!!.writeTo(buffer)
            val body = Json.parseToJsonElement(buffer.readUtf8()).jsonObject
            assertEquals(JsonPrimitive(false), body["store"])
            assertEquals(JsonPrimitive(true), body["stream"])
            assertFalse(body.containsKey("previous_response_id"))
            // Comment, event field and multiple data lines in a single SSE event are all legal.
            val sse = ": ping\n\nevent: response.output_text.delta\ndata: {\"type\":\"response.output_text.delta\",\ndata: \"delta\":\"hello\"}\n\ndata: $terminal\n\n"
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .header("Content-Type", "text/event-stream")
                .body(sse.toResponseBody("text/event-stream".toMediaType())).build()
        }.build()
        val provider = OpenAIResponsesProvider(context, http, Json)
        for (base in listOf("https://api.openai.com/v1", "https://fixture.invalid/providers/openai/v1")) {
            val events = withTimeout(5_000) { provider.stream("fixture-token", base, request).toList() }
            assertEquals(listOf(StreamEvent.Delta("hello"), StreamEvent.Completed(4, 2)), events)
        }
        assertEquals(listOf("https://api.openai.com/v1/responses", "https://fixture.invalid/providers/openai/v1/responses"), urls.toList())
    }

    @Test fun rateLimitedResponseDoesNotRetryAndUnterminatedSseFails() = runBlocking {
        val requested = CopyOnWriteArrayList<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            requested += req.url.toString()
            val isFirst = requested.size == 1
            val payload = if (isFirst) """{"error":{"message":"fixture-token quota"}}""" else "data: $terminal\n"
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                .code(if (isFirst) 429 else 200).message("fixture")
                .header("Content-Type", if (isFirst) "application/json" else "text/event-stream")
                .body(payload.toResponseBody()).build()
        }.build()
        val provider = OpenAIResponsesProvider(context, http, Json)
        val first = provider.stream("fixture-token", "https://api.openai.com/v1", request).toList()
        assertEquals(1, requested.size)
        assertFalse((first.single() as StreamEvent.Failed).retryable)
        assertFalse(first.single().toString().contains("fixture-token"))
        val truncated = provider.stream("fixture-token", "https://api.openai.com/v1", request).toList()
        assertEquals(2, requested.size)
        assertTrue(truncated.single() is StreamEvent.Failed)
    }

    @Test fun cancellingCollectorCancelsRunningHttpCall() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Boolean>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            started.complete(Unit)
            val deadline = System.nanoTime() + 3_000_000_000L
            while (!chain.call().isCanceled() && System.nanoTime() < deadline) Thread.sleep(5)
            cancelled.complete(chain.call().isCanceled())
            throw IOException("fixture cancelled")
        }.build()
        val provider = OpenAIResponsesProvider(context, http, Json)
        val job = launch { provider.stream("fixture-token", "https://api.openai.com/v1", request).toList() }
        withTimeout(3_000) { started.await() }
        job.cancelAndJoin()
        assertTrue(withTimeout(3_000) { cancelled.await() })
    }
}
