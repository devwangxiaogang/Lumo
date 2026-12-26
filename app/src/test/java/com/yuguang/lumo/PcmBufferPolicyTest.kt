package com.yuguang.lumo

import com.yuguang.lumo.data.PcmBufferPolicy
import org.junit.Assert.*
import org.junit.Test

class PcmBufferPolicyTest {
    @Test fun initialBufferWaitsForAudioAndThenStarts() {
        val p = PcmBufferPolicy(24000, 33600)
        assertEquals(20400, p.targetFrames)
        assertFalse(p.ready(0, 0, false))
        assertFalse(p.ready(20000, 0, false))
        assertTrue(p.ready(20400, 0, false))
    }
    @Test fun underrunRaisesTargetWithBound() {
        val p = PcmBufferPolicy(24000, 33600)
        p.onUnderrun()
        assertEquals(24600, p.targetFrames)
        repeat(10) { p.onUnderrun() }
        assertEquals(28800, p.targetFrames)
        assertFalse(p.ready(27000, 0, false))
        assertTrue(p.ready(28800, 0, false))
    }
    @Test fun shortFinalAudioStartsButEmptyNeverStarts() {
        val p = PcmBufferPolicy(24000, 33600)
        assertFalse(p.ready(2400, 0, false))
        assertTrue(p.ready(2400, 0, true))
        assertFalse(p.ready(0, 0, true))
        assertFalse(p.ready(2400, 2400, true))
    }
    @Test fun drainDeadlineUsesUnplayedFrames() {
        val p = PcmBufferPolicy(24000, 33600)
        assertEquals(12000L, p.pending(20000, 8000))
        assertEquals(3000L, p.drainTimeoutMs(20000, 8000))
        assertEquals(0L, p.pending(1000, 2000))
        assertEquals(6000L, p.drainTimeoutMs(1000000, 0))
    }
    @Test fun targetRespectsSmallHardwareBufferAndLegacyFullPrime() {
        assertEquals(8000, PcmBufferPolicy(24000, 8000).targetFrames)
        val old = PcmBufferPolicy(24000, 33600, legacyFullPrime = true)
        assertEquals(33600, old.targetFrames)
        assertFalse(old.ready(33000,0,false))
        assertTrue(old.ready(33600,0,false))
    }
}
