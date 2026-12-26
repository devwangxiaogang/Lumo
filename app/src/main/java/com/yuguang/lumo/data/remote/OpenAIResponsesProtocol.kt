package com.yuguang.lumo.data.remote

import com.yuguang.lumo.domain.model.ChatRequest
import com.yuguang.lumo.domain.model.ModelCapabilities
import com.yuguang.lumo.domain.model.Role
import com.yuguang.lumo.domain.model.StreamEvent
import com.yuguang.lumo.domain.model.ToolCallRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okio.BufferedSource

/** Native Responses protocol. The app owns history; the API never receives previous_response_id. */
object OpenAIResponsesProtocol {
    // The existing opaque in-memory tool continuation field is scoped to this provider and model.
    // Never persist this payload or expose it as reasoning text. It contains encrypted reasoning.
    private const val CONTINUATION_PREFIX = "openai-responses-v1:"

    fun buildRequestBody(request: ChatRequest, json: Json = Json): JsonObject {
        val tools = request.toolSchemas.map { schema ->
            require(schema.string("type") == "function") { "Unsupported tool schema" }
            val function = schema["function"] as? JsonObject ?: error("Missing function schema")
            val name = function.string("name").orEmpty()
            require(name.isNotBlank()) { "Missing function name" }
            buildJsonObject {
                put("type", "function")
                put("name", name)
                function.string("description")?.let { put("description", it) }
                put("parameters", function["parameters"] as? JsonObject ?: error("Missing function parameters"))
                // Keep MCP schemas best-effort as in the existing Chat Completions implementation.
                put("strict", false)
            }
        }
        require(tools.map { it.string("name") }.distinct().size == tools.size) { "Duplicate tool names" }
        val pending = mutableSetOf<String>()
        val usedCalls = mutableSetOf<String>()
        val input = buildJsonArray {
            for (message in request.messages) {
                when (message.role) {
                    Role.SYSTEM, Role.USER -> {
                        require(pending.isEmpty()) { "Unanswered function calls" }
                        require(message.toolCalls.isEmpty() && message.toolCallId.isBlank())
                        if (message.imageDataUrls.isEmpty()) {
                            addJsonObject {
                                put("role", if (message.role == Role.SYSTEM) "system" else "user")
                                put("content", message.text)
                            }
                        } else {
                            require(message.role == Role.USER) { "Only user images are supported" }
                            addJsonObject {
                                put("role", "user")
                                putJsonArray("content") {
                                    if (message.text.isNotBlank()) {
                                        addJsonObject { put("type", "input_text"); put("text", message.text) }
                                    }
                                    message.imageDataUrls.forEach { url ->
                                        require(url.startsWith("data:image/")) { "Invalid image data URL" }
                                        addJsonObject {
                                            put("type", "input_image")
                                            put("image_url", url)
                                            put("detail", "auto")
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Role.ASSISTANT -> {
                        require(pending.isEmpty()) { "Unanswered function calls" }
                        require(message.imageDataUrls.isEmpty() && message.toolCallId.isBlank())
                        if (message.toolCalls.isNotEmpty()) {
                            val replay = decodeContinuation(message.thoughtSignature, request.model, json)
                            require(extractCalls(replay, json) == message.toolCalls) { "Mismatched function continuation" }
                            replay.forEach { add(it) }
                            for (call in message.toolCalls) {
                                require(usedCalls.add(call.id)) { "Repeated function call ID" }
                                pending.add(call.id)
                            }
                        } else if (message.text.isNotBlank()) {
                            // A stored historical reply is reconstructed from visible text only.
                            addJsonObject { put("role", "assistant"); put("content", message.text) }
                        }
                    }
                    Role.TOOL -> {
                        require(pending.remove(message.toolCallId)) { "Unknown function call output" }
                        addJsonObject {
                            put("type", "function_call_output")
                            put("call_id", message.toolCallId)
                            put("output", message.text)
                        }
                    }
                }
            }
        }
        require(pending.isEmpty()) { "Missing function call output" }
        return buildJsonObject {
            put("model", request.model)
            put("stream", true)
            put("store", false)
            putJsonArray("include") { add(JsonPrimitive("reasoning.encrypted_content")) }
            put("input", input)
            if (request.maxOutputTokens > 0) put("max_output_tokens", request.maxOutputTokens)
            if (request.thinking && ModelCapabilities.supportsOpenAiReasoningSummary(request.model)) {
                putJsonObject("reasoning") { put("summary", "auto") }
            }
            if (tools.isNotEmpty()) {
                put("tools", JsonArray(tools))
                put("tool_choice", "auto")
            }
        }
    }

    private fun encodeContinuation(model: String, output: JsonArray): String =
        CONTINUATION_PREFIX + buildJsonObject {
            put("model", model)
            put("output", output)
        }.toString()

    private fun decodeContinuation(value: String, model: String, json: Json): JsonArray {
        require(value.startsWith(CONTINUATION_PREFIX)) { "Missing OpenAI continuation" }
        val envelope = json.parseToJsonElement(value.removePrefix(CONTINUATION_PREFIX)) as? JsonObject
            ?: error("Invalid OpenAI continuation")
        require(envelope.string("model") == model) { "Function continuation model changed" }
        return envelope["output"] as? JsonArray ?: error("Missing function continuation")
    }

    private fun extractCalls(output: JsonArray, json: Json): List<ToolCallRequest> {
        val ids = mutableSetOf<String>()
        return output.mapNotNull { value ->
            val item = value as? JsonObject ?: error("Invalid OpenAI output item")
            if (item.string("type") != "function_call") return@mapNotNull null
            val id = item.string("call_id").orEmpty()
            val name = item.string("name").orEmpty()
            val args = item.string("arguments").orEmpty()
            require(id.isNotBlank() && ids.add(id) && name.isNotBlank()) { "Invalid function call identity" }
            require(item.string("status") in listOf(null, "completed")) { "Incomplete function call" }
            require(json.parseToJsonElement(args) is JsonObject) { "Invalid function arguments" }
            ToolCallRequest(id, name, args)
        }
    }

    private fun visibleText(output: JsonArray): String = buildString {
        for (value in output) {
            val item = value as? JsonObject ?: continue
            if (item.string("type") != "message") continue
            val content = item["content"] as? JsonArray ?: continue
            for (partValue in content) {
                val part = partValue as? JsonObject ?: continue
                when (part.string("type")) {
                    "output_text" -> append(part.string("text").orEmpty())
                    "refusal" -> append(part.string("refusal").orEmpty())
                }
            }
        }
    }

    private fun reasoningSummary(output: JsonArray): String = buildString {
        for (value in output) {
            val item = value as? JsonObject ?: continue
            if (item.string("type") != "reasoning") continue
            val summary = item["summary"] as? JsonArray ?: continue
            for (partValue in summary) {
                val part = partValue as? JsonObject ?: continue
                if (part.string("type") == "summary_text") append(part.string("text").orEmpty())
            }
        }
    }

    fun errorMessage(raw: String, json: Json = Json): String? = runCatching {
        val root = json.parseToJsonElement(raw) as? JsonObject
        (root?.get("error") as? JsonObject)?.string("message")
    }.getOrNull()

    /**
     * Tool arguments/deltas are never actionable. Only response.completed's authoritative output,
     * with status=completed and valid call IDs, offered names and object arguments, may dispatch.
     */
    class Decoder(
        private val request: ChatRequest,
        private val json: Json = Json,
        private val incompleteMessage: String = "OpenAI did not complete the response. No tools ran.",
        private val emptyMessage: String = "OpenAI completed without returning an answer.",
        private val sanitize: (String) -> String = { it.take(400) },
    ) {
        var terminal: Boolean = false
            private set
        private var responseId: String? = null
        private val text = StringBuilder()
        private val summary = StringBuilder()
        private val offered = request.toolSchemas.mapNotNull {
            (it["function"] as? JsonObject)?.string("name")
        }.toSet()

        fun accept(data: String): List<StreamEvent> {
            if (terminal || data.isBlank()) return emptyList()
            if (data.trim() == "[DONE]") return endOfStream()
            return try {
                val event = json.parseToJsonElement(data) as? JsonObject ?: error("Invalid SSE")
                when (event.string("type") ?: error("Missing SSE event type")) {
                    "response.created" -> {
                        val id = (event["response"] as? JsonObject)?.string("id")
                        require(!id.isNullOrBlank() && (responseId == null || responseId == id))
                        responseId = id
                        emptyList()
                    }
                    "response.output_text.delta", "response.refusal.delta" -> {
                        val delta = event.string("delta") ?: error("Missing text delta")
                        text.append(delta)
                        if (delta.isEmpty()) emptyList() else listOf(StreamEvent.Delta(delta))
                    }
                    "response.reasoning_summary_text.delta" -> {
                        val delta = event.string("delta") ?: error("Missing summary delta")
                        summary.append(delta)
                        if (delta.isEmpty()) emptyList() else listOf(StreamEvent.Reasoning(delta))
                    }
                    "response.completed" -> complete(event["response"] as? JsonObject ?: error("Missing response"))
                    "response.failed", "response.incomplete", "response.cancelled", "error" -> {
                        val response = event["response"] as? JsonObject
                        val detail = (response?.get("error") as? JsonObject)?.string("message")
                            ?: (response?.get("incomplete_details") as? JsonObject)?.string("reason")
                            ?: (event["error"] as? JsonObject)?.string("message")
                            ?: event.string("message")
                        fail(detail)
                    }
                    // Partial function calls, raw reasoning, and nonterminal events never execute tools.
                    else -> emptyList()
                }
            } catch (_: Exception) {
                fail()
            }
        }

        fun endOfStream(): List<StreamEvent> = if (terminal) emptyList() else fail()

        private fun fail(detail: String? = null): List<StreamEvent> {
            terminal = true
            val safeDetail = detail?.let(sanitize)?.takeIf { it.isNotBlank() }
            val message = if (safeDetail == null) incompleteMessage else "$incompleteMessage ($safeDetail)"
            return listOf(StreamEvent.Failed(message))
        }

        private fun complete(response: JsonObject): List<StreamEvent> {
            val id = response.string("id")
            require(!id.isNullOrBlank() && (responseId == null || responseId == id))
            require(response.string("status") == "completed")
            val output = response["output"] as? JsonArray ?: error("Missing response output")
            val calls = extractCalls(output, json)
            require(calls.all { it.name in offered }) { "Unoffered function requested" }
            val finalText = visibleText(output)
            val finalSummary = reasoningSummary(output)
            // Terminal output is authoritative; do not accept a contradictory/truncated text stream.
            require(finalText.startsWith(text.toString())) { "Inconsistent response text" }
            if (finalText.isBlank() && calls.isEmpty()) {
                terminal = true
                return listOf(StreamEvent.Failed(emptyMessage))
            }
            val usage = response["usage"] as? JsonObject
            val prompt = (usage?.get("input_tokens") as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 }
            val completion = (usage?.get("output_tokens") as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 }
            terminal = true
            return buildList {
                val textSuffix = finalText.drop(text.length)
                if (textSuffix.isNotEmpty()) add(StreamEvent.Delta(textSuffix))
                if (finalSummary.startsWith(summary.toString())) {
                    val summarySuffix = finalSummary.drop(summary.length)
                    if (summarySuffix.isNotEmpty()) add(StreamEvent.Reasoning(summarySuffix))
                }
                if (calls.isNotEmpty()) {
                    add(StreamEvent.ToolCalls(calls, thoughtSignature = encodeContinuation(request.model, output)))
                }
                add(StreamEvent.Completed(prompt, completion))
            }
        }
    }

    /**
     * Bound decoded input even for direct connections (ignored comments count too). A frame
     * without a terminating blank line is incomplete. No raw SSE diagnostics are logged.
     */
    internal fun readSse(
        source: BufferedSource,
        decoder: Decoder,
        cancelled: () -> Boolean,
        publish: (List<StreamEvent>) -> Boolean,
        maxFrameBytes: Long = 16L * 1024 * 1024,
        maxStreamBytes: Long = 32L * 1024 * 1024,
    ) {
        var remaining = maxStreamBytes
        var frameBytes = 0L
        val data = StringBuilder()
        try {
            while (!cancelled() && !source.exhausted()) {
                // Strict limit is measured on encoded bytes; accounting for CRLF is conservative.
                val lineLimit = minOf(remaining, maxFrameBytes - frameBytes)
                require(lineLimit > 0) { "OpenAI SSE size limit exceeded" }
                val line = source.readUtf8LineStrict(lineLimit)
                val bytes = line.toByteArray(Charsets.UTF_8).size.toLong() + 2L
                remaining -= bytes
                frameBytes += bytes
                require(remaining >= 0 && frameBytes <= maxFrameBytes) { "OpenAI SSE size limit exceeded" }
                if (line.isEmpty()) {
                    if (data.isNotEmpty()) {
                        val events = decoder.accept(data.toString())
                        data.clear()
                        if (!publish(events) || decoder.terminal) return
                    }
                    frameBytes = 0L
                } else if (line.startsWith("data:")) {
                    if (data.isNotEmpty()) data.append('\n')
                    data.append(line.removePrefix("data:").removePrefix(" "))
                }
            }
        } catch (_: Exception) {
            // A malformed, oversized, or interrupted response is an incomplete response.
        }
        if (!cancelled()) publish(decoder.endOfStream())
    }

    private fun JsonObject.string(name: String): String? =
        (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
}
