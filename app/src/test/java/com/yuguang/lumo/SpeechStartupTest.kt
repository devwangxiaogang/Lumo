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
        val long = ShortSpeechBuffer("读".repeat(61)) { writes.add(it.size) }
        long.write(ByteArray(30))
        assertEquals(listOf(30), writes)
        val short = ShortSpeechBuffer("读".repeat(60)) { writes.add(it.size) }
        short.write(ByteArray(576000))
        assertEquals(listOf(30), writes)
        short.write(ByteArray(12))
        short.write(ByteArray(8))
        short.flush()
        assertEquals(listOf(30, 576000, 12, 8), writes)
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
}
