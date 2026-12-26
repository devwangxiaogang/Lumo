package com.yuguang.lumo.ui.chat

import com.yuguang.lumo.domain.model.BranchPath
import com.yuguang.lumo.domain.model.ChatMessage

internal enum class SearchFocusPlan { VISIBLE, SWITCH_BRANCH, MISSING }

internal fun planSearchFocus(messages: List<ChatMessage>, leafId: Long, targetId: Long): SearchFocusPlan {
    if (messages.none { it.id == targetId }) return SearchFocusPlan.MISSING
    return if (BranchPath.resolvePath(messages, leafId).any { it.id == targetId }) {
        SearchFocusPlan.VISIBLE
    } else {
        SearchFocusPlan.SWITCH_BRANCH
    }
}
