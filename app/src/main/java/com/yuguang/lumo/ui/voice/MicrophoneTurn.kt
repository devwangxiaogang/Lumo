package com.yuguang.lumo.ui.voice

import com.yuguang.lumo.data.remote.VoiceSession

/**
 * One press owns one uplink. The socket send only enqueues a frame. Holding
 * this lock over enqueue makes release a boundary even during a blocking read.
 */
internal class MicrophoneTurn(private val session: VoiceSession) {
    enum class End { SUBMITTED, EMPTY, CANCELLED, FAILED, ALREADY_CLOSED }

    private var open = true
    private var failed = false
    private var unmuted = false
    private var frames = 0

    @Synchronized
    fun append(frame: ByteArray): Boolean {
        require(frame.size == FRAME_BYTES)
        if (!open || failed) return false
        // AudioRecord can take several hundred ms to warm up. Unmute and
        // enqueue the first actual frame together, or send nothing on a tap.
        if (!unmuted) {
            unmuted = session.unmute()
            if (!unmuted) {
                failed = true
                return false
            }
        }
        if (!session.appendAudio(frame)) {
            failed = true
            return false
        }
        frames++
        return true
    }

    @Synchronized
    fun finish(submit: Boolean): End {
        if (!open) return End.ALREADY_CLOSED
        open = false
        val commit = submit && !failed && frames > 0
        val committed = commit && session.commitAudio()
        if (unmuted && !session.mute()) return End.FAILED
        return when {
            failed || (commit && !committed) -> End.FAILED
            !submit -> End.CANCELLED
            frames == 0 -> End.EMPTY
            else -> End.SUBMITTED
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val FRAME_BYTES = SAMPLE_RATE * 2 / 50 // 20 ms, mono PCM16
    }
}
