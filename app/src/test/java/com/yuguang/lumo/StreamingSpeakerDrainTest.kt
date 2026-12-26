package com.yuguang.lumo

import com.yuguang.lumo.data.StreamingSpeaker
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class StreamingSpeakerDrainTest {
    @Test fun drainsBeforeReleasingCompletedStream() = runBlocking {
        val events = mutableListOf<String>()
        val draining = CompletableDeferred<Unit>()
        val releaseDrain = CompletableDeferred<Unit>()
        val idle = CompletableDeferred<Unit>()
        val speaker = StreamingSpeaker(
            key = "test", lang = "", scope = this, onFailure = { error(it.message) },
            speak = { _, _ -> events.add("speak") },
            onDrain = {
                events.add("drain")
                draining.complete(Unit)
                releaseDrain.await()
            },
            onIdle = { events.add("idle"); idle.complete(Unit) },
            minChunk = 4,
        )
        speaker.push("Hello.")
        speaker.finish()
        withTimeout(2000) { draining.await() }
        assertFalse(idle.isCompleted)
        releaseDrain.complete(Unit)
        withTimeout(2000) { idle.await() }
        assertEquals(listOf("speak", "drain", "idle"), events)
    }

    @Test fun stopCancelsWithoutDrainingQueuedAudio() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val idle = CompletableDeferred<Unit>()
        var drained = false
        val speaker = StreamingSpeaker(
            key = "test", lang = "", scope = this, onFailure = { error(it.message) },
            speak = { _, _ -> started.complete(Unit); awaitCancellation() },
            onDrain = { drained = true },
            onIdle = { idle.complete(Unit) },
            minChunk = 4,
        )
        speaker.push("Hello.")
        withTimeout(2000) { started.await() }
        speaker.cancel()
        withTimeout(2000) { idle.await() }
        assertFalse(drained)
    }
}
