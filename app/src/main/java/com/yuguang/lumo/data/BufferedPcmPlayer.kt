package com.yuguang.lumo.data

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import kotlinx.coroutines.delay
import kotlin.math.min

/** PCM 16 bit / mono, bounded buffering on the device. No audio or network logging. */
internal class PcmBufferPolicy(
    private val rate: Int,
    private val capacityFrames: Int,
    private val legacyFullPrime: Boolean = false,
    realtime: Boolean = false,
) {
    // The live provider's first chunk is often 8192 samples (341 ms at 24 kHz).
    // Prime across that boundary, or start immediately on end of input.
    private var targetMs = if (realtime) 360 else 850
    val targetFrames: Int
        get() = if (legacyFullPrime) capacityFrames.coerceAtLeast(1)
        else min(capacityFrames, (rate.toLong() * targetMs / 1000).toInt()).coerceAtLeast(1)

    fun onUnderrun() {
        targetMs = (targetMs + 175).coerceAtMost(1200)
    }

    fun pending(written: Long, played: Long): Long = (written - played).coerceAtLeast(0)
    fun ready(written: Long, played: Long, inputEnded: Boolean): Boolean =
        pending(written, played).let { it > 0 && (inputEnded || it >= targetFrames) }
    fun drainTimeoutMs(written: Long, played: Long): Long =
        (pending(written, played) * 1000 / rate + 2500).coerceIn(2500, 6000)
}

