package com.yuguang.lumo

import com.yuguang.lumo.domain.council.CouncilEngine
import com.yuguang.lumo.domain.council.CouncilEntry
import com.yuguang.lumo.domain.council.CouncilEntryKind
import com.yuguang.lumo.domain.council.CouncilSeatCodec
import com.yuguang.lumo.domain.council.defaultCouncilSeats
import com.yuguang.lumo.domain.model.MessageStatus
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CouncilEngineTest {

    @Test
    fun `seat codec round trips presets`() {
        val seats = defaultCouncilSeats(ProviderId.GEMINI, "gemini-helium", isEnglish = false)
        assertEquals(4, seats.size)
        val encoded = CouncilSeatCodec.encode(seats)
        val decoded = CouncilSeatCodec.decode(encoded)
        assertEquals(seats, decoded)
    }

    @Test
    fun `rebuttal excludes own latest statement and includes interjection`() {
        val seats = defaultCouncilSeats(ProviderId.FREE, "test-model", isEnglish = true)
        val entries = listOf(
            CouncilEntry(1, 1, 1, seats[0].id, seats[0].name, seats[0].roleTitle, ProviderId.FREE, "m", CouncilEntryKind.OPENING, "Architect thesis ALPHA"),
            CouncilEntry(2, 1, 1, seats[1].id, seats[1].name, seats[1].roleTitle, ProviderId.FREE, "m", CouncilEntryKind.OPENING, "PM thesis BETA"),
        )
        val msgs = CouncilEngine.buildRebuttalMessages(
            topic = "Native vs Cross-Platform",
            seat = seats[0],
            round = 2,
            priorEntries = entries,
            interjection = "Consider offline reliability",
            isEnglish = true,
        )
        assertEquals(Role.SYSTEM, msgs[0].role)
        val userText = msgs[1].text
        assertTrue(userText.contains("PM thesis BETA"))
        assertFalse(userText.contains("Architect thesis ALPHA"))
        assertTrue(userText.contains("Consider offline reliability"))
    }

    @Test
    fun `verdict and decision artifact prompts include completed statements`() {
        val seats = defaultCouncilSeats(ProviderId.FREE, "m", isEnglish = false)
        val entries = listOf(
            CouncilEntry(1, 1, 1, seats[0].id, seats[0].name, seats[0].roleTitle, ProviderId.FREE, "m", CouncilEntryKind.OPENING, "论点一", status = MessageStatus.DONE),
            CouncilEntry(2, 1, 1, seats[1].id, seats[1].name, seats[1].roleTitle, ProviderId.FREE, "m", CouncilEntryKind.OPENING, "失败内容", status = MessageStatus.FAILED),
        )
        val verdict = CouncilEngine.buildVerdictMessages("议题", seats, entries, isEnglish = false)
        assertTrue(verdict[1].text.contains("论点一"))
        assertFalse(verdict[1].text.contains("失败内容"))

        val board = CouncilEngine.buildDecisionArtifactMessages("议题", entries, isEnglish = false)
        assertTrue(board[0].text.contains("--lumo-bg"))
        assertTrue(board[0].text.contains("SVG"))
    }

    @Test
    fun `podcast speech strips markdown and prefixes speaker`() {
        val entry = CouncilEntry(
            id = 1,
            sessionId = 1,
            round = 1,
            seatId = "a",
            speakerName = "批判架构师",
            roleTitle = "系统",
            provider = ProviderId.FREE,
            model = "m",
            kind = CouncilEntryKind.OPENING,
            content = "## 结论\n**性能**更重要，详见 [文档](https://example.com)。",
        )
        val spoken = CouncilEngine.podcastSpeechText(entry, isEnglish = false)
        assertTrue(spoken.startsWith("批判架构师发言："))
        assertTrue(spoken.contains("结论 性能更重要"))
        assertTrue(spoken.contains("文档"))
        assertFalse(spoken.contains("**"))
        assertFalse(spoken.contains("https://"))
    }
}
