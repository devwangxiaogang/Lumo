package com.yuguang.lumo.data.remote

import java.io.EOFException
import java.io.IOException
import java.net.BindException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.UnknownServiceException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/** Only evidence of a transient transport problem may prompt the UI to consider a new session. */
internal enum class AstProblem(val retryable: Boolean = false) {
    DISCONNECTED(true), OPEN_TIMEOUT(true), INPUT_TIMEOUT(true),
    REJECTED, PROTOCOL, UPSTREAM, WRITE_REJECTED, CONGESTED, RESULT_TIMEOUT, END_TIMEOUT, STALE,
}

internal class AstTransportFailure(
    val problem: AstProblem,
    message: String,
    val code: Int? = null,
) : IllegalStateException(message)

internal fun isRetryableAstError(error: Throwable): Boolean = when (error) {
    is AstTransportFailure -> error.problem.retryable
    else -> isAstNetworkLoss(error)
}

/** No inference from translated server messages or exception text. Never unwrap a policy failure. */
private fun isAstNetworkLoss(error: Throwable): Boolean {
    if (error !is IOException) return false
    var transport = false
    var cause: Throwable? = error
    repeat(12) {
        when (cause) {
            null -> return transport
            is SSLException, is ProtocolException, is UnknownServiceException,
            is BindException, is CertificateException, is SecurityException,
            is IllegalArgumentException, is IllegalStateException -> return false
            is SocketException, is SocketTimeoutException, is EOFException, is UnknownHostException -> transport = true
        }
        cause = cause?.cause
    }
    return false
}

internal fun astFailureKind(error: Throwable, httpStatus: Int?): AstProblem = when {
    httpStatus != null -> AstProblem.REJECTED
    isAstNetworkLoss(error) -> AstProblem.DISCONNECTED
    else -> AstProblem.PROTOCOL
}

internal fun astCloseKind(code: Int): AstProblem = when (code) {
    1001, 1006, 1012 -> AstProblem.DISCONNECTED
    else -> AstProblem.REJECTED
}

internal fun astProviderKind(code: Int?): AstProblem =
    if (code == 45_000_081) AstProblem.INPUT_TIMEOUT else AstProblem.UPSTREAM

/**
 * One pacer per open session. The gateway admits 32,000 PCM bytes/s plus a 64,000-byte burst.
 * Count elapsed wall time, not time spent blocked: a stalled socket never earns an unlimited burst.
 * Catch-up is gently bounded at 1.5x so a cold TCP socket never triggers burst packet loss,
 * then real-time once the 1.76 s headroom is exhausted.
 */
internal class AstAudioPacer(
    private val now: () -> Long = System::nanoTime,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    private var audioEnd: Long? = null
    private var earliest: Long? = null

    suspend fun awaitSlot(pcmBytes: Int) {
        require(pcmBytes in 2..CHUNK_BYTES && pcmBytes % 2 == 0)
        val duration = pcmBytes * NANOS_PER_BYTE
        while (true) {
            currentCoroutineContext().ensureActive()
            val time = now()
            val spacing = earliest?.minus(time) ?: 0L
            val ahead = audioEnd?.let { it - time + duration - MAX_AHEAD_NS } ?: 0L
            val wait = maxOf(spacing, ahead)
            if (wait <= 0L) break
            sleep((wait + NANOS_PER_MS - 1L) / NANOS_PER_MS)
        }
    }

    /** Update only after a successful enqueue, using the actual time after any backpressure. */
    fun sent(pcmBytes: Int) {
        val time = now()
        val duration = pcmBytes * NANOS_PER_BYTE
        val debt = audioEnd?.minus(time)?.coerceAtLeast(0L) ?: 0L
        audioEnd = time + debt + duration
        earliest = time + (duration * 2L + 2L) / 3L
    }

    /** Do not let OkHttp's much larger generic WebSocket buffer hide a stalled connection. */
    suspend fun awaitWritable(
        wireBytes: Int,
        queueBytes: () -> Long,
        closed: () -> Boolean,
    ): Boolean {
        val started = now()
        while (true) {
            currentCoroutineContext().ensureActive()
            if (closed()) return false
            if (queueBytes() <= QUEUE_BYTES - wireBytes) return true
            if (now() - started >= QUEUE_TIMEOUT_NS) return false
            sleep(10)
        }
    }

    companion object {
        const val CHUNK_BYTES = 2_560
        const val QUEUE_BYTES = 16_384L
        private const val NANOS_PER_BYTE = 31_250L
        private const val NANOS_PER_MS = 1_000_000L
        private const val MAX_AHEAD_NS = 1_760L * NANOS_PER_MS
        private const val QUEUE_TIMEOUT_NS = 3_000L * NANOS_PER_MS
    }
}
