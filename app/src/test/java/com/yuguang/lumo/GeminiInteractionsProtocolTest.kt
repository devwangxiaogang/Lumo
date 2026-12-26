package com.yuguang.lumo

import com.yuguang.lumo.data.remote.GeminiInteractionsProtocol
import com.yuguang.lumo.data.remote.GeminiSseEvent
import com.yuguang.lumo.data.remote.toolSchemaOf
import com.yuguang.lumo.domain.model.ChatRequest
import com.yuguang.lumo.domain.model.Role
import com.yuguang.lumo.domain.model.ToolCallRequest
import com.yuguang.lumo.domain.model.WireMessage
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiInteractionsProtocolTest {

    @Test
    fun `builds stateless request with system instruction thinking and image`() {
        val request = ChatRequest(
            model = "gemini-helium",
            thinking = true,
            maxOutputTokens = 2048,
            messages = listOf(
                WireMessage(Role.SYSTEM, "Be concise."),
                WireMessage(
                    role = Role.USER,
                    text = "Describe this.",
                    imageDataUrls = listOf("data:image/png;base64,YWJj"),
                ),
            ),
            toolSchemas = listOf(
                toolSchemaOf(
                    name = "get_time",
                    description = "Current time",
                    parameters = buildJsonObject { put("type", "object") },
                ),
            ),
            enableImageTool = true,
        )

        val body = GeminiInteractionsProtocol.buildRequestBody(request)
        assertEquals("gemini-helium", body["model"]?.jsonPrimitive?.content)
        assertEquals("false", body["store"]?.jsonPrimitive?.content)
        assertEquals("Be concise.", body["system_instruction"]?.jsonPrimitive?.content)

        val genConfig = body["generation_config"]!!.jsonObject
        assertEquals("high", genConfig["thinking_level"]?.jsonPrimitive?.content)
        assertEquals("auto", genConfig["thinking_summaries"]?.jsonPrimitive?.content)
        assertEquals("2048", genConfig["max_output_tokens"]?.jsonPrimitive?.content)

        val input = body["input"]!!.jsonArray
        assertEquals(1, input.size)
        val contents = input[0].jsonObject["content"]!!.jsonArray
        assertEquals("text", contents[0].jsonObject["type"]?.jsonPrimitive?.content)
        assertEquals("image", contents[1].jsonObject["type"]?.jsonPrimitive?.content)
        assertEquals("image/png", contents[1].jsonObject["mime_type"]?.jsonPrimitive?.content)
        assertEquals("YWJj", contents[1].jsonObject["data"]?.jsonPrimitive?.content)

        val tools = body["tools"]!!.jsonArray
        assertEquals(2, tools.size)
        assertEquals("get_time", tools[0].jsonObject["name"]?.jsonPrimitive?.content)
        assertEquals("generate_image", tools[1].jsonObject["name"]?.jsonPrimitive?.content)
    }

    @Test
    fun `round trips thought signature and function call steps`() {
        val request = ChatRequest(
            model = "gemini-4-neon",
            messages = listOf(
                WireMessage(Role.USER, "2+2?"),
                WireMessage(
                    role = Role.ASSISTANT,
                    text = "",
                    toolCalls = listOf(ToolCallRequest("call_1", "calculate", "{\"expression\":\"2+2\"}")),
                    thoughtSignature = "sig_abc",
                ),
                WireMessage(
                    role = Role.TOOL,
                    text = "4",
                    toolCallId = "call_1",
                    toolName = "calculate",
                ),
            ),
        )
        val input = GeminiInteractionsProtocol.buildRequestBody(request)["input"] as JsonArray
        assertEquals("user_input", input[0].jsonObject["type"]?.jsonPrimitive?.content)
        assertEquals("thought", input[1].jsonObject["type"]?.jsonPrimitive?.content)
        assertEquals("sig_abc", input[1].jsonObject["signature"]?.jsonPrimitive?.content)
        assertEquals("function_call", input[2].jsonObject["type"]?.jsonPrimitive?.content)
        assertEquals("function_result", input[3].jsonObject["type"]?.jsonPrimitive?.content)
        assertEquals("call_1", input[3].jsonObject["call_id"]?.jsonPrimitive?.content)
    }

    @Test
    fun `decodes sse deltas thought summary and usage`() {
        val text = GeminiInteractionsProtocol.decodeSseDataLine(
            """{"event_type":"step.delta","index":1,"delta":{"type":"text","text":"你好"}}""",
        )
        assertEquals(GeminiSseEvent.TextDelta("你好"), text)

        val thought = GeminiInteractionsProtocol.decodeSseDataLine(
            """{"event_type":"step.delta","index":0,"delta":{"type":"thought_summary","content":{"type":"text","text":"思考中"}}}""",
        )
        assertEquals(GeminiSseEvent.ThoughtSummary("思考中"), thought)

        val sig = GeminiInteractionsProtocol.decodeSseDataLine(
            """{"event_type":"step.delta","index":0,"delta":{"type":"thought_signature","signature":"sig_xyz"}}""",
        )
        assertEquals(GeminiSseEvent.ThoughtSignature("sig_xyz"), sig)

        val fcStart = GeminiInteractionsProtocol.decodeSseDataLine(
            """{"event_type":"step.start","index":2,"step":{"type":"function_call","id":"c1","name":"get_time"}}""",
        )
        assertEquals(GeminiSseEvent.FunctionCallStart(2, "c1", "get_time", ""), fcStart)

        val fcDelta = GeminiInteractionsProtocol.decodeSseDataLine(
            """{"event_type":"step.delta","index":2,"delta":{"type":"arguments_delta","arguments":"{}"}}""",
        )
        assertEquals(GeminiSseEvent.FunctionCallArgsDelta(2, "{}"), fcDelta)

        val done = GeminiInteractionsProtocol.decodeSseDataLine(
            """{"event_type":"interaction.completed","interaction":{"status":"completed","usage":{"total_input_tokens":10,"total_output_tokens":20,"total_thought_tokens":5}}}""",
        )
        assertEquals(GeminiSseEvent.Completed(10, 25, "completed"), done)
    }

    @Test
    fun `extracts nano banana image payload and omits max_output_tokens`() {
        val req = GeminiInteractionsProtocol.buildImageRequestBody(
            model = "gemini-nano-banana-2.1",
            prompt = "A jade mountain painting",
            referenceDataUrls = listOf("data:image/jpeg;base64,/9j/"),
        )
        assertNull(req["generation_config"])
        assertEquals(2, (req["input"] as JsonArray).size)

        val resp = """
            {
              "steps": [
                {
                  "type": "model_output",
                  "content": [
                    {"type": "text", "text": "Here is your image."},
                    {"type": "image", "mime_type": "image/png", "data": "iVBORw0KGgo="}
                  ]
                }
              ]
            }
        """.trimIndent()
        val payload = GeminiInteractionsProtocol.extractGeneratedImagePayload(resp)
        assertNotNull(payload)
        assertEquals("image/png", payload?.mimeType)
        assertEquals("iVBORw0KGgo=", payload?.base64)
        assertTrue(GeminiInteractionsProtocol.parseDataUrl("invalid") == null)
    }
}
