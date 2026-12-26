package com.yuguang.lumo

import com.yuguang.lumo.ui.voice.VoiceBandReducer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.*
import org.junit.Test

class VoiceBandReducerTest {
    private fun wave(level: Float, hz: Int) =
        FloatArray(320) { level * sin(2 * PI * hz * it / 16_000).toFloat() }

    private fun rms(frame: FloatArray) = sqrt(frame.sumOf { (it * it).toDouble() } / frame.size)

    @Test fun noLookaheadAndNoGateOnTheOpeningWord() {
        val audio = wave(2100f, 700)
        val copy = audio.copyOf()
        VoiceBandReducer().process(copy)
        assertTrue(copy.indices.all { abs(copy[it] - audio[it]) < 0.01f })
    }

    @Test fun backgroundIsReducedWithoutMutingTheNextWord() {
        val reducer = VoiceBandReducer()
        val background = wave(220f, 350)
        repeat(20) { reducer.process(background.copyOf()) }
        val quiet = background.copyOf().also(reducer::process)
        assertTrue(rms(quiet) < 0.4 * rms(background))
        assertTrue(rms(quiet) > 0)
        val word = wave(2100f, 1600)
        val spoken = word.copyOf().also(reducer::process)
        assertTrue(rms(spoken) > 0.55 * rms(word))
        val sustained = word.copyOf().also(reducer::process)
        assertTrue(rms(sustained) > 0.9 * rms(word))
    }

    @Test fun emptyAndVeryLoudFramesStayFinite() {
        val reducer = VoiceBandReducer()
        repeat(40) {
            val frame = if (it % 2 == 0) FloatArray(320) else wave(32767f, 4950)
            reducer.process(frame)
            assertTrue(frame.all(Float::isFinite))
        }
    }
}
