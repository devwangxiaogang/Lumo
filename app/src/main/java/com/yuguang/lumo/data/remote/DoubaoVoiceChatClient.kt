package com.yuguang.lumo.data.remote

import android.content.Context
import android.util.Base64
import android.util.Log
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
    suspend fun connect(
        apiKey: String,
        appId: String,
        accessToken: String,
        voice: String,
        instructions: String,
        speed: Int = 0,
        expectedGateway: com.yuguang.lumo.domain.model.GatewayConfig = settings.observeGateway().value,
        onEvent: (VoiceChatEvent) -> Unit,
    ): VoiceSession = withContext(Dispatchers.IO) {
        val gateway = expectedGateway
        check(speechGateway.isCurrent(gateway)) { context.getString(R.string.gateway_request_blocked) }
        val current = { speechGateway.isCurrent(gateway) }
        val responsePending = AtomicBoolean()
        val ready = CompletableDeferred<Unit>()
        val terminal = CompletableDeferred<Unit>()
        val staleError = IllegalStateException(context.getString(R.string.gateway_request_blocked))
        val requestBuilder = if (gateway.enabled) {
            check(gateway.speechReady && apiKey.trim() == gateway.token && appId.isBlank() && accessToken.isBlank()) {
                context.getString(R.string.gateway_speech_unavailable)
            }
            speechGateway.verify(gateway, ManagedSpeechFeature.REALTIME)
            GatewaySpeechRequest.builder(gateway, "realtime")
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
        check(current()) { context.getString(R.string.gateway_request_blocked) }

        val trace = if (gateway.enabled) speechGateway.realtimeTrace.begin(gateway.revision) else null
        val session = object : SpeechWebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!current()) {
                    ready.completeExceptionally(staleError)
                    terminal.complete(Unit)
                    webSocket.cancel()
                    return
                }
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
                    "session.updated" -> Log.d(TAG, "session.updated")
                    "session.created" -> {
                        trace?.mark(SpeechStage.READY)
                        Log.d(TAG, "session.created")
                        if (ready.complete(Unit)) onEvent(VoiceChatEvent.SessionStarted)
                    }
                    "conversation.item.input_audio_transcription.started" -> Unit
                    "conversation.item.input_audio_transcription.delta" -> {
                        val delta = obj["delta"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (delta.isNotBlank()) onEvent(VoiceChatEvent.UserText(delta, false))
                    }
                    "conversation.item.input_audio_transcription.completed" -> {
                        val text = obj["transcript"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        Log.d(TAG, "asr completed")
                        if (text.isNotBlank()) onEvent(VoiceChatEvent.UserText(text, true))
                    }
                    "input_audio_buffer.committed" -> Log.d(TAG, "audio committed")
                    "conversation.item.input_audio_transcription.failed" -> {
                        responsePending.set(false)
                        // 一句话没识别出来不该摧毁整段会话。
                        val message = obj.errorMessage()
                        onEvent(VoiceChatEvent.Recoverable(message.ifBlank { context.getString(R.string.voice_failed) }))
                    }
                    "response.output_text.delta" -> {
                        val delta = obj["delta"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (delta.isNotBlank()) onEvent(VoiceChatEvent.AssistantText(delta))
                    }
                    "response.output_audio.delta" -> {
                        val delta = obj["delta"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (delta.isNotEmpty()) {
                            val pcm = runCatching { Base64.decode(delta, Base64.DEFAULT) }.getOrNull()
                            if (pcm != null && pcm.isNotEmpty()) {
                                Log.d(TAG, "audio delta ${pcm.size}")
                                onEvent(VoiceChatEvent.Audio(pcm))
                            }
                        }
                    }
                    "response.output_audio.done" -> onEvent(VoiceChatEvent.AssistantAudioDone)
                    "response.done", "response.canceled" -> responsePending.set(false)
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
                val openingFailed = ready.completeExceptionally(IllegalStateException(detail, t))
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

        val socketClient = if (gateway.enabled) http.newBuilder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).build() else http
        val socket = socketClient.newWebSocket(requestBuilder.build(), session)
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
            withTimeout(if (gateway.enabled) 20_000L else SESSION_TIMEOUT_MS) { ready.await() }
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
        VoiceSession(socket, managed = gateway.enabled, responsePending = responsePending, isCurrent = { current() && !terminal.isCompleted },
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
    private val responsePending: AtomicBoolean = AtomicBoolean(),
    private val isCurrent: () -> Boolean = { true },
    private val onClose: () -> Unit = {},
) {
    private var sentBytes = 0L

    fun active(): Boolean = isCurrent()
    private fun send(payload: String): Boolean {
        if (!isCurrent()) {
            socket.cancel()
            onClose()
            return false
        }
        return socket.send(payload)
    }

    fun appendAudio(pcm: ByteArray) {
        if (pcm.isEmpty()) return
        sentBytes += pcm.size
        if (sentBytes % 16_000 < pcm.size) Log.d(TAG, "uplink audio sent ${sentBytes}B")
        val encoded = Base64.encodeToString(pcm, Base64.NO_WRAP)
        send(
            buildJsonObject {
                put("event_id", UUID.randomUUID().toString())
                put("type", "input_audio_buffer.append")
                put("audio", encoded)
            }.toString(),
        )
    }

    /** 松开后强制判停，让模型立刻开始回应。 */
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

    fun commitAudio() {
        responsePending.set(true)
        send(buildJsonObject { put("type", "input_audio_buffer.commit") }.toString())
    }

    fun mute() {
        send(buildJsonObject { put("type", "input_audio_mute.commit") }.toString())
    }

    fun unmute() {
        send(buildJsonObject { put("type", "input_audio_unmute.commit") }.toString())
    }

    fun sendText(text: String) {
        responsePending.set(true)
        send(
            buildJsonObject {
                put("event_id", UUID.randomUUID().toString())
                put("type", "speech_text_buffer.commit")
                put("text", text)
            }.toString(),
        )
    }

    fun cancelResponse() {
        // Press-to-talk also calls this on the first press, before any request.
        if (managed && !responsePending.getAndSet(false)) return
        send(buildJsonObject { put("type", "response.cancel") }.toString())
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

    private companion object {
        const val TAG = "VoiceChat"
    }
}
