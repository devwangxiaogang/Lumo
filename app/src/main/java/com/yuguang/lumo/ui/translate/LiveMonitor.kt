package com.yuguang.lumo.ui.translate

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlin.math.abs
import kotlin.math.sqrt

/** Session diagnostics contain only timing and levels. No words, recording or service identifiers. */
data class LiveMonitor(
    val managed: Boolean = false,
    val continuous: Boolean = false,
    val captionsOnly: Boolean = false,
    val micReady: Boolean = false,
    val inputLevel: Int = 0,
    val reconnecting: Boolean = false,
    val renewing: Boolean = false,
    val playing: Boolean = false,
    val unstable: Boolean = false,
    val onHeadphones: Boolean = false,
    val retry: Int = 0,
    val waitingForSpeech: Boolean = true,
    val connectionMs: Long? = null,
    val firstSourceMs: Long? = null,
    val firstTargetMs: Long? = null,
    val firstAudioMs: Long? = null,
) {
    internal fun afterStop() = copy(
        micReady = false, inputLevel = 0, reconnecting = false, renewing = false, playing = false,
        continuous = false, onHeadphones = false, waitingForSpeech = true,
    )
}

/** Each socket consumes a different window. Old audio is never replayed on a fresh admission. */
internal class LiveWindow {
    private fun channel() = Channel<ByteArray>(CAPACITY, BufferOverflow.DROP_OLDEST)
    @Volatile var frames = channel()
        private set
    @Volatile private var closed = false

    @Synchronized fun record(pcm: ByteArray): Boolean = !closed && frames.trySend(pcm).isSuccess

    @Synchronized fun rotate(finish: Boolean = false) {
        if (closed) return
        val previous = frames
        frames = channel()
        if (finish) previous.close() else previous.cancel()
    }

    @Synchronized fun stop(finish: Boolean = false) {
        closed = true
        if (finish) frames.close() else frames.cancel()
    }

    companion object {
        const val CAPACITY = 24
    }
}

internal class LiveTiming(private val start: Long) {
    @Volatile private var speech: Long? = null
    @Volatile private var output: Long? = null
    @Volatile private var opened: Long? = null
    @Volatile private var source: Long? = null
    @Volatile private var target: Long? = null
    @Volatile var lastVoice: Long? = null
        private set

    fun mic(now: Long, rms: Int) {
        if (rms < 270) return
        if (speech == null) speech = now
        lastVoice = now
    }

    fun connected(now: Long) { if (opened == null) opened = now }
    fun source(now: Long) { if (source == null) source = now }
    fun target(now: Long) { if (target == null) target = now }
    fun audio(now: Long) { if (output == null) output = now }
    private fun fromVoice(t: Long?): Long? {
        val v = speech ?: return null
        return t?.takeIf { it >= v }?.minus(v)
    }
    fun report(base: LiveMonitor): LiveMonitor = base.copy(
        connectionMs = opened?.minus(start),
        firstSourceMs = fromVoice(source),
        firstTargetMs = fromVoice(target),
        firstAudioMs = fromVoice(output),
    )
}

/** The server retains its quota for every admitted connection. Only explicit long sessions renew. */
internal object LiveLimits {
    const val RENEW_AT_MS = 275_000L
    const val MAX_SESSION_MS = 1_800_000L
    const val MAX_RETRIES = 2
    const val MAX_RENEWALS = 6
    fun retryDelay(retry: Int): Long? = when (retry) {
        0 -> 550L
        1 -> 1_400L
        else -> null
    }
    fun canRenew(continuous: Boolean, elapsed: Long, renewals: Int) = continuous &&
        elapsed < MAX_SESSION_MS - 5_000L && renewals < MAX_RENEWALS
    fun canRetry(retries: Int, hasSpoken: Boolean, elapsed: Long, managed: Boolean, continuous: Boolean): Boolean =
        retries in 0 until MAX_RETRIES && elapsed < MAX_SESSION_MS - 5_000L &&
            (!managed || continuous || elapsed < RENEW_AT_MS) && (hasSpoken || retries == 0)
}

