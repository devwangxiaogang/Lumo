package com.yuguang.lumo.data.remote

import java.io.EOFException
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Only the upgrade listener can create this before onOpen. Never retry a
 * negotiated session, a provider request, an HTTP status or a TLS failure. */
internal class VoiceUpgradeEof(message: String, cause: Throwable) : IOException(message, cause)

internal fun isVoiceUpgradeEof(
    error: Throwable,
    managed: Boolean,
    opened: Boolean,
    hasResponse: Boolean,
    current: Boolean,
): Boolean =
    managed && !opened && !hasResponse && current && error is IOException && error !is SSLException &&
        (error is EOFException || error.cause is EOFException ||
            error.message?.startsWith("unexpected end of stream", ignoreCase = true) == true)

internal suspend fun <T> recoverVoiceUpgrade(open: suspend (Boolean) -> T): T =
    try {
        open(false)
    } catch (_: VoiceUpgradeEof) {
        currentCoroutineContext().ensureActive()
        open(true)
    }

/**
 * A live socket is dedicated to one call. Do not share idle connections or a
 * session cache with short HTTPS requests. Keep the configured trust manager,
 * hostname verification, pins, route guards, dispatcher and proxy selection.
 */
internal fun freshVoiceConnection(base: OkHttpClient): OkHttpClient {
    val trust = checkNotNull(base.x509TrustManager)
    val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
    return base.newBuilder()
        .sslSocketFactory(tls.socketFactory, trust)
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .retryOnConnectionFailure(false)
        .build()
}
