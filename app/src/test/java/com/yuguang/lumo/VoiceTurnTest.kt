package com.yuguang.lumo

import com.yuguang.lumo.data.remote.VoiceSession
import com.yuguang.lumo.ui.voice.MicrophoneTurn
import com.yuguang.lumo.ui.voice.VoiceCommits
import com.yuguang.lumo.ui.voice.VoiceReply
import com.yuguang.lumo.ui.voice.rmsPcm16
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import okhttp3.Request
import okhttp3.WebSocket
import okio.ByteString
import org.junit.Assert.*
import org.junit.Test

class VoiceTurnTest {
    private class Socket : WebSocket {
        val types = mutableListOf<String>()
        var reject = ""
        var queued = 0L
        var binary: ByteString? = null
        var closed = false
        var cancelled = false
        var onAudio: (() -> Unit)? = null
        override fun request() = Request.Builder().url("https://example.org/").build()
        override fun queueSize(): Long = queued
        override fun send(text: String): Boolean {
            val type = text.substringAfter("\"type\":\"").substringBefore('"')
            if (type == reject) return false
            if (type == "input_audio_buffer.append") onAudio?.invoke()
            types.add(type)
            return true
        }
        override fun send(bytes: ByteString): Boolean {
            binary = bytes
            return true
        }
        override fun close(code: Int, reason: String?): Boolean {
            closed = true
            return true
        }
        override fun cancel() { cancelled = true }
    }

    private val audio = ByteArray(640)
    private val frameEvents = listOf(
        "input_audio_unmute.commit", "input_audio_buffer.append", "input_audio_buffer.commit", "input_audio_mute.commit",
    )

    @Test fun rapidPressAndReleaseSendsOnlyRealFramesBeforeOneCommit() {
        val socket = Socket()
        val session = VoiceSession(socket, managed = true)
        val tap = MicrophoneTurn(session)
        assertEquals(MicrophoneTurn.End.EMPTY, tap.finish(true))
        assertFalse(tap.append(audio))
        assertTrue(socket.types.isEmpty())
        repeat(5) {
            val turn = MicrophoneTurn(session)
            assertTrue(turn.append(audio))
            assertEquals(MicrophoneTurn.End.SUBMITTED, turn.finish(true))
            assertFalse(turn.append(audio))
            assertEquals(MicrophoneTurn.End.ALREADY_CLOSED, turn.finish(true))
        }
        assertEquals(List(5) { frameEvents }.flatten(), socket.types)
    }

    @Test fun releaseCannotOvertakeAnAudioFrameBeingEnqueued() {
        val socket = Socket()
        val turn = MicrophoneTurn(VoiceSession(socket, managed = true))
        val inSend = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        socket.onAudio = { inSend.countDown(); check(proceed.await(3, TimeUnit.SECONDS)) }
        val capture = thread { turn.append(audio) }
        assertTrue(inSend.await(3, TimeUnit.SECONDS))
        val release = thread { turn.finish(true) }
        proceed.countDown()
        capture.join(3000)
        release.join(3000)
        assertFalse(capture.isAlive || release.isAlive)
        assertEquals(frameEvents, socket.types)
    }

    @Test fun cancelOrSendFailureCannotBecomeASuccessfulSubmission() {
        val socket = Socket()
        val session = VoiceSession(socket, managed = true)
        val cancelled = MicrophoneTurn(session)
        assertTrue(cancelled.append(audio))
        assertEquals(MicrophoneTurn.End.CANCELLED, cancelled.finish(false))
        assertFalse(socket.types.contains("input_audio_buffer.commit"))
        assertEquals("input_audio_mute.commit", socket.types.last())
        for (event in frameEvents) {
            socket.reject = event
            val turn = MicrophoneTurn(session)
            turn.append(audio)
            assertEquals(event, MicrophoneTurn.End.FAILED, turn.finish(true))
        }
    }

    @Test fun uploadAcknowledgementAloneIsNotAnAnswer() {
        val turn = VoiceReply(microphone = true, interrupted = false)
        turn.submit()
        turn.committed()
        assertTrue(turn.waiting)
        assertEquals(VoiceReply.Outcome.NO_SPEECH, turn.finish())
        assertFalse(turn.waiting)
        assertNull(turn.finish())
        assertFalse(turn.acceptAudio())
    }

    @Test fun lateCancelledTurnCannotFinishTheFollowingQuestion() {
        val next = VoiceReply(microphone = true, interrupted = true)
        assertFalse(next.acceptAudio())
        assertNull(next.finish())
        next.submit()
        assertNull(next.finish())
        next.committed()
        assertTrue(next.acceptAudio())
        next.transcript("next", final = true)
        assertTrue(next.acceptText())
        assertEquals(VoiceReply.Outcome.COMPLETE, next.finish())
        assertNull(next.finish())
    }

