package com.yuguang.lumo

import com.yuguang.lumo.data.remote.VoiceUpgradeEof
import com.yuguang.lumo.data.remote.freshVoiceConnection
import com.yuguang.lumo.data.remote.isVoiceUpgradeEof
import com.yuguang.lumo.data.remote.recoverVoiceUpgrade
import java.io.EOFException
import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class VoiceHandshakeTest {
    @Test fun onlyAClosedManagedSocketBeforeHttpUpgradeCanBeRecovered() {
        val eof = IOException("unexpected end of stream on a connection", EOFException())
        assertTrue(isVoiceUpgradeEof(eof, true, false, false, true))
        assertFalse(isVoiceUpgradeEof(eof, false, false, false, true))
        assertFalse(isVoiceUpgradeEof(eof, true, true, false, true))
        assertFalse(isVoiceUpgradeEof(eof, true, false, true, true))
        assertFalse(isVoiceUpgradeEof(eof, true, false, false, false))
        for (error in listOf(
            SSLHandshakeException("unexpected end of stream").apply { initCause(EOFException()) },
            SocketTimeoutException(), IOException("Canceled"), CancellationException(),
        )) assertFalse(isVoiceUpgradeEof(error, true, false, false, true))
    }

    @Test fun openingFailureCanUseExactlyOneFreshSocket() = runBlocking {
        val attempts = mutableListOf<Boolean>()
        val active = recoverVoiceUpgrade { fresh ->
            attempts.add(fresh)
            if (!fresh) throw VoiceUpgradeEof("lost", EOFException())
            "open"
        }
        assertEquals("open", active)
        assertEquals(listOf(false, true), attempts)
    }

    @Test fun aSecondFailureAndAllOrdinaryErrorsAreTerminal() = runBlocking {
        for (error in listOf(VoiceUpgradeEof("lost", EOFException()), IOException("failed"), CancellationException())) {
            var attempts = 0
            val result = runCatching {
                recoverVoiceUpgrade<Unit> {
                    attempts++
                    throw error
                }
            }
            assertSame(error, result.exceptionOrNull())
            assertEquals(if (error is VoiceUpgradeEof) 2 else 1, attempts)
        }
    }

    @Test fun freshVoiceSocketRetainsVerificationAndNetworkGuards() {
        val client = okhttp3.OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false)
            .addInterceptor { chain -> chain.proceed(chain.request()) }
            .addNetworkInterceptor { chain -> chain.proceed(chain.request()) }
            .build()
        val fresh = freshVoiceConnection(client)
        assertNotSame(client.connectionPool, fresh.connectionPool)
        assertNotSame(client.sslSocketFactory, fresh.sslSocketFactory)
        assertSame(client.x509TrustManager, fresh.x509TrustManager)
        assertSame(client.hostnameVerifier, fresh.hostnameVerifier)
        assertEquals(client.certificatePinner, fresh.certificatePinner)
        assertEquals(client.connectionSpecs, fresh.connectionSpecs)
        assertSame(client.proxySelector, fresh.proxySelector)
        assertSame(client.dispatcher, fresh.dispatcher)
        assertEquals(client.interceptors, fresh.interceptors)
        assertEquals(client.networkInterceptors, fresh.networkInterceptors)
        assertFalse(fresh.followRedirects)
        assertFalse(fresh.followSslRedirects)
        assertFalse(fresh.retryOnConnectionFailure)
    }
}
