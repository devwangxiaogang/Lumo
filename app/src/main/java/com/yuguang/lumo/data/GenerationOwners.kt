package com.yuguang.lumo.data

import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** The ownership map is also the UI signal. Never notify a collector under a job-map lock. */
internal class GenerationOwners {
    private val current = MutableStateFlow<Map<Long, Job>>(emptyMap())

    fun isBusy(id: Long): Boolean = current.value[id]?.isCompleted == false
    fun ids(): Set<Long> = current.value.keys.toSet()
    fun observe(id: Long): Flow<Boolean> = current.map { id in it }.distinctUntilChanged()
    fun cancel(id: Long) { current.value[id]?.cancel() }

    /** Lazy jobs and cancelling jobs still own the conversation until cleanup completes. */
    fun claim(id: Long, next: Job): Boolean {
        while (true) {
            val snapshot = current.value
            if (snapshot[id]?.isCompleted == false) return false
            if (current.compareAndSet(snapshot, snapshot + (id to next))) return true
        }
    }

    fun release(id: Long, owner: Job) {
        while (true) {
            val snapshot = current.value
            if (snapshot[id] !== owner) return
            if (current.compareAndSet(snapshot, snapshot - id)) return
        }
    }
}
