package com.yuguang.lumo.domain.mindmap

import com.yuguang.lumo.domain.model.BranchPath
import com.yuguang.lumo.domain.model.ChatMessage
import com.yuguang.lumo.domain.model.MessageStatus
import com.yuguang.lumo.domain.model.Role

/** 平行分支合流方式。 */
enum class MergeMode {
    /** 精华融合：将两条分支的优点合二为一，必要时合成单一离线造物。 */
    SYNTHESIZE,

    /** 差异对比：逐项对比两条分支的分歧、优劣并给出建议。 */
    COMPARE,
}

/**
 * 平行时空分支合流计算（纯 Kotlin，无 Android 依赖）。
 *
 * 关键不变量：
 * - 只有「互不为祖先」的两条不同节点才能合流；
 * - [resolveMergeParentId] 永远返回 `0L` 或一条 `ASSISTANT` 消息 id，
 *   防止新插入的合流 `USER` 消息造成连续 `USER -> USER`（DeepSeek 等严格 API 会拒收）。
 */
object BranchMerge {

    const val MAX_BRANCH_CHARS = 4_000
    private val ORDER: Comparator<ChatMessage> = compareBy({ it.createdAt }, { it.id })

    /** 从根到 [targetId] 的祖先链（含自身），兼容老会话并防环。 */
    fun ancestors(messages: List<ChatMessage>, targetId: Long): List<ChatMessage> {
        if (messages.isEmpty() || targetId <= 0L) return emptyList()
        val sorted = messages.sortedWith(ORDER)
        if (sorted.none { it.id == targetId }) return emptyList()
        val parents = MindMapGraph.effectiveParents(sorted)
        return BranchPath.resolveOrdered(
            items = sorted,
            leafId = targetId,
            order = ORDER,
            idOf = { it.id },
            parentOf = { parents[it.id] ?: 0L },
        )
    }

    /** 两个节点的最近公共祖先；无公共祖先时返回 null。 */
    fun lowestCommonAncestor(messages: List<ChatMessage>, idA: Long, idB: Long): ChatMessage? {
        val chainA = ancestors(messages, idA)
        val chainB = ancestors(messages, idB)
        if (chainA.isEmpty() || chainB.isEmpty()) return null
        val idsB = chainB.mapTo(HashSet(chainB.size)) { it.id }
        return chainA.lastOrNull { it.id in idsB }
    }

    /** 两个节点是否构成可合流的平行分支（存在、不同、互不为祖先）。 */
    fun canMerge(messages: List<ChatMessage>, idA: Long, idB: Long): Boolean {
        if (idA == idB || idA <= 0L || idB <= 0L) return false
        val chainA = ancestors(messages, idA)
        val chainB = ancestors(messages, idB)
        if (chainA.isEmpty() || chainB.isEmpty()) return false
        if (chainA.any { it.id == idB }) return false
        if (chainB.any { it.id == idA }) return false
        return true
    }

    /**
     * 计算合流请求 `USER` 消息应该挂载的父节点 id：
     * - LCA 为 null → 0（根节点）；
     * - LCA 为 ASSISTANT → LCA.id（保持 ASSISTANT → USER 交替）；
     * - LCA 为 USER → LCA 的有效父节点（避免 USER → USER 连续）。
     */
    fun resolveMergeParentId(messages: List<ChatMessage>, idA: Long, idB: Long): Long {
        val lca = lowestCommonAncestor(messages, idA, idB) ?: return 0L
        if (lca.role == Role.ASSISTANT) return lca.id
        val parents = MindMapGraph.effectiveParents(messages.sortedWith(ORDER))
        return parents[lca.id] ?: 0L
    }

    /** 提取 [leafId] 祖先链上严格位于 [stopAtParentId] 之后的 `DONE` 消息段。 */
    fun extractDivergentSegment(
        messages: List<ChatMessage>,
        leafId: Long,
        stopAtParentId: Long,
    ): List<ChatMessage> {
        val chain = ancestors(messages, leafId)
        if (chain.isEmpty()) return emptyList()
        val after = if (stopAtParentId <= 0L) {
            chain
        } else {
            val idx = chain.indexOfFirst { it.id == stopAtParentId }
            if (idx >= 0) chain.subList(idx + 1, chain.size) else chain
        }
        return after.filter { it.status == MessageStatus.DONE }
    }

