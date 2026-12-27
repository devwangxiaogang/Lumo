package com.yuguang.lumo

import com.yuguang.lumo.domain.artifact.Artifact
import com.yuguang.lumo.domain.artifact.ArtifactKind
import com.yuguang.lumo.domain.artifact.ArtifactThemeTokens
import com.yuguang.lumo.ui.artifact.ArtifactRules
import com.yuguang.lumo.ui.artifact.MarkOwner
import com.yuguang.lumo.ui.artifact.OfflineArtifactPage
import com.yuguang.lumo.ui.artifact.ReadingMark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtifactProgressTest {
    private val owner = MarkOwner(7, 10)
    private val item = Artifact(7, "Daily", ArtifactKind.HTML, "<div>OK</div>")
    private val colors = ArtifactThemeTokens(
        "#000000", "#111111", "#222222", "#333333", "#444444",
        "#555555", "#666666", "#777777", "#888888", "apple", true,
    )

    @Test fun shortcutsRequireASavedAndRenderableItem() {
        assertTrue(ArtifactRules.canPin(item))
        assertFalse(ArtifactRules.canPin(item.copy(id = 0L)))
        assertFalse(ArtifactRules.canPin(item.copy(code = "  ")))
        assertFalse(ArtifactRules.canPin(item.copy(code = "not html")))
        assertFalse(ArtifactRules.canPin(item.copy(kind = ArtifactKind.SVG)))
        assertTrue(ArtifactRules.canPin(item.copy(kind = ArtifactKind.SVG, code = "<svg></svg>")))
        assertTrue(ArtifactRules.canPin(item.copy(kind = ArtifactKind.MERMAID, code = "%% note\nflowchart LR\nA-->B")))
        assertFalse(ArtifactRules.canPin(item.copy(kind = ArtifactKind.MERMAID, code = "unsupportedDiagram")))
    }

    @Test fun shortcutIdentityIsStableAndDoesNotExposeNotesOrContents() {
        assertEquals("lumo_artifact_7", ArtifactRules.shortcutId(item.id))
        assertEquals(ArtifactRules.shortcutId(item.id), ArtifactRules.shortcutId(item.copy(title = "Revised").id))
        assertTrue(runCatching { ArtifactRules.shortcutId(0L) }.isFailure)
        assertEquals("HTML", ArtifactRules.label(item.copy(title = "  \n "), 18))
        assertEquals("📌 笔记", ArtifactRules.label(item.copy(title = "📌\u202e笔记"), 4))
        assertEquals("📌", ArtifactRules.label(item.copy(title = "📌下一项"), 1))
    }

    @Test fun ownerAndCreationMustBothMatch() {
        val mark = ReadingMark("从第六段继续\n版本 2", 409)
        val bytes = ArtifactRules.encode(owner, mark)
        assertEquals(mark, ArtifactRules.decode(owner, bytes))
        assertNull(ArtifactRules.decode(owner.copy(id = 8), bytes))
        assertNull(ArtifactRules.decode(owner.copy(createdAt = 11), bytes))
        assertTrue(runCatching { MarkOwner(0, 13) }.isFailure)
    }

    @Test fun boundBothUserInputAndOnDiskValue() {
        val limit = ReadingMark("满".repeat(ArtifactRules.NOTE_CHARS), ArtifactRules.MAX_SCROLL)
        val bytes = ArtifactRules.encode(owner, limit)
        assertTrue(bytes.size <= ArtifactRules.MAX_BYTES)
        assertEquals(limit, ArtifactRules.decode(owner, bytes))
        assertTrue(runCatching { ArtifactRules.encode(owner, limit.copy(note = limit.note + "x")) }.isFailure)
        assertTrue(runCatching { ArtifactRules.encode(owner, limit.copy(scrollY = -1)) }.isFailure)
        assertTrue(runCatching { ArtifactRules.encode(owner, limit.copy(scrollY = ArtifactRules.MAX_SCROLL + 1)) }.isFailure)
    }

    @Test fun rejectCorruptOrOversizeMarksWithoutRendering() {
        val bytes = ArtifactRules.encode(owner, ReadingMark("x", 11))
        assertNull(ArtifactRules.decode(owner, bytes.copyOf(bytes.size - 1)))
        assertNull(ArtifactRules.decode(owner, bytes + 1.toByte()))
        assertNull(ArtifactRules.decode(owner, ByteArray(ArtifactRules.MAX_BYTES + 1)))
        assertNull(ArtifactRules.decode(owner, bytes.apply { this[0] = 77 }))
    }

    @Test fun policyPrecedesMalformedPageAndBlocksFormsAndWorkers() {
        val original = "<script>untrusted()</script><html><head></head><body>hi</body></html>"
        val page = OfflineArtifactPage.wrap(ArtifactKind.HTML, original, colors)
        assertTrue(page.indexOf("Content-Security-Policy") in 0 until page.indexOf("untrusted()"))
        listOf("connect-src", "frame-src", "form-action", "object-src", "worker-src", "base-uri").forEach {
            assertTrue(page.contains("$it 'none'"))
        }
        assertTrue(page.contains("install('localStorage')"))
        assertTrue(page.contains("QuotaExceededError"))
        assertFalse(page.contains("addJavascriptInterface"))
    }
}
