package com.yuguang.lumo.domain.artifact

/**
 * 造物类型：可直接在断网沙盒 WebView 中运行的产物形态。
 *
 * [wire] 写入 Room `artifacts.kind` 与备份 JSON，不要随意改名。
 */
enum class ArtifactKind(val wire: String) {
    HTML("HTML"),
    SVG("SVG"),
    MERMAID("MERMAID"),
    ;

    companion object {
        fun fromWire(raw: String): ArtifactKind =
            entries.firstOrNull { it.wire.equals(raw.trim(), ignoreCase = true) } ?: HTML
    }
}

/** 已收藏到「造物阁」的离线微应用。 */
data class Artifact(
    val id: Long,
    val title: String,
    val kind: ArtifactKind,
    val code: String,
    val conversationId: Long = 0L,
    val messageId: Long = 0L,
    val pinned: Boolean = false,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

/** 从一条消息 Markdown 中提取出的可运行代码块。 */
data class ExtractedArtifact(
    val index: Int,
    val kind: ArtifactKind,
    val language: String,
    val title: String,
    val code: String,
)

/** 注入造物沙盒的双皮肤 / 日夜配色令牌（均为 `#RRGGBB` 十六进制色值）。 */
data class ArtifactThemeTokens(
    val bg: String,
    val surface: String,
    val surfaceVariant: String,
    val ink: String,
    val subInk: String,
    val primary: String,
    val cinnabar: String,
    val gold: String,
    val outline: String,
    val skinId: String,
    val dark: Boolean,
)
