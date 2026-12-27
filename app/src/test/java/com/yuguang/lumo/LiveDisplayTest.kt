package com.yuguang.lumo

import com.yuguang.lumo.ui.translate.FinalCaptions
import com.yuguang.lumo.ui.translate.LiveDisplay
import com.yuguang.lumo.ui.translate.LiveMonitor
import com.yuguang.lumo.ui.translate.LivePhase
import com.yuguang.lumo.ui.translate.MicRequest
import com.yuguang.lumo.ui.translate.TranslateTab
import com.yuguang.lumo.ui.translate.TranslateUiState
import com.yuguang.lumo.ui.translate.inputBars
import com.yuguang.lumo.ui.translate.liveDisplay
import org.junit.Assert.*
import org.junit.Test

class LiveDisplayTest {
    private val ready = LiveMonitor(micReady = true, waitingForSpeech = false)

    @Test fun permissionOnlyBelongsToOneVisibleIdleModeAndRoute() {
        val request = MicRequest(TranslateTab.Live, 5)
        val live = TranslateUiState(tab = TranslateTab.Live)
        assertTrue(request.matches(live, 5))
        assertFalse(request.matches(live, 6))
        assertFalse(request.matches(live.copy(tab = TranslateTab.Text), 5))
        assertFalse(request.matches(live.copy(livePhase = LivePhase.Listening), 5))
        assertFalse(request.matches(live.copy(facePhase = LivePhase.Connecting), 5))
        assertFalse(MicRequest(TranslateTab.Face, 5).matches(live, 5))
        assertFalse(MicRequest(TranslateTab.Photo, 5).matches(live.copy(tab = TranslateTab.Photo), 5))
    }

    @Test fun connectionNeverClaimsLiveListening() {
        for (monitor in listOf(LiveMonitor(), ready, ready.copy(playing = true))) {
            assertEquals(LiveDisplay.CONNECTING, liveDisplay(LivePhase.Connecting, monitor, true))
        }
        assertEquals(LiveDisplay.PREPARING, liveDisplay(LivePhase.Listening, LiveMonitor(), true))
        assertEquals(LiveDisplay.READY, liveDisplay(LivePhase.Listening, ready.copy(waitingForSpeech = true), true))
        assertEquals(LiveDisplay.READY, liveDisplay(LivePhase.Listening, ready, false))
        assertEquals(LiveDisplay.LISTENING, liveDisplay(LivePhase.Listening, ready, true))
    }

    @Test fun silentModeNeverClaimsAudioIsPlaying() {
        val speaking = ready.copy(playing = true)
        assertEquals(LiveDisplay.PLAYING, liveDisplay(LivePhase.Listening, speaking, true))
        assertEquals(LiveDisplay.LISTENING, liveDisplay(LivePhase.Listening, speaking.copy(captionsOnly = true), true))
    }

    @Test fun renewalAndReconnectHavePriorityButStopAlwaysWins() {
        val reconnect = ready.copy(playing = true, retry = 1, reconnecting = true)
        assertEquals(LiveDisplay.RECOVERING, liveDisplay(LivePhase.Listening, reconnect, true))
        val renew = reconnect.copy(renewing = true)
        assertEquals(LiveDisplay.RENEWING, liveDisplay(LivePhase.Connecting, renew, true))
        assertEquals(LiveDisplay.ENDED, liveDisplay(LivePhase.Ended, renew, true))
        assertEquals(LiveDisplay.IDLE, liveDisplay(LivePhase.Idle, renew, true))
    }

    @Test fun meterIsRealClampedAndQuiescentWhenStopped() {
        assertEquals(0, inputBars(LivePhase.Listening, LiveMonitor(inputLevel = 100)))
        assertEquals(0, inputBars(LivePhase.Idle, ready.copy(inputLevel = 100)))
        assertEquals(0, inputBars(LivePhase.Ended, ready.copy(inputLevel = 100)))
        assertEquals(0, inputBars(LivePhase.Listening, ready.copy(inputLevel = -8)))
        assertEquals(5, inputBars(LivePhase.Listening, ready.copy(inputLevel = 50)))
        assertEquals(10, inputBars(LivePhase.Listening, ready.copy(inputLevel = 101)))
    }

    @Test fun onlyLastCaptionChangesWhenPunctuationArrives() {
        val feed = FinalCaptions()
        val old = feed.lines("原话不能丢\n下一句")
        val newer = feed.lines("原话不能丢\n下一句。")
        assertSame(old.first(), newer.first())
        assertEquals("下一句", old.last())
        assertEquals("下一句。", newer.last())
        assertSame(newer, feed.lines("原话不能丢\n下一句。"))
    }

    @Test fun longMeetingRetainsOrderAndNewSessionCannotReusePriorWords() {
        val feed = FinalCaptions()
        val rows = (1..1800).map { "line $it" }
        val input = rows.joinToString("\n")
        val before = feed.lines(input)
        val after = feed.lines(input + "\nlast")
        assertEquals(1801, after.size)
        assertEquals(rows, before)
        assertSame(before[749], after[749])
        assertEquals(listOf("different", "amount 1.25"), feed.lines("different\namount 1.25"))
        assertEquals(emptyList<String>(), feed.lines(""))
    }
}
