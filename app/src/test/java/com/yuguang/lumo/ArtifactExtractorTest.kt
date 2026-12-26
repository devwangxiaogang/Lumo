package com.yuguang.lumo

import com.yuguang.lumo.domain.artifact.ArtifactExtractor
import com.yuguang.lumo.domain.artifact.ArtifactKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtifactExtractorTest {

    @Test
    fun `detects html svg xml-svg and mermaid blocks`() {
        val html = "<!DOCTYPE html><html><head><title>Loan Calc</title></head><body><button>Go</button></body></html>"
        assertEquals(ArtifactKind.HTML, ArtifactExtractor.detectKind("html", html))
        assertEquals(ArtifactKind.HTML, ArtifactExtractor.detectKind("artifact", "<div>ok</div>"))
        assertEquals(ArtifactKind.SVG, ArtifactExtractor.detectKind("svg", "<svg viewBox='0 0 10 10'></svg>"))
        assertEquals(ArtifactKind.SVG, ArtifactExtractor.detectKind("xml", "<svg width='10'></svg>"))
        assertEquals(ArtifactKind.MERMAID, ArtifactExtractor.detectKind("mermaid", "flowchart TD\n A-->B"))
    }

    @Test
    fun `rejects tiny inline html snippets and plain xml or kotlin`() {
        assertNull(ArtifactExtractor.detectKind("html", "<div>hi</div>"))
        assertNull(ArtifactExtractor.detectKind("xml", "<manifest><application/></manifest>"))
        assertNull(ArtifactExtractor.detectKind("kotlin", "fun main() = println(1)"))
        assertNull(ArtifactExtractor.detectKind("mermaid", "   "))
    }

    @Test
    fun `infers titles across html svg and mermaid`() {
        assertEquals(
            "房贷计算器",
            ArtifactExtractor.inferTitle(
                ArtifactKind.HTML,
                "<html><head><title>  房贷计算器  </title></head></html>",
            ),
        )
        assertEquals(
            "Interactive Heading",
            ArtifactExtractor.inferTitle(
                ArtifactKind.HTML,
                "<div><h1><span>Interactive</span> Heading</h1></div>",
            ),
        )
        assertEquals(
            "Seal Emblem",
            ArtifactExtractor.inferTitle(
                ArtifactKind.SVG,
                "<svg><title>Seal Emblem</title><circle r='5'/></svg>",
            ),
        )
        assertEquals(
            "Budget Breakdown",
            ArtifactExtractor.inferTitle(
                ArtifactKind.MERMAID,
                "pie title Budget Breakdown\n\"Rent\" : 50",
            ),
        )
        assertEquals(
            "Sequence Diagram",
            ArtifactExtractor.inferTitle(
                ArtifactKind.MERMAID,
                "sequenceDiagram\nA->>B: Hi",
            ),
        )
    }

    @Test
    fun `extracts multiple artifacts in order`() {
        val md = """
            Here is a chart and a mini-app:
            ```mermaid
            flowchart LR
              A[Start] --> B[End]
            ```
            And plain code:
            ```kotlin
            val x = 1
            ```
            ```html
            <!DOCTYPE html><html><head><title>Counter</title></head><body><button id="b">0</button></body></html>
            ```
        """.trimIndent()
        val found = ArtifactExtractor.extractAll(md)
        assertEquals(2, found.size)
        assertEquals(0, found[0].index)
        assertEquals(ArtifactKind.MERMAID, found[0].kind)
        assertEquals(1, found[1].index)
        assertEquals(ArtifactKind.HTML, found[1].kind)
        assertEquals("Counter", found[1].title)
        assertTrue(ArtifactExtractor.hasArtifact(md))
        assertFalse(ArtifactExtractor.hasArtifact("Just text\n```kotlin\nval a = 1\n```"))
    }
}
