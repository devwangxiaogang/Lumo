package com.yuguang.lumo.ui.voice

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * A light, causal noise reducer for the recognition input. Each crossover
 * splits a low-pass signal from its complementary residual. At unit gain
 * the bands sum to the original sample. No lookahead or dropped frames.
 */
internal class VoiceBandReducer {
    private val memory = FloatArray(poles.size)
    private val bands = Array(poles.size + 1) { FloatArray(MicrophoneTurn.FRAME_BYTES / 2) }
    private val noise = FloatArray(bands.size)
    private val gain = FloatArray(bands.size) { 1f }
    private var quietFrames = 0

    fun process(frame: FloatArray) {
        require(frame.size == bands[0].size)
        var power = 0.0
        for (i in frame.indices) {
            val x = frame[i]
            power += x * x
            var low = 0f
            for (b in poles.indices) {
                val y = memory[b] + poles[b] * (x - memory[b])
                memory[b] = y
                bands[b][i] = y - low
                low = y
            }
            bands.last()[i] = x - low
        }
        val rms = sqrt(power / frame.size).toFloat()
        // Learn from quiet intervals only. If the user speaks straight away,
        // start with unity gain until there is a usable background estimate.
        val quiet = rms in 8f..425f
        if (quiet) quietFrames++
        frame.fill(0f)
        for (b in bands.indices) {
            val signal = bands[b]
            var energy = 0.0
            for (x in signal) energy += x * x
            val strength = sqrt(energy / signal.size).toFloat()
            if (quiet) {
                val weight = when {
                    quietFrames <= 6 -> 1f / quietFrames
                    strength < noise[b] -> 0.25f
                    else -> 0.025f
                }
                noise[b] += weight * (strength - noise[b])
            }
            val snr = strength / noise[b].coerceAtLeast(1f)
            val voice = ((snr - 1.2f) / 1.8f).coerceIn(0f, 1f)
            val target = if (quietFrames < 3) 1f else 0.25f + 0.75f * voice
            val start = gain[b]
            val end = start + (target - start) * if (target > start) 0.92f else 0.42f
            val step = (end - start) / signal.size
            for (i in signal.indices) frame[i] += signal[i] * (start + step * i)
            gain[b] = end
        }
    }

    private companion object {
        val poles = listOf(170, 350, 700, 1350, 2600, 4800).map { frequency ->
            (1.0 - exp(-2.0 * PI * frequency / MicrophoneTurn.SAMPLE_RATE)).toFloat()
        }.toFloatArray()
    }
}
