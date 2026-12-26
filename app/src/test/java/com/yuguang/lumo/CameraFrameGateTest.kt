package com.yuguang.lumo

import com.yuguang.lumo.ui.camera.CameraFrameGate
import org.junit.Assert.*
import org.junit.Test

class CameraFrameGateTest {
    @Test fun oldSurfaceFramesAreNotReadyAfterLensSwitch() {
        val gate = CameraFrameGate()
        gate.onCapture(100L)
        assertTrue(gate.accepts(100L))
        gate.reset()
        assertFalse(gate.accepts(105L))
        gate.onCapture(null)
        assertFalse(gate.accepts(105L))
        gate.onCapture(200L)
        assertFalse(gate.accepts(199L))
        assertTrue(gate.accepts(200L))
        gate.onCapture(220L)
        assertTrue(gate.accepts(210L))
    }
}
