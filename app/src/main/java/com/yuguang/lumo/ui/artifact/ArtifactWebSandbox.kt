package com.yuguang.lumo.ui.artifact

import android.annotation.SuppressLint
import android.util.Base64
import android.view.ViewGroup
import android.webkit.PermissionRequest
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import com.yuguang.lumo.domain.artifact.ArtifactKind
import com.yuguang.lumo.domain.artifact.ArtifactShell
import com.yuguang.lumo.domain.artifact.ArtifactThemeTokens
import com.yuguang.lumo.ui.theme.LocalLumoPalette
import com.yuguang.lumo.ui.theme.LocalSkin
import java.io.ByteArrayInputStream
import java.util.Locale

/** 把当前 Compose 主题 + 皮肤色板转换为沙盒可读取的 `#RRGGBB` 令牌。 */
@Composable
fun rememberArtifactThemeTokens(): ArtifactThemeTokens {
    val scheme = MaterialTheme.colorScheme
    val palette = LocalLumoPalette.current
    val skin = LocalSkin.current
    val dark = scheme.background.luminance() < 0.5f
    return remember(scheme, palette, skin, dark) {
        ArtifactThemeTokens(
            bg = scheme.background.toHexRgb(),
            surface = scheme.surface.toHexRgb(),
            surfaceVariant = scheme.surfaceVariant.toHexRgb(),
            ink = scheme.onSurface.toHexRgb(),
            subInk = scheme.onSurfaceVariant.toHexRgb(),
            primary = scheme.primary.toHexRgb(),
            cinnabar = palette.cinnabar.toHexRgb(),
            gold = palette.gold.toHexRgb(),
            outline = scheme.outline.toHexRgb(),
            skinId = skin.id,
            dark = dark,
        )
    }
}

private fun Color.toHexRgb(): String {
    val rgb = toArgb() and 0x00FF_FFFF
    return String.format(Locale.US, "#%06X", rgb)
}

/** The native editor can read a scroll offset, never page contents or JavaScript values. */
class ArtifactViewport {
    internal var view: WebView? = null
    internal fun position(): Int = (view?.scrollY ?: 0).coerceIn(0, ArtifactRules.MAX_SCROLL)
    internal fun goTo(position: Int) { view?.scrollTo(0, position.coerceIn(0, ArtifactRules.MAX_SCROLL)) }
}

/**
 * Run in a new opaque data: origin. Never use a shared HTTPS host or export this in-memory
 * storage shim. It lets existing localStorage.getItem/setItem widgets run during the session.
 */
internal object OfflineArtifactPage {
    private const val EXTRA_CSP =
        " form-action 'none'; base-uri 'none'; object-src 'none'; worker-src 'none'; child-src 'none';"
    private const val SESSION_STORAGE = """
<script>(function(){
  'use strict';
  function install(name) {
    var entries=new Map(), used=0;
    var api={
      get length(){return entries.size;},
      key:function(i){var value=Array.from(entries.keys())[i];return value===undefined?null:value;},
      getItem:function(k){k=String(k);return entries.has(k)?entries.get(k):null;},
      removeItem:function(k){k=String(k);if(entries.has(k)){used-=k.length+entries.get(k).length;entries.delete(k);}},
      clear:function(){entries.clear();used=0;},
      setItem:function(k,v){
        k=String(k);v=String(v);
        var total=used+(entries.has(k)?-entries.get(k).length:k.length)+v.length;
        if(total>16384||(!entries.has(k)&&entries.size>=64))throw new DOMException('Session limit','QuotaExceededError');
        entries.set(k,v);used=total;
      }
    };
    try{Object.defineProperty(window,name,{value:Object.freeze(api),configurable:false});}catch(ignore){}
  }
  install('localStorage');install('sessionStorage');
})();</script>
"""

    fun wrap(kind: ArtifactKind, code: String, theme: ArtifactThemeTokens): String = buildString {
        // Place the stricter policy before all untrusted document bytes, even for malformed full HTML.
        append("<!doctype html><meta charset=\"utf-8\"><meta http-equiv=\"Content-Security-Policy\" content=\"")
        append(ArtifactShell.OFFLINE_CSP)
        append(EXTRA_CSP)
        append("\">")
        if (kind == ArtifactKind.HTML) append(SESSION_STORAGE)
        append(ArtifactShell.wrap(kind, code, theme))
    }
}

/** One WebView per artifact/revision, no Java bridge, no device permissions or persistent DOM storage. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ArtifactWebSandbox(
    kind: ArtifactKind,
    code: String,
    originKey: String,
    themeTokens: ArtifactThemeTokens,
    reloadKey: Int,
    onConsoleMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
    viewport: ArtifactViewport = remember { ArtifactViewport() },
) {
    val latestOnConsole by rememberUpdatedState(onConsoleMessage)
    key(originKey, kind, code, reloadKey) {
        var lastTheme by remember { mutableStateOf(themeTokens) }
        LaunchedEffect(themeTokens) {
            if (lastTheme != themeTokens) {
                lastTheme = themeTokens
                viewport.view?.evaluateJavascript(ArtifactShell.themeUpdateScript(themeTokens), null)
            }
        }
        AndroidView(
            modifier = modifier,
            factory = { context ->
                WebView(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = false
                        blockNetworkLoads = true
                        allowFileAccess = false
                        allowContentAccess = false
                        setGeolocationEnabled(false)
                        setSupportMultipleWindows(false)
                        javaScriptCanOpenWindowsAutomatically = false
                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        mediaPlaybackRequiresUserGesture = true
                        builtInZoomControls = true
                        displayZoomControls = false
                        useWideViewPort = true
                        loadWithOverviewMode = true
                        cacheMode = WebSettings.LOAD_NO_CACHE
                    }
                    setDownloadListener { _, _, _, _, _ -> }
                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest?,
                        ): WebResourceResponse? {
                            val scheme = request?.url?.scheme?.lowercase(Locale.US)
                            if (scheme == "data" || scheme == "blob") return null
                            return WebResourceResponse(
                                "text/plain", "utf-8", 403, "Offline Sandbox",
                                emptyMap(), ByteArrayInputStream(ByteArray(0)),
                            )
                        }

                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?,
                        ): Boolean = true
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onPermissionRequest(request: PermissionRequest) { request.deny() }

                        override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                            if (consoleMessage != null && viewport.view === this@apply &&
                                (consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.ERROR ||
                                    consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.WARNING)
                            ) {
                                val line = consoleMessage.lineNumber()
                                latestOnConsole("[L$line] ${consoleMessage.message().orEmpty().take(400)}")
                            }
                            return true
                        }
                    }
                    viewport.view = this
                    val html = OfflineArtifactPage.wrap(kind, code, themeTokens)
                    loadData(Base64.encodeToString(html.toByteArray(Charsets.UTF_8), Base64.NO_WRAP), "text/html", "base64")
                }
            },
            onReset = null,
            onRelease = { view ->
                if (viewport.view === view) viewport.view = null
                view.stopLoading()
                view.webChromeClient = null
                view.destroy()
            },
            update = {},
        )
    }
}
