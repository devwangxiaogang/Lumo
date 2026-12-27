package com.yuguang.lumo

import com.yuguang.lumo.data.remote.AstEvent
import com.yuguang.lumo.ui.translate.LiveCaptionRecorder
import com.yuguang.lumo.ui.translate.LiveConnection
import com.yuguang.lumo.ui.translate.LiveEcho
import com.yuguang.lumo.ui.translate.LiveLimits
import com.yuguang.lumo.ui.translate.LiveMonitor
import com.yuguang.lumo.ui.translate.LiveTiming
import com.yuguang.lumo.ui.translate.LiveTranscript
import com.yuguang.lumo.ui.translate.LiveWindow
import com.yuguang.lumo.ui.translate.pcmRms
import java.net.SocketException
import java.util.Random
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class LiveDuplexTest {
    private fun samples(a: IntArray) = ByteArray(a.size * 2).also { data ->
        a.forEachIndexed { i, x -> data[i*2] = x.toByte(); data[i*2+1] = (x shr 8).toByte() }
    }
    private fun noise(seed: Long, range: Int = 5_000, n: Int = 1_280): IntArray {
        val r = Random(seed)
        return IntArray(n) { r.nextInt(2*range) - range }
    }

    @Test fun playbackDoesNotBlankIndependentSpeech() {
        val echo = LiveEcho()
        val speech = samples(noise(19))
        repeat(17) { echo.played(samples(noise(it.toLong()))) }
        assertArrayEquals(speech, echo.clean(speech))
        assertTrue(pcmRms(speech) > 2_000)
    }

    @Test fun delayedPlaybackCanBeSubtractedWithoutDroppingTheNearVoice() {
        val far = noise(5, 6_000)
        val near = noise(7, 1_200)
        val echo = LiveEcho()
        echo.played(samples(noise(22, n = 16_000)))
        echo.played(samples(far))
        echo.played(samples(noise(23, n = 217)))
        val mix = samples(IntArray(far.size) { far[it] / 2 + near[it] })
        val clean = echo.clean(mix)
        assertTrue(pcmRms(clean) in 600..760)
        val ref = samples(near)
        fun sample(b: ByteArray, p: Int) = (b[2*p+1].toInt() shl 8) or (b[2*p].toInt() and 255)
        val error = samples(IntArray(far.size) { sample(clean,it) - sample(ref,it) })
        assertTrue(pcmRms(error) < 100)
    }

    @Test fun silenceDoesNotBecomeSpeechAndOldReferenceCannotAffectNextSession() {
        val filter = LiveEcho()
        val far = samples(noise(21))
        filter.played(far)
        assertEquals(0, pcmRms(filter.clean(ByteArray(far.size))))
        assertTrue(pcmRms(filter.clean(far)) <= 1)
        filter.clear()
        assertArrayEquals(far, filter.clean(far))
    }

    @Test fun firstMetricsAreBasedOnDetectedSpeechNotInitialSilence() {
        val t = LiveTiming(1_000)
        t.mic(1_100, 70)
        assertNull(t.report(LiveMonitor()).firstAudioMs)
        t.mic(1_200, 900)
        t.connected(1_450)
        t.source(1_800); t.source(3_001)
        t.target(1_830); t.audio(1_950); t.audio(9_000)
        val r = t.report(LiveMonitor())
        assertEquals(450L, r.connectionMs)
        assertEquals(600L, r.firstSourceMs)
        assertEquals(630L, r.firstTargetMs)
        assertEquals(750L, r.firstAudioMs)
        assertFalse(r.copy(continuous = true).afterStop().continuous)
    }

    @Test fun warmBufferBoundAndFreshSocketCannotReplayOldFrames() {
        val input = LiveWindow()
        repeat(70) { assertTrue(input.record(byteArrayOf(it.toByte()))) }
        assertEquals(70 - LiveWindow.CAPACITY, input.frames.tryReceive().getOrThrow().first().toInt())
        val first = input.frames
        input.rotate()
        assertTrue(first.tryReceive().isClosed)
        assertTrue(input.frames.tryReceive().isFailure)
        input.record(byteArrayOf(73)); input.stop()
        assertFalse(input.record(byteArrayOf(74)))
        assertTrue(input.frames.tryReceive().isClosed)
    }

    @Test fun sourceAndTranslationStreamsAdvanceIndependently() {
        val log = LiveCaptionRecorder()
        log.accept(AstEvent.SourcePartial("明"))
        log.accept(AstEvent.SourceFinal("明天上午"))
        log.accept(AstEvent.SourcePartial("九点"))
        log.accept(AstEvent.TargetPartial("tomorrow"))
        log.accept(AstEvent.TargetFinal("tomorrow morning"))
        log.accept(AstEvent.SourceFinal("九点开会"))
        log.accept(AstEvent.TargetFinal("Meeting at nine"))
        log.seal()
        val saved = log.archive()
        assertEquals("明天上午\n九点开会", saved.source)
        assertEquals("tomorrow morning\nMeeting at nine", saved.target)
        assertEquals(saved.source.length, saved.confirmedEnd)
        assertTrue(saved.gaps.isEmpty())
    }

    @Test fun draftRetainedAtReconnectButExcludedFromMeetingDecisions() {
        val log = LiveCaptionRecorder()
        log.accept(AstEvent.SourceFinal("上午"))
        log.accept(AstEvent.TargetFinal("AM"))
        log.accept(AstEvent.SourcePartial("未核对👌"))
        log.seal()
        log.accept(AstEvent.TargetFinal("nine"))
        log.accept(AstEvent.SourceFinal("九点"))
        log.accept(AstEvent.SourcePartial("待定"))
        log.seal()
        val saved = log.archive()
        assertEquals("上午\n未核对👌\n九点\n待定", saved.source)
        assertEquals("AM\nnine", saved.target)
        assertEquals("上午\n九点", LiveTranscript.confirmed(saved.source,
            LiveTranscript.option("FEMALE", saved.confirmedEnd, saved.gaps)))
        assertEquals("", LiveTranscript.confirmed(saved.source, "FEMALE|final=4|skip=1-7"))
    }

    @Test fun punctuationCorrectionDoesNotConsumeAnotherSlot() {
        val log = LiveCaptionRecorder()
        log.accept(AstEvent.SourceFinal("价格是20"))
        log.accept(AstEvent.SourceFinal("价格是20。"))
        log.accept(AstEvent.SourceFinal("价格是20。"))
        log.accept(AstEvent.SourceFinal("价格是200。"))
        log.seal()
        assertEquals("价格是20。\n价格是200。", log.archive().source)
    }

    @Test fun halfHourPlanHonorsEveryPerCallLimitAndTheHardDeadline() {
        val one = LiveLimits.RENEW_AT_MS
        var renewals = 0
        var now = 0L
        while (now + one < LiveLimits.MAX_SESSION_MS && LiveLimits.canRenew(true, now, renewals)) {
            now += one
            renewals++
        }
        assertEquals(6, renewals)
        assertEquals(1_800_000L, LiveLimits.MAX_SESSION_MS)
        assertTrue(LiveLimits.MAX_SESSION_MS - now < 300_000)
        assertFalse(LiveLimits.canRenew(false, 0, 0))
        assertFalse(LiveLimits.canRetry(2, true, 100, true, true))
        assertFalse(LiveLimits.canRetry(0, true, 296_000, true, false))
    }

    private fun driver(w: LiveWindow, boundaries: MutableList<Int>, live: () -> Boolean = { true },
                       long: Boolean = false, after: Long = LiveLimits.RENEW_AT_MS) = LiveConnection(
        w, true, long, { 0L }, live, { retry, _ -> boundaries.add(retry) }, {}, {}, renewAfter = after,
    )

    @Test fun transientFailureReconnectsButNeverResubmitsAWord() = runBlocking {
        val w = LiveWindow()
        val boundaries = mutableListOf<Int>()
        w.record(byteArrayOf(1))
        var n = 0
        driver(w, boundaries).run { stream, sink ->
            if (n++ == 0) {
                assertTrue(stream.tryReceive().isSuccess)
                sink(AstEvent.Started)
                throw SocketException("lost link")
            }
            assertTrue(stream.tryReceive().isFailure)
            sink(AstEvent.Finished)
        }
        assertEquals(listOf(1), boundaries)
        assertEquals(2,n)
    }

    @Test fun cancellationWhileWaitingCannotCreateNewSockets() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val count = AtomicInteger()
        val job = launch {
            driver(LiveWindow(), mutableListOf()).run { _, _ ->
                count.incrementAndGet()
                started.complete(Unit)
                throw SocketException("link loss")
            }
        }
        started.await()
        job.cancelAndJoin()
        assertEquals(1,count.get())
    }

    @Test fun noRetryForPermissionOrQuotaFailure() = runBlocking {
        var n = 0
        try {
            driver(LiveWindow(),mutableListOf()).run { _, _ ->
                n++
                throw IllegalStateException("unavailable")
            }
            fail()
        } catch (_: IllegalStateException) {
            assertEquals(1,n)
        }
    }

    @Test fun renewalClosesOldSenderBeforeItOpensTheNext() = runBlocking {
        val w = LiveWindow()
        val first = w.frames
        val boundaries = mutableListOf<Int>()
        val active = AtomicInteger()
        var n = 0
        withTimeout(3_000) {
            driver(w, boundaries, long = true, after = 120L).run { input, sink ->
                assertEquals(1, active.incrementAndGet())
                try {
                    sink(AstEvent.Started)
                    if (++n == 1) {
                        assertSame(first, input)
                        assertTrue(input.receiveCatching().isClosed)
                        w.record(byteArrayOf(2))
                    } else {
                        assertNotSame(first, input)
                        assertEquals(2, input.receive()[0].toInt())
                    }
                    sink(AstEvent.Finished)
                } finally { active.decrementAndGet() }
            }
        }
        assertEquals(2, n)
        assertEquals(listOf(0), boundaries)
    }
}
