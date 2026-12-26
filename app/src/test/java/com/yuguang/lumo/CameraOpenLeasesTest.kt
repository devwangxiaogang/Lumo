package com.yuguang.lumo

import com.yuguang.lumo.ui.camera.CameraOpenLeases
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraOpenLeasesTest {
    @Test
    fun samePendingOpenIsDeduplicatedAndLensReversalDropsOldCallbacks() {
        val leases = CameraOpenLeases<Any>()
        val surface = Any()
        val oldBack = leases.start(surface, false)
        assertTrue(leases.matches(surface, false))
        assertFalse(leases.matches(surface, true))
        val front = leases.start(surface, true)
        val newBack = leases.start(surface, false)
        assertFalse(leases.owns(oldBack))
        assertFalse(leases.owns(front))
        assertTrue(leases.owns(newBack))
    }

    @Test
    fun pauseOrDestroyRejectsLateSessionAndResumeGetsFreshLease() {
        val leases = CameraOpenLeases<Any>()
        val surface = Any()
        val first = leases.start(surface, true)
        leases.clear()
        assertFalse(leases.owns(first))
        val newSurface = Any()
        val resumed = leases.start(newSurface, true)
        assertFalse(leases.matches(surface, true))
        assertTrue(leases.owns(resumed))
    }
}
