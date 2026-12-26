package com.yuguang.lumo.domain.artifact

/**
 * 从 Markdown 回复中识别并提取可运行造物（HTML / SVG / Mermaid）。
 *
 * 纯 Kotlin，无 Android 依赖，可直接跑 JVM 单测。
 * 代码围栏解析与 `splitMarkdownBlocks` 保持一致（按行首 `trimStart().startsWith("```")` 切分）。
 */
object ArtifactExtractor {

    private val EXPLICIT_ARTIFACT_LANGS = setOf("artifact", "lumo-app")
    private val HTML_LANGS = setOf("html", "htm", "html5") + EXPLICIT_ARTIFACT_LANGS
    private val STRUCTURAL_TAG_REGEX = Regex(
        """<(?:!doctype|html|body|style|script|canvas|svg|button|input|form|table|div|section|main)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val TITLE_TAG_REGEX = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val H1_TAG_REGEX = Regex("""<h1[^>]*>(.*?)</h1>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val H2_TAG_REGEX = Regex("""<h2[^>]*>(.*?)</h2>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val HTML_TAG_STRIP_REGEX = Regex("""<[^>]+>""")
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val MERMAID_TITLE_REGEX = Regex("""(?im)^\s*(?:pie\s+)?title\s+(.+?)\s*$""")
    private val MERMAID_FRONTMATTER_TITLE_REGEX = Regex("""(?im)^\s*title\s*:\s*["']?(.+?)["']?\s*$""")

    private const val MIN_HTML_CHARS = 40
    private const val MAX_TITLE_CHARS = 40

    /** 判断一段代码围栏是否属于可运行的造物。 */
    fun detectKind(language: String, code: String): ArtifactKind? {
        val lang = language.trim().lowercase()
        val trimmed = code.trim()
        if (trimmed.isEmpty()) return null
        return when (lang) {
            "svg" -> if (trimmed.contains("<svg", ignoreCase = true)) ArtifactKind.SVG else null
            "xml" -> if (trimmed.contains("<svg", ignoreCase = true)) ArtifactKind.SVG else null
            "mermaid" -> ArtifactKind.MERMAID
            in HTML_LANGS -> {
                if (!trimmed.contains('<') || !trimmed.contains('>')) return null
                if (lang in EXPLICIT_ARTIFACT_LANGS) return ArtifactKind.HTML
                if (trimmed.length >= MIN_HTML_CHARS && STRUCTURAL_TAG_REGEX.containsMatchIn(trimmed)) {
                    ArtifactKind.HTML
                } else {
                    null
                }
            }
            else -> null
        }
    }

    /** 从造物源码中推断简洁标题；找不到时退回 [fallback]。 */
    fun inferTitle(kind: ArtifactKind, code: String, fallback: String = "Artifact"): String {
        val cleanFallback = fallback.trim().ifBlank { "Artifact" }
        val candidate = when (kind) {
            ArtifactKind.HTML -> {
                extractTagText(TITLE_TAG_REGEX, code)
                    ?: extractTagText(H1_TAG_REGEX, code)
                    ?: extractTagText(H2_TAG_REGEX, code)
            }
            ArtifactKind.SVG -> extractTagText(TITLE_TAG_REGEX, code)
            ArtifactKind.MERMAID -> inferMermaidTitle(code)
        }
        return candidate?.let(::sanitizeTitle)?.takeIf { it.isNotBlank() } ?: cleanFallback
    }

    /** 提取 Markdown 正文中的全部造物，按出现顺序编号（从 0 开始）。 */
    fun extractAll(markdown: String, fallbackTitle: String = "Artifact"): List<ExtractedArtifact> {
        if (!markdown.contains("```")) return emptyList()
        val results = ArrayList<ExtractedArtifact>()
        var inCode = false
        var language = ""
        val buffer = StringBuilder()

        fun flush() {
            val code = buffer.toString().trimEnd()
            buffer.clear()
            val kind = detectKind(language, code)
            if (kind != null) {
                results += ExtractedArtifact(
                    index = results.size,
                    kind = kind,
                    language = language,
                    title = inferTitle(kind, code, fallbackTitle),
                    code = code,
                )
            }
            language = ""
        }

        for (line in markdown.lines()) {
            val trimmed = line.trimStart()
            if (trimmed.startsWith("```")) {
                if (inCode) {
                    flush()
                    inCode = false
                } else {
                    language = trimmed.removePrefix("```").trim()
                    inCode = true
                }
                continue
            }
            if (inCode) buffer.appendLine(line)
        }
        if (inCode) flush()
        return results
    }

    fun hasArtifact(markdown: String): Boolean = extractAll(markdown).isNotEmpty()

    fun firstArtifact(markdown: String, fallbackTitle: String = "Artifact"): ExtractedArtifact? =
        extractAll(markdown, fallbackTitle).firstOrNull()

    private fun extractTagText(regex: Regex, code: String): String? =
        regex.find(code)?.groupValues?.getOrNull(1)

    private fun inferMermaidTitle(code: String): String? {
        MERMAID_TITLE_REGEX.find(code)?.groupValues?.getOrNull(1)?.let { return it }
        MERMAID_FRONTMATTER_TITLE_REGEX.find(code)?.groupValues?.getOrNull(1)?.let { return it }
        val firstDirective = code.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("%%") && !it.startsWith("---") }
            ?.lowercase()
            .orEmpty()
        return when {
            firstDirective.startsWith("flowchart") || firstDirective.startsWith("graph") -> "Flowchart"
            firstDirective.startsWith("sequencediagram") -> "Sequence Diagram"
            firstDirective.startsWith("pie") -> "Pie Chart"
            firstDirective.startsWith("mindmap") -> "Mind Map"
            else -> null
        }
    }

    private fun sanitizeTitle(raw: String): String =
        raw.replace(HTML_TAG_STRIP_REGEX, " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
            .take(MAX_TITLE_CHARS)
}
