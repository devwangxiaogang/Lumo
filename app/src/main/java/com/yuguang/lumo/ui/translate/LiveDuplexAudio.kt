package com.yuguang.lumo.ui.translate

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.SystemClock
import com.yuguang.lumo.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

private const val RATE = 16_000
private const val BYTES = 2_560 // 80 ms mono, PCM16
private const val TRACK_CHUNK = 2_560
private const val MAX_PLAYBACK_BYTES = 384_000 // 12 s of 16 kHz PCM16
private const val MAX_PLAYBACK_PACKETS = 160

/** No Bluetooth discovery or global routing changes. Prefer connected personal outputs only. */
private fun AudioDeviceInfo.personalOutput(): Boolean = when (type) {
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> true
    else -> Build.VERSION.SDK_INT >= 31 && type == AudioDeviceInfo.TYPE_BLE_HEADSET
}

internal class LiveDuplexAudio(
    private val context: Context,
    initialCaptions: Boolean,
    private val timing: LiveTiming,
) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val echo = LiveEcho()
    val window = LiveWindow()
    val ready = CompletableDeferred<Unit>()
    @Volatile private var closed = false
    @Volatile var level = 0
        private set
    @Volatile var micReady = false
        private set
    @Volatile private var micSessionId = AudioManager.AUDIO_SESSION_ID_GENERATE
    @Volatile private var lastCapture = 0L
    @Volatile private var lastGap = 0L
    @Volatile private var audibleUntil = 0L
    @Volatile private var generation = 0
    @Volatile private var track: AudioTrack? = null
    @Volatile private var captions = initialCaptions
    @Volatile var degraded = false
        private set
    @Volatile private var headphones = findOutput()
    @Volatile var personal = headphones != null
        private set
    private var nextRouteCheck = 0L
    private var speakerRouteActive = false
    private var previousAudioMode = AudioManager.MODE_NORMAL

    private data class Packet(val epoch: Int, val pcm: ByteArray)
    private val queueLock = Any()
    private val pending = ArrayDeque<Packet>()
    private var pendingBytes = 0
    private val wake = Channel<Unit>(Channel.CONFLATED)

    val playing get() = !closed && !captions && SystemClock.elapsedRealtime() < audibleUntil
    val muted get() = captions || closed
    fun unstable(now: Long) = (lastGap > 0L && now - lastGap < 3_000L) ||
        (micReady && now - lastCapture > 600L)

    private fun findOutput(): AudioDeviceInfo? = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .firstOrNull { it.personalOutput() }

    @Synchronized private fun activateSpeakerRoute() {
        if (closed || captions || headphones != null || speakerRouteActive) return
        previousAudioMode = manager.mode
        speakerRouteActive = true
        runCatching {
            manager.mode = AudioManager.MODE_IN_COMMUNICATION
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val speaker = manager.availableCommunicationDevices
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                if (speaker != null) manager.setCommunicationDevice(speaker)
            } else {
                @Suppress("DEPRECATION")
                manager.isSpeakerphoneOn = true
            }
        }
    }

    @Synchronized private fun restoreSpeakerRoute() {
        if (!speakerRouteActive) return
        speakerRouteActive = false
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                manager.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                manager.isSpeakerphoneOn = false
            }
            manager.mode = previousAudioMode
        }
    }

    // Check routes sparingly. A personal route disappearing never starts broadcasting in public.
    fun checkRoute(now: Long) {
        if (closed || now < nextRouteCheck) return
        nextRouteCheck = now + 1_000
        val current = findOutput()
        if (current?.id == headphones?.id) return
        val removed = headphones != null
        headphones = current
        personal = current != null
        if (removed) {
            fallBack()
        } else {
            restoreSpeakerRoute()
            clearPlayback()
        }
    }

    fun setCaptionsOnly(enabled: Boolean) {
        if (closed) return
        captions = enabled
        if (enabled) restoreSpeakerRoute() else degraded = false
        clearPlayback()
    }

    @Synchronized private fun clearPlayback() {
        generation++
        audibleUntil = 0L
        echo.clear()
        synchronized(queueLock) {
            pending.clear()
            pendingBytes = 0
        }
        runCatching { track?.pause() }
        runCatching { track?.flush() }
    }

    fun fallBack() {
        if (closed || captions) return
        degraded = true
        captions = true
        restoreSpeakerRoute()
        clearPlayback()
    }

    fun offer(bytes: ByteArray) {
        if (muted || bytes.isEmpty()) return
        val epoch = generation
        // A stalled or overloaded playback buffer trims oldest audio instead of stalling
        // the WebSocket reader or permanently killing TTS for the rest of the session.
        synchronized(queueLock) {
            if (muted || epoch != generation) return
            while (pending.isNotEmpty() &&
                (pendingBytes + bytes.size > MAX_PLAYBACK_BYTES || pending.size >= MAX_PLAYBACK_PACKETS)
            ) {
                val oldest = pending.removeFirst()
                pendingBytes -= oldest.pcm.size
            }
            pending.addLast(Packet(epoch, bytes))
            pendingBytes += bytes.size
        }
        wake.trySend(Unit)
    }

    private fun pollPacket(): Packet? = synchronized(queueLock) {
        val next = pending.removeFirstOrNull() ?: return@synchronized null
        pendingBytes -= next.pcm.size
        next
    }

    private fun output(): AudioTrack {
        val privateRoute = headphones
        val preferred = privateRoute ?: manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        if (privateRoute == null) activateSpeakerRoute() else restoreSpeakerRoute()
        val usage = if (privateRoute == null) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
        val buffer = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val builder = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(format)
            .setBufferSizeInBytes(buffer.coerceAtLeast(4 * TRACK_CHUNK))
            .setTransferMode(AudioTrack.MODE_STREAM)
        val session = micSessionId
        if (privateRoute == null && session != AudioManager.AUDIO_SESSION_ID_GENERATE) {
            builder.setSessionId(session)
        }
        val made = builder.build()
        try {
            check(made.state == AudioTrack.STATE_INITIALIZED)
            if (preferred != null && !made.setPreferredDevice(preferred) && privateRoute != null) {
                error("Personal output unavailable")
            }
            return made
        } catch (e: Exception) {
            made.release()
            throw e
        }
    }

    /** Single writer owns track creation and release, and never holds a monitor while writing. */
    suspend fun play() {
        var epoch = -1
        var out: AudioTrack? = null
        try {
            while (!closed && currentCoroutineContext().isActive) {
                val packet = pollPacket()
                if (packet == null) {
                    val result = wake.receiveCatching()
                    if (result.isClosed) break
                    continue
                }
                if (muted || generation != packet.epoch) continue
                try {
                    if (epoch != packet.epoch || out == null) {
                        out?.release()
                        val created = output()
                        out = created
                        track = created
                        epoch = packet.epoch
                        if (muted || generation != epoch) continue
                        created.play()
                    }
                    val sink = out
                    var at = 0
                    var stalledAt = 0L
                    while (!muted && currentCoroutineContext().isActive && epoch == generation && at < packet.pcm.size) {
                        val n = sink.write(packet.pcm, at, minOf(TRACK_CHUNK, packet.pcm.size - at), AudioTrack.WRITE_NON_BLOCKING)
                        val now = SystemClock.elapsedRealtime()
                        check(n >= 0)
                        if (n == 0) {
                            if (stalledAt == 0L) stalledAt = now
                            check(now - stalledAt < 1_500)
                            kotlinx.coroutines.delay(8)
                            continue
                        }
                        stalledAt = 0
                        if (muted || epoch != generation) break
                        if (headphones != null && sink.routedDevice?.personalOutput() == false) {
                            fallBack()
                            break
                        }
                        timing.audio(now)
                        if (!personal) echo.played(packet.pcm, at, n)
                        audibleUntil = maxOf(now, audibleUntil) + n * 1000L / (RATE * 2)
                        at += n
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    fallBack()
                }
            }
        } finally {
            track = null
            runCatching { out?.pause() }
            runCatching { out?.flush() }
            runCatching { out?.release() }
            restoreSpeakerRoute()
        }
    }

    @SuppressLint("MissingPermission")
    private fun openMic(): AudioRecord {
        val size = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val builtin = manager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC
        }
        for (source in intArrayOf(MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)) {
            val recorder = runCatching {
                AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    size.coerceAtLeast(BYTES * 4))
            }.getOrNull() ?: continue
            try {
                check(recorder.state == AudioRecord.STATE_INITIALIZED)
                if (builtin != null) recorder.setPreferredDevice(builtin)
                recorder.startRecording()
                check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                return recorder
            } catch (_: Exception) {
                runCatching { recorder.release() }
            }
        }
        error(context.getString(R.string.mic_unavailable))
    }

    /** Start only after explicit foreground intent. Keep at most the trailing 1.9 s in RAM. */
    suspend fun capture() {
        if (!captions && headphones == null) activateSpeakerRoute()
        val mic = openMic()
        micSessionId = mic.audioSessionId
        var aec: AcousticEchoCanceler? = null
        var denoise: NoiseSuppressor? = null
        try {
            aec = runCatching { AcousticEchoCanceler.create(mic.audioSessionId) }.getOrNull()
            denoise = runCatching { NoiseSuppressor.create(mic.audioSessionId) }.getOrNull()
            runCatching { aec?.enabled = true }
            runCatching { denoise?.enabled = true }
            var used = 0
            var frame = ByteArray(BYTES)
            while (!closed && currentCoroutineContext().isActive) {
                val n = mic.read(frame, used, BYTES - used, AudioRecord.READ_BLOCKING)
                if (closed) break
                if (n <= 0) error(context.getString(R.string.mic_unavailable))
                used += n
                if (used != BYTES) continue
                val now = SystemClock.elapsedRealtime()
                if (lastCapture != 0L && now - lastCapture > 250) lastGap = now
                lastCapture = now
                val pcm = if (!personal && !captions && now < audibleUntil + 350L) echo.clean(frame) else frame
                val rms = pcmRms(pcm)
                timing.mic(now, rms)
                level = (rms / 32).coerceIn(0, 100)
                if (!window.record(pcm)) break
                micReady = true
                ready.complete(Unit)
                frame = ByteArray(BYTES)
                used = 0
            }
        } finally {
            micReady = false
            runCatching { mic.stop() }
            runCatching { aec?.release() }
            runCatching { denoise?.release() }
            runCatching { mic.release() }
            restoreSpeakerRoute()
        }
    }

    fun stop(finish: Boolean = false) {
        closed = true
        window.stop(finish)
        wake.close()
        clearPlayback()
        restoreSpeakerRoute()
    }
}
