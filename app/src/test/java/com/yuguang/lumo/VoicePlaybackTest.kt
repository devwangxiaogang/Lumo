package com.yuguang.lumo

import com.yuguang.lumo.data.PcmBufferPolicy
import com.yuguang.lumo.ui.voice.MicrophoneTurn
import com.yuguang.lumo.ui.voice.VoiceInputFilter
import com.yuguang.lumo.ui.voice.VoicePlayback
import com.yuguang.lumo.ui.voice.microphoneSources
import com.yuguang.lumo.ui.voice.rmsPcm16
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class VoicePlaybackTest {
    @Test fun inputAlternativesRetainRecognitionAndMicFallback() {
        assertEquals(listOf(9, 6, 1), microphoneSources(true))
        assertEquals(listOf(6, 1), microphoneSources(false))
    }

    @Test fun realtimePlaysASingleShortWordWithoutWaitingForHalfASecond() {
        val policy = PcmBufferPolicy(24_000, 12_000, realtime = true)
        assertEquals(8640, policy.targetFrames)
        assertFalse(policy.ready(0, 0, true))
        assertFalse(policy.ready(8192, 0, false))
        assertTrue(policy.ready(8192, 0, true))
        assertTrue(policy.ready(8640, 0, false))
        assertTrue(policy.ready(9600, 0, false)) // 400 ms, the short answer on the Find X7
        assertTrue(policy.ready(480, 0, true))
        assertFalse(policy.ready(480, 480, true))
        val legacy = PcmBufferPolicy(24_000, 6000, legacyFullPrime = true, realtime = true)
        assertEquals(6000, legacy.targetFrames)
        assertEquals(20400, PcmBufferPolicy(24_000, 33_600).targetFrames)
    }

    @Test fun endOfInputPreservesEveryFrameUntilThePlayerDrains() = runBlocking {
        val output = mutableListOf<Byte>()
        val drained = CompletableDeferred<Boolean>()
        val player = VoicePlayback(this, { queue ->
            for (packet in queue) output.addAll(packet.toList())
        }) { drained.complete(it) }
        player.write(byteArrayOf(1, 2))
        player.write(byteArrayOf(3, 4))
        player.finish()
        player.finish()
        assertTrue(player.playing)
        assertTrue(withTimeout(3000) { drained.await() })
        assertFalse(player.playing)
        assertEquals(listOf<Byte>(1, 2, 3, 4), output)
    }

    @Test fun interruptReleasesPreviousPlayerBeforeStartingTheNext() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val released = CompletableDeferred<Unit>()
        val done = CompletableDeferred<Boolean>()
        val results = mutableListOf<Boolean>()
        val player = VoicePlayback(this, { queue ->
            if (queue.receive()[0] == 1.toByte()) {
                try {
                    started.complete(Unit)
                    awaitCancellation()
                } finally {
                    released.complete(Unit)
                }
            } else {
                check(released.isCompleted)
            }
        }) { results.add(it); done.complete(it) }
        player.write(byteArrayOf(1, 0))
        withTimeout(3000) { started.await() }
        player.cancel()
        player.write(byteArrayOf(2, 0))
        player.finish()
        assertTrue(withTimeout(3000) { done.await() })
        assertEquals(listOf(true), results)
    }

    @Test fun earlyAudioCannotEscapeAnOpenOrCancelledMicrophone() = runBlocking {
        val output = mutableListOf<Byte>()
        val drained = CompletableDeferred<Boolean>()
        val player = VoicePlayback(this, { queue ->
            for (packet in queue) output.addAll(packet.toList())
        }) { drained.complete(it) }
        player.hold()
        player.write(byteArrayOf(1, 0))
        player.finish()
        kotlinx.coroutines.yield()
        assertFalse(drained.isCompleted)
        player.cancel()
        player.hold()
        player.write(byteArrayOf(2, 0))
        player.finish()
        kotlinx.coroutines.yield()
        assertFalse(drained.isCompleted)
        player.unhold()
        assertTrue(withTimeout(3000) { drained.await() })
        assertEquals(listOf<Byte>(2, 0), output)
    }

    @Test fun brokenOutputDoesNotReplayTailOrPoisonTheNextReply() = runBlocking {
        val failed = CompletableDeferred<Unit>()
        val recovered = CompletableDeferred<Unit>()
        val player = VoicePlayback(this, { queue ->
            check(queue.receive()[0] != 1.toByte())
        }) { if (it) recovered.complete(Unit) else failed.complete(Unit) }
        player.write(byteArrayOf(1, 0))
        withTimeout(3000) { failed.await() }
        player.write(byteArrayOf(2, 0))
        assertFalse(player.playing)
        player.cancel()
        player.write(byteArrayOf(3, 0))
        player.finish()
        withTimeout(3000) { recovered.await() }
    }

    @Test fun filterKeepsPcm16SilenceAndLimitsLoudSamplesWithoutLosingSpeech() {
        val filter = VoiceInputFilter()
        val silence = ByteArray(MicrophoneTurn.FRAME_BYTES)
        repeat(12) { filter.apply(silence) }
        assertEquals(0, rmsPcm16(silence))
        val tone = ByteBuffer.allocate(silence.size).order(ByteOrder.LITTLE_ENDIAN)
        repeat(silence.size / 2) { tone.putShort((32767 * sin(it * Math.PI / 8)).toInt().toShort()) }
        filter.apply(tone.array())
        assertTrue(rmsPcm16(tone.array()) > 500)
        tone.rewind()
        while (tone.hasRemaining()) assertTrue(abs(tone.short.toInt()) <= 29000)
    }

    @Test fun lowFrequencyOffsetDecaysAndAnotherPressStartsClean() {
        val filter = VoiceInputFilter()
        val offset = ByteArray(640) { if (it % 2 == 0) 0 else 16 }
        val first = offset.copyOf().also(filter::apply)
        val settled = offset.copyOf().also(filter::apply)
        assertTrue(rmsPcm16(first) > rmsPcm16(settled))
        assertEquals(0, rmsPcm16(settled))
        assertArrayEquals(first, offset.copyOf().also(VoiceInputFilter()::apply))
    }

    @Test fun quietSpeechGetsMoreHeadroomThanTheRoomAndSuddenPeaksStayBounded() {
        val filter = VoiceInputFilter()
        fun tone(peak: Int): ByteArray {
            val bytes = ByteBuffer.allocate(640).order(ByteOrder.LITTLE_ENDIAN)
            repeat(320) { bytes.putShort((peak * sin(it * Math.PI / 8)).toInt().toShort()) }
            return bytes.array().also(filter::apply)
        }
        repeat(25) { tone(14) }
        val room = rmsPcm16(tone(14))
        repeat(3) { tone(130) }
        val speech = rmsPcm16(tone(130))
        assertTrue("background=$room", room in 1..100)
        assertTrue("speech=$speech", speech in 820..1800)
        val hot = ByteBuffer.wrap(tone(32767)).order(ByteOrder.LITTLE_ENDIAN)
        while (hot.hasRemaining()) assertTrue(abs(hot.short.toInt()) <= 27001)
    }
}
