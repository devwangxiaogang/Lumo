package com.yuguang.lumo.ui.translate

import com.yuguang.lumo.data.remote.AstEvent
import com.yuguang.lumo.data.remote.isRetryableAstError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * One explicitly started foreground session can own several non-overlapping sockets. Retiring
 * connections never read replacement audio; one bounded window covers each new handshake.
 */
internal class LiveConnection(
    private val window: LiveWindow,
    private val managed: Boolean,
    private val continuous: Boolean,
    private val elapsed: () -> Long,
    private val current: () -> Boolean,
    private val onBoundary: (retry: Int, renewing: Boolean) -> Unit,
    private val onAudio: (ByteArray) -> Unit,
    private val onEvent: (AstEvent) -> Unit,
    private val retryable: (Throwable) -> Boolean = ::isRetryableAstError,
    private val renewAfter: Long = LiveLimits.RENEW_AT_MS,
) {
    suspend fun run(connect: suspend (ReceiveChannel<ByteArray>, (AstEvent) -> Unit) -> Unit) {
        var retries = 0
        var renewals = 0
        var readyOnce = false
        while (current()) {
            val renewable = managed && LiveLimits.canRenew(continuous, elapsed(), renewals) &&
                elapsed() + renewAfter < LiveLimits.MAX_SESSION_MS - 5_000
            try {
                val transition = attempt(renewable, connect) { readyOnce = true }
                if (!transition || !current()) return
                renewals++
                delay(320) // the server must settle the old reservation before the replacement
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                if (!current()) return
                if (!retryable(failure) || !LiveLimits.canRetry(retries, readyOnce, elapsed(), managed, continuous)) {
                    throw failure
                }
                val pause = LiveLimits.retryDelay(retries) ?: throw failure
                retries++
                window.rotate()
                onBoundary(retries, false)
                delay(pause)
            }
        }
    }

    private suspend fun attempt(
        renewable: Boolean,
        connect: suspend (ReceiveChannel<ByteArray>, (AstEvent) -> Unit) -> Unit,
        markReady: () -> Unit,
    ): Boolean = coroutineScope {
        val stream = window.frames
        val events = Channel<AstEvent>(128)
        var renewing = false
        val receiver = launch(Dispatchers.IO) {
            try {
                connect(stream) { event ->
                    if (current()) {
                        if (event is AstEvent.Audio) onAudio(event.pcm)
                        else if (!events.trySend(event).isSuccess && isActive) error("Caption consumer unavailable")
                    }
                }
            } catch (failure: Exception) {
                if (isActive) events.close(failure)
            } finally {
                events.close()
            }
        }
        val rollover = if (!renewable) null else launch {
            delay(renewAfter)
            if (current() && receiver.isActive) {
                renewing = true
                window.rotate(finish = true)
                // Only the old handle sees EOF. Wait for its final captions, bounded to keep the
                // pre-roll useful. A stuck server can never hold the microphone indefinitely.
                delay(1_150)
                receiver.cancel()
            }
        }
        try {
            for (event in events) {
                if (!current()) break
                if (event == AstEvent.Started) markReady()
                onEvent(event)
            }
            if (renewing && current()) onBoundary(0, true)
            renewing
        } finally {
            rollover?.cancel()
            receiver.cancel()
            events.cancel()
        }
    }
}
