package com.yuguang.lumo

import com.yuguang.lumo.data.PhotoLines
import com.yuguang.lumo.ui.translate.fitPhoto
import org.junit.Assert.*
import org.junit.Test

class PhotoOverlayGeometryTest {
    @Test fun portraitAndLandscapeUseImageNotLetterboxCoordinates() {
        val portrait = fitPhoto(400f, 400f, 0.5f)
        assertEquals(100f, portrait.left, 0.001f)
        assertEquals(150f, portrait.x(0.25f), 0.001f)
        assertEquals(300f, portrait.y(0.75f), 0.001f)
        val landscape = fitPhoto(400f, 400f, 2f)
        assertEquals(100f, landscape.top, 0.001f)
        assertEquals(100f, landscape.x(0.25f), 0.001f)
        assertEquals(250f, landscape.y(0.75f), 0.001f)
    }

    @Test fun explicitNoTextResponseDoesNotBecomeFakeOcr() {
        val parsed = PhotoLines.parse("""{"lines":[]}""")
        assertTrue(parsed.lines.isEmpty())
        assertFalse(parsed.fallback)
    }
}
