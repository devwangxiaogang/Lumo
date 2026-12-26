package com.yuguang.lumo.ui.council

import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Main-thread operation ownership: delayed completions may only change their own UI. */
internal class CouncilActionOwner {
    private var generation = 0L
    fun replace(): Long = ++generation
    fun owns(token: Long): Boolean = token == generation
}

/** Keep the predecessor chain intact during fast consecutive skips. */
internal suspend fun awaitCouncilPredecessor(previous: Job?) {
    withContext(NonCancellable) { previous?.join() }
    currentCoroutineContext().ensureActive()
}
