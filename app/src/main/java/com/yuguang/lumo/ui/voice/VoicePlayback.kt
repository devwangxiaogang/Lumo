package com.yuguang.lumo.ui.voice

import com.yuguang.lumo.data.BufferedPcmPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Public operations and completion are on the UI thread. Only the consumer touches AudioTrack. */
internal class VoicePlayback(
    private val scope: CoroutineScope,
    private val consume: suspend (ReceiveChannel<ByteArray>) -> Unit = ::playVoice,
    private val onDrained: (Boolean) -> Unit,
) {
    private val slot = Mutex()
    private var input: Channel<ByteArray>? = null
    private var worker: Job? = null
    private var failed = false
    private var ready: CompletableDeferred<Unit>? = null
    val playing get() = worker != null

    /** Don't send an early full-duplex answer back into the same open microphone. */
    fun hold() {
        ready = CompletableDeferred()
    }

    fun unhold() {
        ready?.complete(Unit)
        ready = null
    }

    fun write(pcm: ByteArray) {
        if (failed || pcm.isEmpty()) return
        val queue = input ?: start()
        if (!queue.trySend(pcm).isSuccess) {
            // Do not grow an unbounded backlog or play a truncated answer as if it were complete.
            cancel()
            failed = true
            onDrained(false)
        }
    }

    /** End of input is different from interruption. Drain the last frames before changing the UI. */
    fun finish() {
        input?.close()
    }

    fun cancel() {
        ready?.cancel()
        ready = null
        worker?.cancel()
        worker = null
        input?.cancel()
        input = null
        failed = false
    }

    private fun start(): Channel<ByteArray> {
        val queue = Channel<ByteArray>(capacity = 64)
        val gate = ready
        input = queue
        worker = scope.launch {
            val success = try {
                gate?.await()
                withContext(Dispatchers.IO) {
                    slot.withLock { consume(queue) }
                }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            } finally {
                queue.cancel()
            }
            if (input === queue) {
                input = null
                worker = null
                failed = !success
                onDrained(success)
            }
        }
        return queue
    }
}

private suspend fun playVoice(queue: ReceiveChannel<ByteArray>) {
    val player = BufferedPcmPlayer(sampleRate = 24_000, realtime = true)
    try {
        for (frame in queue) runInterruptible { player.write(frame) }
        player.finish()
    } finally {
        player.release()
    }
}
