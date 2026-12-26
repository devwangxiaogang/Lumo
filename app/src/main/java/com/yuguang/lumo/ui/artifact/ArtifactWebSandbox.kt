package com.yuguang.lumo.ui.artifact

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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

/**
 * 严格断网沙盒 WebView：
 * - 注入离线 CSP；
 * - 拦截一切外网请求（仅放行 data: / blob:）；
 * - 禁止跳出沙盒、禁止文件/内容 URI 访问、禁止弹窗；
 * - 主题/皮肤切换时走 JS 热更新，不中断微应用内部状态。
 */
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
) {
    val latestOnConsole by rememberUpdatedState(onConsoleMessage)
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var lastLoadSignature by remember(originKey) { mutableStateOf<Triple<ArtifactKind, String, Int>?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.let { view ->
                view.stopLoading()
                view.destroy()
            }
            webViewRef = null
        }
    }

    LaunchedEffect(webViewRef, kind, code, reloadKey, originKey) {
        val view = webViewRef ?: return@LaunchedEffect
        val signature = Triple(kind, code, reloadKey)
        if (lastLoadSignature != signature) {
            lastLoadSignature = signature
            val safeKey = originKey.filter { it.isLetterOrDigit() || it == '-' }.ifBlank { "live" }
            val html = ArtifactShell.wrap(kind, code, themeTokens)
            view.loadDataWithBaseURL(
                "https://artifact-$safeKey.lumo.local/",
                html,
                "text/html",
                "UTF-8",
                null,
            )
        }
    }

    LaunchedEffect(webViewRef, themeTokens) {
        val view = webViewRef ?: return@LaunchedEffect
        if (lastLoadSignature != null) {
            view.evaluateJavascript(ArtifactShell.themeUpdateScript(themeTokens), null)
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
                    domStorageEnabled = true
                    blockNetworkLoads = true
                    allowFileAccess = false
                    allowContentAccess = false
                    setSupportMultipleWindows(false)
                    javaScriptCanOpenWindowsAutomatically = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    mediaPlaybackRequiresUserGesture = false
                    builtInZoomControls = true
                    displayZoomControls = false
                    useWideViewPort = true
                    loadWithOverviewMode = true
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): WebResourceResponse? {
                        val scheme = request?.url?.scheme?.lowercase(Locale.US).orEmpty()
                        if (scheme == "data" || scheme == "blob") return null
                        return WebResourceResponse(
                            "text/plain",
                            "utf-8",
                            403,
                            "Offline Sandbox",
                            emptyMap(),
                            ByteArrayInputStream(ByteArray(0)),
                        )
                    }

                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): Boolean = true
                }
                webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                        if (consoleMessage != null &&
                            (consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.ERROR ||
                                consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.WARNING)
                        ) {
                            val line = consoleMessage.lineNumber()
                            latestOnConsole("[L$line] ${consoleMessage.message().orEmpty()}")
                        }
                        return true
                    }
                }
                webViewRef = this
            }
        },
        update = { view ->
            if (webViewRef !== view) webViewRef = view
        },
    )
}
