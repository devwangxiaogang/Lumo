package com.yuguang.lumo.domain.mindmap

import com.yuguang.lumo.data.local.MemoryEntity
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** 记忆星图中的会话星团中心。 */
data class MemoryHub(
    val conversationId: Long,
    val title: String,
    val x: Float,
    val y: Float,
    val memoryCount: Int,
)

/** 记忆星图中的单条记忆星点。 */
data class MemoryStar(
    val memoryId: Long,
    val content: String,
    val enabled: Boolean,
    val sourceConversationId: Long,
    val x: Float,
    val y: Float,
)

/** 星轨连线（中心→星团，或星团→记忆星点）。 */
data class MemoryLink(
    val fromX: Float,
    val fromY: Float,
    val toX: Float,
    val toY: Float,
    val isHubLink: Boolean,
    val enabled: Boolean,
)

/** 完整的记忆星图布局结果。 */
data class MemoryStarMap(
    val hubs: List<MemoryHub>,
    val stars: List<MemoryStar>,
    val links: List<MemoryLink>,
    val bounds: MindMapBounds,
)

/**
 * 全局长期记忆星图布局（纯 Kotlin，无 Android 依赖）。
 *
 * 将记忆按来源会话聚成星团，围绕中心 `(0, 0)` 呈放射状排布，
 * 同一星团超过 8 颗星时自动扩张到外环，保证节点清晰不重叠且坐标确定。
 */
object MemoryConstellation {

    private const val HUB_RADIUS = 1.6f
    private const val STAR_ORBIT = 0.95f
    private const val OUTER_RING_STEP = 0.52f
    private const val STARS_PER_RING = 8

    fun build(
        memories: List<MemoryEntity>,
        conversationTitles: Map<Long, String>,
        unlinkedTitle: String,
    ): MemoryStarMap {
        if (memories.isEmpty()) {
            return MemoryStarMap(
                hubs = emptyList(),
                stars = emptyList(),
                links = emptyList(),
                bounds = MindMapBounds(-1f, 1f, -1f, 1f),
            )
        }
        val grouped = memories
            .sortedWith(compareBy<MemoryEntity> { it.sourceConversationId }.thenBy { it.id })
            .groupBy { it.sourceConversationId.takeIf(conversationTitles::containsKey) ?: 0L }
            .entries
            .sortedBy { it.key }

        val hubs = ArrayList<MemoryHub>(grouped.size)
        val stars = ArrayList<MemoryStar>(memories.size)
        val links = ArrayList<MemoryLink>()

        var minX = -0.6f
        var maxX = 0.6f
        var minY = -0.6f
        var maxY = 0.6f

        fun expand(x: Float, y: Float) {
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
        }

        val hubCount = grouped.size
        grouped.forEachIndexed { hubIndex, (convId, items) ->
            val hubAngle = (hubIndex.toDouble() / hubCount.toDouble()) * (2.0 * PI) - (PI / 2.0)
            val hx = (cos(hubAngle) * HUB_RADIUS).toFloat()
            val hy = (sin(hubAngle) * HUB_RADIUS).toFloat()
            val title = if (convId <= 0L) {
                unlinkedTitle
            } else {
                conversationTitles[convId]?.takeIf { it.isNotBlank() } ?: unlinkedTitle
            }
            hubs += MemoryHub(
                conversationId = convId,
                title = title,
                x = hx,
                y = hy,
                memoryCount = items.size,
            )
            links += MemoryLink(0f, 0f, hx, hy, isHubLink = true, enabled = items.any { it.enabled })
            expand(hx, hy)

            val spreadTotal = if (hubCount == 1) 1.7 * PI else minOf(1.2 * PI, (2.0 * PI / hubCount) * 0.92)
            items.forEachIndexed { itemIdx, memory ->
                val ring = itemIdx / STARS_PER_RING
                val posInRing = itemIdx % STARS_PER_RING
                val countInRing = minOf(STARS_PER_RING, items.size - ring * STARS_PER_RING)
                val localOffset = if (countInRing <= 1) {
                    0.0
                } else {
                    val t = posInRing.toDouble() / (countInRing - 1).toDouble() - 0.5
                    t * spreadTotal
                }
                val starAngle = hubAngle + localOffset
                val orbit = STAR_ORBIT + ring * OUTER_RING_STEP
                val sx = hx + (cos(starAngle) * orbit).toFloat()
                val sy = hy + (sin(starAngle) * orbit).toFloat()
                stars += MemoryStar(
                    memoryId = memory.id,
                    content = memory.content,
                    enabled = memory.enabled,
                    sourceConversationId = convId,
                    x = sx,
                    y = sy,
                )
                links += MemoryLink(hx, hy, sx, sy, isHubLink = false, enabled = memory.enabled)
                expand(sx, sy)
            }
        }

        return MemoryStarMap(
            hubs = hubs,
            stars = stars,
            links = links,
            bounds = MindMapBounds(minX, maxX, minY, maxY),
        )
    }
}
