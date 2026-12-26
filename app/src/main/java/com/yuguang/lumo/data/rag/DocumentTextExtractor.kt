package com.yuguang.lumo.data.rag

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.InflaterInputStream
import java.util.zip.ZipInputStream

/**
 * 零依赖纯 JDK 文档正文提取器：
 * 支持 `.txt` / `.md` / `.csv` / `.json` / `.xml` / `.html`、`.docx`、`.epub` 与轻量 `.pdf` 文本流。
 */
object DocumentTextExtractor {

    private val HTML_SCRIPT_STYLE = Regex("""(?is)<(script|style)[^>]*>.*?</\1>""")
    private val HTML_TAG = Regex("""(?s)<[^>]+>""")
    private val DOCX_PARAGRAPH_END = Regex("""</w:p>""")
    private val DOCX_TEXT_NODE = Regex("""(?s)<w:t[^>]*>(.*?)</w:t>""")
    private val PDF_STREAM = Regex("""(?s)stream\r?\n(.*?)\r?\nendstream""")
    private val PDF_BT_ET = Regex("""(?s)BT\b(.*?)\bET""")
    private val PDF_TJ_SINGLE = Regex("""\(([^()\\]*(?:\\.[^()\\]*)*)\)\s*Tj""")
    private val PDF_TJ_ARRAY = Regex("""(?s)\[(.*?)]\s*TJ""")
    private val PDF_PAREN_STR = Regex("""\(([^()\\]*(?:\\.[^()\\]*)*)\)""")
    private const val MAX_BYTES = 12 * 1024 * 1024

    fun extract(fileName: String, mime: String, input: InputStream): String {
        val bytes = readBounded(input, MAX_BYTES)
        val lowerName = fileName.lowercase()
        val lowerMime = mime.lowercase()
        return when {
            lowerName.endsWith(".docx") || lowerMime.contains("wordprocessingml") -> extractDocx(bytes)
            lowerName.endsWith(".epub") || lowerMime.contains("epub") -> extractEpub(bytes)
            lowerName.endsWith(".pdf") || lowerMime.contains("pdf") -> extractPdf(bytes)
            lowerName.endsWith(".html") || lowerName.endsWith(".htm") || lowerMime.contains("html") ->
                stripHtml(bytes.toString(Charsets.UTF_8))
            else -> bytes.toString(Charsets.UTF_8)
        }.trim()
    }

    private fun extractDocx(bytes: ByteArray): String {
        val sb = StringBuilder()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name.equals("word/document.xml", ignoreCase = true)) {
                    val xml = zip.readBytes().toString(Charsets.UTF_8)
                    val paragraphs = xml.split(DOCX_PARAGRAPH_END)
                    for (p in paragraphs) {
                        val line = DOCX_TEXT_NODE.findAll(p)
                            .joinToString("") { unescapeXml(it.groupValues[1]) }
                            .trim()
                        if (line.isNotEmpty()) sb.append(line).append("\n\n")
                    }
                    break
                }
            }
        }
        return sb.toString()
    }

    private fun extractEpub(bytes: ByteArray): String {
        val sb = StringBuilder()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name.lowercase()
                if (!entry.isDirectory && (name.endsWith(".xhtml") || name.endsWith(".html") || name.endsWith(".htm"))) {
                    val html = zip.readBytes().toString(Charsets.UTF_8)
                    val text = stripHtml(html)
                    if (text.isNotEmpty()) sb.append(text).append("\n\n")
                }
            }
        }
        return sb.toString()
    }

    private fun extractPdf(bytes: ByteArray): String {
        val raw = String(bytes, Charsets.ISO_8859_1)
        val out = StringBuilder()
        PDF_STREAM.findAll(raw).forEach { match ->
            val streamText = match.groupValues[1]
            val decoded = runCatching {
                val rawStreamBytes = streamText.toByteArray(Charsets.ISO_8859_1)
                InflaterInputStream(ByteArrayInputStream(rawStreamBytes)).use {
                    readBounded(it, 2 * 1024 * 1024).toString(Charsets.ISO_8859_1)
                }
            }.getOrElse { streamText }

            PDF_BT_ET.findAll(decoded).forEach { block ->
                val content = block.groupValues[1]
                PDF_TJ_SINGLE.findAll(content).forEach { tj ->
                    val piece = unescapePdf(tj.groupValues[1])
                    if (piece.isNotBlank()) out.append(piece).append(' ')
                }
                PDF_TJ_ARRAY.findAll(content).forEach { arr ->
                    val joined = PDF_PAREN_STR.findAll(arr.groupValues[1])
                        .joinToString("") { unescapePdf(it.groupValues[1]) }
                    if (joined.isNotBlank()) out.append(joined).append(' ')
                }
                out.append('\n')
            }
        }
        val cleaned = out.toString()
            .replace(Regex("""[ \t]{2,}"""), " ")
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
        return cleaned
    }

    private fun stripHtml(raw: String): String = raw
        .replace(HTML_SCRIPT_STYLE, " ")
        .replace(Regex("""(?i)<(br|/p|/div|/li|/h[1-6])[^>]*>"""), "\n")
        .replace(HTML_TAG, " ")
        .let(::unescapeXml)
        .replace(Regex("""[ \t]+"""), " ")
        .replace(Regex("""\n{3,}"""), "\n\n")
        .trim()

    private fun unescapeXml(text: String): String = text
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&#39;", "'")

    private fun unescapePdf(s: String): String = s
        .replace("\\n", "\n")
        .replace("\\r", " ")
        .replace("\\t", "\t")
        .replace("\\(", "(")
        .replace("\\)", ")")
        .replace("\\\\", "\\")

    private fun readBounded(input: InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (total < limit) {
            val n = input.read(buf, 0, minOf(buf.size, limit - total))
            if (n <= 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }
}
