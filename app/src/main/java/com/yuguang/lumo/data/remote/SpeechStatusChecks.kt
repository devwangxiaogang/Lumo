package com.yuguang.lumo.data.remote

import com.yuguang.lumo.domain.model.GatewayConfig
import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Only a status GET may be shared, never audio or synthesis requests. The short critical
 * sections publish a single result (including failure) for one exact gateway generation.
 * No network work runs under the lock. The last waiter owns cancellation of the GET.
 */
internal class SpeechStatusChecks(
    private val isCurrent: (GatewayConfig) -> Boolean,
    private val fetch: suspend (GatewayConfig, Boolean) -> ManagedSpeechStatus,
    private val now: () -> Long = System::nanoTime,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val warmWaitMs: Long = WARM_TIMEOUT_MS,
) {
    private class Check(val config: GatewayConfig, val warm: Boolean) {
        lateinit var task: Deferred<ManagedSpeechStatus>
        var waiters = 0
    }

    private val lock = Any()
    // The first waiter is often a short-lived preview. Its cancellation must not cancel
    // a second user who is already waiting to start playback.
    private val workers = CoroutineScope(SupervisorJob() + dispatcher)
    private var pending: Check? = null
    val checking = MutableStateFlow(false)
    val failedRevision = MutableStateFlow<Long?>(null)
    val snapshot = MutableStateFlow<ManagedSpeechSnapshot?>(null)

    /** A null TTL requests an explicit refresh. It can join a live GET but never reads cache. */
    suspend fun status(config: GatewayConfig, ttlNanos: Long?, warm: Boolean): ManagedSpeechStatus {
        currentCoroutineContext().ensureActive()
        var replaced: Check? = null
        val check = synchronized(lock) {
            ensureCurrent(config)
            val inProgress = pending
            val request = if (inProgress != null && inProgress.config == config) {
                inProgress
            } else {
                if (ttlNanos != null) snapshot.value?.fresh(config, now(), ttlNanos)?.let { return it }
                replaced = inProgress
                val created = Check(config, warm)
                created.task = workers.async(start = CoroutineStart.LAZY) { refresh(created) }
                pending = created
                checking.value = true
                created
            }
            request.waiters++
            request
        }
        replaced?.task?.cancel()
        try {
            val result = if (warm && !check.warm) {
                // The foreground GET keeps its own timeout, but a joining warm-up must not
                // inherit the longer wait or invalidate another user's still-running request.
                withTimeoutOrNull(warmWaitMs) { check.task.await() }
                    ?: throw SocketTimeoutException("Speech status warm-up timed out")
            } else {
                check.task.await()
            }
            currentCoroutineContext().ensureActive()
            ensureCurrent(config)
            return result
        } finally {
            val abandon = synchronized(lock) {
                check.waiters--
                if (pending === check && check.waiters == 0) {
                    pending = null
                    checking.value = false
                    true
                } else false
            }
            if (abandon) check.task.cancel()
        }
    }

    private suspend fun refresh(check: Check): ManagedSpeechStatus {
        val config = check.config
        try {
            ensureCurrent(config)
            val status = fetch(config, check.warm)
            currentCoroutineContext().ensureActive()
            synchronized(lock) {
                ensureCurrent(config)
                if (pending !== check) throw CancellationException("Speech status check replaced")
                snapshot.value = ManagedSpeechSnapshot(config, status, now())
                failedRevision.value = null
                pending = null
                checking.value = false
            }
            return status
        } catch (failure: Throwable) {
            synchronized(lock) {
                if (pending === check) {
                    if (failure !is CancellationException && isCurrent(config)) {
                        snapshot.value = null
                        failedRevision.value = config.revision
                    }
                    pending = null
                    checking.value = false
                }
            }
            throw failure
        }
    }

    private fun ensureCurrent(config: GatewayConfig) {
        if (!isCurrent(config)) throw CancellationException("Speech gateway changed")
    }

    companion object { const val WARM_TIMEOUT_MS = 5_000L }
}