    @Test fun answeredAndUnansweredTurnsStayIndependent() {
        val recognized = VoiceReply(microphone = true, interrupted = false)
        recognized.transcript("hello", final = true)
        recognized.submit()
        assertEquals(VoiceReply.Outcome.NO_ANSWER, recognized.finish())
        val text = VoiceReply(microphone = false, interrupted = false)
        assertTrue(text.waiting)
        assertTrue(text.acceptText())
        assertFalse(text.waiting)
        assertEquals(VoiceReply.Outcome.COMPLETE, text.finish())
    }

    @Test fun meterUnderstandsLittleEndianSignedPcmAndSilence() {
        assertEquals(0, rmsPcm16(audio))
        assertEquals(256, rmsPcm16(byteArrayOf(0, 1, 0, -1)))
        assertEquals(32768, rmsPcm16(byteArrayOf(0, -128)))
    }

    @Test fun idleHangupNotifiesRelayButQueuedOrStaleAudioIsAborted() {
        val idle = Socket()
        VoiceSession(idle, managed = true).hangUp()
        assertEquals(listOf("session.close"), idle.types)
        assertTrue(idle.closed)
        assertFalse(idle.cancelled)
        val busy = Socket().apply { queued = 640 }
        VoiceSession(busy, managed = true).hangUp()
        assertTrue(busy.cancelled)
        assertTrue(busy.types.isEmpty())
        val stale = Socket()
        VoiceSession(stale, managed = true, isCurrent = { false }).hangUp()
        assertTrue(stale.cancelled)
        assertTrue(stale.types.isEmpty())
    }

    @Test fun microphoneCanCloseDuringStartupWithoutSendingEmptyCommit() {
        val socket = Socket()
        val turn = MicrophoneTurn(VoiceSession(socket, managed = true))
        assertEquals(MicrophoneTurn.End.EMPTY, turn.finish(true))
        assertTrue(socket.types.isEmpty())
        assertFalse(turn.append(audio))
    }

    @Test fun earlyArrivalDoesNotSaveACancelledPressOrStartAFalseTimeout() {
        val turn = VoiceReply(microphone = true, interrupted = false)
        turn.transcript("question", final = true)
        assertNull(turn.takeTranscript())
        assertFalse(turn.endAudio())
        assertTrue(turn.acceptAudio())
        assertTrue(turn.endAudio())
        assertFalse(turn.endAudio())
        assertFalse(turn.expectingOutput)
        assertFalse(turn.acceptAudio())
        assertEquals(VoiceReply.Outcome.COMPLETE, turn.finish())
        assertNull(turn.takeTranscript())
        turn.submit()
        assertEquals("question", turn.takeTranscript())
        assertNull(turn.takeTranscript())
    }

    @Test fun aBlankOrLateTranscriptDoesNotChangeTheNextQuestion() {
        val turn = VoiceReply(microphone = true, interrupted = false)
        turn.submit()
        turn.committed()
        turn.transcript(" ", final = true)
        assertEquals(VoiceReply.Outcome.NO_SPEECH, turn.finish())
        turn.transcript("late", final = true)
        assertNull(turn.takeTranscript())
        val typed = VoiceReply(microphone = false, interrupted = true)
        typed.transcript("old microphone", final = true)
        assertNull(typed.takeTranscript())
    }

    @Test fun aPartialTranscriptIsVisibleButOnlyFinalWordsAreSaved() {
        val turn = VoiceReply(microphone = true, interrupted = true)
        turn.previousResponseEnded()
        turn.transcript("part", final = false)
        turn.submit()
        assertNull(turn.takeTranscript())
        assertTrue(turn.acceptText())
        turn.transcript("complete question", final = true)
        assertEquals("complete question", turn.takeTranscript())
        assertEquals(VoiceReply.Outcome.COMPLETE, turn.finish())
        assertFalse(turn.acceptText())
    }

    @Test fun providerCanEndBeforeAcknowledgingTheButtonRelease() {
        val turn = VoiceReply(microphone = true, interrupted = false)
        turn.submit()
        assertNull(turn.finish())
        assertFalse(turn.pendingEmptyEnd)
        turn.committed()
        assertTrue(turn.pendingEmptyEnd)
        assertEquals(VoiceReply.Outcome.NO_SPEECH, turn.finish())
        assertFalse(turn.pendingEmptyEnd)
    }

    @Test fun lateAudioOrRecognitionWinsOverAnEarlyEmptyEnd() {
        repeat(3) { index ->
            val turn = VoiceReply(microphone = true, interrupted = false)
            turn.submit()
            assertNull(turn.finish())
            turn.committed()
            when (index) {
                0 -> turn.recognitionStarted()
                1 -> turn.acceptAudio()
                else -> turn.transcript("a question", final = true)
            }
            assertFalse(turn.pendingEmptyEnd)
            assertTrue(turn.acceptText())
            assertEquals(VoiceReply.Outcome.COMPLETE, turn.finish())
        }
    }

