package com.yuguang.lumo

import com.yuguang.lumo.domain.model.BranchIndex
import com.yuguang.lumo.domain.model.BranchPath
import com.yuguang.lumo.domain.model.ChatMessage
import com.yuguang.lumo.domain.model.Conversation
import com.yuguang.lumo.domain.model.MessageStatus
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.Role
import com.yuguang.lumo.domain.model.overlayStreaming
import com.yuguang.lumo.ui.chat.ChatPathProjection
import com.yuguang.lumo.ui.chat.MAX_PASSAGE
import com.yuguang.lumo.ui.chat.ReadingSource
import com.yuguang.lumo.ui.chat.ReadingSession
import com.yuguang.lumo.ui.chat.atOffset
import com.yuguang.lumo.ui.chat.canReadPassage
import com.yuguang.lumo.ui.chat.pressedSourceOffset
import com.yuguang.lumo.ui.chat.readingPassages
import com.yuguang.lumo.ui.chat.tailChanged
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatReadingTest {
    private fun row(id: Long, parent: Long = 0L, body: String = "正文 $id") = ChatMessage(
        id, 42L, Role.ASSISTANT, body, "", MessageStatus.DONE, "", id * 10, parentId = parent,
    )

    @Test fun paragraphsAreLiteralAndKeepFencedTextTogether() {
        val source = "  前文\n\n# 计划\n说明\n```kt\nval x = 1\n\n# 这不是标题\n```\n\n费用未确认。 "
        val parts = readingPassages(source)
        assertEquals(
            listOf("前文", "# 计划\n说明", "```kt\nval x = 1\n\n# 这不是标题\n```", "费用未确认。"),
            parts.map { it.extract(source) },
        )
        assertEquals(1, parts.atOffset(source.indexOf("说明")))
        assertEquals(2, parts.atOffset(source.indexOf("不是标题")))
        assertEquals(parts.lastIndex, parts.atOffset(source.length))
        assertTrue(readingPassages(" \n\n\r\n").isEmpty())
    }

    @Test fun longPassagesAreNotTruncatedOrSplitInTheMiddleOfAnEmoji() {
        val source = "a".repeat(MAX_PASSAGE - 1) + "🍎" + "b".repeat(MAX_PASSAGE * 2)
        val parts = readingPassages(source)
        assertEquals(source, parts.joinToString("") { it.extract(source) })
        assertTrue(parts.all { it.end - it.start in 1..MAX_PASSAGE })
        assertTrue(parts.none { source[it.start].isLowSurrogate() || source[it.end - 1].isHighSurrogate() })
        assertEquals(1, parts.atOffset(MAX_PASSAGE))
    }

    @Test fun longPressFindsTheRightSectionAfterHiddenMarkdownAndCrlf() {
        val original = "[文档](https://example.org/test)\r\n\r\n**时区**未写明"
        val shown = "文档\n\n时区未写明"
        val offset = pressedSourceOffset(original, shown, shown.indexOf("时区"))
        assertEquals(1, readingPassages(original).atOffset(offset))
        assertEquals(0, pressedSourceOffset("x", "x", -1))
        assertEquals(1, pressedSourceOffset("x", "x", 123))
    }

    @Test fun theReaderCannotMixSessionsModelsRoutesOrCorrectionVersions() {
        val message = row(2, 1)
        val conversation = Conversation(42, "测试", ProviderId.DEEPSEEK, "x", "", 1)
        val scope = ReadingSource(42, 2, message.content, conversation.provider, "x", 7, 10)
        val messages = listOf(message)
        assertTrue(scope.matches(conversation, messages, 7, 10))
        assertFalse(scope.matches(conversation, emptyList(), 7, 10))
        assertFalse(scope.matches(conversation, messages, 8, 10))
        assertFalse(scope.matches(conversation, messages, 7, 11))
        assertFalse(scope.matches(conversation.copy(id = 100), messages, 7, 10))
        assertFalse(scope.matches(conversation.copy(provider = ProviderId.GEMINI), messages, 7, 10))
        assertFalse(scope.matches(conversation.copy(model = "y"), messages, 7, 10))
        assertFalse(scope.matches(conversation, listOf(message.copy(content = "更正")), 7, 10))
        assertFalse(scope.matches(conversation, listOf(message.copy(conversationId = 8)), 7, 10))
        assertFalse(message.copy(role = Role.TOOL).canReadPassage())
        assertFalse(message.copy(role = Role.SYSTEM).canReadPassage())
        assertFalse(message.copy(status = MessageStatus.STREAMING).canReadPassage())
        assertFalse(message.copy(status = MessageStatus.FAILED).canReadPassage())
        assertFalse(message.copy(content = "   ").canReadPassage())
    }

    @Test fun unreadSignalCoversANewRowAndGrowthInsideOneVeryLongRow() {
        val tail = row(2, body = "hello")
        assertFalse(tailChanged(2, 5, tail))
        assertFalse(tailChanged(2, 5, null))
        assertTrue(tailChanged(2, 5, tail.copy(content = "hello world")))
        assertTrue(tailChanged(2, 5, tail.copy(reasoning = "a")))
        assertTrue(tailChanged(2, 5, tail.copy(id = 3)))
    }

    @Test fun doubleTapCannotResendEvenWhenBothResponsesFailImmediately() {
        val source = ReadingSource(42, 2, "原文", ProviderId.DEEPSEEK, "x", 7, 10)
        val form = ReadingSession(source, readingPassages(source.content), 0, question = "什么意思？")
        val active = requireNotNull(form.startIfCurrent(form))
        assertNull(active.startIfCurrent(form))
        assertNull(active.startIfCurrent(active))
        val failed = active.copy(running = false, error = "已失败")
        assertNull(failed.startIfCurrent(form))
        val retry = requireNotNull(failed.startIfCurrent(failed))
        val failedAgain = retry.copy(running = false, error = "已失败")
        assertNull(failedAgain.startIfCurrent(failed))
        assertTrue(failedAgain.startIfCurrent(failedAgain) != null)
        val oversized = form.copy(question = "字".repeat(1_201))
        assertNull(oversized.startIfCurrent(oversized))
        assertNull(form.copy(source = source.copy(session = 11)).startIfCurrent(form))
    }

    @Test fun identicalTopologyReusesSelectorsButNotStaleText() {
        val projection = ChatPathProjection()
        val rows = listOf(row(1).copy(role = Role.USER), row(2, 1), row(3, 1))
        val first = projection.project(rows, 2)
        assertSame(first, projection.project(rows, 2))
        val hidden = projection.project(rows.dropLast(1) + row(3, 1, "hidden"), 2)
        assertSame(first, hidden)
        val changed = projection.project(listOf(rows[0], row(2, 1, "new"), rows[2]), 2)
        assertSame(first.branches, changed.branches)
        assertNotSame(first.messages, changed.messages)
        assertEquals("new", changed.messages.last().content)
        assertEquals("正文 2", first.messages.last().content)
        assertEquals(1, projection.project(rows, 3).branches.getValue(3).index)
    }

    @Test fun observeNewLeafBeforeItsRowNeverFlashesOtherBranches() = runBlocking<Unit> {
        val projection = ChatPathProjection()
        val old = listOf(row(1).copy(role = Role.USER), row(2, 1), row(3, 1, "hidden"))
        val initial = projection.projectObserved(old, 2)
        assertEquals(listOf(1L, 2L), initial.messages.map { it.id })
        assertSame(initial, projection.projectChecked(old, 5) { 0L })
        val pending = old + row(4, 2).copy(role = Role.USER) +
            row(5, 4, "").copy(status = MessageStatus.STREAMING)
        val showing = projection.projectObserved(pending, 5)
        assertEquals(listOf(1L, 2L, 4L, 5L), showing.messages.map { it.id })
        assertSame(showing, projection.projectChecked(pending.dropLast(1), 5) { 0L })
        assertEquals(listOf(1L, 2L, 4L), projection.projectObserved(pending.dropLast(1), 4).messages.map { it.id })
    }

    @Test fun danglingLeafRecoversWithoutFreezingOrExposingSiblings() = runBlocking<Unit> {
        val rows = listOf(row(1), row(2, 1), row(3, 1))
        val projection = ChatPathProjection()
        val first = projection.projectChecked(rows, 2) { error("No query needed for an existing cursor") }
        assertSame(first, projection.projectChecked(rows, 6) { 0L })
        val visible = projection.projectChecked(rows, 6) { 3L }
        assertEquals(listOf(1L, 3L), visible.messages.map { it.id })
        val fresh = rows.dropLast(1) + row(3, 1, "updated")
        assertEquals("updated", projection.projectChecked(fresh, 6) { 3L }.messages.last().content)
        assertTrue(projection.projectChecked(emptyList(), 6) { error("Empty rows clear immediately") }.messages.isEmpty())
        assertTrue(projection.projectChecked(rows, 6) { null }.messages.isEmpty())
        assertEquals(listOf(1L, 3L), projection.projectObserved(rows.reversed(), 6).messages.map { it.id })
    }

    @Test fun activeReplyCanStreamBeforeItsFinalDatabaseWrite() {
        val projection = ChatPathProjection()
        val old = listOf(row(1).copy(role = Role.USER), row(2, 1))
        projection.projectObserved(old, 2)
        val prompt = old + row(3, 2).copy(role = Role.USER)
        val pending = prompt + row(4, 3, "").copy(status = MessageStatus.STREAMING)
        // The old cursor really does hide row 4. The DAO advances it with the insert.
        assertEquals(2L, projection.projectObserved(pending, 2).messages.last().id)
        val partial = pending.overlayStreaming(4, "第一段", "")
        val second = pending.overlayStreaming(4, "第一段和第二段", "")
        assertEquals("第一段", projection.projectObserved(partial, 4).messages.last().content)
        assertEquals("第一段和第二段", projection.projectObserved(second, 4).messages.last().content)
        assertEquals(MessageStatus.STREAMING, projection.projectObserved(second, 4).messages.last().status)
        assertEquals("最终结果", projection.projectObserved(prompt + row(4, 3, "最终结果"), 4).messages.last().content)
    }

    @Test fun projectionMatchesReferenceAfterBranchEditsReorderingAndLegacyImports() {
        val projection = ChatPathProjection()
        val random = Random(42)
        var rows = List(72) { n ->
            row(n + 1L, if (n < 1) 0L else random.nextLong(0L, n + 1L))
                .copy(role = if (n % 2 == 0) Role.USER else Role.ASSISTANT)
        }
        repeat(90) { iteration ->
            val index = random.nextInt(rows.size)
            val old = rows[index]
            rows = when (iteration % 8) {
                0 -> rows.shuffled(random)
                1 -> rows.mapIndexed { i, r -> if (i == index) old.copy(parentId = 0) else r }
                2 -> rows.mapIndexed { i, r -> if (i == index) old.copy(createdAt = 0) else r }
                3 -> rows.mapIndexed { i, r -> if (i == index) old.copy(role = Role.USER) else r }
                else -> rows.mapIndexed { i, r -> if (i == index) old.copy(content = "part $iteration") else r }
            }
            val leaf = when (iteration % 7) {
                0 -> 0L
                1 -> 999L
                else -> 72L
            }
            val result = projection.project(rows, leaf)
            val path = BranchPath.resolvePath(rows, leaf)
            val branches = BranchIndex.entries(path, rows)
            assertEquals(path, result.messages)
            assertEquals(branches.keys, result.branches.keys)
            for ((id, branch) in branches) {
                assertEquals(branch.ids, result.branches.getValue(id).ids)
                assertEquals(branch.index, result.branches.getValue(id).index)
            }
        }
        val legacy = rows.map { it.copy(parentId = 0L) }
        assertTrue(projection.project(legacy, 0L).branches.isEmpty())
        assertTrue(projection.project(emptyList(), 0L).messages.isEmpty())
    }
}
