package com.yuguang.lumo

import com.yuguang.lumo.data.ArtifactStageBus
import com.yuguang.lumo.data.LiveArtifactDraft
import com.yuguang.lumo.domain.artifact.ArtifactKind
import org.junit.Assert.*
import org.junit.Test

class ArtifactStageBusTest {
    @Test fun previewsInOneMessageStaySeparateAndOldSaveCannotTagNewDraft() {
        val bus = ArtifactStageBus()
        val a = LiveArtifactDraft("A", ArtifactKind.HTML, "<p>A</p>", messageId = 7)
        val b = LiveArtifactDraft("B", ArtifactKind.HTML, "<p>B</p>", messageId = 7)
        assertNotEquals(a.sandboxKey, b.sandboxKey)
        bus.openLive(a)
        bus.openLive(b)
        bus.updateSavedId(a.sandboxKey, 3)
        assertNull(bus.current.value?.savedId)
        bus.updateSavedId(b.sandboxKey, 8)
        assertEquals(8L, bus.current.value?.savedId ?: -1L)
        assertEquals(b.sandboxKey, bus.current.value?.sandboxKey)
    }
}