    @Test fun lateFirstQuestionCannotReplaceASecondQuestionAlreadyBeingRecorded() {
        val uploads = VoiceCommits()
        val first = VoiceReply(microphone = true, interrupted = false)
        uploads.submitted(first, sentCommit = true)
        val second = VoiceReply(microphone = true, interrupted = true)
        // The first ASR final and answer reached the Find X7 during press 2.
        assertFalse(second.transcript("1+1", final = true))
        assertFalse(second.acceptText())
        assertFalse(second.acceptAudio())
        assertFalse(second.endAudio())
        assertFalse(uploads.acknowledge(second))
        second.cancellationReceived()
        assertNull(second.finish())
        assertFalse(second.answered)
        uploads.submitted(second, sentCommit = true)
        assertNull(second.takeTranscript())
        assertTrue(uploads.acknowledge(second))
        assertTrue(second.transcript("2+3", final = true))
        assertEquals("2+3", second.takeTranscript())
        assertTrue(second.acceptText())
        assertTrue(second.acceptAudio())
        assertEquals(VoiceReply.Outcome.COMPLETE, second.finish())
    }

    @Test fun crossedAcknowledgementsAndTypedInterruptionKeepTheirBoundaries() {
        val uploads = VoiceCommits()
        uploads.submitted(VoiceReply(true, false), true)
        val next = VoiceReply(true, true)
        uploads.submitted(next, true)
        assertFalse(uploads.acknowledge(next))
        assertFalse(next.acceptAudio())
        assertTrue(uploads.acknowledge(next))
        assertTrue(next.acceptAudio())
        assertFalse(uploads.acknowledge(next))
        val typed = VoiceReply(false, true)
        assertFalse(typed.acceptText())
        typed.previousResponseEnded()
        assertTrue(typed.acceptText())
        uploads.submitted(VoiceReply(true, false), true)
        uploads.clear()
        assertFalse(uploads.acknowledge(null))
    }

    @Test fun onlyAnExplicitlyNegotiatedGatewayGetsLosslessPcm() {
        for (managed in listOf(false, true)) for (negotiated in listOf(false, true)) {
            val socket = Socket()
            val session = VoiceSession(socket, managed = managed, compactPCM = negotiated)
            val frame = ByteArray(640) { (it * 7).toByte() }
            val original = frame.clone()
            assertTrue(session.appendAudio(frame))
            frame.fill(0)
            if (managed && negotiated) {
                assertArrayEquals(original, socket.binary?.toByteArray())
                assertTrue(socket.types.isEmpty())
            } else {
                assertNull(socket.binary)
                assertEquals(listOf("input_audio_buffer.append"), socket.types)
            }
        }
        val stale = Socket()
        val session = VoiceSession(stale, managed = true, compactPCM = true, isCurrent = { false })
        assertFalse(session.appendAudio(audio))
        assertTrue(stale.cancelled)
        assertNull(stale.binary)
    }

    @Test fun residualAudioAfterCancelCannotConsumeAnOpenPress() {
        val next = VoiceReply(microphone = true, interrupted = true)
        assertFalse(next.acceptAudio())
        next.cancellationReceived()
        // Real sequence: 20480 bytes arrived 46 ms after response.canceled,
        // then response.done, a false start, then the new question.
        assertFalse(next.acceptAudio())
        assertFalse(next.acceptText())
        assertFalse(next.transcript("stale", final = true))
        assertNull(next.finish())
        next.recognitionStarted()
        assertNull(next.finish())
        next.recognitionStarted()
        assertFalse(next.answered)
        next.submit()
        next.committed()
        assertTrue(next.transcript("2+3", final = true))
        assertEquals("2+3", next.takeTranscript())
        assertTrue(next.acceptText())
        assertTrue(next.acceptAudio())
        assertTrue(next.endAudio())
        assertEquals(VoiceReply.Outcome.COMPLETE, next.finish())
    }

    @Test fun freshRecognitionCanProceedWhenThereIsNoCancelledDone() {
        val next = VoiceReply(true, true)
        next.cancellationReceived()
        assertFalse(next.acceptAudio())
        next.recognitionStarted()
        assertTrue(next.transcript("new question", final = true))
        assertTrue(next.acceptText())
        next.submit()
        assertEquals("new question", next.takeTranscript())
        assertEquals(VoiceReply.Outcome.COMPLETE, next.finish())
    }

    @Test fun recoveryOnlyOnNegotiatedGatewayAndOnlyOncePerPress() {
        val socket = Socket()
        val session = VoiceSession(socket, managed = true, compactPCM = true, canRecover = true)
        assertNull(session.recoverOnce())
        repeat(2) { index ->
            assertTrue(session.unmute())
            assertTrue(session.commitAudio())
            assertTrue(session.mute())
            assertEquals(index + 1, session.recoverOnce())
            assertNull(session.recoverOnce())
        }
        assertEquals(2, socket.types.count { it == "lumo.recover" })
        for (other in listOf(
            VoiceSession(Socket(), managed = true, compactPCM = true),
            VoiceSession(Socket(), managed = false, compactPCM = true, canRecover = true),
            VoiceSession(Socket(), managed = true, compactPCM = false, canRecover = true),
        )) {
            assertTrue(other.unmute())
            assertNull(other.recoverOnce())
        }
    }
}
