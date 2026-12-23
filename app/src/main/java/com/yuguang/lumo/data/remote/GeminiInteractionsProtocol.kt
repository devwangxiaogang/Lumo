package com.yuguang.lumo.data.remote

import com.yuguang.lumo.domain.model.ChatRequest
import com.yuguang.lumo.domain.model.Role
import com.yuguang.lumo.domain.model.WireMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** SSE 解码出的 Gemini Interactions 事件。 */
sealed interface GeminiSseEvent {
    data class TextDelta(val text: String) : GeminiSseEvent

    data class ThoughtSummary(val text: String) : GeminiSseEvent

    data class ThoughtSignature(val signature: String) : GeminiSseEvent

    data class FunctionCallStart(
        val index: Int,
        val id: String,
        val name: String,
        val argumentsJson: String = "",
    ) : GeminiSseEvent

    data class FunctionCallArgsDelta(
        val index: Int,
        val argumentsDelta: String,
    ) : GeminiSseEvent

    data class Completed(
        val promptTokens: Int?,
        val completionTokens: Int?,
        val status: String = "completed",
    ) : GeminiSseEvent

    data class Failed(val message: String) : GeminiSseEvent
}

/** 提取出的 Nano Banana 图片数据。 */
data class GeminiImagePayload(
    val base64: String,
    val mimeType: String,
)

/**
 * Google Gemini Interactions REST API（v1）纯 Kotlin 协议编解码器。
 *
 * 采用无状态模式（`store = false`），完美契合 Lumo 本地 Room 分支树与平行时空合流架构；
 * 同时支持思考摘要、思考签名回填、流式函数调用与 Nano Banana 生图响应解析。
 */
object GeminiInteractionsProtocol {

