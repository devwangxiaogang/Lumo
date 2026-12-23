package com.yuguang.lumo.domain.mindmap

import com.yuguang.lumo.domain.artifact.ArtifactExtractor
import com.yuguang.lumo.domain.artifact.ArtifactKind
import com.yuguang.lumo.domain.model.BranchPath
import com.yuguang.lumo.domain.model.ChatMessage
import com.yuguang.lumo.domain.model.Role

/** 思绪画卷中的一个节点（一条对话消息）。 */
data class MindMapNode(
    val message: ChatMessage,
    val parentId: Long,
    val depth: Int,
    val x: Float,
    val y: Float,
    val onActivePath: Boolean,
    val isActiveLeaf: Boolean,
    val artifactCount: Int,
    val primaryArtifactKind: ArtifactKind?,
    val snippet: String,
)

/** 节点之间的有向父子连线。 */
data class MindMapEdge(
    val fromId: Long,
    val toId: Long,
    val onActivePath: Boolean,
)

/** 世界坐标包围盒，供画布「适配全图」与自动居中计算。 */
data class MindMapBounds(
    val minX: Float,
    val maxX: Float,
    val minY: Float,
    val maxY: Float,
)

/** 一次完整树布局结果。 */
data class MindMapLayoutResult(
    val nodes: List<MindMapNode>,
    val edges: List<MindMapEdge>,
    val bounds: MindMapBounds,
    val activeLeafId: Long,
    val branchCount: Int,
    val artifactNodeCount: Int,
)

/**
 * 2D 分支树布局引擎（纯 Kotlin，无 Android 依赖）。
 *
 * 布局规则：
 * - 叶子节点在 X 轴按 DFS 后序依次分配等距槽位（相邻间距 1f），内部节点居中于首尾子节点之间；
 * - Y 轴为节点深度（每层间距 1f），保证任意宽度与深度的树都绝不重叠且结果确定；
 * - 对 1.2 及更早遗留的全 `parentId == 0` 线性会话，自动合成为单链，避免铺成 N 个孤立根节点。
 */
object MindMapGraph {

    private val ORDER: Comparator<ChatMessage> = compareBy({ it.createdAt }, { it.id })
    private val FENCE_REGEX = Regex("""```[\s\S]*?(?:```|$)""")
    private val MD_NOISE_REGEX = Regex("""[#>*_`~]+""")
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private const val MAX_SNIPPET_CHARS = 42

    /** 推断有效父节点表；全 `parentId == 0` 的老会话合成为线性链表。 */
    internal fun effectiveParents(sorted: List<ChatMessage>): Map<Long, Long> {
        val map = LinkedHashMap<Long, Long>(sorted.size)
        val isLegacyLinear = sorted.size > 1 && sorted.all { it.parentId == 0L }
        if (isLegacyLinear) {
            sorted.forEachIndexed { idx, msg ->
                map[msg.id] = if (idx == 0) 0L else sorted[idx - 1].id
            }
            return map
        }
        val knownIds = sorted.mapTo(HashSet(sorted.size)) { it.id }
        for (msg in sorted) {
            val p = msg.parentId
            map[msg.id] = if (p > 0L && p != msg.id && p in knownIds) p else 0L
        }
        return map
    }

