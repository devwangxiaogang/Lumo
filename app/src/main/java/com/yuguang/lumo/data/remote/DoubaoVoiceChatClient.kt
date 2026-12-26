package com.yuguang.lumo.data.remote

import android.content.Context
import android.util.Base64
import android.util.Log
import com.yuguang.lumo.BuildConfig
import com.yuguang.lumo.R
import com.yuguang.lumo.di.AppScope
import com.yuguang.lumo.domain.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import java.util.UUID
import java.util.concurrent.TimeUnit
import okio.ByteString.Companion.toByteString
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

sealed interface VoiceChatEvent {
    data object SessionStarted : VoiceChatEvent

    /** 用户说话的实时文本；[final] 为 true 表示这一句已定稿。 */
    data class UserText(val text: String, val final: Boolean) : VoiceChatEvent

    /** 模型回复的一句话（显示用）。 */
    data class AssistantText(val text: String) : VoiceChatEvent

    /** 模型回复的 PCM 音频（24kHz / 单声道 / 16bit 小端）。 */
    data class Audio(val pcm: ByteArray) : VoiceChatEvent

    data object AssistantAudioDone : VoiceChatEvent
    data object RecognitionStarted : VoiceChatEvent
    data object AudioCommitted : VoiceChatEvent
    data class Recovered(val turn: Int, val text: String) : VoiceChatEvent
    data object ResponseCancelled : VoiceChatEvent
    data object ResponseDone : VoiceChatEvent
    data object Ended : VoiceChatEvent
    data class Failed(val message: String) : VoiceChatEvent

    /** 会话还活着，只是这一步出错（例如某句音频没识别出来）：提示即可，不挂断。 */
    data class Recoverable(val message: String) : VoiceChatEvent
}

/**
 * 豆包实时语音模型 3.0（Seeduplex）全双工端到端客户端。
 *
 * 接口：wss://openspeech.bytedance.com/api/v3/duplex/realtime/dialogue
 * 协议：JSON 文本事件（session.create / input_audio_buffer.append / response.cancel ...），
 * 上行音频 16k 单声道 16bit、20ms 一包；下行音频 24k 单声道 16bit，Base64 分片。
 */
