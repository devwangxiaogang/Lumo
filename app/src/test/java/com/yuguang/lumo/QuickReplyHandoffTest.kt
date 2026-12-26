package com.yuguang.lumo

import com.yuguang.lumo.domain.model.StreamEvent
import com.yuguang.lumo.ui.quick.QuickReplyHandoff
import com.yuguang.lumo.ui.quick.QuickTurn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class QuickReplyHandoffTest {
    private val done = StreamEvent.Completed(null, null)

    @Test fun doubleTapWhileStreamingCannotCreateTwoOrTruncatedChats() = runBlocking {
        val gate = QuickReplyHandoff()
        val finish = CompletableDeferred<Unit>()
        val previews = mutableListOf<String>()
        val task = launch(start = CoroutineStart.UNDISPATCHED) {
            gate.receive(flow {
                emit(StreamEvent.Delta("one"))
                finish.await()
                emit(StreamEvent.Delta(" two"))
                emit(done)
                emit(StreamEvent.Delta("late"))
            }, "q", "route", "sent-model") { previews.add(it) }
        }
        assertEquals(listOf("one"), previews)
        assertNull(gate.claim())
        finish.complete(Unit)
        task.join()
        assertEquals(listOf("one", "one two"), previews)
        assertEquals(QuickTurn("q", "one two", "route", "sent-model"), gate.claim())
        assertNull(gate.claim())
    }

    @Test fun partialFailureAndEofNeverPromote() = runBlocking {
        val gate = QuickReplyHandoff()
        val partial = StreamEvent.Delta("unfinished")
        val error = gate.receive(flowOf(partial, StreamEvent.Failed("offline"), done), "q", "r", "m") {}
        assertEquals("offline", error)
        assertNull(gate.claim())
        gate.receive(flowOf(partial), "q", "r", "m") {}
        assertNull(gate.claim())
        gate.receive(flowOf(StreamEvent.Delta(" "), done), "q", "r", "m") {}
        assertNull(gate.claim())
    }

    @Test fun rolledBackSaveMayRetryButNewQuestionDropsPriorTurn() = runBlocking {
        val gate = QuickReplyHandoff()
        gate.receive(flowOf(StreamEvent.Delta("ok"), done), "old", "r1", "m1") {}
        val first = requireNotNull(gate.claim())
        assertNull(gate.claim())
        gate.retry(first) // a transaction failed
        assertSame(first, gate.claim())
        gate.retry(first)
        gate.reset() // send, before async model selection
        assertNull(gate.claim())
        gate.receive(flowOf(StreamEvent.Delta("new"), done), "new question", "r2", "m2") {}
        assertEquals("m2", gate.claim()?.model)
    }

    @Test fun stoppedOldReplyCannotPromoteAfterReplacement() = runBlocking {
        val gate = QuickReplyHandoff()
        val releaseOld = CompletableDeferred<Unit>()
        val previews = mutableListOf<String>()
        val old = launch(start = CoroutineStart.UNDISPATCHED) {
            gate.receive(flow {
                emit(StreamEvent.Delta("old partial"))
                // Simulates an old provider completing after the UI invalidates ownership.
                releaseOld.await()
                emit(StreamEvent.Delta(" stale"))
                emit(done)
            }, "old", "r", "m") { previews += it }
        }
        gate.reset() // Stop
        gate.receive(flowOf(StreamEvent.Delta("new answer"), done), "new", "r", "m") { previews += it }
        releaseOld.complete(Unit)
        old.join()
        assertEquals(listOf("old partial", "new answer"), previews)
        assertEquals("new", gate.claim()?.question)
    }
}
