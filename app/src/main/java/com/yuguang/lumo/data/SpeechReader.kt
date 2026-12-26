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
                when (SpeechRouter.playbackRoute(preferences, gatewayAtStart, settingsRepository.observeGateway().value, forceLocal)) {
                    SpeechRouter.TtsRoute.LOCAL -> local.speak(content)
                    SpeechRouter.TtsRoute.FREE_CLOUD -> playFree(preferences, content, lang)
                    SpeechRouter.TtsRoute.DOUBAO -> {
                        val config = settingsRepository.get(ProviderId.DOUBAO)
                        val apiKey = config.speechApiKey.trim()
                        val appId = config.speechAppId.trim()
                        val accessToken = config.speechAccessToken.trim()
                        if (apiKey.isEmpty() && (appId.isEmpty() || accessToken.isEmpty())) {
                            onFailure(SpeakFailure(context.getString(R.string.need_speech_key_or_local), canUseLocal = true))
                            return@launch
                        }
                        playDoubao(apiKey, appId, accessToken, preferences.speaker, content, expectedGateway = gatewayAtStart)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                onFailure(
                    SpeakFailure(
                        error.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.tts_failed),
                        canUseLocal = true,
                    ),
                )
            } finally {
                synchronized(this@SpeechReader) {
                    if (job === launched) {
                        job = null
                        val current = player
                        player = null
                        current?.release()
                    }
                }
                if (speakingState.value == key) speakingState.value = null
            }
        }
        job = launched
        launched.start()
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
    ) {
        val content = text.trim()
        if (content.isEmpty()) return
        stop()
        val gatewayAtStart = settingsRepository.observeGateway().value
        speakingState.value = key
        try {
            val preferences = settingsRepository.speech()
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
                )
                SpeechRouter.TtsRoute.DOUBAO -> {
                    val config = settingsRepository.get(ProviderId.DOUBAO)
                    val apiKey = config.speechApiKey.trim()
                    val appId = config.speechAppId.trim()
                    val accessToken = config.speechAccessToken.trim()
                    if (apiKey.isEmpty() && (appId.isEmpty() || accessToken.isEmpty())) {
                        local.speak(content, pitch = pitch, rate = rate)
                    } else {
                        playDoubao(apiKey, appId, accessToken, effectiveVoice, content, expectedGateway = gatewayAtStart)
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 播客模式遇到云端波动时静默降级至本机不同音调声线，不打断整场播报。
            runCatching { local.speak(content, pitch = pitch, rate = rate) }
        } finally {
            if (speakingState.value == key) speakingState.value = null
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
        when (SpeechRouter.playbackRoute(preferences, expectedGateway, settingsRepository.observeGateway().value)) {
            SpeechRouter.TtsRoute.LOCAL -> local.speak(text)
            SpeechRouter.TtsRoute.FREE_CLOUD -> playFree(preferences, text, lang, owner = owner)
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

    private fun createPlayer(rate: Int, clipBytes: Int = 0): BufferedPcmPlayer = synchronized(this) {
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
        expectedGateway: GatewayConfig,
    ) {
        val voice = (if (speaker == VoiceChoice.CLONE) VoiceChoice.FEMALE else speaker).ttsSpeakerId
        withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            val chunks = speechChunks(text, DOUBAO_CHUNK)
            var active = owner?.let { streamPlayerFor(SAMPLE_RATE, it) }
            fun output(): BufferedPcmPlayer = active ?: createPlayer(SAMPLE_RATE).also { active = it }
            try {
                for (chunk in chunks) {
                    currentCoroutineContext().ensureActive()
                    check(settingsRepository.observeGateway().value == expectedGateway) { context.getString(R.string.gateway_request_blocked) }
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
                        if (com.yuguang.lumo.BuildConfig.DEBUG) {
                            val now = System.nanoTime()
                            android.util.Log.d("LumoPcm", "bytes=${pcm.size} gapMs=${(now - lastChunk) / 1_000_000}")
                            lastChunk = now
                        }
                        if (short != null) short.write(pcm) else output().write(pcm)
                    }
                    currentCoroutineContext().ensureActive()
                    if (settingsRepository.observeGateway().value != expectedGateway) {
                        throw CancellationException("Speech gateway changed")
                    }
                    val clip = if (owner == null && chunks.size == 1 && active == null) short?.takeComplete() else null
                    if (clip != null) {
                        check(clip.size % 2 == 0) { "Incomplete PCM sample" }
                        val single = runCatching { createPlayer(SAMPLE_RATE, clip.size) }.getOrNull()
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
    ) {
        val voice = if (preferences.speaker == VoiceChoice.CLONE) VoiceChoice.FEMALE else preferences.speaker
        val speech = freeTts.synthesize(
            text = text,
            lang = lang.ifBlank { "zh" },
            speed = 0,
            voice = voice,
            backend = preferences.freeTtsBackend,
        ) ?: run {
            local.speak(text, pitch = fallbackPitch, rate = fallbackRate)
            return
        }
        withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            val playback = if (owner != null) streamPlayerFor(speech.sampleRate, owner) else createPlayer(speech.sampleRate)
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
        private var done: (() -> Unit)? = null
        private var fail: (() -> Unit)? = null
        private val resumed = java.util.concurrent.atomic.AtomicBoolean(false)
        private val tts: TextToSpeech = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val preferred = tts.setLanguage(Locale.getDefault())
                if (preferred == TextToSpeech.LANG_MISSING_DATA || preferred == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts.setLanguage(Locale.US)
                }
                ready = true
                pending?.let { (text, pitch, rate) -> speakNow(text, pitch, rate) }
                pending = null
            } else {
                failed = true
                pending = null
                val onFail = fail
                fail = null
                done = null
                onFail?.invoke()
            }
        }

        init {
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit

                override fun onDone(utteranceId: String?) {
                    if (utteranceId == LAST) main.post { done?.invoke() }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (utteranceId == LAST) main.post { done?.invoke() }
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    if (utteranceId == LAST) main.post { done?.invoke() }
                }
            })
        }

        suspend fun speak(text: String, pitch: Float = 1.0f, rate: Float = 1.0f) {
            suspendCancellableCoroutine { continuation ->
                if (failed) {
                    continuation.resumeWithException(
                        IllegalStateException(app.getString(R.string.local_tts_failed)),
                    )
                    return@suspendCancellableCoroutine
                }
                resumed.set(false)
                done = { if (resumed.compareAndSet(false, true)) continuation.resume(Unit) }
                fail = {
                    if (resumed.compareAndSet(false, true)) {
                        continuation.resumeWithException(
                            IllegalStateException(app.getString(R.string.local_tts_failed)),
                        )
                    }
                }
                continuation.invokeOnCancellation { stop() }
                if (ready) speakNow(text, pitch, rate) else pending = Triple(text, pitch, rate)
            }
        }

        fun stop() {
            tts.stop()
            pending = null
            fail = null
            done?.invoke()
            done = null
        }

        private fun speakNow(text: String, pitch: Float, rate: Float) {
            tts.setPitch(pitch.coerceIn(0.6f, 1.6f))
            tts.setSpeechRate(rate.coerceIn(0.6f, 1.6f))
            val chunks = speechChunks(text)
            if (chunks.isEmpty()) {
                done?.invoke()
                return
            }
            chunks.forEachIndexed { index, chunk ->
                val utterance = if (index == chunks.lastIndex) LAST else "$index"
                val mode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                tts.speak(chunk, mode, null, utterance)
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
            const val LAST = "last"
        }
    }

    private companion object {
        const val SAMPLE_RATE = 24_000
        const val DOUBAO_CHUNK = 800
    }
}
