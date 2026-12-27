package com.yuguang.lumo.data.remote

import android.content.Context
import com.yuguang.lumo.R
import com.yuguang.lumo.domain.SettingsRepository
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okio.ByteString.Companion.toByteString
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

sealed interface AstEvent {
    data object Started : AstEvent
    data class SourcePartial(val text: String) : AstEvent
    data class SourceFinal(val text: String) : AstEvent
    data class TargetPartial(val text: String) : AstEvent
    data class TargetFinal(val text: String) : AstEvent
    data class Audio(val pcm: ByteArray) : AstEvent
    data object Finished : AstEvent
    data object Quiet : AstEvent
}

/**
 * 豆包同声传译 2.0。资源 ID 固定为 volc.service_type.10053，可切换的是音色和语言。
 * 麦克风按 16 kHz 单声道送入，译文语音按 16 kHz PCM 返回，方便直接播放。
 */
@Singleton
class DoubaoAstClient @Inject constructor(
    @ApplicationContext private val context: Context,
    private val http: OkHttpClient,
    private val settings: SettingsRepository,
    private val speechGateway: GatewaySpeechClient,
) {
    suspend fun interpret(
        apiKey: String,
        sourceLanguage: String,
        targetLanguage: String,
        speakerId: String?,
        audio: ReceiveChannel<ByteArray>,
        appId: String = "",
        accessToken: String = "",
        expectedGateway: com.yuguang.lumo.domain.model.GatewayConfig = settings.observeGateway().value,
        onAudioDropped: () -> Unit = {},
        muteDownlink: () -> Boolean = { false },
        onEvent: (AstEvent) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val gateway = expectedGateway
        val current = { speechGateway.isCurrent(gateway) }
        if (!current()) throw failure(AstProblem.STALE)
        val request = if (gateway.enabled) {
            if (!gateway.speechReady || apiKey.trim() != gateway.token || appId.isNotBlank() || accessToken.isNotBlank()) {
                throw failure(AstProblem.STALE)
            }
            GatewaySpeechRequest.builder(gateway, "ast")
                .header(AstWireCodec.HEADER, AstWireCodec.ADPCM_V1)
        } else {
            check(!com.yuguang.lumo.domain.model.GatewayConfig.validToken(apiKey.trim())) {
                context.getString(R.string.gateway_request_blocked)
            }
            Request.Builder().url(ENDPOINT)
                .header("X-Api-Resource-Id", RESOURCE_ID)
                .also { DoubaoSpeechHeaders.applyAuth(it, apiKey, appId, accessToken) }
        }
        val sessionId = UUID.randomUUID().toString()
        if (!gateway.enabled) request.header("X-Api-Connect-Id", sessionId)
        val trace = if (gateway.enabled) speechGateway.astTrace.begin(gateway.revision) else null
        val client = if (gateway.enabled) {
            freshVoiceConnection(speechGateway.speechHttp).newBuilder()
                .pingInterval(15, TimeUnit.SECONDS)
                .build()
        } else http

        try {
            if (gateway.enabled) speechGateway.verify(gateway, ManagedSpeechFeature.AST)
            currentCoroutineContext().ensureActive()
            if (!current()) throw failure(AstProblem.STALE)
        } catch (cancelled: CancellationException) {
            trace?.mark(SpeechStage.STOPPED)
            throw cancelled
        } catch (error: Exception) {
            if (!current()) {
                trace?.mark(SpeechStage.STOPPED)
                throw failure(AstProblem.STALE)
            }
            trace?.mark(SpeechStage.NETWORK)
            if (isRetryableAstError(error)) throw failure(AstProblem.DISCONNECTED)
            throw error
        }
        val builtRequest = request.build()
        val exchange = AstExchange(current, ::failure, trace, managed = gateway.enabled)
        val socket = try {
            client.newWebSocket(builtRequest, exchange)
        } catch (error: Exception) {
            trace?.mark(SpeechStage.NETWORK)
            throw error
        }
        var finished = false
        val watch = launch(start = CoroutineStart.UNDISPATCHED) {
            settings.observeGateway().first { it != gateway }
            exchange.stale(socket)
        }
        try {
            // One deadline includes the upgrade and 150 acknowledgment. Ignored events do not extend it.
            val started = withTimeoutOrNull(OPEN_TIMEOUT_MS) {
                exchange.opened.await()
                exchange.send(socket, startSession(sessionId, sourceLanguage, targetLanguage, speakerId).toByteString())
                exchange.receive(onAudioDropped)
            }
            if (!current()) throw failure(AstProblem.STALE)
            if (started == null) {
                trace?.mark(SpeechStage.TIMEOUT)
                throw failure(AstProblem.OPEN_TIMEOUT)
            }
            if (started != AstEvent.Started) {
                trace?.mark(SpeechStage.UPSTREAM)
                throw failure(AstProblem.PROTOCOL)
            }
            trace?.mark(SpeechStage.READY)
            onEvent(AstEvent.Started)
            coroutineScope {
                val sending = launch {
                    try {
                        sendAudio(socket, exchange, audio, muteDownlink)
                    } catch (cancelled: CancellationException) {
                        // Cancelling the input channel alone would otherwise complete just this child
                        // and leave the reader waiting for a result that can never come.
                        if (currentCoroutineContext().isActive) this@coroutineScope.cancel(cancelled)
                        throw cancelled
                    }
                }
                try {
                    while (true) {
                        val event = withTimeoutOrNull(RESULT_TIMEOUT_MS) {
                            exchange.receive(onAudioDropped)
                        } ?: run {
                            trace?.mark(SpeechStage.TIMEOUT)
                            throw failure(AstProblem.RESULT_TIMEOUT)
                        }
                        if (!current()) throw failure(AstProblem.STALE)
                        when (event) {
                            AstEvent.Finished -> {
                                finished = true
                                sending.cancel()
                                onEvent(event)
                                break
                            }
                            AstEvent.Started -> Unit
                            else -> onEvent(event)
                        }
                    }
                } finally {
                    sending.cancel()
                }
            }
        } finally {
            watch.cancel()
            exchange.release(socket, graceful = finished && !gateway.enabled && current())
        }
    }

    private suspend fun sendAudio(
        socket: WebSocket,
        exchange: AstExchange,
        audio: ReceiveChannel<ByteArray>,
        muteDownlink: () -> Boolean,
    ) {
        val pacer = AstAudioPacer()
        val compact = exchange.compactWire.get()
        val encoder = if (compact) ImaAdpcmEncoder() else null
        var lastMuted = false
        suspend fun write(bytes: ByteArray): Boolean {
            if (!pacer.awaitWritable(bytes.size, socket::queueSize) { exchange.closed }) {
                exchange.fail(AstProblem.CONGESTED, SpeechStage.NETWORK)
                return false
            }
            return exchange.send(socket, bytes.toByteString())
        }
        if (compact && muteDownlink()) {
            if (!write(AstWireCodec.muteFrame(true))) return
            lastMuted = true
        }
        for (chunk in audio) {
            if (chunk.isEmpty() || chunk.size % 2 != 0) {
                exchange.fail(AstProblem.PROTOCOL, SpeechStage.STOPPED)
                return
            }
            if (compact) {
                val wantMuted = muteDownlink()
                if (wantMuted != lastMuted) {
                    if (!write(AstWireCodec.muteFrame(wantMuted))) return
                    lastMuted = wantMuted
                }
            }
            var start = 0
            while (start < chunk.size) {
                val end = minOf(chunk.size, start + AstAudioPacer.CHUNK_BYTES)
                val pcm = if (start == 0 && end == chunk.size) chunk else chunk.copyOfRange(start, end)
                pacer.awaitSlot(pcm.size)
                val wire = encoder?.encodeAudioFrame(pcm) ?: taskAudio(pcm)
                if (!write(wire)) return
                pacer.sent(pcm.size)
                start = end
            }
        }
        // Closing the producer is a graceful stop. It still requires the provider's final 152.
        if (write(finishSession())) {
            delay(FINISH_TIMEOUT_MS)
            exchange.fail(AstProblem.END_TIMEOUT, SpeechStage.TIMEOUT)
        }
    }

    private fun failure(problem: AstProblem, code: Int? = null): AstTransportFailure {
        val detail = when (problem) {
            AstProblem.DISCONNECTED -> context.getString(R.string.ast_network_interrupted)
            AstProblem.OPEN_TIMEOUT -> context.getString(R.string.ast_open_timeout)
            AstProblem.INPUT_TIMEOUT -> context.getString(R.string.live_input_timeout)
            AstProblem.END_TIMEOUT -> context.getString(R.string.ast_end_timeout)
            AstProblem.RESULT_TIMEOUT -> context.getString(R.string.ast_result_timeout)
            AstProblem.CONGESTED -> context.getString(R.string.ast_queue_full)
            AstProblem.WRITE_REJECTED -> context.getString(R.string.ast_write_failed)
            AstProblem.STALE -> context.getString(R.string.gateway_request_blocked)
            AstProblem.PROTOCOL -> context.getString(R.string.ast_protocol_error)
            AstProblem.REJECTED -> if (code != null && code in 100..599) {
                context.getString(R.string.live_connect_detail, "HTTP $code")
            } else context.getString(R.string.ast_closed, code ?: 0)
            AstProblem.UPSTREAM -> if (code == null) context.getString(R.string.live_failed)
                else context.getString(R.string.live_failed_detail, code.toString())
        }
        return AstTransportFailure(problem, detail, code)
    }

    private fun startSession(
        sessionId: String,
        sourceLanguage: String,
        targetLanguage: String,
        speakerId: String?,
    ): ByteArray = ProtoWriter().apply {
        message(1) {
            string(4, RESOURCE_ID)
            string(5, sessionId)
            string(6, sessionId)
        }
        int32(2, EVENT_START)
        message(3) {
            string(1, "aidemo")
            string(3, "Android")
        }
        message(4) {
            string(4, "wav")
            string(5, "raw")
            int32(7, 16_000)
            int32(8, 16)
            int32(9, 1)
        }
        message(5) {
            string(4, "pcm")
            int32(7, 16_000)
            int32(8, 16)
            int32(9, 1)
        }
        message(6) {
            string(1, "s2s")
            string(2, sourceLanguage)
            string(3, targetLanguage)
            if (speakerId != null) string(4, speakerId)
        }
    }.toByteArray()

    private fun taskAudio(pcm: ByteArray): ByteArray = ProtoWriter().apply {
        int32(2, EVENT_AUDIO)
        message(4) { bytes(14, pcm) }
    }.toByteArray()

    private fun finishSession(): ByteArray = ProtoWriter().apply {
        int32(2, EVENT_FINISH)
    }.toByteArray()

    private companion object {
        const val ENDPOINT = "wss://openspeech.bytedance.com/api/v4/ast/v2/translate"
        const val RESOURCE_ID = "volc.service_type.10053"
        const val EVENT_START = 100
        const val EVENT_FINISH = 102
        const val EVENT_AUDIO = 200
        const val FINISH_TIMEOUT_MS = 5_000L
        const val OPEN_TIMEOUT_MS = 15_000L
        const val RESULT_TIMEOUT_MS = 60_000L
    }
}
