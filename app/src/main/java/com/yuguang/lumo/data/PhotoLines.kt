package com.yuguang.lumo.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** 归一化边界框（0f..1f），对应原图上的相对位置。 */
data class PhotoBox(
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
)

/** 图片里的一行：原文、译文与可选原位框坐标。译文可能为空（只做了识别）。 */
data class PhotoLine(
    val source: String,
    val target: String,
    val box: PhotoBox? = null,
)

/** 解析结果。fallback 表示模型没按约定返回结构，内容被当成整段处理。 */
data class PhotoParseResult(val lines: List<PhotoLine>, val fallback: Boolean)

/**
 * 图片文字翻译的容错解析。
 *
 * 视觉模型不一定老老实实返回 JSON：可能带 ```json 围栏、可能用别名键、
 * 也可能直接吐一段纯文本。这里按「结构化优先、文本兜底」的顺序处理，
 * 保证界面上永远有东西可看，而不是一句解析失败。
 */
object PhotoLines {
    fun parse(raw: String, json: Json = Json): PhotoParseResult {
        val text = raw.trim().removeSurrounding("```json", "```").removeSurrounding("```").trim()
        if (text.isEmpty()) return PhotoParseResult(emptyList(), false)
        val element = runCatching { json.parseToJsonElement(text) }.getOrNull()
        val fromStructure = element?.let { collect(it) }.orEmpty()
        // A valid empty JSON result is not OCR text. Never display raw {"lines":[]} as a translation.
        if (element is JsonObject || element is JsonArray) return PhotoParseResult(fromStructure, false)
        if (fromStructure.isNotEmpty()) return PhotoParseResult(fromStructure, false)
        // 没有结构：按行拆，至少能给出原文。
        val lines = text.split('\n')
            .map { it.trim().removePrefix("-").trim() }
            .filter { it.isNotEmpty() }
            .map { PhotoLine(it, "") }
        return PhotoParseResult(lines, lines.isNotEmpty())
    }

    private fun collect(element: JsonElement): List<PhotoLine> = when (element) {
        is JsonArray -> element.mapNotNull(::line)
        is JsonObject -> {
            val nested = listOf("lines", "items", "data", "result", "results")
                .firstNotNullOfOrNull { key -> (element[key] as? JsonArray)?.let { collect(it) } }
            when {
                nested != null -> nested
                else -> listOfNotNull(line(element))
            }
        }
        is JsonPrimitive -> element.contentOrNull?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { listOf(PhotoLine(it, "")) }
            .orEmpty()
    }

    private fun line(element: JsonElement): PhotoLine? = when (element) {
        is JsonObject -> {
            val source = pick(element, "text", "source", "original", "src", "ocr", "line").orEmpty()
            val target = pick(element, "translation", "translated", "target", "dst", "result").orEmpty()
            val box = parseBox(element["box"] ?: element["bbox"])
            if (source.isBlank() && target.isBlank()) null else PhotoLine(source, target, box)
        }
        is JsonPrimitive -> element.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { PhotoLine(it, "") }
        else -> null
    }

    private fun parseBox(raw: JsonElement?): PhotoBox? {
        val arr = raw as? JsonArray ?: return null
        if (arr.size < 4) return null
        val nums = (0 until 4).map { idx ->
            (arr[idx] as? JsonPrimitive)?.contentOrNull?.toFloatOrNull() ?: return null
        }
        if (nums.any { !it.isFinite() }) return null
        val scale = if (nums.any { it > 1.0f } && nums.all { it in 0f..1000f }) 1000f else 1f
        val x = (nums[0] / scale).coerceIn(0f, 1f)
        val y = (nums[1] / scale).coerceIn(0f, 1f)
        val w = (nums[2] / scale).coerceIn(0f, 1f - x)
        val h = (nums[3] / scale).coerceIn(0f, 1f - y)
        return if (w > 0f && h > 0f) PhotoBox(x, y, w, h) else null
    }

    private fun pick(element: JsonObject, vararg keys: String): String? {
        for (key in keys) {
            val value = element[key] ?: continue
            val text = (value as? JsonPrimitive)?.contentOrNull?.trim()
            if (!text.isNullOrEmpty()) return text
        }
        return null
    }
}
