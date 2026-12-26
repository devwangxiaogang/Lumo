package com.yuguang.lumo

import com.yuguang.lumo.data.PhotoLines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PhotoLinesBoxTest {

    @Test
    fun `parses normalized 0-1 bounding box`() {
        val raw = """{"lines":[{"text":"Exit","translation":"出口","box":[0.1,0.2,0.5,0.15]}]}"""
        val result = PhotoLines.parse(raw)
        assertEquals(1, result.lines.size)
        val box = result.lines[0].box
        assertNotNull(box)
        assertEquals(0.1f, box!!.x, 0.001f)
        assertEquals(0.2f, box.y, 0.001f)
        assertEquals(0.5f, box.w, 0.001f)
        assertEquals(0.15f, box.h, 0.001f)
    }

    @Test
    fun `normalizes 0-1000 bbox scale`() {
        val raw = """{"lines":[{"text":"Open","translation":"营业中","bbox":[100,250,400,100]}]}"""
        val box = PhotoLines.parse(raw).lines[0].box
        assertNotNull(box)
        assertEquals(0.1f, box!!.x, 0.001f)
        assertEquals(0.25f, box.y, 0.001f)
        assertEquals(0.4f, box.w, 0.001f)
        assertEquals(0.1f, box.h, 0.001f)
    }

    @Test
    fun `missing or degenerate box falls back to null`() {
        val raw = """{"lines":[{"text":"A","translation":"甲"},{"text":"B","translation":"乙","box":[0.2,0.2,0,0.1]}]}"""
        val lines = PhotoLines.parse(raw).lines
        assertNull(lines[0].box)
        assertNull(lines[1].box)
    }
}
