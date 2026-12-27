package com.yuguang.lumo.data.remote

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/**
 * Each interpretation owns a single bounded response queue. Reserve room for final text even
 * if audio production outpaces playback. Neither a slow consumer nor a callback blocks OkHttp.
 */
internal class AstExchange(
    private val current: () -> Boolean,
    private val failure: (AstProblem, Int?) -> AstTransportFailure,
    private val trace: SpeechConnectionTrace.Attempt?,
    private val managed: Boolean = false,
) : WebSocketListener() {
    val opened = CompletableDeferred<Unit>()
    val compactWire = AtomicBoolean(false)
    val didOpen = AtomicBoolean(false)
    private val queue = Channel<AstEvent>(CAPACITY)
    private val terminated = AtomicBoolean(false)
    private val count = AtomicInteger()
    private val audioSize = AtomicInteger()
    private val dropped = AtomicBoolean(false)
    val closed: Boolean get() = terminated.get()

    override fun onOpen(webSocket: WebSocket, response: Response) {
        didOpen.set(true)
        if (!current()) {
            stale(webSocket)
        } else if (!closed) {
            compactWire.set(managed && response.header(AstWireCodec.HEADER) == AstWireCodec.ADPCM_V1)
            trace?.mark(SpeechStage.OPEN)
            opened.complete(Unit)
        }
    }

    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
        if (closed) return
        if (!current()) return stale(webSocket)
        val event = try {
            require(bytes.size in 1..AstResponse.MAX_BYTES)
            val raw = bytes.toByteArray()
            if (compactWire.get() && raw[0] == AstWireCodec.OP_TTS) {
                AstEvent.Audio(AstWireCodec.decodeTtsFrame(raw))
            } else {
                AstResponse.decode(raw) ?: return
            }
        } catch (rejected: AstServerFailure) {
            fail(astProviderKind(rejected.code), SpeechStage.UPSTREAM, rejected.code)
            return
        } catch (_: Exception) {
            fail(AstProblem.PROTOCOL, SpeechStage.UPSTREAM)
            return
        }
        if (event == AstEvent.Finished) {
            // Finish is a terminal marker, not an ordinary queue slot. Closing the channel
            // preserves earlier accepted captions; the later WebSocket close cannot replace it.
            if (terminated.compareAndSet(false, true)) queue.close()
            return
        }

        val size = if (event is AstEvent.Audio) event.pcm.size else 0
        if (size > 0 && (count.get() >= AUDIO_SLOTS || audioSize.get() + size > MAX_QUEUED_PCM)) {
            dropped.set(true)
            return
        }
        if (count.get() >= INTERIM_SLOTS &&
            (event is AstEvent.SourcePartial || event is AstEvent.TargetPartial || event == AstEvent.Quiet)
        ) return
        count.incrementAndGet()
        if (size > 0) audioSize.addAndGet(size)
        if (queue.trySend(event).isFailure) {
            count.decrementAndGet()
            if (size > 0) audioSize.addAndGet(-size)
            if (fail(AstProblem.CONGESTED, SpeechStage.NETWORK)) webSocket.cancel()
        }
    }

    override fun onMessage(webSocket: WebSocket, text: String) {
        fail(AstProblem.PROTOCOL, SpeechStage.UPSTREAM)
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        // A peer may never complete the closing handshake. Wake both waiters immediately.
        fail(astCloseKind(code), SpeechStage.CLOSED, code)
        webSocket.close(1000, null)
    }

    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
        fail(astCloseKind(code), SpeechStage.CLOSED, code)
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        if (current()) fail(astFailureKind(t, response?.code), SpeechStage.NETWORK, response?.code)
        else fail(AstProblem.STALE, SpeechStage.STOPPED)
    }

    fun stale(socket: WebSocket) {
        fail(AstProblem.STALE, SpeechStage.STOPPED)
        socket.cancel()
    }

    fun fail(problem: AstProblem, stage: SpeechStage, code: Int? = null): Boolean {
        if (!terminated.compareAndSet(false, true)) return false
        trace?.mark(stage, code)
        val error = failure(problem, code)
        opened.completeExceptionally(error)
        queue.close(error)
        return true
    }

    suspend fun receive(onAudioDropped: () -> Unit): AstEvent {
        currentCoroutineContext().ensureActive()
        val result = queue.receiveCatching()
        if (dropped.getAndSet(false)) onAudioDropped()
        result.exceptionOrNull()?.let { throw it }
        val event = result.getOrNull() ?: return AstEvent.Finished
        count.decrementAndGet()
        if (event is AstEvent.Audio) audioSize.addAndGet(-event.pcm.size)
        return event
    }

    /** A rejected write is never a successful end-of-audio. Preserve an earlier server error. */
    fun send(socket: WebSocket, payload: ByteString): Boolean {
        if (closed) return false
        if (!current()) {
            stale(socket)
            return false
        }
        val accepted = try {
            socket.send(payload)
        } catch (error: IOException) {
            fail(astFailureKind(error, null), SpeechStage.NETWORK)
            return false
        }
        if (!accepted) fail(AstProblem.WRITE_REJECTED, SpeechStage.NETWORK)
        return accepted
    }

    fun release(socket: WebSocket, graceful: Boolean) {
        terminated.set(true)
        opened.cancel()
        queue.cancel()
        trace?.mark(SpeechStage.STOPPED)
        if (!graceful || !socket.close(1000, null)) socket.cancel()
    }

    private companion object {
        const val CAPACITY = 128
        const val AUDIO_SLOTS = 80
        const val INTERIM_SLOTS = 100
        const val MAX_QUEUED_PCM = 256 * 1024
    }
}
