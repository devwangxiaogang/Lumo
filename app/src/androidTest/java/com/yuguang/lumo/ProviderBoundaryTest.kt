package com.yuguang.lumo

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yuguang.lumo.data.SettingsRepositoryImpl
import com.yuguang.lumo.data.local.AppDatabase
import com.yuguang.lumo.data.mcp.McpClient
import com.yuguang.lumo.data.mcp.McpRepositoryImpl
import com.yuguang.lumo.data.mcp.ToolApprovalBus
import com.yuguang.lumo.data.remote.GeminiProvider
import com.yuguang.lumo.domain.mcp.McpProtocol
import com.yuguang.lumo.domain.mcp.ToolApprovalDecision
import com.yuguang.lumo.domain.model.ChatRequest
import com.yuguang.lumo.domain.model.Role
import com.yuguang.lumo.domain.model.StreamEvent
import com.yuguang.lumo.domain.model.WireMessage
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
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
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Offline wire/authorization tests. The application interceptor responds without a network call. */
@RunWith(AndroidJUnit4::class)
class ProviderBoundaryTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun ragStartsOffAndPreservesExplicitChoice() = runBlocking {
        val name = "rag-test-${UUID.randomUUID()}"
        val prefs = ctx.getSharedPreferences(name, Context.MODE_PRIVATE)
        try {
            val repo = SettingsRepositoryImpl(prefs)
            assertFalse(repo.ragEnabled())
            repo.setRagEnabled(true)
            assertTrue(SettingsRepositoryImpl(prefs).ragEnabled())
            repo.setRagEnabled(false)
            assertFalse(SettingsRepositoryImpl(prefs).ragEnabled())
        } finally { ctx.deleteSharedPreferences(name) }
        Unit
    }

    private val start = """{"event_type":"step.start","index":0,"step":{"type":"function_call","id":"call1","name":"calculate","arguments":{"value":2}}}"""
    private fun end(status: String) = """{"event_type":"interaction.completed","interaction":{"status":"$status"}}"""
    private suspend fun stream(vararg frames: String): List<StreamEvent> {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val data = frames.joinToString("") { "data: $it\n\n" }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(data.toResponseBody("text/event-stream".toMediaType())).build()
        }.build()
        return GeminiProvider(ctx, http, json).stream("fixture", "https://fixture.invalid/v1",
            ChatRequest("fixture", listOf(WireMessage(Role.USER, "test")))).toList()
    }

    @Test fun interruptedAndIncompleteStreamsDoNotDispatchTools() = runBlocking {
        for (frames in listOf(arrayOf(start), arrayOf(start, end("incomplete")), arrayOf(start, end("cancelled")),
                arrayOf(start, """{"event_type":"interaction.completed"}"""))) {
            val events = stream(*frames)
            assertTrue(events.last() is StreamEvent.Failed)
            assertFalse(events.any { it is StreamEvent.ToolCalls || it is StreamEvent.Completed })
        }
        for (status in listOf("requires_action", "completed")) {
            val events = stream(start, end(status))
            assertEquals("calculate", events.filterIsInstance<StreamEvent.ToolCalls>().single().calls.single().name)
            assertTrue(events.last() is StreamEvent.Completed)
        }
    }

    @Test fun mcpAuthorizationBindsServerAndRejectsUnlistedOrChangedTargets() = runBlocking {
        val sent = java.util.concurrent.CopyOnWriteArrayList<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val buf = Buffer()
            req.body!!.writeTo(buf)
            val method = json.parseToJsonElement(buf.readUtf8()).jsonObject["method"]!!.jsonPrimitive.content
            val payload = when (method) {
                "initialize" -> """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26","capabilities":{},"serverInfo":{"name":"fixture","version":"1"}}}"""
                "tools/list" -> """{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"lookup","inputSchema":{"type":"object"}}]}}"""
                "tools/call" -> { sent.add(req.url.host); """{"jsonrpc":"2.0","id":3,"result":{"content":[{"type":"text","text":"ok"}]}}""" }
                else -> ""
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(payload.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).build()
        try {
            val repo = McpRepositoryImpl(db.mcpDao(), McpClient(http, json), json)
            suspend fun add(host: String): Long {
                val id = repo.addServer("Shared label", "https://$host/mcp", "")
                repo.refreshTools(id).getOrThrow()
                repo.setEnabled(id, true)
                return id
            }
            val a = add("a.invalid")
            val b = add("b.invalid")
            val bus = ToolApprovalBus()
            val keys = mutableMapOf<Long, String>()
            suspend fun prepare(id: Long): String {
                repo.callTool(McpProtocol.namespacedToolName(id, "lookup"), "{}") { _, key, destination ->
                    assertEquals("https://${if (id == a) "a" else "b"}.invalid", destination)
                    keys[id] = key; false
                }
                return keys.getValue(id)
            }
            val ka = prepare(a)
            val kb = prepare(b)
            assertNotEquals(ka, kb)
            val trust = async(start = CoroutineStart.UNDISPATCHED) {
                bus.requestApproval(1L, "lookup", "Shared label", ka, "{}", "https://a.invalid")
            }
            bus.resolve(bus.pending.value!!.id, ToolApprovalDecision.TRUST_CONVERSATION)
            assertEquals(ToolApprovalDecision.TRUST_CONVERSATION, trust.await())
            assertEquals(ToolApprovalDecision.ALLOW_ONCE, bus.requestApproval(1L, "lookup", "Shared label", ka, "{}", "https://a.invalid"))
            val second = async(start = CoroutineStart.UNDISPATCHED) {
                bus.requestApproval(1L, "lookup", "Shared label", kb, "{}", "https://b.invalid")
            }
            assertEquals("https://b.invalid", bus.pending.value?.destination)
            bus.resolve(bus.pending.value!!.id, ToolApprovalDecision.DENY)
            assertEquals(ToolApprovalDecision.DENY, second.await())

            repo.callTool(McpProtocol.namespacedToolName(a, "missing"), "{}") { _, _, _ -> error("not listed") }
            assertEquals("ok", repo.callTool(McpProtocol.namespacedToolName(a, "lookup"), "{}") { _, _, _ -> true })
            repo.callTool(McpProtocol.namespacedToolName(b, "lookup"), "{}") { _, _, _ ->
                repo.updateServer(b, "Shared label", "https://c.invalid/mcp", "")
                true
            }
            assertEquals(listOf("a.invalid"), sent.toList())
            assertEquals(0, db.mcpDao().updateSyncResult(b, "https://b.invalid/mcp", "", "[]", 42L, ""))
            assertFalse(db.mcpDao().get(b)!!.enabled)
        } finally { db.close() }
    }
}
