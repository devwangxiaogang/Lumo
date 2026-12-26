package com.yuguang.lumo

import com.yuguang.lumo.data.SpeechRouter
import com.yuguang.lumo.data.remote.ManagedSpeechFeature
import com.yuguang.lumo.data.remote.ManagedSpeechSnapshot
import com.yuguang.lumo.data.remote.ManagedSpeechStatus
import com.yuguang.lumo.data.remote.SpeechWebSocketListener
import com.yuguang.lumo.data.remote.VoiceSession
import com.yuguang.lumo.domain.model.GatewayConfig
import com.yuguang.lumo.domain.model.SpeechPreferences
import com.yuguang.lumo.domain.model.SpeechTier
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import okhttp3.Request
import okhttp3.WebSocket
import okio.ByteString
import org.junit.Assert.*
import org.junit.Test

class GatewayManagedSpeechTest {
    private val config = GatewayConfig(true, "https://vps.example", "lumo_" + "x".repeat(43),
        speechEnabled = true, revision = 17)

    @Test fun oldGatewayStatusNeverAuthorizesNewFeatures() {
        val legacy = ManagedSpeechStatus.parse("""{"tts":true,"asr":true}""", Json)
        assertTrue(legacy.tts)
        assertTrue(legacy.asr)
        assertFalse(legacy.ast)
        assertFalse(legacy.realtime)
        val mixed = ManagedSpeechStatus.parse("""{"tts":"true","asr":1,"ast":true,"realtime":false}""", Json)
        assertTrue(mixed.allows(ManagedSpeechFeature.AST))
        assertFalse(mixed.allows(ManagedSpeechFeature.TTS))
        assertFalse(mixed.allows(ManagedSpeechFeature.ASR))
        assertFalse(mixed.allows(ManagedSpeechFeature.REALTIME))
        assertFalse(ManagedSpeechStatus.parse("{}", Json).any)
    }

    @Test fun capabilitiesAreBoundToConfigAndRevision() {
        val status = ManagedSpeechStatus(tts = true, ast = true)
        val snapshot = ManagedSpeechSnapshot(config, status, 100L)
        assertEquals(status, snapshot.current(config))
        assertNull(snapshot.current(config.copy(speechEnabled = false)))
        assertNull(snapshot.current(config.copy(revision = 18)))
        assertNull(snapshot.current(config.copy(origin = "https://other.example")))
        assertNull(snapshot.current(config.copy(token = "lumo_" + "y".repeat(43))))
        assertNull(snapshot.current(config.copy(enabled = false)))
    }

    @Test fun staleReadAloudCannotSwitchToRestoredFreeCloudPreferences() {
        val free = SpeechPreferences(tier = SpeechTier.FREE)
        val direct = GatewayConfig(revision = 18)
        assertEquals(SpeechRouter.TtsRoute.FREE_CLOUD, SpeechRouter.playbackRoute(free, direct, direct))
        for (current in listOf(direct, config.copy(revision = 19))) {
            assertThrows(CancellationException::class.java) {
                SpeechRouter.playbackRoute(free, config, current)
            }
        }
    }

    @Test fun managedSessionCancelsInsteadOfSendingBufferedAudioAfterChangeOrClose() {
        val fake = FakeSocket()
        var current = true
        var released = 0
        val session = VoiceSession(fake, managed = true, isCurrent = { current }, onClose = { released++ })
        session.sendText("fixture")
        assertEquals(1, fake.text.size)
        current = false
        session.sendText("must-not-go-out")
        assertEquals(1, fake.text.size)
        assertTrue(fake.cancelled)
        assertFalse(fake.closed)
        assertEquals(1, released)

        val closing = FakeSocket()
        VoiceSession(closing, managed = true).close()
        assertTrue(closing.cancelled)
        assertFalse(closing.closed)
        assertTrue(closing.text.isEmpty())

        val direct = FakeSocket()
        VoiceSession(direct).close()
        assertTrue(direct.closed)
        assertFalse(direct.cancelled)
        assertTrue(direct.text.single().contains("session.close"))
    }

