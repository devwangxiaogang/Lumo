package com.yuguang.lumo

import com.yuguang.lumo.data.mcp.McpClient
import com.yuguang.lumo.domain.mcp.McpEndpoint
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpHandshakeTest {
    private val initOk = """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26","capabilities":{"tools":{}},"serverInfo":{"name":"fixture","version":"1"}}}"""
    private class Exchange(val method: String, val session: String?, val hasId: Boolean)
    private fun client(log: MutableList<Exchange>, init: String, notifyStatus: Int = 202,
        toolsList: String = """{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"lookup"}]}}""",
    ): McpClient {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val buffer = Buffer()
            request.body!!.writeTo(buffer)
            val message = Json.parseToJsonElement(buffer.readUtf8()).jsonObject
            val method = message["method"]!!.jsonPrimitive.content
            log += Exchange(method, request.header("Mcp-Session-Id"), message.containsKey("id"))
            val builder = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("fixture")
            val payload = when (method) {
                "initialize" -> { builder.header("Mcp-Session-Id", "fixture-session"); init }
                "notifications/initialized" -> ""
                "tools/list" -> toolsList
                "tools/call" -> """{"jsonrpc":"2.0","id":3,"result":{"content":[{"type":"text","text":"ok"}]}}"""
                else -> error("Unexpected fixture request")
            }
            builder.code(if (method == "notifications/initialized") notifyStatus else 200)
                .body(payload.toResponseBody("application/json".toMediaType())).build()
        }.build()
        return McpClient(http, Json)
    }

    @Test fun discoveryAndToolUseCompleteHandshakeBeforeOperation() = runBlocking {
        val log = mutableListOf<Exchange>()
        val client = client(log, initOk)
        assertEquals("lookup", client.fetchTools(7L, "fixture", "https://fixture.invalid/mcp", "").single().name)
        assertEquals("ok", client.callTool("https://fixture.invalid/mcp", "", "lookup", "{}"))
        assertEquals(listOf("initialize", "notifications/initialized", "tools/list",
            "initialize", "notifications/initialized", "tools/call"), log.map { it.method })
        assertTrue(log.filter { it.method != "initialize" }.all { it.session == "fixture-session" })
        assertFalse(log.filter { it.method == "notifications/initialized" }.any { it.hasId })
    }

    @Test fun failedHandshakeNeverSendsToolArguments() = runBlocking {
        val endpoint = "https://fixture.invalid/mcp"
        val bad = listOf("""{"jsonrpc":"2.0","id":1,"error":{"code":-32603,"message":"not ready"}}""",
            """{"jsonrpc":"2.0","id":99,"result":{"protocolVersion":"2025-03-26"}}""",
            """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"unsupported"}}""")
        for (reply in bad) {
            val log = mutableListOf<Exchange>()
            val fixture = client(log, reply)
            assertTrue(runCatching { fixture.callTool(endpoint, "", "lookup", "{}") }.isFailure)
            assertEquals(listOf("initialize"), log.map { it.method })
        }
        val log = mutableListOf<Exchange>()
        val fixture = client(log, initOk, notifyStatus = 403)
        assertTrue(runCatching { fixture.callTool(endpoint, "", "lookup", "{}") }.isFailure)
        assertEquals(listOf("initialize", "notifications/initialized"), log.map { it.method })
    }

    @Test fun emptyDiscoveryIsValidButMissingOrWrongResultIsNot() = runBlocking {
        val empty = client(mutableListOf(), initOk, toolsList =
            """{"jsonrpc":"2.0","id":2,"result":{"tools":[]}}""")
        assertTrue(empty.fetchTools(7L, "fixture", "https://fixture.invalid/mcp", "").isEmpty())
        for (payload in listOf("{}", """{"jsonrpc":"2.0","id":2,"result":{}}""",
                """{"jsonrpc":"2.0","id":9,"result":{"tools":[]}}""")) {
            val malformed = client(mutableListOf(), initOk, toolsList = payload)
            assertTrue(runCatching { malformed.fetchTools(7L, "fixture", "https://fixture.invalid/mcp", "") }.isFailure)
        }
    }

    @Test fun cancellingDiscoveryCancelsHttpAndNeverContinuesHandshake() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Boolean>()
        val methods = CopyOnWriteArrayList<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val buffer = Buffer()
            chain.request().body!!.writeTo(buffer)
            methods += Json.parseToJsonElement(buffer.readUtf8()).jsonObject["method"]!!.jsonPrimitive.content
            started.complete(Unit)
            // Bounded fixture even when regression fails; no real network.
            val deadline = System.nanoTime() + 3_000_000_000L
            while (!chain.call().isCanceled() && System.nanoTime() < deadline) Thread.sleep(5)
            cancelled.complete(chain.call().isCanceled())
            throw IOException("fake cancelled request")
        }.build()
        val fixture = McpClient(http, Json)
        val job = launch { fixture.fetchTools(7L, "fixture", "https://fixture.invalid/mcp", "") }
        withTimeout(3_000) { started.await() }
        job.cancelAndJoin()
        assertTrue(withTimeout(3_000) { cancelled.await() })
        assertEquals(listOf("initialize"), methods.toList())
    }

    @Test fun approvedDestinationOmitsCredentialsAndPathButKeepsSchemeAndPort() {
        assertEquals("https://fixture.invalid:8443",
            McpEndpoint.origin("https://fixture.invalid:8443/mcp?token=dummy"))
        assertEquals("http://[::1]:8080", McpEndpoint.origin("http://[::1]:8080/api"))
        assertNull(McpEndpoint.origin("https://user:dummy@fixture.invalid/mcp"))
        assertNull(McpEndpoint.origin("https://fixture.invalid/mcp#fragment"))
        assertNull(McpEndpoint.origin("file:///tmp/mcp"))
    }
}
