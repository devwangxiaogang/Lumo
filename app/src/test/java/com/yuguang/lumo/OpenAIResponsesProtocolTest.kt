package com.yuguang.lumo

import com.yuguang.lumo.data.remote.OpenAIResponsesProtocol
import com.yuguang.lumo.domain.model.ChatRequest
import com.yuguang.lumo.domain.model.Role
import com.yuguang.lumo.domain.model.StreamEvent
import com.yuguang.lumo.domain.model.ToolCallRequest
import com.yuguang.lumo.domain.model.WireMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class OpenAIResponsesProtocolTest {
    private val schema = Json.parseToJsonElement(
        """{"type":"function","function":{"name":"lookup","description":"fixture","parameters":{"type":"object","properties":{"topic":{"type":"string"}}}}}""",
    ).jsonObject
    private val request = ChatRequest(
        model = "gpt-6-luna",
        messages = listOf(WireMessage(Role.SYSTEM, "System fixture"), WireMessage(Role.USER, "Question")),
        thinking = true,
        toolSchemas = listOf(schema),
    )
    private val output = """[{"type":"reasoning","id":"rs_1","summary":[{"type":"summary_text","text":"Summary"}],"encrypted_content":"opaque-not-visible"},{"type":"message","id":"msg_1","role":"assistant","status":"completed","phase":"commentary","content":[{"type":"output_text","text":"Checking"}]},{"type":"function_call","id":"fc_1","call_id":"call_1","name":"lookup","arguments":"{\"topic\":\"fixture\"}","status":"completed"}]"""
    private fun terminal(items: String = output, status: String = "completed", id: String = "resp_1") =
        """{"type":"response.completed","response":{"id":"$id","status":"$status","output":$items,"usage":{"input_tokens":10,"output_tokens":7}}}"""

    @Test fun buildsNativeStoreFalseRequestWithImagesAndFlattenedTools() {
        val body = OpenAIResponsesProtocol.buildRequestBody(request.copy(
            messages = request.messages + WireMessage(Role.ASSISTANT, "Reply") +
                WireMessage(Role.USER, "Describe", listOf("data:image/png;base64,fixture")),
            maxOutputTokens = 2048,
            fallbackModels = listOf("must-not-appear"),
        ))
        assertEquals(JsonPrimitive(false), body["store"])
        assertEquals(JsonPrimitive(true), body["stream"])
        assertEquals(JsonPrimitive(2048), body["max_output_tokens"])
        assertEquals(JsonPrimitive("auto"), body["reasoning"]!!.jsonObject["summary"])
        assertEquals(JsonPrimitive("reasoning.encrypted_content"), (body["include"] as JsonArray).single())
        assertFalse(body.containsKey("previous_response_id"))
        assertFalse(body.toString().contains("must-not-appear"))
        val input = body["input"] as JsonArray
        assertEquals(JsonPrimitive("system"), input[0].jsonObject["role"])
        assertEquals(JsonPrimitive("assistant"), input[2].jsonObject["role"])
        val parts = input[3].jsonObject["content"] as JsonArray
        assertEquals(JsonPrimitive("input_image"), parts[1].jsonObject["type"])
        assertEquals(JsonPrimitive("data:image/png;base64,fixture"), parts[1].jsonObject["image_url"])
        val tool = (body["tools"] as JsonArray).single().jsonObject
        assertEquals(JsonPrimitive("lookup"), tool["name"])
        assertEquals(JsonPrimitive(false), tool["strict"])
        assertFalse(tool.containsKey("function"))
        val legacy = OpenAIResponsesProtocol.buildRequestBody(request.copy(model = "gpt-4o", thinking = true))
        assertFalse(legacy.containsKey("reasoning"))
        assertFalse(OpenAIResponsesProtocol.buildRequestBody(request.copy(thinking = false)).containsKey("reasoning"))
    }

    @Test fun onlyCompletedOutputDispatchesCallsAndReplaysOpaqueReasoningAndAllItems() {
        val decoder = OpenAIResponsesProtocol.Decoder(request)
        assertEquals(listOf(StreamEvent.Delta("Check")), decoder.accept("""{"type":"response.output_text.delta","delta":"Check"}"""))
        assertEquals(listOf(StreamEvent.Reasoning("Summary")), decoder.accept("""{"type":"response.reasoning_summary_text.delta","delta":"Summary"}"""))
        assertTrue(decoder.accept("""{"type":"response.output_item.added","item":{"type":"function_call","id":"fc_1","call_id":"call_1","name":"lookup","arguments":""}}""").isEmpty())
        assertTrue(decoder.accept("""{"type":"response.function_call_arguments.delta","delta":"not actionable"}""").isEmpty())
        val events = decoder.accept(terminal())
        assertTrue(decoder.terminal)
        assertEquals(StreamEvent.Delta("ing"), events.first())
        val calls = events.filterIsInstance<StreamEvent.ToolCalls>().single()
        assertEquals(listOf(ToolCallRequest("call_1", "lookup", """{"topic":"fixture"}""")), calls.calls)
        assertTrue(events.none { it is StreamEvent.Reasoning })
        assertEquals(StreamEvent.Completed(10, 7), events.last())
        assertTrue(decoder.accept(terminal()).isEmpty())
        assertTrue(decoder.endOfStream().isEmpty())
        val next = OpenAIResponsesProtocol.buildRequestBody(request.copy(messages = request.messages +
            WireMessage(Role.ASSISTANT, "Checking", toolCalls = calls.calls, thoughtSignature = calls.thoughtSignature) +
            WireMessage(Role.TOOL, "Result", toolCallId = "call_1", toolName = "lookup")
        ))
        val input = next["input"] as JsonArray
        assertEquals(Json.parseToJsonElement(output), JsonArray(input.subList(2, 5)))
        val result = input.last().jsonObject
        assertEquals(JsonPrimitive("function_call_output"), result["type"])
        assertEquals(JsonPrimitive("call_1"), result["call_id"])
        assertEquals(JsonPrimitive("Result"), result["output"])
        assertEquals(JsonPrimitive(false), next["store"])
    }

    @Test fun truncatedFailedIncompleteAndMalformedCallsNeverDispatchTools() {
        val bad = listOf(
            """{"type":"response.incomplete","response":{"id":"resp_1","incomplete_details":{"reason":"max_output_tokens"}}}""",
            """{"type":"response.failed","response":{"id":"resp_1","error":{"message":"failure"}}}""",
            """{"type":"error","message":"failure"}""",
            """{"type":"response.cancelled"}""",
            "[DONE]",
            terminal(status = "incomplete"),
            terminal(items = output.replace("lookup", "not_offered")),
            terminal(items = output.replace("call_1", "")),
            terminal(items = output.replace("""{\"topic\":\"fixture\"}""", "[]")),
            terminal(items = output.replace("\"status\":\"completed\"", "\"status\":\"incomplete\"")),
            terminal(items = JsonArray((Json.parseToJsonElement(output) as JsonArray).toList() +
                (Json.parseToJsonElement(output) as JsonArray).last()).toString()),
        )
        // Every error in malformed or interrupted function delivery becomes Failed, not ToolCalls.
        for (value in bad) {
            val decoder = OpenAIResponsesProtocol.Decoder(request)
            decoder.accept("""{"type":"response.output_item.done","item":{"type":"function_call","call_id":"call_1","name":"lookup","arguments":"{}"}}""")
            val events = decoder.accept(value)
            assertTrue("Fixture: $value", events.single() is StreamEvent.Failed)
        }
        val truncated = OpenAIResponsesProtocol.Decoder(request)
        truncated.accept("""{"type":"response.function_call_arguments.delta","delta":"{}"}""")
        assertTrue(truncated.endOfStream().single() is StreamEvent.Failed)
        val wrongId = OpenAIResponsesProtocol.Decoder(request)
        wrongId.accept("""{"type":"response.created","response":{"id":"other"}}""")
        assertTrue(wrongId.accept(terminal()).single() is StreamEvent.Failed)
    }

    @Test fun rejectsForeignOrMismatchedToolContinuationsAndUnansweredCalls() {
        val calls = OpenAIResponsesProtocol.Decoder(request).accept(terminal()).filterIsInstance<StreamEvent.ToolCalls>().single()
        val assistant = WireMessage(Role.ASSISTANT, "Checking", toolCalls = calls.calls, thoughtSignature = calls.thoughtSignature)
        val result = WireMessage(Role.TOOL, "result", toolCallId = "call_1")
        for (badRequest in listOf(
            request.copy(messages = request.messages + assistant),
            request.copy(messages = request.messages + assistant.copy(thoughtSignature = "foreign") + result),
            request.copy(messages = request.messages + assistant + result.copy(toolCallId = "wrong")),
            request.copy(messages = request.messages + assistant.copy(toolCalls = listOf(ToolCallRequest("call_1", "other", "{}"))) + result),
            request.copy(model = "gpt-6.2-sol", messages = request.messages + assistant + result),
        )) {
            assertTrue(runCatching { OpenAIResponsesProtocol.buildRequestBody(badRequest) }.isFailure)
        }
    }

    @Test fun terminalTextAndRefusalAreVisibleWithoutLeakingOpaqueReasoning() {
        val decoder = OpenAIResponsesProtocol.Decoder(request.copy(toolSchemas = emptyList()))
        val events = decoder.accept(terminal(items = """[{"type":"reasoning","encrypted_content":"hidden","summary":[]},{"type":"message","role":"assistant","content":[{"type":"refusal","refusal":"Unable"}]}]"""))
        assertEquals(listOf(StreamEvent.Delta("Unable"), StreamEvent.Completed(10, 7)), events)
        val empty = OpenAIResponsesProtocol.Decoder(request.copy(toolSchemas = emptyList()))
        assertTrue(empty.accept(terminal(items = "[]")).single() is StreamEvent.Failed)
        val summaryOnly = OpenAIResponsesProtocol.Decoder(request.copy(toolSchemas = emptyList()))
        summaryOnly.accept("""{"type":"response.reasoning_summary_text.delta","delta":"Summary"}""")
        assertTrue(summaryOnly.accept(terminal(items =
            """[{"type":"reasoning","summary":[{"type":"summary_text","text":"Summary"}],"encrypted_content":"hidden"}]"""
        )).single() is StreamEvent.Failed)
        val inconsistent = OpenAIResponsesProtocol.Decoder(request)
        inconsistent.accept("""{"type":"response.output_text.delta","delta":"wrong text"}""")
        assertTrue(inconsistent.accept(terminal()).single() is StreamEvent.Failed)
    }

    @Test fun cumulativeAndIndividualSseLimitsFailBeforeAnyToolDispatch() {
        fun eventsFor(raw: String, frameBytes: Long, streamBytes: Long): List<StreamEvent> {
            val events = mutableListOf<StreamEvent>()
            val decoder = OpenAIResponsesProtocol.Decoder(request)
            OpenAIResponsesProtocol.readSse(Buffer().writeUtf8(raw), decoder, { false }, {
                events.addAll(it)
                true
            }, maxFrameBytes = frameBytes, maxStreamBytes = streamBytes)
            return events
        }
        val complete = "data: ${terminal()}\n\n"
        assertTrue(eventsFor(complete, 64, 4096).single() is StreamEvent.Failed)
        val comments = ": fixture ping\n\n".repeat(20)
        assertTrue(eventsFor(comments + complete, 1024, 250).single() is StreamEvent.Failed)
        assertTrue(eventsFor(complete, 2048, 4096).last() is StreamEvent.Completed)
    }
}
