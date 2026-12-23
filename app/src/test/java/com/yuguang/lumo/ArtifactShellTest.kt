package com.yuguang.lumo

import com.yuguang.lumo.domain.artifact.ArtifactKind
import com.yuguang.lumo.domain.artifact.ArtifactShell
import com.yuguang.lumo.domain.artifact.ArtifactThemeTokens
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtifactShellTest {

    private val lumosLight = ArtifactThemeTokens(
        bg = "#F2EADA",
        surface = "#FAF5EA",
        surfaceVariant = "#EDE6D6",
        ink = "#232A26",
        subInk = "#4C574F",
        primary = "#35626E",
        cinnabar = "#B23A2E",
        gold = "#B08A4A",
        outline = "#D9D2C0",
        skinId = "lumo",
        dark = false,
    )

    private val arcaneDark = ArtifactThemeTokens(
        bg = "#0B1020",
        surface = "#141A2E",
        surfaceVariant = "#1E263C",
        ink = "#EFE9D8",
        subInk = "#B0B3CC",
        primary = "#9AA6DE",
        cinnabar = "#D2643F",
        gold = "#D6AE5C",
        outline = "#3A4468",
        skinId = "arcane",
        dark = true,
    )

    @Test
    fun `html fragment gets offline csp and dual-skin theme vars`() {
        val wrapped = ArtifactShell.wrap(
            ArtifactKind.HTML,
            "<div class='card'><button>Click me</button></div>",
            lumosLight,
        )
        assertTrue(wrapped.contains("Content-Security-Policy"))
        assertTrue(wrapped.contains("connect-src 'none'"))
        assertTrue(wrapped.contains("--lumo-bg:#F2EADA"))
        assertTrue(wrapped.contains("--lumo-cinnabar:#B23A2E"))
        assertTrue(wrapped.contains("window.LUMO_THEME="))
        assertTrue(wrapped.contains("data-lumo-skin=\"lumo\""))
        assertTrue(wrapped.contains("color-scheme:light"))
        assertTrue(wrapped.contains("<button>Click me</button>"))
    }

    @Test
    fun `full html document keeps structure and injects csp inside head`() {
        val doc = "<!DOCTYPE html><html><head><title>App</title></head><body><h1>Hello</h1></body></html>"
        val wrapped = ArtifactShell.wrap(ArtifactKind.HTML, doc, arcaneDark)
        assertTrue(wrapped.contains("<head><meta charset=\"utf-8\">"))
        assertTrue(wrapped.contains("connect-src 'none'"))
        assertTrue(wrapped.contains("--lumo-bg:#0B1020"))
        assertTrue(wrapped.contains("color-scheme:dark"))
        assertTrue(wrapped.contains("<title>App</title>"))
    }

    @Test
    fun `svg and mermaid wrap offline with no external cdn`() {
        val svgHtml = ArtifactShell.wrap(ArtifactKind.SVG, "<svg viewBox='0 0 10 10'><circle r='4'/></svg>", lumosLight)
        assertTrue(svgHtml.contains("lumo-svg-stage"))
        assertTrue(svgHtml.contains("connect-src 'none'"))
        assertFalse(svgHtml.contains("https://cdn"))

        val mermaidSrc = "flowchart TD\n  A[Start] --> B[Done]</script>"
        val mermaidHtml = ArtifactShell.wrap(ArtifactKind.MERMAID, mermaidSrc, arcaneDark)
        assertTrue(mermaidHtml.contains("__LUMO_MERMAID_SRC__"))
        assertTrue(mermaidHtml.contains("renderFlow"))
        assertTrue(mermaidHtml.contains("renderSequence"))
        assertTrue(mermaidHtml.contains("renderPie"))
        assertTrue(mermaidHtml.contains("renderMindmap"))
        // Escaped `<` prevents premature </script> breakout.
        assertFalse(mermaidHtml.contains("B[Done]</script>"))
        assertTrue(mermaidHtml.contains("\\u003C/script\\u003E"))
    }

    @Test
    fun `themeUpdateScript updates css variables and dispatches custom event`() {
        val js = ArtifactShell.themeUpdateScript(arcaneDark)
        assertTrue(js.contains("setProperty('--lumo-bg',t.bg)"))
        assertTrue(js.contains("setProperty('--lumo-gold',t.gold)"))
        assertTrue(js.contains("lumo-theme-change"))
        assertTrue(js.contains("\"skinId\":\"arcane\""))
        assertTrue(js.contains("\"dark\":true"))
    }
}
