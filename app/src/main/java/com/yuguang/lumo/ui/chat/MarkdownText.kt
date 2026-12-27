package com.yuguang.lumo.ui.chat

import android.content.ClipData
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yuguang.lumo.R
import com.yuguang.lumo.domain.artifact.ArtifactExtractor
import com.yuguang.lumo.domain.artifact.ArtifactKind
import com.yuguang.lumo.domain.artifact.ExtractedArtifact
import com.yuguang.lumo.ui.components.InkDots
import com.yuguang.lumo.ui.theme.LocalLumoPalette
import kotlinx.coroutines.launch
import com.yuguang.lumo.ui.theme.LumoIcons
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clip

/** 轻量 Markdown：粗体、行内代码、链接、列表，以及围栏代码块（支持造物卡片）。 */
@Composable
fun MarkdownText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface,
    style: TextStyle = MaterialTheme.typography.bodyLarge,
    /** 流式生成中：块级结果按增量复用，避免每个 token 都重切整段。 */
    streaming: Boolean = false,
    onRunArtifact: ((ExtractedArtifact) -> Unit)? = null,
    onSaveArtifact: ((ExtractedArtifact) -> Unit)? = null,
    onTextLongPress: ((Int) -> Unit)? = null,
) {
    // Plain answers have no fences. Avoid splitting and copying every line for
    // every partial update just to discover that it is a single block.
    val blocks = if ("```" in text) rememberMarkdownBlocks(text, streaming) else emptyList()
    if (blocks.none { it is MarkdownBlock.Code }) {
        InlineMarkdown(
            text = text.trim(), modifier = modifier, color = color, style = style,
            onTextLongPress = onTextLongPress?.let { open ->
                { offset -> open(text.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0) + offset) }
            },
        )
        return
    }
    var artifactIdx = 0
    val defaultArtifactTitle = stringResource(R.string.artifact_default_title)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        blocks.forEachIndexed { blockIndex, block ->
            when (block) {
                is MarkdownBlock.Paragraph -> {
                    if (block.text.isNotBlank()) {
                        InlineMarkdown(
                            text = block.text.trim(),
                            modifier = Modifier.fillMaxWidth(),
                            color = color,
                            style = style,
                        onTextLongPress = onTextLongPress?.let { open ->
                            { offset -> open(text.indexOf(block.text.trim()).coerceAtLeast(0) + offset) }
                        },
                        )
                    }
                }
                is MarkdownBlock.Code -> {
                    val detectedKind = if (onRunArtifact != null) {
                        ArtifactExtractor.detectKind(block.language, block.code)
                    } else {
                        null
                    }
                    val extracted = if (detectedKind != null) {
                        ExtractedArtifact(
                            index = artifactIdx++,
                            kind = detectedKind,
                            language = block.language,
                            title = ArtifactExtractor.inferTitle(detectedKind, block.code, defaultArtifactTitle),
                            code = block.code,
                        )
                    } else {
                        null
                    }
                    val weaving = streaming && blockIndex == blocks.lastIndex && detectedKind != null
                    CodeBlock(
                        block = block,
                        color = color,
                        artifact = extracted,
                        weaving = weaving,
                        onRunArtifact = onRunArtifact,
                        onSaveArtifact = onSaveArtifact,
                    )
                }
            }
        }
    }
}

/**
 * 流式期间走 [MarkdownCache] 的增量路径，静止后回到最朴素的 `remember(text)`。
 *
 * 静止文本只解析一次，没有增量收益，多留一层状态反而增加重组成本。
 * 缓存在 composable 外部持有（[remember] 一个可变持有者），避免把
 * `mutableStateOf` 写进组合过程导致每次重组都触发一次无意义的失效。
 */
@Composable
private fun rememberMarkdownBlocks(text: String, streaming: Boolean): List<MarkdownBlock> {
    if (!streaming) return remember(text) { splitMarkdownBlocks(text) }
    val holder = remember { MarkdownCacheHolder() }
    return remember(text) { holder.advance(text) }
}

private class MarkdownCacheHolder {
    private var snapshot: MarkdownCache.Snapshot? = null

    fun advance(text: String): List<MarkdownBlock> {
        val next = MarkdownCache.advance(snapshot, text)
        snapshot = next
        return next.blocks()
    }
}

