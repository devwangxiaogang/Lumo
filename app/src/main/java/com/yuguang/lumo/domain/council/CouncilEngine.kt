package com.yuguang.lumo.domain.council

import com.yuguang.lumo.domain.model.MessageStatus
import com.yuguang.lumo.domain.model.Role
import com.yuguang.lumo.domain.model.WireMessage

/**
 * 诸神圆桌纯函数提示词与播客文本引擎。
 *
 * 无 Android 依赖，可直接跑 JVM 单元测试。
 */
object CouncilEngine {

    private const val MAX_ENTRY_EXCERPT = 800
    private const val MAX_TOTAL_CONTEXT = 6_000
    private val MARKDOWN_STRIP = Regex("""(?m)(```[\s\S]*?```|`|\*\*|\*|#+\s?|>\s?|\[(.*?)\]\([^)]*\))""")

    /** 第 1 轮：独立立论。 */
    fun buildOpeningMessages(
        topic: String,
        seat: CouncilSeat,
        allSeats: List<CouncilSeat>,
        isEnglish: Boolean,
    ): List<WireMessage> {
        val others = allSeats.filter { it.id != seat.id }.joinToString(if (isEnglish) ", " else "、") { it.name }
        val system = if (isEnglish) {
            "You are ${seat.name} (${seat.roleTitle}) in a live multi-model roundtable debate alongside: $others.\n" +
                "Stance: ${seat.personaPrompt}\n" +
                "Be sharp, opinionated, concise (180–300 words), and structure with: Core Thesis, Key Evidence, Biggest Risk."
        } else {
            "你是「诸神圆桌」多模型实时辩论中的「${seat.name}」（${seat.roleTitle}），同席辩手有：$others。\n" +
                "你的立场与风格：${seat.personaPrompt}\n" +
                "要求立场鲜明、言辞锋利且逻辑严密，控制在 200~350 字，包含：核心主张、关键论据、最大风险。"
        }
        val user = if (isEnglish) {
            "Roundtable topic:\n$topic\n\nDeliver your opening statement."
        } else {
            "圆桌议题：\n$topic\n\n请发表你的首轮立论。"
        }
        return listOf(WireMessage(Role.SYSTEM, system), WireMessage(Role.USER, user))
    }

    /** 第 2+ 轮：引用其他席位上一轮观点进行交叉反驳，若用户「拍案插话」则正面回应。 */
    fun buildRebuttalMessages(
        topic: String,
        seat: CouncilSeat,
        round: Int,
        priorEntries: List<CouncilEntry>,
        interjection: String?,
        isEnglish: Boolean,
    ): List<WireMessage> {
        val digest = buildTranscriptDigest(
            entries = priorEntries.filter { it.status == MessageStatus.DONE && it.kind != CouncilEntryKind.VERDICT },
            excludeSeatInLatestRound = seat.id,
            latestRound = priorEntries.maxOfOrNull { it.round } ?: 1,
            isEnglish = isEnglish,
        )
        val system = if (isEnglish) {
            "You are ${seat.name} (${seat.roleTitle}) entering Round $round of a live roundtable debate.\n" +
                "Stance: ${seat.personaPrompt}\n" +
                "Directly name and challenge at least one peer's weak point, refine or concede where warranted, and propose a sharper move. Keep it under 280 words."
        } else {
            "你是「诸神圆桌」第 $round 轮交锋中的「${seat.name}」（${seat.roleTitle}）。\n" +
                "你的立场与风格：${seat.personaPrompt}\n" +
                "请点名反驳至少一位同席辩手的漏洞，吸收合理部分并升级你的方案。如有用户「拍案插话」，必须正面回应。控制在 200~320 字。"
        }
        val interjectionBlock = interjection?.trim()?.takeIf { it.isNotEmpty() }?.let { note ->
            if (isEnglish) "\n\nUser interjection (address this directly!):\n$note"
            else "\n\n用户拍案插话（务必正面回应！）：\n$note"
        }.orEmpty()
        val user = if (isEnglish) {
            "Topic:\n$topic\n\nPrevious statements:\n$digest$interjectionBlock\n\nDeliver your Round $round rebuttal."
        } else {
            "圆桌议题：\n$topic\n\n此前发言纪要：\n$digest$interjectionBlock\n\n请发表第 $round 轮交锋回应。"
        }
        return listOf(WireMessage(Role.SYSTEM, system), WireMessage(Role.USER, user))
    }

    /** 裁判席终审裁决：四段式结构化总结。 */
    fun buildVerdictMessages(
        topic: String,
        seats: List<CouncilSeat>,
        entries: List<CouncilEntry>,
        isEnglish: Boolean,
    ): List<WireMessage> {
        val digest = buildTranscriptDigest(
            entries = entries.filter { it.status == MessageStatus.DONE && it.kind != CouncilEntryKind.VERDICT },
            excludeSeatInLatestRound = null,
            latestRound = -1,
            isEnglish = isEnglish,
        )
        val roster = seats.joinToString(if (isEnglish) ", " else "、") { it.name }
        val system = if (isEnglish) {
            "You are the impartial Chief Judge presiding over a roundtable featuring: $roster.\n" +
                "Synthesize the debate strictly into four Markdown sections:\n" +
                "## Core Consensus\n## Key Disagreements\n## Risk Checklist\n## Final Action Plan"
        } else {
            "你是「诸神圆桌」的客观主审裁判，刚刚听取了 $roster 的多轮辩论。\n" +
                "请严格按以下四个 Markdown 小节给出终审裁决：\n" +
                "## 核心共识\n## 关键分歧\n## 风险清单\n## 最终行动建议"
        }
        val user = if (isEnglish) {
            "Topic:\n$topic\n\nFull debate digest:\n$digest\n\nDeliver the final verdict."
        } else {
            "圆桌议题：\n$topic\n\n辩论全过程纪要：\n$digest\n\n请宣读最终裁决。"
        }
        return listOf(WireMessage(Role.SYSTEM, system), WireMessage(Role.USER, user))
    }

