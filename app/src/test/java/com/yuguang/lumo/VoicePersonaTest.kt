package com.yuguang.lumo

import com.yuguang.lumo.domain.model.Role
import com.yuguang.lumo.domain.voice.VoicePersonaId
import com.yuguang.lumo.domain.voice.VoicePersonas
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePersonaTest {

    @Test
    fun `all four personas have bilingual prompts`() {
        assertEquals(4, VoicePersonas.all.size)
        VoicePersonaId.entries.forEach { id ->
            val p = VoicePersonas.of(id)
            assertTrue(p.systemPrompt(false).isNotBlank())
            assertTrue(p.systemPrompt(true).isNotBlank())
        }
    }

    @Test
    fun `normalizeTranscript trims and keeps only user and assistant turns`() {
        val out = VoicePersonas.normalizeTranscript(
            listOf(
                Role.SYSTEM to "ignored",
                Role.USER to "  hello  ",
                Role.ASSISTANT to "   ",
                Role.ASSISTANT to "hi there",
            ),
        )
        assertEquals(
            listOf(Role.USER to "hello", Role.ASSISTANT to "hi there"),
            out,
        )
    }
}
