package com.yuguang.lumo

import com.yuguang.lumo.data.GenerationOwners
import com.yuguang.lumo.domain.model.ChatMessage
import com.yuguang.lumo.domain.model.MessageStatus
import com.yuguang.lumo.domain.model.Role
import com.yuguang.lumo.domain.model.StreamingOverlay
import com.yuguang.lumo.domain.model.StreamingText
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class StreamingLifecycleTest {
    @Test fun aLateCallbackCannotReleaseOrCancelANewTurn() = runBlocking<Unit> {
        val owners = GenerationOwners()
        val old = Job()
        val next = Job()
        val other = Job()
        assertTrue(owners.claim(1, old))
        assertFalse(owners.claim(1, next))
        assertTrue(owners.claim(2, other))
        old.complete()
        assertTrue(owners.claim(1, next))
        owners.release(1, old)
        assertTrue(owners.observe(1).first())
        assertTrue(owners.isBusy(1))
        owners.cancel(1)
        assertTrue(next.isCancelled)
        assertTrue(other.isActive)
        owners.release(1, next)
        assertFalse(owners.observe(1).first())
        assertEquals(setOf(2L), owners.ids())
        other.complete()
        owners.release(2, other)
        assertTrue(owners.ids().isEmpty())
    }

    private fun reply(id: Long, text: String = "") =
        ChatMessage(id, 1L, Role.ASSISTANT, text, "", MessageStatus.STREAMING, "", id)

    @Test fun textSurvivesProducerCleanupOnlyUntilTheSameRowSettles() {
        val items = listOf(reply(1), reply(2))
        val overlay = StreamingOverlay()
        val live = StreamingText(2, "answer", "thought")
        val snapshot = overlay.merge(items, live)
        assertSame(items.first(), snapshot.first())
        assertEquals("answer", snapshot.last().content)
        assertEquals("thought", overlay.merge(items, null).last().reasoning)
        val flushed = listOf(items[0], reply(2, "answer extended"))
        assertEquals("answer extended", overlay.merge(flushed, live).last().content)
        assertEquals("answer extended", overlay.merge(items, null).last().content)
        val final = listOf(items[0], reply(2, "final").copy(status = MessageStatus.DONE))
        assertSame(final, overlay.merge(final, null))
        assertSame(items, overlay.merge(items, null))
        assertEquals("answer", snapshot.last().content)
    }

    @Test fun backfilledRowsNeverReceiveAnotherMessageOrStaleFailedOutput() {
        val overlay = StreamingOverlay()
        val rows = listOf(reply(10), reply(7), reply(11))
        val live = StreamingText(7, "old", "pending")
        val changed = overlay.merge(rows, live)
        assertSame(rows.last(), changed.last())
        assertEquals("old", changed[1].content)
        val replaced = overlay.merge(rows, StreamingText(11, "new", ""))
        assertEquals("", replaced[1].content)
        assertEquals("new", replaced.last().content)
        assertEquals("", replaced.last().reasoning)
        assertSame(rows, overlay.merge(rows, StreamingText(45, "unseen", "")))
        assertSame(rows, overlay.merge(rows, null))
        val failed = listOf(reply(7, "stopped").copy(status = MessageStatus.FAILED))
        assertSame(failed, overlay.merge(failed, live))
        assertSame(rows, overlay.merge(rows, null))
    }

    @Test fun onlyTheTailIsLookedUpForOrdinaryStreamUpdates() {
        val tail = reply(2)
        val rows = object : AbstractList<ChatMessage>() {
            override val size = 2
            override fun get(index: Int): ChatMessage = if (index == lastIndex) tail else error("walked history")
        }
        val output = StreamingOverlay().merge(rows, StreamingText(2, "ok", ""))
        assertEquals("ok", output.last().content)
    }
}
