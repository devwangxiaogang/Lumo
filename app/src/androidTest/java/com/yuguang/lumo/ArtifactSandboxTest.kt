package com.yuguang.lumo

import android.webkit.WebView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.yuguang.lumo.domain.artifact.ArtifactKind
import com.yuguang.lumo.ui.artifact.ArtifactViewport
import com.yuguang.lumo.ui.artifact.ArtifactWebSandbox
import com.yuguang.lumo.ui.artifact.rememberArtifactThemeTokens
import com.yuguang.lumo.ui.theme.AiTheme
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A wholly synthetic offline page. It never requests a real network resource or device permission. */
@RunWith(AndroidJUnit4::class)
class ArtifactSandboxTest {
    @get:Rule val compose = createComposeRule()

    @Test fun localStatsAreSessionOnlyAndSwitchingItemsReplacesTheView() {
        val output = CopyOnWriteArrayList<String>()
        val viewport = ArtifactViewport()
        var page by mutableIntStateOf(1)
        compose.setContent {
            AiTheme {
                ArtifactWebSandbox(
                    kind = ArtifactKind.HTML,
                    code = SAMPLE,
                    originKey = "saved-$page",
                    themeTokens = rememberArtifactThemeTokens(),
                    reloadKey = 0,
                    onConsoleMessage = { output.add(it) },
                    modifier = Modifier.fillMaxSize(),
                    viewport = viewport,
                )
            }
        }
        fun waitForPage(count: Int) {
            compose.waitUntil(timeoutMillis = 15_000) {
                output.count { it.endsWith("READY") || it.endsWith("BAD") } >= count
            }
            assertTrue(output.toString(), output.count { it.endsWith("READY") } == count)
        }
        waitForPage(1)
        val first: WebView = compose.runOnIdle {
            val view = requireNotNull(viewport.view)
            assertTrue(view.settings.blockNetworkLoads)
            assertFalse(view.settings.domStorageEnabled)
            assertFalse(view.settings.allowFileAccess)
            assertFalse(view.settings.allowContentAccess)
            page = 2
            view
        }
        waitForPage(2)
        compose.runOnIdle { assertNotSame(first, requireNotNull(viewport.view)) }
    }

    private companion object {
        const val SAMPLE = """<!doctype html><html><head><title>Demo</title></head><body>
            <script>
            (function(){
              var ok=false;
              try {
                var clean=localStorage.getItem('score')===null && sessionStorage.getItem('note')===null;
                localStorage.setItem('score','2048');
                sessionStorage.setItem('note','完成');
                var limited=false;
                try{localStorage.setItem('too-big','x'.repeat(16500));}catch(e){limited=e.name==='QuotaExceededError';}
                ok=clean && limited && location.origin==='null' && localStorage.getItem('score')==='2048'
                   && sessionStorage.getItem('note')==='完成' && window.LUMO_THEME!=null;
              } catch(e) {}
              console.warn(ok?'READY':'BAD');
            })();
            </script></body></html>"""
    }
}