    @Test fun serverCloseIsAcknowledgedWithoutEchoingItsReasonOrReservedCode() {
        val listener = object : SpeechWebSocketListener() {}
        for (code in listOf(1000, 1005, 1008)) {
            val socket = FakeSocket()
            listener.onClosing(socket, code, "private provider detail")
            assertEquals(1000, socket.closeCode)
            assertNull(socket.closeReason)
            assertFalse(socket.cancelled)
            assertTrue(socket.text.isEmpty())
        }
    }

    @Test fun firstPressDoesNotCancelANonexistentResponse() {
        val socket = FakeSocket()
        val session = VoiceSession(socket, managed = true)
        session.cancelResponse()
        session.unmute()
        assertTrue(socket.text.single().contains("input_audio_unmute.commit"))
        session.commitAudio()
        session.cancelResponse()
        session.cancelResponse()
        assertEquals(1, socket.text.count { it.contains("response.cancel") })
    }

    private class FakeSocket : WebSocket {
        val text = mutableListOf<String>()
        var cancelled = false
        var closeCode: Int? = null
        var closeReason: String? = null
        val closed get() = closeCode != null
        override fun request(): Request = Request.Builder().url("https://vps.example/").build()
        override fun queueSize(): Long = 0
        override fun send(text: String): Boolean { this.text.add(text); return true }
        override fun send(bytes: ByteString): Boolean = error("unexpected binary send")
        override fun close(code: Int, reason: String?): Boolean {
            closeCode = code
            closeReason = reason
            return true
        }
        override fun cancel() { cancelled = true }
    }

    @Test fun speechStatusOnlyReusedForMatchingFreshConfiguration() {
        val denied = ManagedSpeechStatus(tts = false)
        val snapshot = ManagedSpeechSnapshot(config, denied, 100)
        assertSame(denied, snapshot.fresh(config, 150, 50))
        assertNull(snapshot.fresh(config, 151, 50))
        assertNull(snapshot.fresh(config.copy(revision = 18), 120, 50))
        assertNull(snapshot.fresh(config, 99, 50))
    }

    @Test fun speechReplayIsBoundedAndIsolated() {
        val cache = com.yuguang.lumo.data.remote.LastSpeechClip()
        cache.store(17, "a", "hello", byteArrayOf(1, 2), 0)
        assertNull(cache.read(17, "b", "hello", 10))
        assertNull(cache.read(17, "a", "Hello", 10))
        cache.read(17, "a", "hello", 10)!![0] = 0
        assertArrayEquals(byteArrayOf(1, 2), cache.read(17, "a", "hello", 20))
        assertNull(cache.read(18, "a", "hello", 30))
        assertNull(cache.read(17, "a", "hello", 40))
        cache.store(17, "a", "hello", byteArrayOf(1, 2), 0)
        assertNull(cache.read(17, "a", "hello", 90_000_000_001L))
        for (size in listOf(0, 3, 576002)) {
            cache.store(17, "a", "hello", ByteArray(size), 0)
            assertNull(cache.read(17, "a", "hello", 50))
        }
        // Multiple short clips coexist up to MAX_ENTRIES and evict LRU.
        cache.store(17, "a", "one", byteArrayOf(1, 2), 100)
        cache.store(17, "a", "two", byteArrayOf(3, 4), 101)
        assertArrayEquals(byteArrayOf(1, 2), cache.read(17, "a", "one", 102))
        assertArrayEquals(byteArrayOf(3, 4), cache.read(17, "a", "two", 103))
        for (i in 1..com.yuguang.lumo.data.remote.LastSpeechClip.MAX_ENTRIES) {
            cache.store(17, "a", "k$i", byteArrayOf(i.toByte(), 0), 110L + i)
        }
        assertNull(cache.read(17, "a", "one", 200))
        assertNotNull(cache.read(17, "a", "k${com.yuguang.lumo.data.remote.LastSpeechClip.MAX_ENTRIES}", 200))
    }
}
