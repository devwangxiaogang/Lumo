package com.yuguang.lumo.data.remote

import android.content.Context
import android.util.Base64
import com.yuguang.lumo.R
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 豆包语音合成 2.0。一次送入全文，按行返回 base64 PCM。
 * 音色必须属于 seed-tts-2.0，否则服务会拒绝资源不匹配。
 */
@Singleton
class DoubaoTtsClient @Inject constructor(
    @ApplicationContext private val context: Context,
    private val http: OkHttpClient,
    private val json: Json,
    private val settings: com.yuguang.lumo.domain.SettingsRepository,
    private val speechGateway: GatewaySpeechClient,
) {
    private val replay = LastSpeechClip()
    private val shortSpeechHttp by lazy {
        speechGateway.speechHttp.newBuilder()
            .connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    suspend fun synthesize(
        apiKey: String,
        speaker: String,
        text: String,
        appId: String = "",
        accessToken: String = "",
        expectedGateway: com.yuguang.lumo.domain.model.GatewayConfig = settings.observeGateway().value,
        onPcm: (ByteArray) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val started = System.nanoTime()
        fun trace(stage: String) {
            if (com.yuguang.lumo.BuildConfig.DEBUG) android.util.Log.d("LumoPcm",
                "tts=$stage elapsedMs=" + (System.nanoTime() - started) / 1_000_000)
        }
        val gateway = expectedGateway
        val short = gateway.enabled && text.codePointCount(0, text.length) <= 60
        check(speechGateway.isCurrent(gateway)) { context.getString(R.string.gateway_request_blocked) }
        if (gateway.enabled) {
            check(gateway.speechReady && apiKey == gateway.token) { context.getString(R.string.gateway_speech_unavailable) }
            speechGateway.verify(gateway, ManagedSpeechFeature.TTS)
            trace("authorized")
            if (short) replay.read(gateway.revision, speaker, text, System.nanoTime())?.let {
                currentCoroutineContext().ensureActive()
                check(speechGateway.isCurrent(gateway)) { context.getString(R.string.gateway_request_blocked) }
                trace("replay")
                onPcm(it)
                return@withContext
            }
        } else check(!com.yuguang.lumo.domain.model.GatewayConfig.validToken(apiKey)) {
            context.getString(R.string.gateway_request_blocked)
        }
        val pieces = if (gateway.enabled) buildList {
            var start = 0
            while (start < text.length) {
                var end = minOf(start + 800, text.length)
                if (end < text.length && Character.isHighSurrogate(text[end - 1])) end--
                add(text.substring(start, end))
                start = end
            }
        } else listOf(text)
        for (part in pieces) {
        currentCoroutineContext().ensureActive()
        check(settings.observeGateway().value == gateway) { context.getString(R.string.gateway_request_blocked) }
        val body = buildJsonObject {
            putJsonObject("user") { put("uid", "aidemo") }
            putJsonObject("req_params") {
                put("text", part)
                put("speaker", speaker)
                putJsonObject("audio_params") {
                    put("format", "pcm")
                    put("sample_rate", SAMPLE_RATE)
                }
            }
        }
        val requestBuilder = if (gateway.enabled) GatewaySpeechRequest.builder(gateway, "tts")
            else Request.Builder().url(ENDPOINT)
                .header("X-Api-Resource-Id", RESOURCE_ID)
                .header("X-Api-Request-Id", UUID.randomUUID().toString())
                .also { check(DoubaoSpeechHeaders.applyAuth(it, apiKey, appId, accessToken)) {
                    context.getString(R.string.need_speech_key_or_local)
                } }
        if (short) {
            requestBuilder.header("X-Lumo-Clip", "mp3")
            requestBuilder.header("X-Lumo-Transport", "clip-v1")
        }
        val request = requestBuilder
            .post(body.toString().toRequestBody(JSON))
            .build()
        val client = when {
            short -> shortSpeechHttp
            gateway.enabled -> speechGateway.speechHttp
            else -> http
        }
        val measured = if (short && com.yuguang.lumo.BuildConfig.DEBUG) {
            client.newBuilder().eventListener(object : okhttp3.EventListener() {
                override fun connectionAcquired(call: okhttp3.Call, connection: okhttp3.Connection) {
                    trace("connected_" + connection.protocol())
                }
                override fun requestBodyEnd(call: okhttp3.Call, byteCount: Long) {
                    trace("sent")
                }
                override fun secureConnectStart(call: okhttp3.Call) {
                    trace("tls")
                }
            }).build()
        } else client
        val call = measured.newCall(request)
        coroutineScope {
        val cancelling = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        val stale = launch(start = CoroutineStart.UNDISPATCHED) {
            settings.observeGateway().first { it != gateway }
            call.cancel()
        }
        try {
        trace("post")
        call.execute().use { response ->
            trace("headers")
            var saved = if (short) java.io.ByteArrayOutputStream() else null
            val payload = response.body ?: error(context.getString(R.string.tts_no_audio))
            if (!response.isSuccessful) {
                val detail = if (gateway.enabled) "HTTP ${response.code}" else
                    payload.string().lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
                error(context.getString(R.string.tts_failed_detail, detail.ifBlank { "HTTP ${response.code}" }))
            }
            val compact = short && response.header("X-Lumo-Clip") == "mp3"
            val encoded = if (compact) java.io.ByteArrayOutputStream() else null
            val source = payload.source()
            var finished = false
            if (encoded != null && response.header("X-Lumo-Transport") == "clip-v1") {
                val size = payload.contentLength()
                check(size in 1L..LastSpeechClip.MAX_BYTES.toLong() && payload.contentType()?.toString() == "audio/mpeg") {
                    context.getString(R.string.response_incomplete)
                }
                if (com.yuguang.lumo.BuildConfig.DEBUG) {
                    response.header("X-Lumo-Upstream-Ms")?.toLongOrNull()?.let {
                        android.util.Log.d("LumoPcm", "relayMs=$it")
                    }
                }
                check(!source.exhausted()) { context.getString(R.string.tts_no_audio) }
                trace("first")
                encoded.write(source.readByteArray(size))
                finished = true
                check(source.exhausted()) { context.getString(R.string.response_incomplete) }
            } else {
                var heard = false
                while (!source.exhausted()) {
                    currentCoroutineContext().ensureActive()
                    check(speechGateway.isCurrent(gateway)) { context.getString(R.string.gateway_request_blocked) }
                    val line = source.readUtf8Line() ?: break
                    check(speechGateway.isCurrent(gateway)) { context.getString(R.string.gateway_request_blocked) }
                    if (line.isBlank()) continue
                    val obj = runCatching { json.parseToJsonElement(line.removePrefix("data:").trim()).jsonObject }.getOrNull() ?: continue
                    val code = obj["code"]?.jsonPrimitive?.intOrNull ?: 0
                    if (code != 0 && code != SUCCESS) {
                        val message = obj["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        error(context.getString(R.string.tts_failed_detail, message.ifBlank { code.toString() }))
                    }
                    if (code == SUCCESS) finished = true
                    val audio = obj["data"]?.jsonPrimitive?.contentOrNull
                    if (!audio.isNullOrBlank()) {
                        val pcm = Base64.decode(audio, Base64.DEFAULT)
                        if (pcm.isNotEmpty()) {
                            if (!heard) trace("first")
                            if (encoded != null) {
                                check(pcm.size <= LastSpeechClip.MAX_BYTES - encoded.size()) {
                                    context.getString(R.string.response_incomplete)
                                }
                                encoded.write(pcm)
                                heard = true
                                continue
                            }
                            saved?.let { if (pcm.size <= LastSpeechClip.MAX_BYTES - it.size()) it.write(pcm) else saved = null }
                            onPcm(pcm)
                            heard = true
                        }
                    }
                }
                if (!heard) error(context.getString(R.string.tts_no_audio))
                if (gateway.enabled && !finished) error(context.getString(R.string.response_incomplete))
            }
            trace("complete")
            if (encoded != null) {
                val decoded = com.yuguang.lumo.data.audio.Mp3Decoder.decode(encoded.toByteArray())
                check(decoded != null && decoded.sampleRate == SAMPLE_RATE && decoded.bytes.isNotEmpty()) {
                    context.getString(R.string.tts_no_audio)
                }
                currentCoroutineContext().ensureActive()
                check(speechGateway.isCurrent(gateway)) { context.getString(R.string.gateway_request_blocked) }
                trace("decoded")
                if (com.yuguang.lumo.BuildConfig.DEBUG) android.util.Log.d("LumoPcm", "encodedBytes="+encoded.size())
                onPcm(decoded.bytes)
                saved = null
                if (speechGateway.isCurrent(gateway)) {
                    replay.store(gateway.revision, speaker, text, decoded.bytes, System.nanoTime())
                }
            }
            currentCoroutineContext().ensureActive()
            if (finished && speechGateway.isCurrent(gateway)) saved?.let {
                replay.store(gateway.revision, speaker, text, it.toByteArray(), System.nanoTime())
            }
        }
        } catch (timeout: java.net.SocketTimeoutException) {
            if (!short) throw timeout
            throw java.io.IOException(context.getString(R.string.short_speech_timeout), timeout)
        } finally { stale.cancel(); cancelling.cancel() }
        }
        }
    }

    private companion object {
        const val ENDPOINT = "https://openspeech.bytedance.com/api/v3/tts/unidirectional"
        const val RESOURCE_ID = "seed-tts-2.0"
        const val SAMPLE_RATE = 24_000
        const val SUCCESS = 20_000_000
        val JSON = "application/json".toMediaType()
    }
}
