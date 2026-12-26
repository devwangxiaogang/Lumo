package com.yuguang.lumo

import com.yuguang.lumo.ui.council.CouncilActionOwner
import com.yuguang.lumo.ui.council.awaitCouncilPredecessor
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class CouncilActionOwnerTest {
    @Test fun switchingAndCancellingInvalidateDelayedBoardCompletions() {
        val owner = CouncilActionOwner()
        val oldRequest = owner.replace()
        owner.replace() // switch or cancel
        val newRequest = owner.replace()
        assertFalse(owner.owns(oldRequest))
        assertTrue(owner.owns(newRequest))
        owner.replace() // leave the screen
        assertFalse(owner.owns(newRequest))
    }

    @Test fun repeatedSpeakerSkipsWaitForOldPlaybackWithoutClearingNewState() = runBlocking {
        val owner = CouncilActionOwner()
        val releaseOld = CompletableDeferred<Unit>()
        val enteredCleanup = CompletableDeferred<Unit>()
        val newStarted = CompletableDeferred<Unit>()
        var state = "old"
        val oldToken = owner.replace()
        val old = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally {
                withContext(NonCancellable) {
                    enteredCleanup.complete(Unit)
                    releaseOld.await()
                    if (owner.owns(oldToken)) state = "cleared"
                }
            }
        }
        old.cancel()
        enteredCleanup.await()
        val skippedToken = owner.replace()
        state = "skipped"
        val skipped = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCouncilPredecessor(old)
                fail("cancelled speaker must not start")
            } finally {
                if (owner.owns(skippedToken)) state = "cleared"
            }
        }
        skipped.cancel()
        val latest = owner.replace()
        state = "new"
        val newJob = launch(start = CoroutineStart.UNDISPATCHED) {
            awaitCouncilPredecessor(skipped)
            assertTrue(owner.owns(latest))
            newStarted.complete(Unit)
        }
        yield()
        assertFalse(newStarted.isCompleted)
        releaseOld.complete(Unit)
        withTimeout(5_000) { newJob.join(); newStarted.await() }
        assertEquals("new", state)
    }
}