internal class BufferedPcmPlayer(
    private val sampleRate: Int,
    private val clipBytes: Int = 0,
    realtime: Boolean = false,
) {
    private val lock = Any()
    private var closed = false
    private var playing = false
    private var writtenFrames = 0L
    private var carried: Byte? = null
    private var lastUnderruns = 0
    private val track: AudioTrack = AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        .setAudioFormat(
            AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build(),
        )
        .setBufferSizeInBytes(
            if (clipBytes > 0) clipBytes else AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(if (realtime) sampleRate * 6 / 5 else sampleRate * 2 * 14 / 10),
        )
        .setTransferMode(if (clipBytes > 0) AudioTrack.MODE_STATIC else AudioTrack.MODE_STREAM)
        .build()
    private val policy = PcmBufferPolicy(sampleRate, track.bufferSizeInFrames.coerceAtLeast(1), Build.VERSION.SDK_INT < 31, realtime)

    init {
        if (track.state == AudioTrack.STATE_UNINITIALIZED) {
            track.release()
            error("PCM audio output unavailable")
        }
    }

    private fun headLocked(): Long = track.playbackHeadPosition.toLong() and 0xffffffffL

    private fun traceLocked(event: String) {
        if (!com.yuguang.lumo.BuildConfig.DEBUG) return
        android.util.Log.d("LumoPcm", "$event rate=$sampleRate capacity=${track.bufferSizeInFrames} " +
            "target=${policy.targetFrames} written=$writtenFrames played=${headLocked()} underruns=${track.underrunCount}")
    }

    private fun startLocked(inputEnded: Boolean) {
        if (closed || playing || !policy.ready(writtenFrames, headLocked(), inputEnded)) return
        val pending = policy.pending(writtenFrames, headLocked())
        if (clipBytes == 0 && Build.VERSION.SDK_INT >= 31) {
            // Lower the start threshold only when a short final segment has arrived.
            track.setStartThresholdInFrames(min(policy.targetFrames.toLong(), pending).toInt().coerceAtLeast(1))
        }
        track.play()
        playing = true
        traceLocked("play")
        lastUnderruns = track.underrunCount
    }

    private fun maybeRebufferLocked() {
        if (!playing) return
        val underruns = track.underrunCount
        if (underruns > lastUnderruns) {
            // Don't pause on incidental counter noise if ample audio is queued.
            if (policy.pending(writtenFrames, headLocked()) < policy.targetFrames / 2) {
                track.pause()
                playing = false
                policy.onUnderrun()
                traceLocked("rebuffer")
            }
            lastUnderruns = underruns
        }
    }

    /** A complete, bounded clip needs no streaming refill or EOF padding. */
    fun playClip(pcm: ByteArray) = synchronized(lock) {
        if (closed) return@synchronized
        check(clipBytes > 0 && pcm.size == clipBytes && clipBytes % 2 == 0 && writtenFrames == 0L)
        check(track.write(pcm, 0, clipBytes) == clipBytes) { "Incomplete PCM clip" }
        writtenFrames = clipBytes / 2L
        track.play()
        playing = true
        traceLocked("clip")
    }

    /** Called on the decoder/IO thread. Nonblocking track writes keep stop() responsive. */
    fun write(pcm: ByteArray) {
        val aligned = synchronized(lock) {
            if (closed) return
            val prefix = carried
            val all = if (prefix == null) pcm else ByteArray(pcm.size + 1).also {
                it[0] = prefix
                pcm.copyInto(it, 1)
            }
            val evenSize = all.size and -2
            carried = if (evenSize < all.size) all.last() else null
            if (evenSize == all.size) all else all.copyOf(evenSize)
        }
        writeAligned(aligned)
    }

    private fun writeAligned(pcm: ByteArray) {
        var offset = 0
        var lastProgress = System.nanoTime()
        while (offset < pcm.size) {
            val count = synchronized(lock) {
                if (closed) return
                maybeRebufferLocked()
                val n = track.write(pcm, offset, pcm.size - offset, AudioTrack.WRITE_NON_BLOCKING)
                check(n >= 0 && n % 2 == 0) { "PCM audio output error" }
                writtenFrames += n / 2L
                startLocked(inputEnded = false)
                // Drivers can offer a smaller initial writable amount than reported capacity.
                if (n == 0 && !playing) startLocked(inputEnded = true)
                n
            }
            if (count > 0) {
                offset += count
                lastProgress = System.nanoTime()
            } else {
                check(System.nanoTime() - lastProgress < 5_000_000_000L) { "PCM audio output stalled" }
                Thread.sleep(10)
            }
        }
    }

    /** For a short segment, do not wait indefinitely for a subsequent network chunk. */
    fun endSegment() {
        synchronized(lock) {
            if (!closed) startLocked(inputEnded = Build.VERSION.SDK_INT >= 31)
        }
    }

    /** Wait for actual frame playback instead of flushing queued tail audio on EOF. */
    suspend fun finish() {
        val target = synchronized(lock) {
            if (closed) return
            check(carried == null) { "Incomplete PCM sample" }
            writtenFrames
        }
        if (target == 0L) return
        // Pre-S AudioTrack may require full priming for a very short paused/stopped stream.
        if (clipBytes == 0 && Build.VERSION.SDK_INT < 31) {
            val padFrames = synchronized(lock) {
                if (closed) return
                if (playing) 0 else (track.bufferSizeInFrames -
                    policy.pending(writtenFrames, headLocked())).coerceAtLeast(0).toInt()
            }
            if (padFrames > 0) writeAligned(ByteArray(padFrames * 2))
        }
        endSegment()
        val timeoutMs = if (clipBytes > 0) target * 1000 / sampleRate + 2500 else synchronized(lock) {
            if (closed) return
            policy.drainTimeoutMs(target, headLocked())
        }
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (true) {
            val done = synchronized(lock) { closed || headLocked() >= target }
            if (done) {
                synchronized(lock) { if (!closed) traceLocked("drained") }
                return
            }
            check(System.nanoTime() < deadline) { "PCM playback did not finish" }
            delay(15)
        }
    }

    /** Cancel is immediate, while normal EOF must call finish() first. */
    fun release() {
        synchronized(lock) {
            if (closed) return
            traceLocked("release")
            closed = true
            carried = null
            runCatching {
                track.pause()
                track.flush()
                track.stop()
            }
            track.release()
        }
    }
}
