package com.yuguang.lumo.ui.voice

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Mono 16 kHz PCM16. Reduce low-frequency rumble and excess gain on hot
 * inputs. Lift soft speech only when the background is quiet.
 * Preserve all samples and frame timing.
 * Each press starts with a new filter, including after an interruption.
 */
internal class VoiceInputFilter(reduceNoise: Boolean = false) {
    private val reducer = if (reduceNoise) VoiceBandReducer() else null
    private var previousIn = 0f
    private var previousOut = 0f
    private var gain = 1f
    private var noise = 120f
    private val filtered = FloatArray(MicrophoneTurn.FRAME_BYTES / 2)

    fun apply(frame: ByteArray) {
        require(frame.size == MicrophoneTurn.FRAME_BYTES)
        var power = 0.0
        var peak = 0f
        for (i in filtered.indices) {
            val raw = ((frame[2 * i].toInt() and 255) or (frame[2 * i + 1].toInt() shl 8)).toFloat()
            // One-pole high-pass at about 90 Hz.
            val y = 0.966f * (previousOut + raw - previousIn)
            previousIn = raw
            previousOut = y
            filtered[i] = y
        }
        reducer?.process(filtered)
        for (y in filtered) {
            power += y * y
            peak = maxOf(peak, abs(y))
        }
        val rms = sqrt(power / filtered.size).toFloat()
        // Fast fall, slow rise so a spoken vowel does not become the noise floor.
        val estimate = rms.coerceIn(8f, 200f)
        noise += (estimate - noise) * if (estimate < noise) 0.25f else 0.0025f
        // Quiet inputs can lose the first word while a slow automatic gain
        // control ramps up. Allow extra headroom only for speech well above
        // the estimated noise. A fast limiter still takes priority.
        val base = (80f / noise).coerceIn(1f, 6f)
        val presence = ((rms / noise - 1.5f) / 2f).coerceIn(0f, 1f)
        val ceiling = (185f / noise).coerceIn(1f, 14f)
        val headroom = base + (ceiling - base) * presence
        val peakLimit = 27000f / maxOf(1f, peak)
        val start = minOf(gain, peakLimit)
        val limit = minOf(2400f / maxOf(1f, rms), peakLimit)
        val next = minOf(limit, gain + (headroom - gain) * if (headroom > gain) 0.45f else 0.18f)
        val step = (next - start) / filtered.size
        for (i in filtered.indices) {
            val sample = (filtered[i] * (start + step * i)).roundToInt().coerceIn(-29000, 29000)
            frame[2 * i] = sample.toByte()
            frame[2 * i + 1] = (sample shr 8).toByte()
        }
        gain = next
    }
}