@Composable
private fun InlineMarkdown(
    text: String,
    modifier: Modifier = Modifier,
    color: Color,
    style: TextStyle,
    onTextLongPress: ((Int) -> Unit)? = null,
) {
    val linkColor = MaterialTheme.colorScheme.primary
    val annotated = remember(text, color, linkColor) { parseMarkdown(text, color, linkColor) }
    val uriHandler = LocalUriHandler.current
    val currentLongPress by rememberUpdatedState(onTextLongPress)
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    BasicText(
        text = annotated,
        modifier = modifier.pointerInput(text, annotated, onTextLongPress != null) {
            detectTapGestures(
                onLongPress = if (onTextLongPress == null) null else { pos ->
                    val offset = layout?.getOffsetForPosition(pos) ?: 0
                    currentLongPress?.invoke(pressedSourceOffset(text, annotated.text, offset))
                },
            ) { pos ->
                val layoutResult = layout ?: return@detectTapGestures
                val offset = layoutResult.getOffsetForPosition(pos)
                annotated.getStringAnnotations("URL", offset, offset)
                    .firstOrNull()
                    ?.let { uriHandler.openUri(it.item) }
            }
        },
        style = style,
        onTextLayout = { layout = it },
    )
}

/** 代码块单独渲染，等宽字体、可横向滚动、一键复制；可运行造物额外呈现「运行 / 收藏」控制条。 */
@Composable
private fun CodeBlock(
    block: MarkdownBlock.Code,
    color: Color,
    artifact: ExtractedArtifact? = null,
    weaving: Boolean = false,
    onRunArtifact: ((ExtractedArtifact) -> Unit)? = null,
    onSaveArtifact: ((ExtractedArtifact) -> Unit)? = null,
) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val copyLabel = stringResource(R.string.copy_code)
    val palette = LocalLumoPalette.current
    var expanded by remember(artifact == null) { mutableStateOf(artifact == null) }
    val lineCount = remember(block.code) { block.code.lineSequence().count() }
    val canCollapse = artifact != null && !weaving && lineCount > 8
    val displayCode = remember(block.code, expanded, canCollapse) {
        if (canCollapse && !expanded) {
            block.code.lineSequence().take(8).joinToString("\n") + "\n…"
        } else {
            block.code
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            if (artifact != null && onRunArtifact != null) {
                val kindLabelRes = when (artifact.kind) {
                    ArtifactKind.HTML -> R.string.artifact_kind_html
                    ArtifactKind.SVG -> R.string.artifact_kind_svg
                    ArtifactKind.MERMAID -> R.string.artifact_kind_mermaid
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.cinnabar.copy(alpha = 0.10f))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        LumoIcons.Craft,
                        contentDescription = null,
                        tint = palette.cinnabar,
                        modifier = Modifier.size(16.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = artifact.title,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(kindLabelRes),
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.cinnabar,
                            maxLines = 1,
                        )
                    }
                    if (weaving) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            InkDots()
                            Text(
                                text = stringResource(R.string.artifact_weaving),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    } else {
                        if (onSaveArtifact != null) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.72f))
                                    .clickable { onSaveArtifact(artifact) }
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    LumoIcons.Craft,
                                    contentDescription = stringResource(R.string.artifact_save),
                                    tint = palette.cinnabar,
                                    modifier = Modifier.size(13.dp),
                                )
                                Spacer(Modifier.width(3.dp))
                                Text(
                                    text = stringResource(R.string.artifact_save),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.cinnabar,
                                    maxLines = 1,
                                )
                            }
                        }
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(palette.cinnabar)
                                .clickable { onRunArtifact(artifact) }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                LumoIcons.Play,
                                contentDescription = stringResource(R.string.artifact_run),
                                tint = palette.sealInk,
                                modifier = Modifier.size(13.dp),
                            )
                            Spacer(Modifier.width(3.dp))
                            Text(
                                text = stringResource(R.string.artifact_run),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                                color = palette.sealInk,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 2.dp, top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = block.language.ifBlank { "code" },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (canCollapse) {
                    Text(
                        text = stringResource(
                            if (expanded) R.string.artifact_hide_code else R.string.artifact_show_code,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { expanded = !expanded }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                IconButton(
                    onClick = {
                        scope.launch {
                            clipboard.setClipEntry(ClipData.newPlainText(copyLabel, block.code).toClipEntry())
                        }
                    },
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = LumoIcons.Copy,
                        contentDescription = copyLabel,
                        modifier = Modifier.size(15.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                text = displayCode,
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 18.sp,
                ),
                color = color,
            )
        }
    }
}

internal sealed interface MarkdownBlock {
    data class Paragraph(val text: String) : MarkdownBlock
    data class Code(val language: String, val code: String) : MarkdownBlock
}

/** 按 ``` 围栏把正文拆成段落和代码块。 */
internal fun splitMarkdownBlocks(source: String): List<MarkdownBlock> {
    val blocks = mutableListOf<MarkdownBlock>()
    val text = StringBuilder()
    val code = StringBuilder()
    var language = ""
    var inCode = false
    fun flushText() {
        if (text.isNotBlank()) blocks += MarkdownBlock.Paragraph(text.toString())
        text.clear()
    }
    fun flushCode() {
        blocks += MarkdownBlock.Code(language, code.toString().trimEnd())
        code.clear()
        language = ""
    }
    for (line in source.lines()) {
        val trimmed = line.trimStart()
        if (trimmed.startsWith("```")) {
            if (inCode) {
                flushCode()
                inCode = false
            } else {
                flushText()
                language = trimmed.removePrefix("```").trim()
                inCode = true
            }
            continue
        }
        if (inCode) code.appendLine(line) else text.appendLine(line)
    }
    if (inCode) flushCode() else flushText()
    return blocks
}

private val HeadingMarker = Regex("""^#{1,6}\s+""")
private val QuoteMarker = Regex("""^>\s?""")
private val HorizontalRule = Regex("""^([-*_])\1{2,}$""")
private val BulletMarker = Regex("""^\s*[-*+]\s+""", RegexOption.MULTILINE)
private val InlineImage = Regex("""!\[([^\]]*)]\(([^)]+)\)""")
private val ImageUrl = Regex("""!\[[^\]]*]\(([^)]+)\)""")

/**
 * 把模型常吐的块级记号收敛成「一看就干净」的正文：
 * `### 标题` 拿掉井号并加粗，`> 引用` 去掉尖角，`---` 换成三点线，`- ` 换成「• 」。
 *
 * 只做行级替换，不碰行内粗体/代码/链接的语义；围栏代码块在此之前已由
 * [splitMarkdownBlocks] 拆走，不会被改写。
 */
internal fun normalizeMarkdown(source: String): String {
    val lines = source.lineSequence().map { raw ->
        val trimmed = raw.trimStart()
        when {
            HorizontalRule.matches(trimmed) -> "· · ·"
            HeadingMarker.containsMatchIn(trimmed) -> {
                val title = HeadingMarker.replace(trimmed, "").trimEnd('#', ' ').trim()
                if (title.isEmpty()) "" else "**$title**"
            }
            QuoteMarker.containsMatchIn(trimmed) -> QuoteMarker.replace(trimmed, "")
            else -> raw
        }
    }
    return lines.joinToString("\n").replace(BulletMarker, "• ")
}

internal fun parseMarkdown(source: String, color: Color, linkColor: Color): AnnotatedString {
    // Common plain-language responses need just one style span, without a
    // line split, regular expressions or a character-at-a-time append loop.
    if ('*' !in source && '`' !in source && '[' !in source && '#' !in source &&
        '>' !in source && '-' !in source && '+' !in source && '_' !in source && '\r' !in source
    ) {
        return buildAnnotatedString { withStyle(SpanStyle(color = color)) { append(source) } }
    }
    val cleaned = normalizeMarkdown(source).let {
        if ("![" in it) it.replace(InlineImage, "$1 ($2)") else it
    }
    return buildAnnotatedString {
        withStyle(SpanStyle(color = color)) {
            var i = 0
            while (i < cleaned.length) {
                when {
                    cleaned.startsWith("**", i) -> {
                        val end = cleaned.indexOf("**", i + 2)
                        if (end > i) {
                            withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = color)) {
                                append(cleaned.substring(i + 2, end))
                            }
                            i = end + 2
                        } else {
                            append(cleaned[i])
                            i++
                        }
                    }
                    cleaned.startsWith("`", i) -> {
                        val end = cleaned.indexOf('`', i + 1)
                        if (end > i) {
                            withStyle(
                                SpanStyle(
                                    fontFamily = FontFamily.Monospace,
                                    background = Color(0x22000000),
                                    color = color,
                                ),
                            ) {
                                append(cleaned.substring(i + 1, end))
                            }
                            i = end + 1
                        } else {
                            append(cleaned[i])
                            i++
                        }
                    }
                    cleaned.startsWith("[", i) -> {
                        val close = cleaned.indexOf(']', i + 1)
                        val openParen = if (close >= 0) cleaned.indexOf('(', close) else -1
                        val closeParen = if (openParen >= 0) cleaned.indexOf(')', openParen) else -1
                        if (close > i && openParen == close + 1 && closeParen > openParen) {
                            val label = cleaned.substring(i + 1, close)
                            val url = cleaned.substring(openParen + 1, closeParen)
                            pushStringAnnotation("URL", url)
                            withStyle(
                                SpanStyle(
                                    color = linkColor,
                                    textDecoration = TextDecoration.Underline,
                                ),
                            ) {
                                append(label)
                            }
                            pop()
                            i = closeParen + 1
                        } else {
                            append(cleaned[i])
                            i++
                        }
                    }
                    else -> {
                        append(cleaned[i])
                        i++
                    }
                }
            }
        }
    }
}

/** 只认 http(s)，避免把模型给出的相对路径或奇怪 scheme 交给图片加载器。 */
fun extractMarkdownImageUrls(text: String): List<String> =
    if ("![" !in text) emptyList() else ImageUrl
        .findAll(text)
        .map { it.groupValues[1].trim() }
        .filter { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
        .toList()
