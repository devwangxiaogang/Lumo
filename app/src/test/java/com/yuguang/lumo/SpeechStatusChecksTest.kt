package com.yuguang.lumo

import com.yuguang.lumo.data.remote.ManagedSpeechFeature
import com.yuguang.lumo.data.remote.ManagedSpeechStatus
import com.yuguang.lumo.data.remote.SpeechStatusChecks
import com.yuguang.lumo.domain.model.GatewayConfig
import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Controlled suspensions replace the HTTP transport. No live gateway, credentials or audio. */
class SpeechStatusChecksTest {
    private val gateway = GatewayConfig(true, "https://vps.example", "lumo_" + "x".repeat(43), true, 7)
    private val accepted = ManagedSpeechStatus(tts = true, asr = true)
    private val ttl = 30_000_000_000L

    @Test fun coldWarmupAndForegroundWaitersUseOneGet() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val starts = mutableListOf<Boolean>()
        val checks = SpeechStatusChecks({ it == gateway }, { _, warm ->
            starts += warm
            release.await()
            accepted
        }, dispatcher = Dispatchers.Unconfined)
        val all = List(4) { i ->
            async(start = CoroutineStart.UNDISPATCHED) {
                checks.status(gateway, if (i == 3) null else ttl, warm = i == 0)
            }
        }
        assertTrue(checks.checking.value)
        assertEquals(listOf(true), starts)
        release.complete(Unit)
        all.forEach { assertEquals(accepted, it.await()) }
        assertFalse(checks.checking.value)
        assertNull(checks.failedRevision.value)
        assertEquals(accepted, checks.status(gateway, ttl, warm = false))
        assertEquals(1, starts.size)
        // A new explicit refresh cannot return the cache.
        assertEquals(accepted, checks.status(gateway, null, warm = false))
        assertEquals(listOf(true, false), starts)
    }

    @Test fun failedWarmupDoesNotLaunchAForegroundRetryPerWaiter() = runBlocking {
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val checks = SpeechStatusChecks({ it == gateway }, { _, _ ->
            if (++calls == 1) {
                release.await()
                throw SocketTimeoutException("fixture")
            }
            accepted
        }, dispatcher = Dispatchers.Unconfined)
        val outcomes = List(3) { i ->
            async(start = CoroutineStart.UNDISPATCHED) {
                runCatching { checks.status(gateway, ttl, warm = i == 0) }.exceptionOrNull()
            }
        }
        release.complete(Unit)
        outcomes.forEach { assertTrue(it.await() is SocketTimeoutException) }
        assertEquals(1, calls)
        assertFalse(checks.checking.value)
        assertNull(checks.snapshot.value)
        assertEquals(gateway.revision, checks.failedRevision.value)
        assertEquals(accepted, checks.status(gateway, ttl, warm = false))
        assertEquals(2, calls)
        assertNull(checks.failedRevision.value)
    }

    @Test fun errorsInvalidateEvenAnUnexpiredGrantAndExplicitDenialReplacesIt() = runBlocking {
        for (code in listOf(401, 403, 500)) {
            var calls = 0
            val checks = SpeechStatusChecks({ it == gateway }, { _, _ ->
                when (++calls) {
                    1 -> accepted
                    2 -> error("HTTP $code")
                    else -> ManagedSpeechStatus(tts = false)
                }
            }, { 0L }, Dispatchers.Unconfined)
            assertTrue(checks.status(gateway, ttl, false).tts)
            assertTrue(runCatching { checks.status(gateway, null, false) }.isFailure)
            assertNull(checks.snapshot.value)
            assertEquals(gateway.revision, checks.failedRevision.value)
            assertFalse(checks.status(gateway, ttl, false).tts)
            assertFalse(checks.status(gateway, ttl, false).allows(ManagedSpeechFeature.TTS))
            assertEquals(3, calls)
        }
    }

    @Test fun cancelFirstWaiterAndContinueForRemainingPlayback() = runBlocking {
        val release = CompletableDeferred<Unit>()
        var stopped = false
        var calls = 0
        val checks = SpeechStatusChecks({ true }, { _, _ ->
            calls++
            try {
                release.await()
                accepted
            } finally {
                stopped = true
            }
        }, dispatcher = Dispatchers.Unconfined)
        val preview = async(start = CoroutineStart.UNDISPATCHED) { checks.status(gateway, ttl, true) }
        val playback = async(start = CoroutineStart.UNDISPATCHED) { checks.status(gateway, ttl, false) }
        preview.cancelAndJoin()
        assertTrue(checks.checking.value)
        assertFalse(stopped)
        release.complete(Unit)
        assertEquals(accepted, playback.await())
        assertEquals(1, calls)
        assertTrue(stopped)
    }

    @Test fun cancelLastWaiterAbortsGetAndAllowsFreshRequest() = runBlocking {
        val aborted = CompletableDeferred<Unit>()
        var calls = 0
        val checks = SpeechStatusChecks({ true }, { _, _ ->
            if (++calls == 1) {
                try { awaitCancellation() } finally { aborted.complete(Unit) }
            }
            accepted
        }, dispatcher = Dispatchers.Unconfined)
        val first = async(start = CoroutineStart.UNDISPATCHED) { checks.status(gateway, ttl, false) }
        val second = async(start = CoroutineStart.UNDISPATCHED) { checks.status(gateway, ttl, false) }
        first.cancelAndJoin()
        assertFalse(aborted.isCompleted)
        second.cancelAndJoin()
        withTimeout(1_000) { aborted.await() }
        assertFalse(checks.checking.value)
        assertNull(checks.failedRevision.value)
        assertNull(checks.snapshot.value)
        assertTrue(checks.status(gateway, ttl, false).tts)
        assertEquals(2, calls)
    }

    @Test fun sameCredentialsNewRevisionRejectsOldLateSuccessAndDoesNotClearNewState() = runBlocking {
        val released = CompletableDeferred<Unit>()
        var active = gateway
        var calls = 0
        val checks = SpeechStatusChecks({ it == active }, { config, _ ->
            calls++
            if (config == gateway) {
                withContext(NonCancellable) { released.await() }
                accepted
            } else ManagedSpeechStatus(tts = false)
        }, dispatcher = Dispatchers.Unconfined)
        val old = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { checks.status(gateway, ttl, false) }.exceptionOrNull()
        }
        active = gateway.copy(revision = 8)
        assertFalse(checks.status(active, ttl, false).tts)
        released.complete(Unit)
        assertTrue(old.await() is CancellationException)
        assertFalse(checks.status(active, ttl, false).tts)
        assertTrue(runCatching { checks.status(gateway, ttl, false) }.exceptionOrNull() is CancellationException)
        assertEquals(2, calls)
        assertNull(checks.failedRevision.value)
    }

    @Test fun credentialSwapBeforeCompletionCannotPublishAnOldResult() = runBlocking {
        val release = CompletableDeferred<Unit>()
        var active = gateway
        val checks = SpeechStatusChecks({ it == active }, { _, _ ->
            release.await()
            accepted
        }, dispatcher = Dispatchers.Unconfined)
        val old = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { checks.status(gateway, ttl, false) }.exceptionOrNull()
        }
        active = gateway.copy(token = "lumo_" + "y".repeat(43))
        release.complete(Unit)
        assertTrue(old.await() is CancellationException)
        assertNull(checks.snapshot.value)
        assertNull(checks.failedRevision.value)
        assertFalse(checks.checking.value)
    }

    @Test fun freshnessUsesOriginalClockAndPerCallerBoundaries() = runBlocking {
        var clock = 10L
        var calls = 0
        val checks = SpeechStatusChecks({ true }, { _, _ -> calls++; accepted }, { clock }, Dispatchers.Unconfined)
        checks.status(gateway, ttl, false)
        clock += ttl
        checks.status(gateway, ttl, false)
        clock++
        checks.status(gateway, 3 * ttl, false)
        assertEquals(1, calls)
        checks.status(gateway, ttl, false)
        assertEquals(2, calls)
        clock += 3 * ttl + 1
        checks.status(gateway, 3 * ttl, false)
        assertEquals(3, calls)
        clock--
        checks.status(gateway, 3 * ttl, false)
        assertEquals(4, calls)
    }

    @Test fun warmWaiterDoesNotInheritLongerTimeoutOrCancelForeground() = runBlocking {
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val checks = SpeechStatusChecks({ true }, { _, _ ->
            calls++
            release.await()
            accepted
        }, dispatcher = Dispatchers.Unconfined, warmWaitMs = 5)
        val foreground = async(start = CoroutineStart.UNDISPATCHED) { checks.status(gateway, ttl, false) }
        val error = withTimeout(2_000) {
            runCatching { checks.status(gateway, ttl, true) }.exceptionOrNull()
        }
        assertTrue(error is SocketTimeoutException)
        assertTrue(checks.checking.value)
        assertNull(checks.failedRevision.value)
        release.complete(Unit)
        assertTrue(foreground.await().tts)
        assertEquals(1, calls)
    }
}
