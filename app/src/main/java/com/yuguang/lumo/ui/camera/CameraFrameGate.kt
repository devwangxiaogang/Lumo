package com.yuguang.lumo.ui.camera

/** Compare timestamps from the same Camera2 session; a texture update alone can be from the previous lens. */
internal class CameraFrameGate {
    private var firstCapture: Long? = null

    fun reset() { firstCapture = null }
    fun onCapture(timestamp: Long?) {
        if (firstCapture == null) firstCapture = timestamp
    }
    fun accepts(textureTimestamp: Long): Boolean = firstCapture?.let { textureTimestamp >= it } == true
}
