package com.yuguang.lumo.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.yuguang.lumo.R
import com.yuguang.lumo.data.remote.DoubaoTtsClient
import com.yuguang.lumo.data.remote.free.FreeTtsClient
import com.yuguang.lumo.domain.SettingsRepository
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.GatewayConfig
import com.yuguang.lumo.domain.model.SpeechPreferences
import com.yuguang.lumo.domain.model.VoiceChoice
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class SpeakFailure(val message: String, val canUseLocal: Boolean)

/**
 * 朗读文字。默认走豆包语音合成，设置里可以改成本机朗读。
 * 同声翻译进行中的实时播报不经过这里。
 */
@Singleton
class SpeechReader @Inject constructor(
    @ApplicationContext context: Context,
    private val settingsRepository: SettingsRepository,
    private val ttsClient: DoubaoTtsClient,
    private val freeTts: FreeTtsClient,
) {
    private val context = context
    private val local = LocalSpeaker(context)
    private val speakingState = MutableStateFlow<String?>(null)
    val speaking: StateFlow<String?> = speakingState.asStateFlow()
    private var job: Job? = null
    private var player: BufferedPcmPlayer? = null
    private var streamSpeaker: StreamingSpeaker? = null
    private var streamPlayer: BufferedPcmPlayer? = null
    private var streamRate = 0

    fun toggle(
        scope: CoroutineScope,
        key: String,
        text: String,
        forceLocal: Boolean = false,
        lang: String = "",
        onFailure: (SpeakFailure) -> Unit = {},
    ) {
        if (speakingState.value == key) {
            stop()
            return
        }
        stop()
        val content = text.trim()
        if (content.isEmpty()) return
        val gatewayAtStart = settingsRepository.observeGateway().value
        lateinit var launched: Job
        launched = scope.launch(start = CoroutineStart.LAZY) {
            speakingState.value = key
            try {
                val preferences = settingsRepository.speech()
                requireOwner(launched, null, gatewayAtStart)
                when (SpeechRouter.playbackRoute(preferences, gatewayAtStart, settingsRepository.observeGateway().value, forceLocal)) {
                    SpeechRouter.TtsRoute.LOCAL -> local.speak(content)
                    SpeechRouter.TtsRoute.FREE_CLOUD -> playFree(preferences, content, lang,
                        turn = launched, expectedGateway = gatewayAtStart)
                    SpeechRouter.TtsRoute.DOUBAO -> {
                        val config = settingsRepository.get(ProviderId.DOUBAO)
                        requireOwner(launched, null, gatewayAtStart)
                        val apiKey = config.speechApiKey.trim()
                        val appId = config.speechAppId.trim()
                        val accessToken = config.speechAccessToken.trim()
                        if (apiKey.isEmpty() && (appId.isEmpty() || accessToken.isEmpty())) {
                            onFailure(SpeakFailure(context.getString(R.string.need_speech_key_or_local), canUseLocal = true))
                            return@launch
                        }
                        playDoubao(apiKey, appId, accessToken, preferences.speaker, content,
                            turn = launched, expectedGateway = gatewayAtStart)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                requireOwner(launched, null, gatewayAtStart)
                onFailure(
                    SpeakFailure(
                        error.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.tts_failed),
                        canUseLocal = true,
                    ),
                )
            } finally {
                finishTurn(launched)
            }
        }
        synchronized(this) { job = launched }
        launched.start()
    }

    private fun finishTurn(owner: Job) {
        synchronized(this) {
            if (job !== owner) return
            job = null
            val current = player
            player = null
            current?.release()
            speakingState.value = null
        }
    }

    private fun requireOwner(turn: Job?, stream: StreamingSpeaker?, gateway: GatewayConfig) {
        synchronized(this) {
            if (stream != null) {
                if (streamSpeaker !== stream) throw CancellationException("Speech stream replaced")
            } else {
                requireSpeechOwner(job, turn)
            }
            if (settingsRepository.observeGateway().value != gateway) {
                throw CancellationException("Speech gateway changed")
            }
        }
    }

    fun stop() {
        val speaker = synchronized(this) {
            val current = streamSpeaker
            streamSpeaker = null
            current
        }
        speaker?.cancel()
        releaseStreamPlayer()
        val cancelled = synchronized(this) {
            val currentJob = job
            job = null
            val current = player
            player = null
            current?.release()
            currentJob
        }
        cancelled?.cancel()
        local.stop()
        speakingState.value = null
    }

    /**
     * 挂起式单段朗读：支持指定角色音色与本机 TTS 音调/语速，
     * 供「诸神圆桌播客」按顺序播报多位辩手使用。
     */
    suspend fun speakTurn(
        key: String,
        text: String,
        voiceOverride: VoiceChoice? = null,
        pitch: Float = 1.0f,
        rate: Float = 1.0f,
        forceLocal: Boolean = false,
        lang: String = "",
    ): Unit = coroutineScope {
        val content = text.trim()
        if (content.isEmpty()) return@coroutineScope
        currentCoroutineContext().ensureActive()
        stop()
        // Register this child, not the caller's launch or the entire podcast scope.
        val owner = checkNotNull(currentCoroutineContext()[Job])
        synchronized(this@SpeechReader) { job = owner }
        val gatewayAtStart = settingsRepository.observeGateway().value
        speakingState.value = key
        try {
            val preferences = settingsRepository.speech()
            requireOwner(owner, null, gatewayAtStart)
            val effectiveVoice = (voiceOverride ?: preferences.speaker).let {
                if (it == VoiceChoice.CLONE) VoiceChoice.FEMALE else it
            }
            when (SpeechRouter.playbackRoute(preferences, gatewayAtStart, settingsRepository.observeGateway().value, forceLocal)) {
                SpeechRouter.TtsRoute.LOCAL -> local.speak(content, pitch = pitch, rate = rate)
                SpeechRouter.TtsRoute.FREE_CLOUD -> playFree(
                    preferences = preferences.copy(speaker = effectiveVoice),
                    text = content,
                    lang = lang,
                    fallbackPitch = pitch,
                    fallbackRate = rate,
                    turn = owner,
                    expectedGateway = gatewayAtStart,
                )
                SpeechRouter.TtsRoute.DOUBAO -> {
                    val config = settingsRepository.get(ProviderId.DOUBAO)
                    requireOwner(owner, null, gatewayAtStart)
                    val apiKey = config.speechApiKey.trim()
                    val appId = config.speechAppId.trim()
                    val accessToken = config.speechAccessToken.trim()
                    if (apiKey.isEmpty() && (appId.isEmpty() || accessToken.isEmpty())) {
                        local.speak(content, pitch = pitch, rate = rate)
                    } else {
                        playDoubao(apiKey, appId, accessToken, effectiveVoice, content,
                            turn = owner, expectedGateway = gatewayAtStart)
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: LocalSpeechFailure) {
            // This turn already used the local engine. Do not submit it twice.
        } catch (_: Exception) {
            // 播客模式遇到云端波动时静默降级至本机不同音调声线，不打断整场播报。
            requireOwner(owner, null, gatewayAtStart)
            try {
                local.speak(content, pitch = pitch, rate = rate)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Podcast playback remains best effort when both engines fail.
            }
        } finally {
            finishTurn(owner)
        }
    }

    /**
     * 边生成边朗读：返回的句柄接受增量文本，按句合成。
     *
     * 与 [toggle] 的区别是「不打断、可续写」：startStreaming 会先停掉正在进行的朗读，
     * 之后逐句播放，直到 [StreamingSpeaker.finish] 或 [StreamingSpeaker.cancel]。
     */
    fun beginStreaming(
        scope: CoroutineScope,
        key: String,
        lang: String = "",
        minChunk: Int = SpeechSplitter.MIN_CHUNK,
        onFailure: (SpeakFailure) -> Unit = {},
    ): StreamingSpeaker {
        stop()
        val gatewayAtStart = settingsRepository.observeGateway().value
        lateinit var created: StreamingSpeaker
        created = StreamingSpeaker(
            key = key,
            lang = lang,
            scope = scope,
            onFailure = onFailure,
            minChunk = minChunk,
            speak = { text, language -> speakStreamSentence(text, language, created, gatewayAtStart) },
            onDrain = {
                val current = synchronized(this) { if (streamSpeaker === created) streamPlayer else null }
                withContext(Dispatchers.IO) { current?.finish() }
            },
            onIdle = {
                val current = synchronized(this) {
                    if (streamSpeaker === created) {
                        streamSpeaker = null
                        if (speakingState.value == key) speakingState.value = null
                        val existing = streamPlayer
                        streamPlayer = null
                        streamRate = 0
                        if (player === existing) player = null
                        existing
                    } else null
                }
                current?.release()
            },
        )
        streamSpeaker = created
        speakingState.value = key
        return created
    }

    /** 流式模式下的单句合成：三条链路共用，播放器跨句复用避免反复建 AudioTrack。 */
    private suspend fun speakStreamSentence(text: String, lang: String, owner: StreamingSpeaker, expectedGateway: GatewayConfig) {
        val preferences = settingsRepository.speech()
        requireOwner(null, owner, expectedGateway)
        when (SpeechRouter.playbackRoute(preferences, expectedGateway, settingsRepository.observeGateway().value)) {
            SpeechRouter.TtsRoute.LOCAL -> local.speak(text)
            SpeechRouter.TtsRoute.FREE_CLOUD -> playFree(preferences, text, lang, owner = owner, expectedGateway = expectedGateway)
            SpeechRouter.TtsRoute.DOUBAO -> {
                val config = settingsRepository.get(ProviderId.DOUBAO)
                val apiKey = config.speechApiKey.trim()
                val appId = config.speechAppId.trim()
                val accessToken = config.speechAccessToken.trim()
                if (apiKey.isEmpty() && (appId.isEmpty() || accessToken.isEmpty())) {
                    error(context.getString(R.string.need_speech_key_or_local))
                }
                playDoubao(apiKey, appId, accessToken, preferences.speaker, text, owner = owner, expectedGateway = expectedGateway)
            }
        }
    }

    private suspend fun streamPlayerFor(rate: Int, owner: StreamingSpeaker): BufferedPcmPlayer {
        val previous = synchronized(this) {
            if (streamSpeaker !== owner) throw CancellationException("Speech stream replaced")
            val current = streamPlayer
            if (current != null && streamRate == rate) return current
            current
        }
        // Different free providers may return different sample rates. Drain old PCM first.
        previous?.finish()
        return synchronized(this) {
            if (streamSpeaker !== owner) throw CancellationException("Speech stream replaced")
            previous?.release()
            BufferedPcmPlayer(rate).also {
                streamPlayer = it
                streamRate = rate
                player = it
            }
        }
    }

    private fun createPlayer(rate: Int, turn: Job?, gateway: GatewayConfig, clipBytes: Int = 0): BufferedPcmPlayer = synchronized(this) {
        requireOwner(turn, null, gateway)
        BufferedPcmPlayer(rate, clipBytes).also { player = it }
    }

    private fun disposePlayer(playback: BufferedPcmPlayer) {
        synchronized(this) { if (player === playback) player = null }
        playback.release()
    }

    private fun releaseStreamPlayer() {
        val current = synchronized(this) {
            val existing = streamPlayer
            streamPlayer = null
            streamRate = 0
            if (player === existing) player = null
            existing
        }
        current?.release()
    }

    private suspend fun playDoubao(
        apiKey: String,
        appId: String,
        accessToken: String,
        speaker: VoiceChoice,
        text: String,
        owner: StreamingSpeaker? = null,
        turn: Job? = null,
        expectedGateway: GatewayConfig,
    ) {
        val voice = (if (speaker == VoiceChoice.CLONE) VoiceChoice.FEMALE else speaker).ttsSpeakerId
        withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            val chunks = speechChunks(text, DOUBAO_CHUNK)
            var active = owner?.let { streamPlayerFor(SAMPLE_RATE, it) }
            fun output(): BufferedPcmPlayer = active ?: createPlayer(SAMPLE_RATE, turn, expectedGateway).also { active = it }
            try {
                for (chunk in chunks) {
                    currentCoroutineContext().ensureActive()
                    requireOwner(turn, owner, expectedGateway)
                    val short = if (expectedGateway.enabled) ShortSpeechBuffer(chunk) { output().write(it) } else null
                    var lastChunk = System.nanoTime()
                    ttsClient.synthesize(
                        apiKey = apiKey,
                        speaker = voice,
                        text = chunk,
                        appId = appId,
                        accessToken = accessToken,
                        expectedGateway = expectedGateway,
                    ) { pcm ->
                        requireOwner(turn, owner, expectedGateway)
                        if (com.yuguang.lumo.BuildConfig.DEBUG) {
                            val now = System.nanoTime()
                            android.util.Log.d("LumoPcm", "bytes=${pcm.size} gapMs=${(now - lastChunk) / 1_000_000}")
                            lastChunk = now
                        }
                        if (short != null) short.write(pcm) else output().write(pcm)
                    }
                    currentCoroutineContext().ensureActive()
                    requireOwner(turn, owner, expectedGateway)
                    val clip = if (owner == null && chunks.size == 1 && active == null) short?.takeComplete() else null
                    if (clip != null) {
                        check(clip.size % 2 == 0) { "Incomplete PCM sample" }
                        val single = try {
                            createPlayer(SAMPLE_RATE, turn, expectedGateway, clip.size)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                        if (single != null) {
                            active = single
                            currentCoroutineContext().ensureActive()
                            single.playClip(clip)
                        } else {
                            // Fall back to streaming AudioTrack if the device rejects a static buffer.
                            output().write(clip)
                            active?.endSegment()
                        }
                    } else {
                        short?.flush()
                        active?.endSegment()
                    }
                }
                if (owner == null) active?.finish()
            } finally {
                if (owner == null) active?.let(::disposePlayer)
            }
        }
    }

    /**
     * 免费朗读：公开端点返回 MP3，本地解码成 PCM 再播放。
     *
     * 采样率以解码结果为准（实测 16 kHz），不能复用豆包的 24 kHz。
     * 任何一步失败都退回本机 TTS，并把原因交给调用方提示。
     */
    private suspend fun playFree(
        preferences: SpeechPreferences,
        text: String,
        lang: String,
        owner: StreamingSpeaker? = null,
        fallbackPitch: Float = 1.0f,
        fallbackRate: Float = 1.0f,
        turn: Job? = null,
        expectedGateway: GatewayConfig,
    ) {
        val voice = if (preferences.speaker == VoiceChoice.CLONE) VoiceChoice.FEMALE else preferences.speaker
        val speech = freeTts.synthesize(
            text = text,
            lang = lang.ifBlank { "zh" },
            speed = 0,
            voice = voice,
            backend = preferences.freeTtsBackend,
        )
        currentCoroutineContext().ensureActive()
        requireOwner(turn, owner, expectedGateway)
        if (speech == null) {
            local.speak(text, pitch = fallbackPitch, rate = fallbackRate)
            return
        }
        withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            val playback = if (owner != null) streamPlayerFor(speech.sampleRate, owner)
                else createPlayer(speech.sampleRate, turn, expectedGateway)
            try {
                playback.write(speech.pcm)
                playback.endSegment()
                if (owner == null) playback.finish()
            } finally {
                if (owner == null) disposePlayer(playback)
            }
        }
    }

    private fun speechChunks(text: String, limit: Int): List<String> {
        if (text.length <= limit) return listOf(text)
        val parts = mutableListOf<String>()
        var rest = text
        while (rest.isNotEmpty()) {
            if (rest.length <= limit) {
                parts += rest
                break
            }
            val window = rest.substring(0, limit)
            val cut = listOf('。', '！', '？', '\n', '.', '!', '?').maxOf { window.lastIndexOf(it) }
            var end = if (cut >= 20) cut + 1 else limit
            if (end < rest.length && Character.isHighSurrogate(rest[end - 1])) end--
            parts += rest.substring(0, end).trim()
            rest = rest.substring(end).trimStart()
        }
        return parts.filter { it.isNotBlank() }
    }

    private class LocalSpeaker(context: Context) {
        private val app = context.applicationContext
        private val main = Handler(Looper.getMainLooper())
        private var ready = false
        private var failed = false
        private var pending: Triple<String, Float, Float>? = null
        private val tickets = LocalSpeechTickets()
        private var complete: ((Boolean) -> Unit)? = null
        private val tts: TextToSpeech = TextToSpeech(context) { status ->
            main.post { initialized(status) }
        }

        private fun initialized(status: Int) {
            if (status == TextToSpeech.SUCCESS) {
                val preferred = tts.setLanguage(Locale.getDefault())
                if (preferred == TextToSpeech.LANG_MISSING_DATA || preferred == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts.setLanguage(Locale.US)
                }
                ready = true
                val first = pending
                pending = null
                first?.let { (text, pitch, rate) -> speakNow(tickets.current, text, pitch, rate) }
            } else {
                failed = true
                finish(tickets.current, success = false)
            }
        }

        init {
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit

                override fun onDone(utteranceId: String?) {
                    completed(utteranceId, success = true)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    completed(utteranceId, success = false)
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    completed(utteranceId, success = false)
                }
            })
        }

        private fun completed(id: String?, success: Boolean) {
            main.post {
                val owner = tickets.accept(id, success) ?: return@post
                finish(owner, success)
            }
        }

        private fun finish(owner: Long, success: Boolean, stopAudio: Boolean = !success) {
            if (!tickets.retire(owner)) return
            pending = null
            val callback = complete
            complete = null
            if (stopAudio) runCatching { tts.stop() }
            callback?.invoke(success)
        }

        suspend fun speak(text: String, pitch: Float = 1.0f, rate: Float = 1.0f) = withContext(Dispatchers.Main.immediate) {
            if (failed) throw LocalSpeechFailure(app.getString(R.string.local_tts_failed))
            suspendCancellableCoroutine<Unit> { continuation ->
                stop()
                val owner = tickets.begin()
                complete = { success ->
                    if (success) continuation.resume(Unit)
                    else continuation.resumeWithException(LocalSpeechFailure(app.getString(R.string.local_tts_failed)))
                }
                continuation.invokeOnCancellation {
                    main.post { finish(owner, success = true, stopAudio = true) }
                }
                if (!continuation.isActive) finish(owner, success = true, stopAudio = true)
                else if (ready) speakNow(owner, text, pitch, rate)
                else pending = Triple(text, pitch, rate)
            }
        }

        fun stop() {
            val owner = tickets.current
            if (owner == 0L) return
            if (Looper.myLooper() == main.looper) finish(owner, success = true, stopAudio = true)
            else main.post { finish(owner, success = true, stopAudio = true) }
        }

        private fun speakNow(owner: Long, text: String, pitch: Float, rate: Float) {
            if (owner == 0L || owner != tickets.current) return
            try {
                tts.setPitch(pitch.coerceIn(0.6f, 1.6f))
                tts.setSpeechRate(rate.coerceIn(0.6f, 1.6f))
                val chunks = speechChunks(text)
                if (chunks.isEmpty()) {
                    finish(owner, success = true)
                    return
                }
                chunks.forEachIndexed { index, chunk ->
                    val utterance = tickets.id(owner, index, last = index == chunks.lastIndex)
                    val mode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                    if (tts.speak(chunk, mode, null, utterance) != TextToSpeech.SUCCESS) {
                        finish(owner, success = false)
                        return
                    }
                }
            } catch (_: Exception) {
                finish(owner, success = false)
            }
        }

        private fun speechChunks(text: String): List<String> {
            if (text.length <= LOCAL_CHUNK) return listOf(text)
            val parts = mutableListOf<String>()
            var rest = text
            while (rest.isNotEmpty()) {
                if (rest.length <= LOCAL_CHUNK) {
                    parts += rest
                    break
                }
                val window = rest.substring(0, LOCAL_CHUNK)
                val cut = listOf('。', '！', '？', '\n', '.', '!', '?').maxOf { window.lastIndexOf(it) }
                val end = if (cut >= 80) cut + 1 else LOCAL_CHUNK
                parts += rest.substring(0, end)
                rest = rest.substring(end).trimStart()
            }
            return parts
        }

        private companion object {
            const val LOCAL_CHUNK = 3000
        }
    }

    private companion object {
        const val SAMPLE_RATE = 24_000
        const val DOUBAO_CHUNK = 800
    }
}

private class LocalSpeechFailure(message: String) : IllegalStateException(message)

/** Single-utterance owners are not the caller's scope. Stops only retire the current child. */
internal fun requireSpeechOwner(current: Job?, owner: Job?) {
    if (owner == null || owner !== current || !owner.isActive) throw CancellationException("Speech replaced")
}

/** Mutations are confined to the main thread. A delayed event cannot finish the next phrase. */
internal class LocalSpeechTickets {
    private var serial = 0L
    @Volatile var current = 0L
        private set

    fun begin(): Long = (++serial).also { current = it }

    fun id(owner: Long, index: Int, last: Boolean): String = if (last) "$owner:last" else "$owner:$index"

    fun accept(id: String?, success: Boolean): Long? {
        val owner = current
        if (owner == 0L || id == null || !id.startsWith("$owner:")) return null
        return if (!success || id == "$owner:last") owner else null
    }

    fun retire(owner: Long): Boolean {
        if (owner == 0L || current != owner) return false
        current = 0
        return true
    }
}
