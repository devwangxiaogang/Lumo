package com.yuguang.lumo

import com.yuguang.lumo.data.ShortSpeechBuffer
import com.yuguang.lumo.data.remote.SpeechConnectionTrace
import com.yuguang.lumo.data.remote.SpeechStage
import org.junit.Assert.*
import org.junit.Test

class SpeechStartupTest {
    @Test fun shortSentenceWaitsForSuccessAndPreservesOddChunkBoundaries() {
        val writes = mutableListOf<ByteArray>()
        val buffer = ShortSpeechBuffer("你好") { writes.add(it) }
        buffer.write(byteArrayOf(1, 2, 3))
        buffer.write(byteArrayOf(4))
        assertTrue(writes.isEmpty())
        buffer.flush()
        buffer.flush()
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), writes.single())
    }

    @Test fun longTextStreamsAndShortOverflowStreamsWithoutLosingAudio() {
        val writes = mutableListOf<Int>()
        val long = ShortSpeechBuffer("读".repeat(ShortSpeechBuffer.MAX_CODE_POINTS + 1)) { writes.add(it.size) }
        long.write(ByteArray(30))
        assertEquals(listOf(30), writes)
        val short = ShortSpeechBuffer("读".repeat(ShortSpeechBuffer.MAX_CODE_POINTS)) { writes.add(it.size) }
        short.write(ByteArray(ShortSpeechBuffer.MAX_BYTES))
        assertEquals(listOf(30), writes)
        short.write(ByteArray(12))
        short.write(ByteArray(8))
        short.flush()
        assertEquals(listOf(30, ShortSpeechBuffer.MAX_BYTES, 12, 8), writes)
    }

    @Test fun queuedUpstreamErrorSurvivesSocketCloseAndOldCallbacksCannotReplaceNewTrace() {
        val trace = SpeechConnectionTrace()
        val first = trace.begin(2)
        first.mark(SpeechStage.OPEN)
        first.mark(SpeechStage.CLOSED, 1008)
        first.mark(SpeechStage.UPSTREAM, 45000001)
        first.mark(SpeechStage.STOPPED)
        assertEquals(SpeechStage.OPEN, trace.last.value?.reached)
        assertEquals(45000001, trace.last.value?.code)
        val second = trace.begin(3)
        second.mark(SpeechStage.READY)
        first.mark(SpeechStage.UPSTREAM, 1234)
        second.mark(SpeechStage.NETWORK, -1)
        assertEquals(3L, trace.last.value?.revision)
        assertEquals(SpeechStage.READY, trace.last.value?.reached)
        assertNull(trace.last.value?.code)
    }
    @Test fun completeClipIsConsumedOnceAndOverflowStaysStreaming() {
        val writes = mutableListOf<Int>()
        val clip = ShortSpeechBuffer("Hello") { writes.add(it.size) }
        clip.write(byteArrayOf(1, 2))
        clip.write(byteArrayOf(3, 4))
        check(clip.takeComplete()!!.contentEquals(byteArrayOf(1, 2, 3, 4)))
        clip.flush()
        check(writes.isEmpty())
        val overflow = ShortSpeechBuffer("Hello") { writes.add(it.size) }
        overflow.write(ByteArray(ShortSpeechBuffer.MAX_BYTES))
        overflow.write(ByteArray(2))
        check(overflow.takeComplete() == null && writes == listOf(ShortSpeechBuffer.MAX_BYTES, 2))
    }
}
