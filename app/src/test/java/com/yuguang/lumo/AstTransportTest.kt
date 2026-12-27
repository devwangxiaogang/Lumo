package com.yuguang.lumo

import com.yuguang.lumo.data.remote.AstAudioPacer
import com.yuguang.lumo.data.remote.AstEvent
import com.yuguang.lumo.data.remote.AstExchange
import com.yuguang.lumo.data.remote.AstProblem
import com.yuguang.lumo.data.remote.AstResponse
import com.yuguang.lumo.data.remote.AstServerFailure
import com.yuguang.lumo.data.remote.AstTransportFailure
import com.yuguang.lumo.data.remote.AstWireCodec
import com.yuguang.lumo.data.remote.ImaAdpcmEncoder
import com.yuguang.lumo.data.remote.ProtoWriter
import com.yuguang.lumo.data.remote.SpeechConnectionTrace
import com.yuguang.lumo.data.remote.SpeechStage
import com.yuguang.lumo.data.remote.astCloseKind
import com.yuguang.lumo.data.remote.astFailureKind
import com.yuguang.lumo.data.remote.astProviderKind
import com.yuguang.lumo.data.remote.isRetryableAstError
import java.io.EOFException
import java.io.IOException
import java.net.BindException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Assert.*
import org.junit.Test

/** Deterministic wall-clock and socket doubles. No credentials, network, or microphone. */
class AstTransportTest {
    private val socket = TestSocket()
    private val trace = SpeechConnectionTrace()
    private var authorized = true
    private val exchange = AstExchange(
        { authorized }, { reason, code -> AstTransportFailure(reason, reason.name, code) }, trace.begin(1L),
    )

    private class TestSocket : WebSocket {
        var accepts = true
        var cancelled = false
        var closedWith = 0
        val sent = mutableListOf<ByteString>()
        override fun request(): Request = Request.Builder().url("https://ast.invalid/").build()
        override fun queueSize(): Long = 0
        override fun send(text: String) = error("No text send expected")
        override fun send(bytes: ByteString): Boolean {
            if (accepts) sent.add(bytes)
            return accepts
        }
        override fun close(code: Int, reason: String?): Boolean {
            closedWith = code
            return true
        }
        override fun cancel() { cancelled = true }
    }

    private class Clock {
        var now = 0L
        val pacer = AstAudioPacer({ now }, { now += it * 1_000_000 })
        suspend fun enqueue(bytes: Int = AstAudioPacer.CHUNK_BYTES): Long {
            pacer.awaitSlot(bytes)
            pacer.sent(bytes)
            return now
        }
    }

    private fun frame(id: Int, text: String = "") = ProtoWriter().apply {
        int32(2, id)
        if (text.isNotEmpty()) string(4, text)
    }.toByteArray().toByteString()

    private fun reply(code: Int) = Response.Builder()
        .code(code)
        .protocol(Protocol.HTTP_1_1)
        .request(socket.request())
        .message("test")
        .build()

    private suspend fun failed(): AstTransportFailure {
        val cause = runCatching { withTimeout(1_500L) { exchange.receive {} } }.exceptionOrNull()
        return cause as? AstTransportFailure ?: error("Expected an explicit transport failure, got $cause")
    }