    private val DATA_URL_REGEX = Regex("""^data:([^;,]+);base64,(.+)$""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    /** 构造流式对话请求体。 */
    fun buildRequestBody(request: ChatRequest, json: Json = defaultJson): JsonObject {
        val systemText = request.messages
            .filter { it.role == Role.SYSTEM && it.text.isNotBlank() }
            .joinToString("\n\n") { it.text.trim() }

        val steps = request.messages.filter { it.role != Role.SYSTEM }
        val tools = buildToolsArray(request)

        return buildJsonObject {
            put("model", request.model)
            put("store", false)
            put("stream", true)
            if (systemText.isNotBlank()) {
                put("system_instruction", systemText)
            }
            putJsonObject("generation_config") {
                put("thinking_level", if (request.thinking) "high" else "low")
                put("thinking_summaries", if (request.thinking) "auto" else "none")
                if (request.maxOutputTokens > 0) {
                    put("max_output_tokens", request.maxOutputTokens)
                }
            }
            putJsonArray("input") {
                steps.forEach { message ->
                    appendMessageSteps(message, json)
                }
            }
            if (tools.isNotEmpty()) {
                put("tools", JsonArray(tools))
            }
        }
    }

    /** 构造 Nano Banana 图片生成 / 编辑请求体（按规范省略 max_output_tokens）。 */
    fun buildImageRequestBody(
        model: String,
        prompt: String,
        referenceDataUrls: List<String> = emptyList(),
    ): JsonObject = buildJsonObject {
        put("model", model)
        put("store", false)
        putJsonArray("response_modalities") {
            add(JsonPrimitive("text"))
            add(JsonPrimitive("image"))
        }
        if (referenceDataUrls.isEmpty()) {
            put("input", prompt)
        } else {
            putJsonArray("input") {
                referenceDataUrls.forEach { dataUrl ->
                    parseDataUrl(dataUrl)?.let { (mime, b64) ->
                        addJsonObject {
                            put("type", "image")
                            put("mime_type", mime)
                            put("data", b64)
                        }
                    }
                }
                addJsonObject {
                    put("type", "text")
                    put("text", prompt)
                }
            }
        }
    }

    /** 从 Interactions 非流式 JSON 响应中提取首张生成的图片。 */
    fun extractGeneratedImagePayload(rawJson: String, json: Json = defaultJson): GeminiImagePayload? {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
        val steps = root["steps"] as? JsonArray ?: return null
        for (stepElement in steps) {
            val step = stepElement as? JsonObject ?: continue
            if (step.string("type") != "model_output") continue
            val contents = step["content"] as? JsonArray ?: continue
            for (itemElement in contents) {
                val item = itemElement as? JsonObject ?: continue
                if (item.string("type") != "image") continue
                val data = item.string("data").orEmpty()
                if (data.isBlank()) continue
                val mime = item.string("mime_type")?.takeIf { it.isNotBlank() } ?: "image/png"
                return GeminiImagePayload(base64 = data, mimeType = mime)
            }
        }
        return null
    }

    /** 解码一条 SSE `data:` JSON 负载；无关生命周期事件返回 null。 */
    fun decodeSseDataLine(dataJson: String, json: Json = defaultJson): GeminiSseEvent? {
        val trimmed = dataJson.trim()
        if (trimmed.isEmpty() || trimmed == "[DONE]") return null
        val root = runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull() ?: return null

        val errorObj = root["error"] as? JsonObject
        if (errorObj != null) {
            val msg = errorObj.string("message")?.takeIf { it.isNotBlank() } ?: "Gemini API error"
            return GeminiSseEvent.Failed(msg)
        }

        val eventType = root.string("event_type").orEmpty()
        return when (eventType) {
            "step.start" -> {
                val step = root["step"] as? JsonObject ?: return null
                if (step.string("type") != "function_call") return null
                val index = root.int("index") ?: 0
                val id = step.string("id").orEmpty()
                val name = step.string("name").orEmpty()
                val argsEl = step["arguments"]
                val argsJson = when (argsEl) {
                    is JsonObject -> argsEl.toString()
                    is JsonPrimitive -> argsEl.contentOrNull.orEmpty()
                    else -> ""
                }
                GeminiSseEvent.FunctionCallStart(index = index, id = id, name = name, argumentsJson = argsJson)
            }

            "step.delta" -> {
                val index = root.int("index") ?: 0
                val delta = root["delta"] as? JsonObject ?: return null
                when (delta.string("type")) {
                    "text" -> delta.string("text")?.takeIf { it.isNotEmpty() }?.let { GeminiSseEvent.TextDelta(it) }
                    "thought_summary" -> {
                        val contentObj = delta["content"] as? JsonObject
                        val text = contentObj?.string("text") ?: delta.string("text")
                        text?.takeIf { it.isNotEmpty() }?.let { GeminiSseEvent.ThoughtSummary(it) }
                    }
                    "thought_signature" -> {
                        delta.string("signature")?.takeIf { it.isNotBlank() }?.let { GeminiSseEvent.ThoughtSignature(it) }
                    }
                    "arguments_delta" -> {
                        val chunk = delta.string("arguments") ?: delta.string("text")
                        chunk?.takeIf { it.isNotEmpty() }?.let {
                            GeminiSseEvent.FunctionCallArgsDelta(index = index, argumentsDelta = it)
                        }
                    }
                    else -> null
                }
            }

            "interaction.completed" -> {
                val interaction = root["interaction"] as? JsonObject
                val usage = (interaction?.get("usage") as? JsonObject) ?: (root["usage"] as? JsonObject)
                val status = interaction?.string("status") ?: "completed"
                if (status == "failed") {
                    val msg = (interaction?.get("error") as? JsonObject)?.string("message")
                        ?.takeIf { it.isNotBlank() }
                        ?: "Gemini interaction failed"
                    return GeminiSseEvent.Failed(msg)
                }
                val prompt = usage?.int("total_input_tokens")
                val outTokens = usage?.int("total_output_tokens")
                val thoughtTokens = usage?.int("total_thought_tokens") ?: 0
                val completion = outTokens?.let { it + thoughtTokens } ?: thoughtTokens.takeIf { it > 0 }
                GeminiSseEvent.Completed(promptTokens = prompt, completionTokens = completion, status = status)
            }

            "error" -> {
                val msg = root.string("message")?.takeIf { it.isNotBlank() } ?: "Gemini stream error"
                GeminiSseEvent.Failed(msg)
            }

            else -> null
        }
    }

    /** 将 OpenAI 风格 tool schema 展平为 Gemini Interactions tools 元素。 */
    private fun buildToolsArray(request: ChatRequest): List<JsonObject> {
        val list = ArrayList<JsonObject>(request.toolSchemas.size + 1)
        request.toolSchemas.forEach { raw ->
            val fn = raw["function"] as? JsonObject
            if (fn != null) {
                val name = fn.string("name").orEmpty()
                if (name.isNotBlank()) {
                    list += buildJsonObject {
                        put("type", "function")
                        put("name", name)
                        fn.string("description")?.let { put("description", it) }
                        (fn["parameters"] as? JsonObject)?.let { put("parameters", it) }
                    }
                }
            } else if (raw.string("type") == "function" && !raw.string("name").isNullOrBlank()) {
                list += raw
            }
        }
        if (request.enableImageTool) {
            list += buildJsonObject {
                put("type", "function")
                put("name", DoubaoProvider.GENERATE_IMAGE_TOOL)
                put("description", "Generate an image from a text prompt. Use when the user asks to draw, paint, or create a picture.")
                putJsonObject("parameters") {
                    put("type", "object")
                    putJsonObject("properties") {
                        putJsonObject("prompt") {
                            put("type", "string")
                            put("description", "Detailed image generation prompt")
                        }
                    }
                    putJsonArray("required") { add(JsonPrimitive("prompt")) }
                }
            }
        }
        return list
    }

    private fun kotlinx.serialization.json.JsonArrayBuilder.appendMessageSteps(
        message: WireMessage,
        json: Json,
    ) {
        when (message.role) {
            Role.SYSTEM -> Unit
            Role.USER -> {
                addJsonObject {
                    put("type", "user_input")
                    putJsonArray("content") {
                        if (message.text.isNotBlank() || message.imageDataUrls.isEmpty()) {
                            addJsonObject {
                                put("type", "text")
                                put("text", message.text.ifBlank { "Please describe this image." })
                            }
                        }
                        message.imageDataUrls.forEach { dataUrl ->
                            parseDataUrl(dataUrl)?.let { (mime, b64) ->
                                addJsonObject {
                                    put("type", "image")
                                    put("mime_type", mime)
                                    put("data", b64)
                                }
                            }
                        }
                    }
                }
            }

            Role.ASSISTANT -> {
                if (message.thoughtSignature.isNotBlank()) {
                    addJsonObject {
                        put("type", "thought")
                        put("signature", message.thoughtSignature)
                    }
                }
                if (message.text.isNotBlank()) {
                    addJsonObject {
                        put("type", "model_output")
                        putJsonArray("content") {
                            addJsonObject {
                                put("type", "text")
                                put("text", message.text)
                            }
                        }
                    }
                }
                message.toolCalls.forEach { call ->
                    val argsObject = runCatching {
                        json.parseToJsonElement(call.argumentsJson.ifBlank { "{}" }).jsonObject
                    }.getOrElse { JsonObject(emptyMap()) }
                    addJsonObject {
                        put("type", "function_call")
                        put("id", call.id)
                        put("name", call.name)
                        put("arguments", argsObject)
                    }
                }
            }

            Role.TOOL -> {
                addJsonObject {
                    put("type", "function_result")
                    put("name", message.toolName)
                    put("call_id", message.toolCallId)
                    putJsonArray("result") {
                        addJsonObject {
                            put("type", "text")
                            put("text", message.text)
                        }
                    }
                }
            }
        }
    }

    /** 解析 `data:<mime>;base64,<data>` URL；不匹配时返回 null。 */
    fun parseDataUrl(dataUrl: String): Pair<String, String>? {
        val match = DATA_URL_REGEX.find(dataUrl.trim()) ?: return null
        val mime = match.groupValues[1].trim().ifBlank { "image/jpeg" }
        val base64 = match.groupValues[2].trim().replace("\n", "").replace("\r", "")
        if (base64.isEmpty()) return null
        return mime to base64
    }

    /** 从 Google API 错误响应 JSON 解析 message 字段。 */
    fun parseErrorMessage(raw: String, json: Json = defaultJson): String? {
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
        val errorObj = root["error"] as? JsonObject ?: return root.string("message")
        return errorObj.string("message")?.takeIf { it.isNotBlank() }
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private val defaultJson = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }
}