    /** 组装发送给模型的合流 / 对比提示词，单支受 [MAX_BRANCH_CHARS] 字符预算约束。 */
    fun buildMergePrompt(
        mode: MergeMode,
        branchA: List<ChatMessage>,
        branchB: List<ChatMessage>,
        userInstruction: String,
        hasArtifacts: Boolean,
        isEnglish: Boolean,
    ): String {
        val textA = formatBranch(branchA, isEnglish)
        val textB = formatBranch(branchB, isEnglish)
        val extra = userInstruction.trim()
        return if (isEnglish) {
            buildString {
                when (mode) {
                    MergeMode.SYNTHESIZE -> {
                        appendLine("Please synthesize the two parallel conversation branches below into a single superior, unified response that combines the strongest ideas, clarity, and accuracy from both.")
                        if (hasArtifacts) {
                            appendLine("At least one branch contains an interactive artifact (HTML/SVG/Mermaid). Merge the best UI, styling, and logic of both branches into ONE complete, self-contained offline ```html artifact using CSS variables (var(--lumo-bg), var(--lumo-surface), var(--lumo-ink), var(--lumo-primary), var(--lumo-cinnabar), var(--lumo-gold)) with safe fallbacks and no external CDNs or network requests.")
                        }
                    }
                    MergeMode.COMPARE -> {
                        appendLine("Please produce a structured comparison of the two parallel conversation branches below:")
                        appendLine("1. Core differences")
                        appendLine("2. Strengths and trade-offs of Branch A")
                        appendLine("3. Strengths and trade-offs of Branch B")
                        appendLine("4. Recommended choice or next step")
                    }
                }
                appendLine()
                appendLine("=== Branch A ===")
                appendLine(textA)
                appendLine()
                appendLine("=== Branch B ===")
                appendLine(textB)
                if (extra.isNotEmpty()) {
                    appendLine()
                    appendLine("Additional instruction: $extra")
                }
            }.trimEnd()
        } else {
            buildString {
                when (mode) {
                    MergeMode.SYNTHESIZE -> {
                        appendLine("请将下面两条平行对话分支的精华融合成一份更完整、更清晰、更高质量的统一回答。")
                        if (hasArtifacts) {
                            appendLine("检测到分支中包含可运行造物（HTML/SVG/Mermaid）。请融合两者的最佳界面、交互与逻辑，输出为一个完整、自包含、完全断网可用的 ```html 造物（禁止任何外链/CDN/网络请求），并优先使用 var(--lumo-bg)、var(--lumo-surface)、var(--lumo-ink)、var(--lumo-primary)、var(--lumo-cinnabar)、var(--lumo-gold) 等 CSS 变量且提供兜底色。")
                        }
                    }
                    MergeMode.COMPARE -> {
                        appendLine("请对下面两条平行对话分支进行结构化对比：")
                        appendLine("1. 核心分歧")
                        appendLine("2. 分支 A 的优势与不足")
                        appendLine("3. 分支 B 的优势与不足")
                        appendLine("4. 推荐方案与下一步建议")
                    }
                }
                appendLine()
                appendLine("=== 分支 A ===")
                appendLine(textA)
                appendLine()
                appendLine("=== 分支 B ===")
                appendLine(textB)
                if (extra.isNotEmpty()) {
                    appendLine()
                    appendLine("补充要求：$extra")
                }
            }.trimEnd()
        }
    }

    internal fun formatBranch(messages: List<ChatMessage>, isEnglish: Boolean): String {
        if (messages.isEmpty()) return if (isEnglish) "(empty)" else "（空）"
        val joined = messages.joinToString("\n\n") { msg ->
            val label = when (msg.role) {
                Role.USER -> if (isEnglish) "User" else "用户"
                Role.ASSISTANT -> if (isEnglish) "Assistant" else "助手"
                Role.SYSTEM -> if (isEnglish) "System" else "系统"
                Role.TOOL -> if (isEnglish) "Tool" else "工具"
            }
            "[$label] ${msg.content.trim()}"
        }
        if (joined.length <= MAX_BRANCH_CHARS) return joined
        // 超限时优先保留尾部（含最新造物代码块与结论），并用省略标记提示截断。
        val marker = if (isEnglish) "...(earlier content omitted)\n" else "…（较早内容已省略）\n"
        val keep = (MAX_BRANCH_CHARS - marker.length).coerceAtLeast(1)
        return marker + joined.takeLast(keep)
    }
}
