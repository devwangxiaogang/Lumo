package com.yuguang.lumo

import com.yuguang.lumo.data.local.ConversationEntity
import com.yuguang.lumo.data.local.MessageEntity
import com.yuguang.lumo.domain.model.MessageStatus
import com.yuguang.lumo.domain.model.Role
import com.yuguang.lumo.ui.voice.VoiceChatUiState
import com.yuguang.lumo.ui.voice.VoiceRecoveryStep
import com.yuguang.lumo.ui.voice.VoiceReply
import com.yuguang.lumo.ui.voice.VoiceReplyBoundary
import com.yuguang.lumo.ui.voice.VoiceSnapshotLink
import com.yuguang.lumo.ui.voice.VoiceTurnTiming
import com.yuguang.lumo.ui.voice.VoiceTurnTiming.Stage
import com.yuguang.lumo.ui.voice.canExtendVoiceSnapshot
import com.yuguang.lumo.ui.voice.voiceLines
import com.yuguang.lumo.ui.voice.voiceRecoveryMessages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceInteractionTest {
    @Test fun earlyAndLateAudioUseSeparatePressAndReleaseAnchors() {
        val first = VoiceTurnTiming(1, 3_000)
        assertEquals("turn=1 stage=AUDIO_IN fromPressMs=140", first.mark(Stage.AUDIO_IN, 3_140))
        assertTrue(checkNotNull(first.mark(Stage.RELEASED, 3_970)).endsWith("afterReleaseMs=0"))
        assertNull(first.mark(Stage.AUDIO_IN, 4_000))
        val next = VoiceTurnTiming(2, 8_200)
        next.mark(Stage.RELEASED, 9_000)
        assertEquals("turn=2 stage=AUDIO_IN fromPressMs=1620 afterReleaseMs=820", next.mark(Stage.AUDIO_IN, 9_820))
    }

    @Test fun eachStageIsLoggedAtMostOnceOnItsOwnTurn() {
        val timing = VoiceTurnTiming(3, 1_000)
        Stage.entries.forEach { stage ->
            assertTrue(checkNotNull(timing.mark(stage, 2_500)).contains("fromPressMs=1500"))
            assertNull(timing.mark(stage, 2_600))
        }
    }

    @Test fun manualStopProtectsTheNextTurnUntilFreshInputIsProven() {
        val boundary = VoiceReplyBoundary()
        boundary.interrupt()
        boundary.cancellationReceived()
        val next = boundary.start(microphone = true)
        assertFalse(next.acceptAudio())
        assertFalse(next.acceptText())
        assertFalse(next.transcript("late transcript", final = true))
        next.recognitionStarted()
        assertTrue(next.transcript("new question", final = true))
        assertTrue(next.acceptText())
        assertTrue(next.acceptAudio())
    }

    @Test fun terminalBetweenStopAndNextQuestionDoesNotBlockTheNewReply() {
        val boundary = VoiceReplyBoundary()
        boundary.interrupt()
        boundary.clear()
        boundary.cancellationReceived()
        val turn = boundary.start(microphone = false)
        assertTrue(turn.acceptText())
        assertTrue(turn.acceptAudio())
        assertEquals(VoiceReply.Outcome.COMPLETE, turn.finish())
    }

    @Test fun missingCancelAckStillAcceptsAnAcknowledgedMicrophoneTurn() {
        val boundary = VoiceReplyBoundary()
        boundary.interrupt()
        val turn = boundary.start(microphone = true)
        assertFalse(turn.acceptText())
        turn.submit()
        turn.committed()
        assertTrue(turn.acceptAudio())
        assertEquals(VoiceReply.Outcome.COMPLETE, turn.finish())
    }

    @Test fun recoveredAnswerIsNotAudioUntilTheProviderActuallySendsIt() {
        val waiting = VoiceReply(microphone = false, interrupted = false)
        assertTrue(waiting.waiting)
        assertEquals(VoiceReply.Outcome.NO_ANSWER, waiting.finish())
        val spoken = VoiceReply(microphone = false, interrupted = false)
        assertTrue(spoken.acceptAudio())
        assertEquals(VoiceReply.Outcome.COMPLETE, spoken.finish())
    }

    @Test fun stopIsAvailableDuringAllRecoveryStepsButNeverWhileHoldingOrReviewing() {
        val active = VoiceChatUiState(connected = true)
        assertFalse(active.canInterrupt)
        assertTrue(active.copy(speaking = true).canInterrupt)
        assertTrue(active.copy(partialAnswer = "draft").canInterrupt)
        assertTrue(active.copy(waitingForAnswer = true).canInterrupt)
        for (step in VoiceRecoveryStep.entries) {
            val pending = active.copy(recoveryStep = step)
            assertEquals(step != VoiceRecoveryStep.IDLE, pending.canInterrupt)
            assertFalse(pending.copy(holding = true).canInterrupt)
            assertFalse(pending.copy(connected = false).canInterrupt)
        }
    }

    @Test fun aStreamDeltaDoesNotTraverseThousandsOfCompletedVoiceMessages() {
        var reads = 0
        val history = object : AbstractList<Pair<Role, String>>() {
            override val size = 10_000
            override fun get(index: Int): Pair<Role, String> {
                reads++
                return Role.USER to index.toString()
            }
        }
        val lines = voiceLines(history, "", "streaming")
        assertEquals(10_001, lines.size)
        assertEquals("streaming", lines.last().text)
        assertEquals(0, reads)
        assertEquals("5", lines[5].text)
        assertEquals(1, reads)
    }

    @Test fun recoveryKeepsOnlyTheCurrentQuestionAndRecentCompleteMessages() {
        val history = (1..4).flatMap {
            listOf(Role.USER to "q$it", Role.ASSISTANT to "a$it")
        }
        val messages = voiceRecoveryMessages("persona", false, history, emptySet(), " current ")
        assertEquals(Role.SYSTEM, messages.first().role)
        assertTrue(messages.first().text.startsWith("persona"))
        assertEquals(listOf("q3", "a3", "q4", "a4", "current"), messages.drop(1).map { it.text })
        assertEquals(Role.USER, messages.last().role)
    }

    @Test fun interruptedDraftAndPartialOlderSentencesAreExcludedWithoutClippingTheQuestion() {
        val history = listOf(
            Role.USER to "x".repeat(1_600),
            Role.ASSISTANT to "old answer",
            Role.USER to "new",
            Role.ASSISTANT to "unfinished",
        )
        val question = "q".repeat(820) + " not approved"
        val result = voiceRecoveryMessages("persona", true, history, setOf(3), question)
        assertEquals(listOf("new", question), result.drop(1).map { it.text })
    }

    private val turns = listOf(Role.USER to "first", Role.ASSISTANT to "answer", Role.USER to "next")
    private val anchor = VoiceSnapshotLink(11L, 2)
    private val chat = ConversationEntity(
        id = 11, title = "test", provider = "FREE", model = "model", systemPrompt = "persona",
        updatedAt = 100, leafMessageId = 2,
    )
    private val stored = turns.take(2).mapIndexed { i, (role, text) ->
        MessageEntity(
            id = i + 1L, conversationId = 11, role = role.name, content = text,
            status = MessageStatus.DONE.name, createdAt = 100L + i, parentId = i.toLong(),
        )
    }

    @Test fun archivePinOrRenameAloneDoNotForceDuplicateConversations() {
        val renamed = chat.copy(title = "keep this title", pinned = true, archived = true)
        assertTrue(canExtendVoiceSnapshot(anchor, renamed, stored, turns, "persona"))
        assertTrue(canExtendVoiceSnapshot(anchor, renamed, stored, turns.take(2), "persona"))
    }

    @Test fun missingTrashedOrReplacedConversationCannotBeWrittenBack() {
        for (existing in listOf(null, chat.copy(trashedAt = 12), chat.copy(id = 22), chat.copy(leafMessageId = 1))) {
            assertFalse(canExtendVoiceSnapshot(anchor, existing, stored, turns, "persona"))
        }
        assertFalse(canExtendVoiceSnapshot(anchor, chat, stored, turns, "new persona"))
    }

    @Test fun editsBranchesAndUnfinishedMessagesAreNeverOverwritten() {
        val second = stored[1]
        for (changed in listOf(
            second.copy(content = "changed"), second.copy(parentId = 0), second.copy(role = Role.USER.name),
            second.copy(status = "STREAMING"), second.copy(conversationId = 12),
        )) {
            assertFalse(canExtendVoiceSnapshot(anchor, chat, listOf(stored[0], changed), turns, "persona"))
        }
        assertFalse(canExtendVoiceSnapshot(anchor, chat, stored + second, turns, "persona"))
        assertFalse(canExtendVoiceSnapshot(anchor, chat, stored, turns.take(1), "persona"))
    }
}