internal fun pcmRms(pcm: ByteArray): Int {
    if (pcm.size < 2) return 0
    var squares = 0L
    for (i in 0 until pcm.lastIndex step 2) {
        val sample = (pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 255)
        squares += sample.toLong() * sample
    }
    return sqrt(squares.toDouble() / (pcm.size / 2)).toInt()
}

/**
 * A small, transient far-end reference supplements Android's acoustic echo canceller on speakers.
 * Project out only the component aligned with played PCM. Independent near-end speech survives
 * even if it overlaps playback. No acoustic match means the input is passed through unchanged.
 */
internal class LiveEcho {
    private val far = ShortArray(RING_SAMPLES)
    private val mask = far.lastIndex
    private var count = 0
    private var next = 0
    private val scratch = ShortArray(SEARCH_WINDOW)

    @Synchronized fun clear() {
        next = 0
        count = 0
        far.fill(0)
    }

    @Synchronized fun played(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset) {
        for (i in offset until (offset + length - 1) step 2) {
            far[next] = ((bytes[i + 1].toInt() shl 8) or (bytes[i].toInt() and 255)).toShort()
            next = (next + 1) and mask
        }
        count = (count + length / 2).coerceAtMost(far.size)
    }

    fun clean(mic: ByteArray): ByteArray {
        val size = mic.size / 2
        if (size < 160) return mic
        val available: Int
        synchronized(this) {
            available = minOf(count, SEARCH_WINDOW)
            if (size > available) return mic
            val start = (next - available) and mask
            val firstPart = minOf(available, far.size - start)
            far.copyInto(scratch, destinationOffset = 0, startIndex = start, endIndex = start + firstPart)
            if (firstPart < available) {
                far.copyInto(scratch, destinationOffset = firstPart, startIndex = 0, endIndex = available - firstPart)
            }
        }
        val near = ShortArray(size) { i ->
            ((mic[2 * i + 1].toInt() shl 8) or (mic[2 * i].toInt() and 255)).toShort()
        }
        // Match a sparse fingerprint over the realistic acoustic echo window (<= 300 ms).
        var power = 0.0
        for (i in 0 until size step 16) {
            val v = near[i].toDouble()
            power += v * v
        }
        if (power < (size / 16) * 80.0 * 80.0) return mic
        var best = -1
        var score = 0.0
        val limit = available - size
        for (begin in 0..limit) {
            var xy = 0.0
            var yy = 0.0
            for (i in 0 until size step 16) {
                val sample = scratch[begin + i].toDouble()
                xy += sample * near[i]
                yy += sample * sample
            }
            val correlation = if (yy > 0.0) xy * xy / yy else 0.0
            if (correlation > score) {
                score = correlation
                best = begin
            }
        }
        if (best < 0 || score < power * 0.36) return mic
        var xy = 0.0
        var xx = 0.0
        var yy = 0.0
        for (i in near.indices) {
            val x = near[i].toDouble()
            val y = scratch[best + i].toDouble()
            xy += x * y
            xx += x * x
            yy += y * y
        }
        if (yy == 0.0 || xy * xy < 0.46 * xx * yy || abs(xy / yy) > 2.5) return mic
        val gain = (xy / yy).coerceIn(-1.6, 1.6)
        return ByteArray(mic.size).also { result ->
            for (i in near.indices) {
                val residual = (near[i] - gain * scratch[best + i]).toInt().coerceIn(-32768, 32767)
                result[2 * i] = residual.toByte()
                result[2 * i + 1] = (residual shr 8).toByte()
            }
        }
    }

    private companion object {
        const val RING_SAMPLES = 8_192 // 512 ms at 16 kHz
        const val SEARCH_WINDOW = 4_800 // 300 ms speaker-to-mic acoustic window
    }
}
