package com.yuguang.lumo

import com.yuguang.lumo.domain.mindmap.BranchMerge
import com.yuguang.lumo.domain.mindmap.MergeMode
import com.yuguang.lumo.domain.model.ChatMessage
import com.yuguang.lumo.domain.model.MessageStatus
import com.yuguang.lumo.domain.model.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BranchMergeTest {

    private fun msg(
        id: Long,
        role: Role,
        content: String,
        parentId: Long = 0L,
        status: MessageStatus = MessageStatus.DONE,
    ) = ChatMessage(
        id = id,
        conversationId = 1L,
        role = role,
        content = content,
        reasoning = "",
        status = status,
        error = "",
        createdAt = id * 10L,
        parentId = parentId,
    )

    @Test
    fun `canMerge rejects same node and ancestor-descendant pairs`() {
        val tree = listOf(
            msg(1, Role.USER, "Q1", parentId = 0),
            msg(2, Role.ASSISTANT, "A1", parentId = 1),
            msg(3, Role.ASSISTANT, "A2", parentId = 1),
            msg(4, Role.USER, "Follow", parentId = 2),
        )
        assertFalse(BranchMerge.canMerge(tree, 2, 2))
        assertFalse(BranchMerge.canMerge(tree, 1, 4))
        assertFalse(BranchMerge.canMerge(tree, 4, 2))
        assertTrue(BranchMerge.canMerge(tree, 3, 4))
        assertTrue(BranchMerge.canMerge(tree, 2, 3))
    }

    @Test
    fun `resolveMergeParentId preserves strict role alternation when LCA is user`() {
        val tree = listOf(
            msg(1, Role.USER, "Start", parentId = 0),
            msg(2, Role.ASSISTANT, "Reply 1", parentId = 1),
            msg(3, Role.USER, "Next Q", parentId = 2),
            msg(4, Role.ASSISTANT, "Branch A", parentId = 3),
            msg(5, Role.ASSISTANT, "Branch B", parentId = 3),
        )
        // LCA of 4 and 5 is message 3 (USER), whose parent is 2 (ASSISTANT).
        assertEquals(3L, BranchMerge.lowestCommonAncestor(tree, 4, 5)?.id)
        assertEquals(2L, BranchMerge.resolveMergeParentId(tree, 4, 5))

        // Root user split (LCA=1, parent=0) resolves to 0L.
        val rootSplit = listOf(
            msg(1, Role.USER, "Root", parentId = 0),
            msg(2, Role.ASSISTANT, "A", parentId = 1),
            msg(3, Role.ASSISTANT, "B", parentId = 1),
        )
        assertEquals(0L, BranchMerge.resolveMergeParentId(rootSplit, 2, 3))

        // Split after an assistant node keeps that assistant node id.
        val assistantSplit = listOf(
            msg(1, Role.USER, "Root", parentId = 0),
            msg(2, Role.ASSISTANT, "Common", parentId = 1),
            msg(3, Role.USER, "Q-A", parentId = 2),
            msg(4, Role.USER, "Q-B", parentId = 2),
        )
        assertEquals(2L, BranchMerge.resolveMergeParentId(assistantSplit, 3, 4))
        assertNull(BranchMerge.lowestCommonAncestor(assistantSplit, 3, 999))
    }

    @Test
    fun `extractDivergentSegment returns only DONE messages after stopAtParentId`() {
        val tree = listOf(
            msg(1, Role.USER, "Root", parentId = 0),
            msg(2, Role.ASSISTANT, "Common", parentId = 1),
            msg(3, Role.USER, "Q-A", parentId = 2),
            msg(4, Role.ASSISTANT, "A-reply", parentId = 3, status = MessageStatus.DONE),
            msg(5, Role.ASSISTANT, "A-failed", parentId = 3, status = MessageStatus.FAILED),
        )
        val seg = BranchMerge.extractDivergentSegment(tree, 4, 2)
        assertEquals(listOf(3L, 4L), seg.map { it.id })
        val segFailed = BranchMerge.extractDivergentSegment(tree, 5, 2)
        assertEquals(listOf(3L), segFailed.map { it.id })
    }

    @Test
    fun `buildMergePrompt includes artifact guidance and enforces branch char cap`() {
        val longBody = "X".repeat(BranchMerge.MAX_BRANCH_CHARS + 500)
        val branchA = listOf(msg(1, Role.ASSISTANT, longBody, parentId = 0))
        val branchB = listOf(msg(2, Role.ASSISTANT, "Short B", parentId = 0))
        val formattedA = BranchMerge.formatBranch(branchA, isEnglish = true)
        assertTrue(formattedA.length <= BranchMerge.MAX_BRANCH_CHARS)
        assertTrue(formattedA.contains("omitted"))

        val synth = BranchMerge.buildMergePrompt(
            mode = MergeMode.SYNTHESIZE,
            branchA = branchA,
            branchB = branchB,
            userInstruction = "Keep it minimal",
            hasArtifacts = true,
            isEnglish = true,
        )
        assertTrue(synth.contains("```html"))
        assertTrue(synth.contains("var(--lumo-bg)"))
        assertTrue(synth.contains("Keep it minimal"))

        val compareZh = BranchMerge.buildMergePrompt(
            mode = MergeMode.COMPARE,
            branchA = branchA,
            branchB = branchB,
            userInstruction = "",
            hasArtifacts = false,
            isEnglish = false,
        )
        assertTrue(compareZh.contains("核心分歧"))
        assertTrue(compareZh.contains("分支 A"))
        assertTrue(compareZh.contains("分支 B"))
    }
}
