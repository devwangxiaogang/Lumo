package com.yuguang.lumo

import com.yuguang.lumo.domain.model.ChatStreamBuffer
import org.junit.Assert.*
import org.junit.Test

class ChatStreamBufferTest {
    @Test fun firstVisibleAnswerIsImmediateEvenDuringReasoning() {
        val b = ChatStreamBuffer(startedAt = 1000)
        assertTrue(b.append("think", true, 1000).show)
        assertFalse(b.append("ing", true, 1001).show)
        assertFalse(b.append(" ", false, 1003).show)
        assertTrue(b.append("Hello", false, 1005).show)
        assertEquals(" Hello", b.answerText())
        assertEquals("thinking", b.reasoningText())
        assertFalse(b.append("!", false, 1040).show)
        assertTrue(b.append("!", false, 1065).show)
    }

    @Test fun storingIsIndependentFromDisplayAndSnapshotsStayImmutable() {
        val b = ChatStreamBuffer(startedAt = 0)
        val first = b.append("a", false, 10)
        assertTrue(first.show)
        assertFalse(first.store)
        val old = b.answerText()
        assertSame(old, b.answerText())
        b.append("b", false, 999)
        assertEquals(ChatStreamBuffer.Update.STORE, b.append("c", false, 1000))
        assertEquals("a", old)
        assertEquals("abc", b.answerText())
    }

    @Test fun eachToolRoundOnlyCarriesItsOwnTextWhileTheAnswerAccumulates() {
        val b = ChatStreamBuffer(0L)
        b.startRound()
        b.append("first", false, 0L)
        b.startRound()
        b.append("hidden", true, 40)
        b.append("second", false, 90)
        assertEquals("second", b.roundText())
        assertEquals("firstsecond", b.answerText())
        assertEquals("hidden", b.reasoningText())
    }

    @Test fun longAnswerDoesNotRebuildAStringPerTokenOrLoseTheTail() {
        val b = ChatStreamBuffer(startedAt = 0L)
        var published = 0
        var saved = 0
        repeat(10_000) { i ->
            val update = b.append("字", false, i.toLong())
            if (update.show) { published++; b.answerText() }
            if (update.store) { saved++; b.answerText() }
        }
        assertEquals(167, published)
        assertEquals(9, saved)
        assertEquals("字".repeat(10000), b.answerText())
    }
}
