package com.yuguang.lumo.data.remote

import okhttp3.WebSocket
import okhttp3.WebSocketListener

/** OkHttp waits for both close frames before delivering onClosed. */
internal abstract class SpeechWebSocketListener : WebSocketListener() {
    final override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        // Never echo provider text or reserved local codes such as 1005.
        webSocket.close(1000, null)
    }
}
