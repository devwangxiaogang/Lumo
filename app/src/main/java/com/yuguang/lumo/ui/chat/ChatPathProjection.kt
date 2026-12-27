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
     * Room invalidates the two queries in one transaction, but combine can still
     * receive the new cursor before its row (or a discarded row before the fallback).
     * Do not briefly display all sibling branches in that gap.
     */
    fun projectObserved(all: List<ChatMessage>, leafId: Long): ChatPath {
        val old = source
        if (old != null && leafId > 0L && (leaf != leafId || old.size != all.size) &&
            all.none { it.id == leafId }
        ) return result
        return project(all, leafId)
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
