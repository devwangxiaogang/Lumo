package com.yuguang.lumo

import com.yuguang.lumo.domain.model.ChatMessage
import com.yuguang.lumo.domain.model.MessageStatus
import com.yuguang.lumo.domain.model.Role
import com.yuguang.lumo.ui.chat.SearchFocusPlan
import com.yuguang.lumo.ui.chat.planSearchFocus
import com.yuguang.lumo.ui.list.featureHubColumns
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeInteractionTest {
    @Test fun adaptiveToolsRemainLegibleOnSmallPhonesAndLargeText() {
        assertEquals(2, featureHubColumns(328f, 1f))
        assertEquals(1, featureHubColumns(328f, 1.5f))
        assertEquals(1, featureHubColumns(220f, 1f))
        assertEquals(3, featureHubColumns(600f, 1f))
    }

    @Test fun exactSearchResultDoesNotSwitchBranchesUnnecessarily() {
        val messages = listOf(message(1, 0), message(2, 1), message(3, 1), message(4, 3))
        assertEquals(SearchFocusPlan.VISIBLE, planSearchFocus(messages, 4, 1))
        assertEquals(SearchFocusPlan.VISIBLE, planSearchFocus(messages, 4, 3))
        assertEquals(SearchFocusPlan.SWITCH_BRANCH, planSearchFocus(messages, 4, 2))
        assertEquals(SearchFocusPlan.MISSING, planSearchFocus(messages, 4, 42))
        assertEquals(SearchFocusPlan.VISIBLE, planSearchFocus(messages, 0, 2))
    }

    private fun message(id: Long, parentId: Long) = ChatMessage(
        id = id,
        conversationId = 1L,
        role = Role.USER,
        content = "synthetic",
        reasoning = "",
        status = MessageStatus.DONE,
        error = "",
        createdAt = id,
        parentId = parentId,
    )
}
