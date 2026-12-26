package com.yuguang.lumo

import com.yuguang.lumo.domain.model.Role
import com.yuguang.lumo.ui.voice.VoiceLine
import com.yuguang.lumo.ui.voice.voiceLines
import org.junit.Assert.*
import org.junit.Test

class VoiceLineTest {
    @Test fun eachSpokenTurnKeepsItsPlaceAndEmbeddedLineBreaks() {
        val saved = listOf(
            Role.USER to "问题", Role.ASSISTANT to "第一行\n第二行",
            Role.USER to "问题", Role.ASSISTANT to "第二次回答",
        )
        val lines = voiceLines(saved, "", "")
        assertEquals(listOf(true, false, true, false), lines.map { it.mine })
        assertEquals(saved.map { it.second }, lines.map { it.text })
        assertFalse(lines.any { it.draft })
    }

    @Test fun streamingMessagesAreNotAppendedToRecordedHistory() {
        val saved = listOf(Role.USER to "hello", Role.ASSISTANT to "Hi")
        assertEquals(2, voiceLines(saved, "  ", "\n").size)
        assertEquals(VoiceLine(true, "new", true), voiceLines(saved, "new", "").last())
        assertEquals(VoiceLine(false, "answer", true), voiceLines(saved, "new", "answer").last())
        assertEquals(2, saved.size)
        assertEquals(2, voiceLines(saved, "", "").size)
    }

    @Test fun unansweredAndInterruptedQuestionsAreNotPairedByIndex() {
        val saved = listOf(Role.USER to "first", Role.USER to "next")
        val rows = voiceLines(saved, "", "response to next")
        assertEquals(listOf("first", "next", "response to next"), rows.map { it.text })
        assertEquals(listOf(true, true, false), rows.map { it.mine })
        assertEquals(listOf(false, false, true), rows.map { it.draft })
    }
}