    @Test fun networkClassificationDoesNotTreatProtocolOrAuthorizationAsConnectivity() {
        assertTrue(isRetryableAstError(EOFException()))
        assertTrue(isRetryableAstError(SocketException("connection reset")))
        assertTrue(isRetryableAstError(IOException("stream", EOFException())))
        assertTrue(isRetryableAstError(SocketTimeoutException()))
        assertTrue(isRetryableAstError(AstTransportFailure(AstProblem.OPEN_TIMEOUT, "test")))
        assertTrue(isRetryableAstError(AstTransportFailure(astProviderKind(45_000_081), "test")))
        assertFalse(isRetryableAstError(IllegalStateException("stale", EOFException())))
        assertFalse(isRetryableAstError(SSLHandshakeException("bad certificate").apply { initCause(EOFException()) }))
        assertFalse(isRetryableAstError(ProtocolException("malformed")))
        assertFalse(isRetryableAstError(BindException("port unavailable")))
        assertFalse(isRetryableAstError(IOException("45000081")))
        assertFalse(isRetryableAstError(CancellationException("paused")))
        assertFalse(isRetryableAstError(AstTransportFailure(AstProblem.END_TIMEOUT, "test")))
        for (status in listOf(400, 401, 403, 408, 429, 500, 503)) {
            assertFalse(astFailureKind(SocketTimeoutException(), status).retryable)
        }
        for (code in listOf(1000, 1002, 1003, 1008, 1009, 1011, 1013, 4001, 4429)) {
            assertFalse(astCloseKind(code).retryable)
        }
        for (code in listOf(1001, 1006, 1012)) assertTrue(astCloseKind(code).retryable)
    }

    @Test fun sustainedInputHasNoArtificialDelay() = runBlocking<Unit> {
        val c = Clock()
        repeat(100) { index ->
            val due = index * 80_000_000L
            c.now = due
            assertEquals(due, c.enqueue())
        }
    }

    @Test fun prerollIsPacedAndEverySlidingWindowFitsTheGatewayAllowance() = runBlocking<Unit> {
        val c = Clock()
        val times = List(130) { c.enqueue() }
        assertEquals(0L, times.first())
        assertTrue(times[19] in 1_000_000_000L..1_100_000_000L)
        for (end in times.indices) {
            if (end > 0) assertTrue(times[end] - times[end - 1] >= 53_000_000L)
            for (start in 0..end) {
                val duration = (end - start + 1) * 80_000_000L
                val elapsed = times[end] - times[start]
                assertTrue(duration <= elapsed + 1_760_000_000L)
            }
        }
        assertEquals(80_000_000L, times.last() - times[times.lastIndex - 1])
    }

    @Test fun longPauseDoesNotBankUnlimitedBurstCredit() = runBlocking<Unit> {
        val c = Clock()
        repeat(48) { c.enqueue() }
        c.now += 8_000_000_000L
        val resumed = c.now
        assertEquals(resumed, c.enqueue())
        val second = c.enqueue()
        assertTrue(second - resumed >= 53_000_000L)
        repeat(47) { c.enqueue() }
        assertTrue(c.now - resumed >= 49L * 80_000_000L - 1_760_000_000L)
    }

    @Test fun queueBackpressureIsBoundedAndStopsOnCancellation() = runBlocking<Unit> {
        val c = Clock()
        assertFalse(c.pacer.awaitWritable(2568, { 15_000L }) { false })
        assertEquals(3_000_000_000L, c.now)
        val time = c.now
        assertFalse(c.pacer.awaitWritable(2568, { 0 }) { true })
        assertEquals(time, c.now)
        assertTrue(c.pacer.awaitWritable(2568, { if (c.now - time < 30_000_000L) 15_000L else 0L }) { false })
        assertEquals(30_000_000L, c.now - time)
        val waiting = CompletableDeferred<Unit>()
        val stalled = AstAudioPacer({ 0L }, { waiting.complete(Unit); CompletableDeferred<Unit>().await() })
        val blocked = launch { stalled.awaitWritable(2568, { 999_999L }) { false } }
        withTimeout(1_500L) { waiting.await(); blocked.cancelAndJoin() }
        assertTrue(blocked.isCancelled)
    }

    @Test fun earlyClosingWakesBothHandshakeAndReceiverWithoutOnClosed() = runBlocking<Unit> {
        exchange.onClosing(socket, 1008, "untrusted")
        assertTrue(exchange.opened.isCompleted)
        val error = failed()
        assertFalse(isRetryableAstError(error))
        assertEquals(1008, error.code)
        assertEquals(1000, socket.closedWith)
        assertFalse(error.message.orEmpty().contains("untrusted"))
        exchange.onFailure(socket, EOFException(), null)
        assertEquals(SpeechStage.CLOSED, trace.last.value?.stage)
        assertEquals(1008, trace.last.value?.code)
    }

