package com.yuguang.lumo.ui.chat

import com.yuguang.lumo.domain.model.BranchIndex
import com.yuguang.lumo.domain.model.BranchPath
import com.yuguang.lumo.domain.model.ChatMessage

internal data class ChatPath(
    val messages: List<ChatMessage> = emptyList(),
    val branches: Map<Long, BranchEntry> = emptyMap(),
)

/**
 * One instance per conversation, owned by one serial flow collector.
 * Room can replace every object on flush. A text-only change still needs
 * fresh message objects, but not another sort, tree walk and sibling grouping.
 */
internal class ChatPathProjection {
    private var source: List<ChatMessage>? = null
    private var leaf = 0L
    private var indices = IntArray(0)
    private var result = ChatPath()

    /**
     * A missing leaf can mean either a permanently invalid cursor or a new row still in transit.
     * Consult Room only for this mismatch, never on ordinary partial text updates.
     */
    suspend fun projectChecked(
        all: List<ChatMessage>,
        leafId: Long,
        fallback: suspend (Long) -> Long?,
    ): ChatPath {
        if (all.isEmpty() || leafId <= 0L || containsLeaf(all, leafId)) return project(all, leafId)
        return when (val verified = fallback(leafId)) {
            null -> project(emptyList(), 0L)
            0L -> result
            else -> if (containsLeaf(all, verified)) project(all, verified) else result
        }
    }

    /** An already consistent in-memory snapshot (also used by the UI fixture). */
    fun projectObserved(all: List<ChatMessage>, leafId: Long): ChatPath {
        if (all.isEmpty() || leafId <= 0L || containsLeaf(all, leafId)) return project(all, leafId)
        // Without a DB lookup never let resolvePath's legacy linear fallback mix siblings.
        val latest = all.maxWithOrNull(compareBy<ChatMessage>({ it.createdAt }, { it.id }))
        return project(all, latest?.id ?: 0L)
    }

    private fun containsLeaf(all: List<ChatMessage>, leafId: Long): Boolean {
        if (all.lastOrNull()?.id == leafId) return true
        if (leaf == leafId && indices.isNotEmpty() && all.getOrNull(indices.last())?.id == leafId) return true
        return all.any { it.id == leafId }
    }

    fun project(all: List<ChatMessage>, leafId: Long): ChatPath {
        val previous = source
        if (previous === all && leaf == leafId) return result
        if (leaf == leafId && previous != null && sameShape(previous, all)) {
            // Non-active siblings may also have been updated. Keep their positions,
            // but never insert their text into the visible conversation.
            if (indices.any { previous[it] !== all[it] }) {
                result = result.copy(messages = indices.map { all[it] })
            }
        } else {
            val active = BranchPath.resolvePath(all, leafId)
            val positions = HashMap<Long, Int>(all.size)
            all.forEachIndexed { i, message -> positions[message.id] = i }
            indices = IntArray(active.size) { positions.getValue(active[it].id) }
            val entries = BranchIndex.entries(active, all).mapValues { (_, entry) ->
                BranchEntry(entry.ids, entry.index)
            }
            result = ChatPath(active, entries)
        }
        source = all
        leaf = leafId
        return result
    }

    private fun sameShape(before: List<ChatMessage>, after: List<ChatMessage>): Boolean {
        if (before.size != after.size) return false
        return before.indices.all { index ->
            val old = before[index]
            val new = after[index]
            old === new || (old.id == new.id && old.parentId == new.parentId &&
                old.role == new.role && old.createdAt == new.createdAt)
        }
    }
}
