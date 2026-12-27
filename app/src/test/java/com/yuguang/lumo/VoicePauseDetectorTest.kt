package com.yuguang.lumo

import com.yuguang.lumo.ui.voice.VoicePauseDetector
import com.yuguang.lumo.ui.voice.VoicePauseDetector.Decision.*
import org.junit.Assert.assertEquals
import org.junit.Test

class VoicePauseDetectorTest {
    @Test fun silenceAndTapsAreNotQuestions() {
        val gate = VoicePauseDetector(100)
        assertEquals(LISTEN, gate.sample(200, .8f))
        assertEquals(LISTEN, gate.sample(3500, .9f))
        assertEquals(LISTEN, gate.sample(5000, Float.NaN))
        assertEquals(CANCEL, gate.sample(8100, .01f))
        assertEquals(CANCEL, gate.sample(9000, .6f, answered = true))
    }

    @Test fun pauseInsideSentenceAndFinalSilenceAreDifferent() {
        val gate = VoicePauseDetector(0)
        for (time in listOf(100L, 180L, 260L)) assertEquals(LISTEN, gate.sample(time, .2f))
        assertEquals(LISTEN, gate.sample(870, 0f))
        assertEquals(LISTEN, gate.sample(940, .25f))
        assertEquals(LISTEN, gate.sample(1989, .01f))
        assertEquals(SUBMIT, gate.sample(1990, .01f))
    }

    @Test fun recognizerCanConfirmSoftSpeechAndProviderCanEndEarly() {
        val gate = VoicePauseDetector(0)
        assertEquals(LISTEN, gate.sample(200, .01f, transcript = true))
        assertEquals(SUBMIT, gate.sample(1400, 0f))
        assertEquals(SUBMIT, VoicePauseDetector(0).sample(500, .03f, answered = true))
    }

    @Test fun continuousNoiseHasHardStop() {
        val gate = VoicePauseDetector(0)
        repeat(300) { assertEquals(LISTEN, gate.sample(it * 80L, .6f)) }
        assertEquals(CANCEL, gate.sample(24_000, .6f))
    }
}