    fun build(messages: List<ChatMessage>, leafMessageId: Long): MindMapLayoutResult {
        if (messages.isEmpty()) {
            return MindMapLayoutResult(
                nodes = emptyList(),
                edges = emptyList(),
                bounds = MindMapBounds(0f, 0f, 0f, 0f),
                activeLeafId = 0L,
                branchCount = 0,
                artifactNodeCount = 0,
            )
        }
        val sorted = messages.sortedWith(ORDER)
        val byId = sorted.associateBy { it.id }
        val parentMap = effectiveParents(sorted)
        val isLegacyLinear = sorted.size > 1 && sorted.all { it.parentId == 0L }

        val activeChain = if (isLegacyLinear) {
            val resolvedLeaf = if (leafMessageId > 0L && leafMessageId in byId) leafMessageId else sorted.last().id
            BranchPath.resolveOrdered(
                items = sorted,
                leafId = resolvedLeaf,
                order = ORDER,
                idOf = { it.id },
                parentOf = { parentMap[it.id] ?: 0L },
            )
        } else {
            BranchPath.resolvePath(sorted, leafMessageId)
        }
        val activeLeafId = activeChain.lastOrNull()?.id ?: sorted.last().id
        val activeIds = activeChain.mapTo(HashSet(activeChain.size)) { it.id }

        val childrenMap = HashMap<Long, MutableList<ChatMessage>>()
        val roots = ArrayList<ChatMessage>()
        for (msg in sorted) {
            val p = parentMap[msg.id] ?: 0L
            if (p == 0L) {
                roots += msg
            } else {
                childrenMap.getOrPut(p) { ArrayList() } += msg
            }
        }
        // 防御成环脏数据导致没有根节点：补上尚未访问到的首个节点。
        val visited = HashSet<Long>()
        val xPos = HashMap<Long, Float>(sorted.size)
        val depthMap = HashMap<Long, Int>(sorted.size)
        val layoutChildren = HashMap<Long, List<ChatMessage>>(sorted.size)
        val placedOrder = ArrayList<ChatMessage>(sorted.size)
        var nextSlot = 0f

        fun dfs(node: ChatMessage, depth: Int) {
            if (!visited.add(node.id)) return
            depthMap[node.id] = depth
            val kids = childrenMap[node.id].orEmpty().filter { it.id !in visited }
            val actualKids = ArrayList<ChatMessage>()
            for (kid in kids) {
                if (kid.id !in visited) {
                    actualKids += kid
                    dfs(kid, depth + 1)
                }
            }
            layoutChildren[node.id] = actualKids
            val x = if (actualKids.isEmpty()) {
                val slot = nextSlot
                nextSlot += 1f
                slot
            } else {
                val first = xPos[actualKids.first().id] ?: 0f
                val last = xPos[actualKids.last().id] ?: first
                (first + last) * 0.5f
            }
            xPos[node.id] = x
            placedOrder += node
        }

        for (root in roots) {
            dfs(root, 0)
        }
        for (msg in sorted) {
            if (msg.id !in visited) dfs(msg, 0)
        }

        val edges = ArrayList<MindMapEdge>()
        var branchCount = 0
        var artifactNodeCount = 0
        var minX = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY

        val nodes = placedOrder.map { msg ->
            val x = xPos[msg.id] ?: 0f
            val depth = depthMap[msg.id] ?: 0
            val y = depth.toFloat()
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y

            val kids = layoutChildren[msg.id].orEmpty()
            if (kids.isEmpty()) branchCount++
            val onActive = msg.id in activeIds
            for (kid in kids) {
                edges += MindMapEdge(
                    fromId = msg.id,
                    toId = kid.id,
                    onActivePath = onActive && kid.id in activeIds,
                )
            }

            val artifacts = if (msg.role == Role.ASSISTANT) {
                ArtifactExtractor.extractAll(msg.content)
            } else {
                emptyList()
            }
            if (artifacts.isNotEmpty()) artifactNodeCount++

            MindMapNode(
                message = msg,
                parentId = parentMap[msg.id] ?: 0L,
                depth = depth,
                x = x,
                y = y,
                onActivePath = onActive,
                isActiveLeaf = msg.id == activeLeafId,
                artifactCount = artifacts.size,
                primaryArtifactKind = artifacts.firstOrNull()?.kind,
                snippet = buildSnippet(msg.content, artifacts.firstOrNull()?.title),
            )
        }

        val bounds = if (nodes.isEmpty()) {
            MindMapBounds(0f, 0f, 0f, 0f)
        } else {
            MindMapBounds(minX, maxX, minY, maxY)
        }

        return MindMapLayoutResult(
            nodes = nodes,
            edges = edges,
            bounds = bounds,
            activeLeafId = activeLeafId,
            branchCount = branchCount,
            artifactNodeCount = artifactNodeCount,
        )
    }

    internal fun buildSnippet(content: String, artifactTitle: String? = null): String {
        val noFences = content.replace(FENCE_REGEX, if (!artifactTitle.isNullOrBlank()) " [$artifactTitle] " else " ")
        val cleaned = noFences
            .replace(MD_NOISE_REGEX, "")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
        val chosen = when {
            cleaned.isNotEmpty() -> cleaned
            !artifactTitle.isNullOrBlank() -> artifactTitle
            else -> ""
        }
        return if (chosen.length > MAX_SNIPPET_CHARS) {
            chosen.take(MAX_SNIPPET_CHARS - 1) + "…"
        } else {
            chosen
        }
    }
}