@Singleton
class DoubaoVoiceChatClient @Inject constructor(
    @ApplicationContext private val context: Context,
    private val http: OkHttpClient,
    private val json: Json,
    private val settings: SettingsRepository,
    private val speechGateway: GatewaySpeechClient,
    @AppScope private val appScope: CoroutineScope,
) {
    // Not an authorization token. This short-lived identifier only lets our
    // gateway wait briefly for this same process's previous socket to close.
    private val voiceClientId = UUID.randomUUID().toString()

    suspend fun connect(
        apiKey: String,
        appId: String,
        accessToken: String,
        voice: String,
        instructions: String,
        speed: Int = 0,
        recoverMisses: Boolean = false,
        expectedGateway: com.yuguang.lumo.domain.model.GatewayConfig = settings.observeGateway().value,
        onEvent: (VoiceChatEvent) -> Unit,
    ): VoiceSession = withContext(Dispatchers.IO) {
        val gateway = expectedGateway
        check(speechGateway.isCurrent(gateway)) { context.getString(R.string.gateway_request_blocked) }
        val requestBuilder = if (gateway.enabled) {
            check(gateway.speechReady && apiKey.trim() == gateway.token && appId.isBlank() && accessToken.isBlank()) {
                context.getString(R.string.gateway_speech_unavailable)
            }
            val access = speechGateway.verify(gateway, ManagedSpeechFeature.REALTIME)
            GatewaySpeechRequest.builder(gateway, "realtime")
                .header("X-Lumo-Voice-Client", voiceClientId)
                .header(WIRE_HEADER, WIRE_PCM)
                .apply { if (recoverMisses && access.asr) header(RECOVERY_HEADER, RECOVERY_VERSION) }
        } else {
            check(!com.yuguang.lumo.domain.model.GatewayConfig.validToken(apiKey.trim())) {
                context.getString(R.string.gateway_request_blocked)
            }
            Request.Builder().url(ENDPOINT)
                .header("X-Api-Connect-Id", UUID.randomUUID().toString())
                .header("X-Api-Request-Id", UUID.randomUUID().toString())
                .also { check(DoubaoSpeechHeaders.applyRealtimeAuth(it, apiKey, appId, accessToken)) {
                    context.getString(R.string.need_speech_key)
                } }
        }
        val request = requestBuilder.build()
        val timeoutMs = if (gateway.enabled) 20_000L else SESSION_TIMEOUT_MS
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        recoverVoiceUpgrade { fresh ->
            val remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (remaining <= 0L) error(context.getString(R.string.voice_connect_timeout))
            openSession(gateway, request, voice, instructions, speed, remaining, fresh, onEvent)
        }
    }

    private suspend fun openSession(
        gateway: com.yuguang.lumo.domain.model.GatewayConfig,
        request: Request,
        voice: String,
        instructions: String,
        speed: Int,
        remaining: Long,
        freshConnection: Boolean,
        onEvent: (VoiceChatEvent) -> Unit,
    ): VoiceSession {
        val current = { speechGateway.isCurrent(gateway) }
        val compactPCM = AtomicBoolean()
        val recover = AtomicBoolean()
        val ready = CompletableDeferred<Unit>()
        val terminal = CompletableDeferred<Unit>()
        val staleError = IllegalStateException(context.getString(R.string.gateway_request_blocked))
        currentCoroutineContext().ensureActive()
        check(current()) { context.getString(R.string.gateway_request_blocked) }
        val opened = AtomicBoolean()
        val trace = if (gateway.enabled) speechGateway.realtimeTrace.begin(gateway.revision) else null
        val session = object : SpeechWebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                opened.set(true)
                if (!current() || terminal.isCompleted) {
                    ready.completeExceptionally(staleError)
                    terminal.complete(Unit)
                    webSocket.cancel()
                    return
                }
                compactPCM.set(gateway.enabled && response.header(WIRE_HEADER) == WIRE_PCM)
                recover.set(compactPCM.get() && request.header(RECOVERY_HEADER) == RECOVERY_VERSION &&
                    response.header(RECOVERY_HEADER) == RECOVERY_VERSION)
                if (BuildConfig.DEBUG) Log.d(TAG, "compactPCM=" + compactPCM.get() + " recovery=" + recover.get())
                trace?.mark(SpeechStage.OPEN)
                if (!webSocket.send(sessionCreate(voice, instructions, speed))) {
                    ready.completeExceptionally(IllegalStateException(context.getString(R.string.voice_connect_failed)))
                    terminal.complete(Unit)
                    webSocket.cancel()
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!current() || terminal.isCompleted) {
                    webSocket.cancel()
                    return
                }
                val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                when (val type = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty()) {
                    "lumo.recovery" -> if (recover.get()) {
                        val seq = obj["turn"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: return
                        val recovered = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                        if (BuildConfig.DEBUG) Log.d(TAG, "recovery result=" + recovered.isNotEmpty())
                        onEvent(VoiceChatEvent.Recovered(seq, recovered))
                    }
                    "session.updated" -> debugEvent("session.updated")
                    "session.created" -> {
                        trace?.mark(SpeechStage.READY)
                        debugEvent("session.created")
                        if (ready.complete(Unit)) onEvent(VoiceChatEvent.SessionStarted)
                    }
                    "conversation.item.input_audio_transcription.started" -> {
                        debugEvent("asr started")
                        onEvent(VoiceChatEvent.RecognitionStarted)
                    }
                    "conversation.item.input_audio_transcription.delta" -> {
                        val delta = obj["delta"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (delta.isNotBlank()) onEvent(VoiceChatEvent.UserText(delta, false))
                    }
                    "conversation.item.input_audio_transcription.completed" -> {
                        val text = obj["transcript"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        debugEvent("asr completed")
                        onEvent(VoiceChatEvent.UserText(text, true))
                    }
                    "input_audio_buffer.committed" -> {
                        debugEvent("audio committed")
                        onEvent(VoiceChatEvent.AudioCommitted)
                    }
                    "conversation.item.input_audio_transcription.failed" -> {
                        debugEvent("asr failed")
                        // 一句话没识别出来不该摧毁整段会话。
                        val message = obj.errorMessage()
                        onEvent(VoiceChatEvent.Recoverable(message.ifBlank { context.getString(R.string.voice_failed) }))
                    }
                    "response.output_text.delta" -> {
                        val delta = obj["delta"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (delta.isNotEmpty()) onEvent(VoiceChatEvent.AssistantText(delta))
                    }
                    "response.output_audio.delta" -> {
                        val delta = obj["delta"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (delta.isNotEmpty()) {
                            val pcm = runCatching { Base64.decode(delta, Base64.DEFAULT) }.getOrNull()
                            if (pcm != null && pcm.isNotEmpty()) {
                                if (BuildConfig.DEBUG) Log.d(TAG, "audio delta ${pcm.size}")
                                onEvent(VoiceChatEvent.Audio(pcm))
                            }
                        }
                    }
                    "response.output_audio.done" -> {
                        debugEvent("answer completed")
                        onEvent(VoiceChatEvent.AssistantAudioDone)
                    }
                    "response.done" -> {
                        debugEvent("response.done")
                        onEvent(VoiceChatEvent.ResponseDone)
                    }
                    // The cancellation acknowledgement belongs to the interrupted turn.
                    "response.canceled" -> {
                        debugEvent("response.canceled")
                        onEvent(VoiceChatEvent.ResponseCancelled)
                    }
                    "session.closed" -> {
                        trace?.mark(SpeechStage.CLOSED)
                        val openingFailed = ready.completeExceptionally(IllegalStateException(context.getString(R.string.voice_failed)))
                        terminal.complete(Unit)
                        if (!openingFailed) onEvent(VoiceChatEvent.Ended)
                        webSocket.cancel()
                    }
                    "error" -> {
                        trace?.mark(SpeechStage.UPSTREAM, (obj["error"] as? JsonObject)?.get("code")?.toString()?.toIntOrNull())
                        Log.w(TAG, "server voice error")
                        val message = obj.errorMessage().ifBlank { context.getString(R.string.voice_failed) }
                        // 建连阶段的错误是致命的；会话建立后只提示，避免一次可恢复错误就断线。
                        if (!ready.isCompleted) {
                            ready.completeExceptionally(IllegalStateException(message))
                            terminal.complete(Unit)
                            webSocket.cancel()
                        } else if (gateway.enabled) {
                            // Relay errors after connect terminate this paid stream. Do not silently switch routes.
                            terminal.complete(Unit)
                            onEvent(VoiceChatEvent.Failed(message))
                            webSocket.cancel()
                        } else {
                            onEvent(VoiceChatEvent.Recoverable(message))
                        }
                    }
                    else -> Unit
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                trace?.mark(SpeechStage.NETWORK, response?.code)
                val code = response?.code ?: 0
                val logId = if (gateway.enabled) "" else response?.header("X-Tt-Logid").orEmpty()
                Log.w(TAG, "voice socket failed http=$code")
                val detail = if (gateway.enabled) {
                    if (code != 0) context.getString(R.string.request_failed_code, code)
                    else context.getString(R.string.voice_connect_failed)
                } else describeFailure(code, t.message.orEmpty(), logId)
                val retryable = isVoiceUpgradeEof(
                    t, managed = gateway.enabled, opened = opened.get(), hasResponse = response != null,
                    current = current() && !terminal.isCompleted,
                )
                val failure = if (retryable) VoiceUpgradeEof(detail, t) else IllegalStateException(detail, t)
                val openingFailed = ready.completeExceptionally(failure)
                if (terminal.complete(Unit) && current() && !openingFailed) onEvent(VoiceChatEvent.Failed(detail))
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                trace?.mark(SpeechStage.CLOSED, code)
                val openingFailed = ready.completeExceptionally(IllegalStateException(context.getString(R.string.voice_failed)))
                if (terminal.complete(Unit) && current() && !openingFailed) {
                    if (gateway.enabled && code != 1000) {
                        onEvent(VoiceChatEvent.Failed(context.getString(R.string.voice_failed)))
                    } else onEvent(VoiceChatEvent.Ended)
                }
            }
        }

        val socketClient = if (gateway.enabled) freshVoiceConnection(speechGateway.speechHttp) else http
        if (freshConnection) debugEvent("retrying unopened gateway handshake")
        val socket = socketClient.newWebSocket(request, session)
        // Realtime outlives connect(): retain a structured watcher until socket terminal/close.
        appScope.launch(start = CoroutineStart.UNDISPATCHED) {
            coroutineScope {
                val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                    settings.observeGateway().first { it != gateway }
                    ready.completeExceptionally(staleError)
                    terminal.complete(Unit)
                    socket.cancel()
                }
                try { terminal.await() } finally { watcher.cancel() }
            }
        }
        try {
            // Managed setup includes both the phone handshake and the gateway's 10s upstream dial.
            withTimeout(remaining) { ready.await() }
            currentCoroutineContext().ensureActive()
            check(current() && !terminal.isCompleted) { context.getString(R.string.gateway_request_blocked) }
        } catch (timeout: TimeoutCancellationException) {
            trace?.mark(SpeechStage.TIMEOUT)
            terminal.complete(Unit)
            socket.cancel()
            throw timeout
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            trace?.mark(SpeechStage.STOPPED)
            terminal.complete(Unit)
            socket.cancel()
            throw cancelled
        } catch (error: Exception) {
            terminal.complete(Unit)
            socket.cancel()
            throw error
        }
        return VoiceSession(socket, managed = gateway.enabled, compactPCM = compactPCM.get(), canRecover = recover.get(), isCurrent = { current() && !terminal.isCompleted },
            onClose = { trace?.mark(SpeechStage.STOPPED); terminal.complete(Unit) })
    }

    private fun describeFailure(code: Int, message: String, logId: String): String {
        val base = when (code) {
            401 -> context.getString(R.string.error_api_key_invalid)
            403 -> context.getString(R.string.voice_forbidden_hint)
            else -> message.ifBlank { context.getString(R.string.voice_connect_failed) }
        }
        return if (logId.isBlank()) base else "$base（$logId）"
    }

    private fun sessionCreate(voice: String, instructions: String, speed: Int): String = buildJsonObject {
        put("type", "session.create")
        putJsonObject("session") {
            put("model", MODEL)
            if (instructions.isNotBlank()) put("instructions", instructions)
            putJsonObject("audio") {
                putJsonObject("input") {
                    putJsonObject("format") {
                        put("type", "pcm")
                        put("rate", 16_000)
                    }
                }
                putJsonObject("output") {
                    putJsonObject("format") {
                        put("type", "pcm_s16le")
                        put("rate", 24_000)
                    }
                    put("voice", voice.ifBlank { DEFAULT_VOICE })
                    put("speed", speed)
                    put("loudness", 0)
                }
            }
        }
    }.toString()

    private fun JsonObject.errorMessage(): String {
        val error = this["error"]
        if (error is JsonObject) {
            return error["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
        }
        return this["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
    }

    private companion object {
        const val TAG = "VoiceChat"
        const val WIRE_HEADER = "X-Lumo-Voice-Frames"
        const val WIRE_PCM = "pcm16-v1"
        const val RECOVERY_HEADER = "X-Lumo-Voice-Recovery"
        const val RECOVERY_VERSION = "one-shot-v1"

        fun debugEvent(message: String) {
            if (BuildConfig.DEBUG) Log.d(TAG, message)
        }

        const val ENDPOINT = "wss://openspeech.bytedance.com/api/v3/duplex/realtime/dialogue"
        const val MODEL = "1.2.6.1"
        const val DEFAULT_VOICE = "zh_female_vv_jupiter_bigtts"
        const val SESSION_TIMEOUT_MS = 10_000L
    }
}

/** 建好的会话：按住说话时持续 append，松开后 commit；也可以直接发文本。 */
class VoiceSession internal constructor(
    private val socket: WebSocket,
    private val managed: Boolean = false,
    private val compactPCM: Boolean = false,
    internal val canRecover: Boolean = false,
    private val responsePending: AtomicBoolean = AtomicBoolean(),
    private val isCurrent: () -> Boolean = { true },
    private val onClose: () -> Unit = {},
) {

    fun active(): Boolean = isCurrent()
    private inline fun enqueue(block: () -> Boolean): Boolean {
        if (!isCurrent()) {
            socket.cancel()
            onClose()
            return false
        }
        return block()
    }

    private fun send(payload: String) = enqueue { socket.send(payload) }

    fun appendAudio(pcm: ByteArray): Boolean {
        if (pcm.isEmpty()) return false
        if (managed && compactPCM && pcm.size == 640) {
            // Snapshot the reused recorder buffer. Only the negotiated
            // gateway hop changes. The provider still receives PCM16 JSON.
            return enqueue { socket.send(pcm.toByteString()) }
        }
        val encoded = pcm.toByteString().base64()
        return send(
            buildJsonObject {
                put("event_id", UUID.randomUUID().toString())
                put("type", "input_audio_buffer.append")
                put("audio", encoded)
            }.toString(),
        )
    }

    /** 不挂断直接切换音色/语速（session.update）。 */
    fun updateAudio(voice: String, speed: Int) {
        send(
            buildJsonObject {
                put("type", "session.update")
                putJsonObject("session") {
                    put("model", "1.2.6.1")
                    putJsonObject("audio") {
                        putJsonObject("input") {
                            putJsonObject("format") {
                                put("type", "pcm")
                                put("rate", 16_000)
                            }
                        }
                        putJsonObject("output") {
                            putJsonObject("format") {
                                put("type", "pcm_s16le")
                                put("rate", 24_000)
                            }
                            put("voice", voice)
                            put("speed", speed)
                            put("loudness", 0)
                        }
                    }
                }
            }.toString(),
        )
    }

    private fun control(type: String) = send(buildJsonObject { put("type", type) }.toString())

    fun commitAudio(): Boolean {
        responsePending.set(true)
        return control("input_audio_buffer.commit").also { if (!it) responsePending.set(false) }
    }

    fun mute(): Boolean = control("input_audio_mute.commit")

    private val press = java.util.concurrent.atomic.AtomicInteger()
    private var recoveryRequested = 0

    fun unmute(): Boolean = control("input_audio_unmute.commit").also { if (it) press.incrementAndGet() }

    /** Only request processing of the last eligible clip. No second upload. */
    internal fun recoverOnce(): Int? {
        val id = press.get()
        if (!managed || !canRecover || !compactPCM || id <= recoveryRequested) return null
        recoveryRequested = id
        return if (control("lumo.recover")) id else null
    }

    fun sendText(text: String): Boolean {
        responsePending.set(true)
        return send(
            buildJsonObject {
                put("event_id", UUID.randomUUID().toString())
                put("type", "speech_text_buffer.commit")
                put("text", text)
            }.toString(),
        ).also { if (!it) responsePending.set(false) }
    }

    fun responseEnded() { responsePending.set(false) }

    fun cancelResponse(): Boolean {
        if (!responsePending.getAndSet(false)) return true
        return control("response.cancel")
    }

    /** A user hang-up can notify the relay immediately when no private frames
     * are queued. Stale credentials, background teardown and queued recordings
     * always use the abort path. */
    fun hangUp() {
        if (managed && isCurrent() && socket.queueSize() == 0L) {
            val sent = control("session.close")
            if (!sent || !socket.close(1000, "done")) socket.cancel()
            onClose()
        } else {
            close()
        }
    }

    fun close() {
        if (managed) {
            onClose()
            socket.cancel()
            return
        }
        if (!isCurrent()) socket.cancel() else {
            runCatching { send(buildJsonObject { put("type", "session.close") }.toString()) }
            socket.close(1000, "done")
        }
        onClose()
    }
}