    /** 一键生成「交互决策画卷」HTML 提示词（使用 --lumo-* 双皮肤 CSS 变量，零外链）。 */
    fun buildDecisionArtifactMessages(
        topic: String,
        entries: List<CouncilEntry>,
        isEnglish: Boolean,
    ): List<WireMessage> {
        val digest = buildTranscriptDigest(
            entries = entries.filter { it.status == MessageStatus.DONE },
            excludeSeatInLatestRound = null,
            latestRound = -1,
            isEnglish = isEnglish,
        )
        val system = if (isEnglish) {
            "Build ONE self-contained offline HTML interactive Decision Board mini-app in a single ```html code block. " +
                "Zero external CDNs, fonts, or network calls. Use inline CSS + vanilla JS + inline SVG chart/radar. " +
                "Style with var(--lumo-bg, #F2EADA), var(--lumo-surface, #FAF5EA), var(--lumo-ink, #232A26), var(--lumo-sub, #4C574F), " +
                "var(--lumo-primary, #35626E), var(--lumo-cinnabar, #B23A2E), var(--lumo-gold, #B08A4A), var(--lumo-outline, #D9D2C0). " +
                "Include: option comparison cards derived from the debate, interactive criterion weight sliders (0–10) that dynamically recompute total scores & ranking, and an inline SVG radar or horizontal bar chart."
        } else {
            "请只输出一个完整的 ```html 代码块，制作可直接在手机断网沙盒运行的「交互决策画卷」微应用。\n" +
                "要求：\n" +
                "1. 禁止任何外部 CDN、字体或网络请求，全部使用内联 CSS、原生 JS 与内联 SVG；\n" +
                "2. 严格使用语光双皮肤变量（含兜底值）：var(--lumo-bg, #F2EADA)、var(--lumo-surface, #FAF5EA)、var(--lumo-surface-variant, #EDE6D6)、var(--lumo-ink, #232A26)、var(--lumo-sub, #4C574F)、var(--lumo-primary, #35626E)、var(--lumo-cinnabar, #B23A2E)、var(--lumo-gold, #B08A4A)、var(--lumo-outline, #D9D2C0)；\n" +
                "3. 提炼辩论中的候选方案与评估维度，提供可拖拽的维度权重滑块（0~10），实时重算加权总分、排序与 SVG 雷达/对比图；\n" +
                "4. 包含清晰的 <title> 与舒适的移动端触控布局。"
        }
        val user = if (isEnglish) {
            "Topic: $topic\n\nDebate summary:\n$digest\n\nOutput the ```html interactive decision board now."
        } else {
            "议题：$topic\n\n辩论摘要：\n$digest\n\n请立即生成交互决策画卷 HTML。"
        }
        return listOf(WireMessage(Role.SYSTEM, system), WireMessage(Role.USER, user))
    }

    /** 清洗 Markdown 符号并拼接角色报幕前缀，供「圆桌播客」逐条朗读。 */
    fun podcastSpeechText(entry: CouncilEntry, isEnglish: Boolean): String {
        val cleaned = entry.content
            .replace(MARKDOWN_STRIP) { m -> m.groupValues.getOrNull(2).orEmpty() }
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (cleaned.isEmpty()) return ""
        val prefix = when (entry.kind) {
            CouncilEntryKind.INTERJECTION -> if (isEnglish) "Audience interjection: " else "现场插话："
            CouncilEntryKind.VERDICT -> if (isEnglish) "Chief Judge verdict: " else "主审裁判终审："
            CouncilEntryKind.OPENING, CouncilEntryKind.REBUTTAL ->
                if (isEnglish) "${entry.speakerName}: " else "${entry.speakerName}发言："
        }
        return prefix + cleaned
    }

    private fun buildTranscriptDigest(
        entries: List<CouncilEntry>,
        excludeSeatInLatestRound: String?,
        latestRound: Int,
        isEnglish: Boolean,
    ): String {
        val kept = entries.filter { entry ->
            !(excludeSeatInLatestRound != null && entry.round == latestRound && entry.seatId == excludeSeatInLatestRound)
        }
        if (kept.isEmpty()) return if (isEnglish) "(none yet)" else "（暂无）"
        val parts = ArrayList<String>(kept.size)
        var total = 0
        for (entry in kept.asReversed()) {
            val tag = when (entry.kind) {
                CouncilEntryKind.INTERJECTION -> if (isEnglish) "[User Interjection]" else "[用户插话]"
                CouncilEntryKind.VERDICT -> if (isEnglish) "[Verdict]" else "[裁判终审]"
                CouncilEntryKind.OPENING, CouncilEntryKind.REBUTTAL ->
                    if (isEnglish) "[Round ${entry.round} · ${entry.speakerName}]" else "[第${entry.round}轮 · ${entry.speakerName}]"
            }
            val body = entry.content.trim().let {
                if (it.length > MAX_ENTRY_EXCERPT) it.take(MAX_ENTRY_EXCERPT) + "…" else it
            }
            val block = "$tag\n$body"
            if (total + block.length > MAX_TOTAL_CONTEXT && parts.isNotEmpty()) break
            parts += block
            total += block.length
        }
        return parts.asReversed().joinToString("\n\n")
    }
}
