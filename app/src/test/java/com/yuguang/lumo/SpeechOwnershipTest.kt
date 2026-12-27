package com.yuguang.lumo

import com.yuguang.lumo.data.LocalSpeechTickets
import com.yuguang.lumo.data.requireSpeechOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechOwnershipTest {
    @Test fun aDelayedDoneOrErrorForAPreviousPhraseCannotFinishItsReplacement() {
        val tickets = LocalSpeechTickets()
        val former = tickets.begin()
        val oldFinal = tickets.id(former, 0, last = true)
        val oldPart = tickets.id(former, 0, last = false)
        assertTrue(tickets.retire(former))
        val current = tickets.begin()
        assertNull(tickets.accept(oldFinal, success = true))
        assertNull(tickets.accept(oldFinal, success = false))
        assertNull(tickets.accept(oldPart, success = false))
        assertFalse(tickets.retire(former))
        assertEquals(current, tickets.current)
        assertEquals(current, tickets.accept(tickets.id(current, 0, true), success = true))
    }

    @Test fun onlyFinalChunkCompletesSuccessButFirstErrorTerminatesTheQueue() {
        val tickets = LocalSpeechTickets()
        val owner = tickets.begin()
        val first = tickets.id(owner, 0, last = false)
        val last = tickets.id(owner, 1, last = true)
        assertNull(tickets.accept(first, success = true))
        assertEquals(owner, tickets.accept(first, success = false))
        assertTrue(tickets.retire(owner))
        assertNull(tickets.accept(last, success = true))
        assertNull(tickets.accept(first, success = false))
        assertFalse(tickets.retire(owner))
    }

    @Test fun abandonedInitializationAndDelayedCancellationCannotRetireAnotherUtterance() {
        val tickets = LocalSpeechTickets()
        assertFalse(tickets.retire(0L))
        val old = tickets.begin()
        repeat(8) { tickets.begin() }
        val latest = tickets.begin()
        assertNull(tickets.accept(null, success = false))
        assertNull(tickets.accept(tickets.id(old, 1, true), success = false))
        assertFalse(tickets.retire(old))
        assertTrue(tickets.retire(latest))
        assertEquals(0L, tickets.current)
    }

    @Test fun cancelledOrReplacedJobsCannotCreateAudioOrStartLocalFallback() {
        val first = Job()
        val next = Job()
        try {
            requireSpeechOwner(first, first)
            assertTrue(runCatching { requireSpeechOwner(next, first) }.exceptionOrNull() is CancellationException)
            assertTrue(runCatching { requireSpeechOwner(null, first) }.exceptionOrNull() is CancellationException)
            assertTrue(runCatching { requireSpeechOwner(null, null) }.exceptionOrNull() is CancellationException)
            first.cancel()
            assertTrue(runCatching { requireSpeechOwner(first, first) }.exceptionOrNull() is CancellationException)
            requireSpeechOwner(next, next)
        } finally {
            first.cancel()
            next.cancel()
        }
    }

    @Test fun cancellingOnlyTheSpeechChildLeavesItsParentAvailable() = runBlocking {
        val parent = currentCoroutineContext()[Job]
        val stopped = runCatching {
            coroutineScope {
                val child = checkNotNull(currentCoroutineContext()[Job])
                assertTrue(child !== parent)
                child.cancel()
                requireSpeechOwner(child, child)
            }
        }
        assertTrue(stopped.exceptionOrNull() is CancellationException)
        assertTrue(currentCoroutineContext().isActive)
    }
}