    @Test fun failedOpeningWithHttpStatusIsNotAnEofRetry() = runBlocking<Unit> {
        exchange.onFailure(socket, EOFException(), reply(429))
        assertTrue(exchange.opened.isCompleted)
        val error = failed()
        assertEquals(429, error.code)
        assertFalse(isRetryableAstError(error))
    }

    @Test fun rejectedWriteCannotMasqueradeAsSuccessfulFinish() = runBlocking<Unit> {
        exchange.onOpen(socket, reply(101))
        socket.accepts = false
        assertFalse(exchange.send(socket, frame(200)))
        assertFalse(exchange.send(socket, frame(102)))
        assertTrue(socket.sent.isEmpty())
        assertEquals(AstProblem.WRITE_REJECTED, failed().problem)
    }

    @Test fun validFinishOutranksSubsequentSocketCloseAndRejectedSend() = runBlocking<Unit> {
        exchange.onOpen(socket, reply(101))
        exchange.onMessage(socket, frame(150))
        exchange.onMessage(socket, frame(652, "source"))
        exchange.onMessage(socket, frame(655, "translation"))
        exchange.onMessage(socket, frame(152))
        exchange.onClosing(socket, 1000, "")
        assertFalse(exchange.send(socket, frame(200)))
        withTimeout(1_500L) {
            assertEquals(AstEvent.Started, exchange.receive {})
            assertEquals(AstEvent.SourceFinal("source"), exchange.receive {})
            assertEquals(AstEvent.TargetFinal("translation"), exchange.receive {})
            assertEquals(AstEvent.Finished, exchange.receive {})
        }
    }

    @Test fun closedWhileBusyDoesNotReplaceQueuedProviderFailure() = runBlocking<Unit> {
        exchange.onOpen(socket, reply(101))
        exchange.onMessage(socket, frame(652, "source"))
        val packet = ProtoWriter().apply {
            message(1) { int32(1, 45_000_081); string(2, "private vendor message") }
            int32(2, 153)
        }.toByteArray()
        exchange.onMessage(socket, packet.toByteString())
        exchange.onClosing(socket, 1008, "")
        assertEquals(AstEvent.SourceFinal("source"), exchange.receive {})
        val error = failed()
        assertEquals(45_000_081, error.code)
        assertTrue(isRetryableAstError(error))
        assertFalse(error.message.orEmpty().contains("private"))
        assertEquals(SpeechStage.UPSTREAM, trace.last.value?.stage)
    }

    @Test fun excessAudioDoesNotDisplaceFinalTextOrFinish() = runBlocking<Unit> {
        exchange.onOpen(socket, reply(101))
        val pcm = ProtoWriter().apply { int32(2, 352); bytes(3, ByteArray(8192)) }.toByteArray().toByteString()
        repeat(200) { exchange.onMessage(socket, pcm) }
        exchange.onMessage(socket, frame(655, "final"))
        exchange.onMessage(socket, frame(152))
        var drops = 0
        var bytes = 0
        var caption = ""
        withTimeout(1_500L) {
            while (true) {
                when (val item = exchange.receive { drops++ }) {
                    AstEvent.Finished -> break
                    is AstEvent.TargetFinal -> caption = item.text
                    is AstEvent.Audio -> bytes += item.pcm.size
                    else -> fail("Unexpected event")
                }
            }
        }
        assertEquals(1, drops)
        assertEquals(256 * 1024, bytes)
        assertEquals("final", caption)
    }

    @Test fun finalTextOverloadIsExplicitAndNeverRetried() = runBlocking<Unit> {
        exchange.onOpen(socket, reply(101))
        repeat(129) { exchange.onMessage(socket, frame(652, "committed")) }
        assertTrue(socket.cancelled)
        repeat(128) { assertEquals(AstEvent.SourceFinal("committed"), exchange.receive {}) }
        val error = failed()
        assertEquals(AstProblem.CONGESTED, error.problem)
        assertFalse(isRetryableAstError(error))
    }

