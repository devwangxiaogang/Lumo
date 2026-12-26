package com.yuguang.lumo.ui.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import com.yuguang.lumo.BuildConfig
import com.yuguang.lumo.ui.voice.MicrophoneTurn.Companion.FRAME_BYTES
import com.yuguang.lumo.ui.voice.MicrophoneTurn.Companion.SAMPLE_RATE
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlin.math.sqrt

/** The caller serializes recorder ownership, including cleanup after cancellation. */
internal class VoiceMicrophone(private val context: Context) {
    private val sources by lazy {
        val raw = runCatching {
            context.getSystemService(AudioManager::class.java)
                ?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED)
                .toBoolean()
        }.getOrDefault(false)
        microphoneSources(raw)
    }

    @SuppressLint("MissingPermission")
    private fun open(): AudioRecord {
        val minimum = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        check(minimum > 0)
        // Push-to-talk stops local playback before capture. Do not apply the
        // device's VoIP suppressor and a second pair of app-created effects.
        for (source in sources) {
            val recorder = try {
                AudioRecord(
                    source, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, FRAME_BYTES * 8),
                )
            } catch (_: IllegalArgumentException) {
                continue
            }
            var started = false
            try {
                if (recorder.state == AudioRecord.STATE_INITIALIZED) {
                    recorder.startRecording()
                    started = recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING
                    if (started) {
                        if (BuildConfig.DEBUG) Log.d("LumoVoice", "captureSource=$source")
                        return recorder
                    }
                }
            } catch (_: IllegalStateException) {
                // Some devices reject the recognition input even after construction.
            } finally {
                if (!started) recorder.release()
            }
        }
        error("No microphone input")
    }

    suspend fun capture(turn: MicrophoneTurn, onLevel: (Float) -> Unit) {
        currentCoroutineContext().ensureActive()
        val start = SystemClock.elapsedRealtime()
        val record = open()
        val stats = if (BuildConfig.DEBUG) InputStats(start) else null
        try {
            val frame = ByteArray(FRAME_BYTES)
            val filter = VoiceInputFilter(reduceNoise = record.audioSource == MediaRecorder.AudioSource.VOICE_RECOGNITION)
            var filled = 0
            var lastRead = SystemClock.elapsedRealtime()
            var lastMeter = 0L
            while (currentCoroutineContext().isActive) {
                val bytes = record.read(frame, filled, frame.size - filled, AudioRecord.READ_NON_BLOCKING)
                val now = SystemClock.elapsedRealtime()
                check(bytes >= 0 && now - lastRead < 2_000) { "Microphone input stalled" }
                if (bytes == 0) {
                    delay(5)
                    continue
                }
                lastRead = now
                filled += bytes
                if (filled < frame.size) continue
                currentCoroutineContext().ensureActive()
                filter.apply(frame)
                if (!turn.append(frame)) {
                    currentCoroutineContext().ensureActive()
                    error("Audio enqueue failed")
                }
                filled = 0
                if (stats != null || now - lastMeter >= 80) {
                    val rms = rmsPcm16(frame)
                    stats?.add(rms, now)
                    if (now - lastMeter >= 80) {
                        lastMeter = now
                        onLevel((rms / 6000f).coerceIn(0f, 1f))
                    }
                }
            }
        } finally {
            runCatching { record.stop() }
            record.release()
            stats?.log(SystemClock.elapsedRealtime() - start)
        }
    }

    /** Debug-only timing, no samples or recognized words. */
    private class InputStats(val start: Long) {
        var first = 0L
        var audible = 0L
        var lastAudible = 0L
        var energy = 0L
        var voiced = 0
        var frames = 0
        private val samples = IntArray(501)
        var maxRms = 0
        var maxGap = 0L
        var last = 0L
        fun add(rms: Int, at: Long) {
            if (frames == 0) first = at - start
            if (rms > 600) {
                if (voiced == 0) audible = at - start
                lastAudible = at - start
                energy += rms.toLong() * rms
                voiced++
            }
            if (frames > 0) maxGap = maxOf(maxGap, at - last)
            last = at
            maxRms = maxOf(maxRms, rms)
            if (frames < samples.size) samples[frames] = rms
            frames++
        }
        fun log(duration: Long) {
            val distribution = samples.copyOf(minOf(samples.size, frames)).sorted()
            val quiet = distribution.getOrNull(distribution.size / 10) ?: 0
            val rms = sqrt(energy.toDouble() / maxOf(1, voiced)).toInt()
            Log.d("LumoVoice", "frames=$frames first=$first maxRms=$maxRms quiet=$quiet strongRms=$rms active=$voiced voiceRange=$audible-$lastAudible maxGap=$maxGap duration=$duration")
        }
    }
}

// Devices without a guaranteed unprocessed path use the speech recognition input.
internal fun microphoneSources(supportsRaw: Boolean): List<Int> = buildList {
    if (supportsRaw) add(MediaRecorder.AudioSource.UNPROCESSED)
    add(MediaRecorder.AudioSource.VOICE_RECOGNITION)
    add(MediaRecorder.AudioSource.MIC)
}

internal fun rmsPcm16(pcm: ByteArray): Int {
    if (pcm.size < 2) return 0
    var sum = 0L
    for (i in 0 until pcm.size - 1 step 2) {
        val sample = (pcm[i].toInt() and 0xff) or (pcm[i + 1].toInt() shl 8)
        sum += sample.toLong() * sample
    }
    return sqrt(sum.toDouble() / (pcm.size / 2)).toInt()
}