    @Test fun staleAuthorizationIsNotRetriedEvenWhenSocketReportsReset() = runBlocking<Unit> {
        exchange.onOpen(socket, reply(101))
        authorized = false
        exchange.onFailure(socket, SocketException("reset"), null)
        assertEquals(AstProblem.STALE, failed().problem)
    }

    @Test fun malformedOrTruncatedInputIsAProtocolErrorAndNeverARetry() = runBlocking<Unit> {
        exchange.onOpen(socket, reply(101))
        val good = frame(655, "final").toByteArray()
        exchange.onMessage(socket, good.copyOf(good.size - 1).toByteString())
        assertEquals(AstProblem.PROTOCOL, failed().problem)
        assertTrue(runCatching { AstResponse.decode(byteArrayOf(16, 0x80.toByte())) }.isFailure)
        assertTrue(runCatching { AstResponse.decode(byteArrayOf(16, -32, 2, 26, 1, 0)) }.isFailure)
        assertNull(AstResponse.decode(frame(652).toByteArray()))
        assertNull(AstResponse.decode(frame(999).toByteArray()))
        val denied = ProtoWriter().apply { message(1) { int32(1, 45_000_099) }; int32(2, 153) }.toByteArray()
        val failure = runCatching { AstResponse.decode(denied) }.exceptionOrNull()
        assertTrue(failure is AstServerFailure)
        assertFalse(astProviderKind((failure as AstServerFailure).code).retryable)
    }

    @Test fun compactAdpcmMatchesGatewayVectorAndNegotiatesStrictly() = runBlocking<Unit> {
        val samples = shortArrayOf(0, 1000, 4000, 12000, 20000, 15000, -5000, -18000, -2000, 500)
        val pcm = ByteArray(samples.size * 2).also { b ->
            samples.forEachIndexed { i, v -> b[i * 2] = v.toByte(); b[i * 2 + 1] = (v.toInt() shr 8).toByte() }
        }
        val encoder = ImaAdpcmEncoder()
        val block = encoder.encodeBlock(pcm)
        val want = byteArrayOf(
            0x00, 0x00, 0x00, 0x01, 0x77, 0x77, 0xf7.toByte(), 0x9f.toByte(), 0x07,
        )
        assertArrayEquals(want, block)
        assertEquals(63, encoder.stepIndex)
        assertEquals(pcm.size, AstWireCodec.decodeBlock(block).size)
        val frame80ms = ImaAdpcmEncoder().encodeAudioFrame(ByteArray(2_560))
        assertEquals(645, frame80ms.size)
        assertEquals(AstWireCodec.OP_AUDIO, frame80ms[0])
        assertArrayEquals(byteArrayOf(AstWireCodec.OP_MUTE, 0), AstWireCodec.muteFrame(true))
        assertArrayEquals(byteArrayOf(AstWireCodec.OP_MUTE, 1), AstWireCodec.muteFrame(false))

        // Unnegotiated compact TTS frame must fail closed as a protocol error.
        exchange.onOpen(socket, reply(101))
        val compactTts = byteArrayOf(AstWireCodec.OP_TTS) + block
        exchange.onMessage(socket, compactTts.toByteString())
        assertEquals(AstProblem.PROTOCOL, failed().problem)

        // Negotiated managed session decodes compact TTS transparently into PCM16.
        val compactExchange = AstExchange(
            { true }, { reason, code -> AstTransportFailure(reason, reason.name, code) }, trace.begin(2L),
            managed = true,
        )
        val negotiatedReply = reply(101).newBuilder()
            .header(AstWireCodec.HEADER, AstWireCodec.ADPCM_V1)
            .build()
        compactExchange.onOpen(socket, negotiatedReply)
        assertTrue(compactExchange.compactWire.get())
        compactExchange.onMessage(socket, compactTts.toByteString())
        val event = withTimeout(1_500L) { compactExchange.receive {} }
        assertTrue(event is AstEvent.Audio && event.pcm.size == pcm.size)
    }
}
