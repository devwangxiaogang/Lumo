package com.yuguang.lumo.data.remote

import android.content.Context
import com.yuguang.lumo.R
import com.yuguang.lumo.domain.SettingsRepository
import com.yuguang.lumo.domain.model.GatewayConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import javax.inject.Inject
import javax.inject.Singleton

/** In-process route identity; never serialized or sent on the wire. */
internal data class GatewaySpeechRoute(val gateway: GatewayConfig, val capability: String)

/** Gateway tokens are never sent as vendor X-Api-Key; all routes are fixed. */
internal object GatewaySpeechRequest {
    fun builder(config: GatewayConfig, capability: String): Request.Builder {
        require(config.enabled && config.ready && (capability == "status" || config.speechReady))
        require(capability in setOf("status", "tts", "asr", "ast", "realtime"))
        val origin = requireNotNull(GatewayConfig.normalizedOrigin(config.origin))
        val root = if (capability in setOf("asr", "ast", "realtime")) origin.replaceFirst("https://", "wss://") else origin
        return Request.Builder().url("$root/providers/speech/v1/$capability")
            .tag(GatewaySpeechRoute::class.java, GatewaySpeechRoute(config, capability))
            .header("Authorization", "Bearer ${config.token}")
    }
}

enum class ManagedSpeechFeature { TTS, ASR, AST, REALTIME }

data class ManagedSpeechStatus(
    val tts: Boolean = false,
    val asr: Boolean = false,
    val ast: Boolean = false,
    val realtime: Boolean = false,
) {
    val any: Boolean get() = tts || asr || ast || realtime

    fun allows(feature: ManagedSpeechFeature): Boolean = when (feature) {
        ManagedSpeechFeature.TTS -> tts
        ManagedSpeechFeature.ASR -> asr
        ManagedSpeechFeature.AST -> ast
        ManagedSpeechFeature.REALTIME -> realtime
    }

    companion object {
        fun parse(raw: String, json: Json): ManagedSpeechStatus {
            val obj = json.parseToJsonElement(raw).jsonObject
            // Absent fields from older gateway releases and non-Boolean values are false.
            fun enabled(key: String) = (obj[key] as? JsonPrimitive)?.let {
                !it.isString && it.booleanOrNull == true
            } == true
            return ManagedSpeechStatus(enabled("tts"), enabled("asr"), enabled("ast"), enabled("realtime"))
        }
    }
}

/** A verified capability belongs to exactly one gateway configuration and process generation. */
internal data class ManagedSpeechSnapshot(
    val gateway: GatewayConfig,
    val status: ManagedSpeechStatus,
    val checkedAtNanos: Long,
) {
    fun fresh(config: GatewayConfig, now: Long, ttl: Long): ManagedSpeechStatus? =
        current(config)?.takeIf { now - checkedAtNanos in 0..ttl }

    fun current(config: GatewayConfig): ManagedSpeechStatus? = status.takeIf { gateway == config && config.ready }
}

@Singleton
class GatewaySpeechClient @Inject constructor(
    @ApplicationContext private val context: Context,
    private val http: OkHttpClient,
    private val json: Json,
    private val settings: SettingsRepository,
) {
    internal val astTrace = SpeechConnectionTrace()
    internal val realtimeTrace = SpeechConnectionTrace()
    // Keep small speech calls off the model catalog's multiplexed connection.
    // Retain the shared client guards, TLS policy, proxy selector and dispatcher.
    internal val speechHttp by lazy {
        http.newBuilder().connectionPool(
            okhttp3.ConnectionPool(2, 15, java.util.concurrent.TimeUnit.SECONDS)
        )
            .protocols(listOf(okhttp3.Protocol.HTTP_2, okhttp3.Protocol.HTTP_1_1))
            .followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).build()
    }
    private val statusHttp by lazy {
        speechHttp.newBuilder().callTimeout(12, java.util.concurrent.TimeUnit.SECONDS).build()
    }
    private val warmStatusHttp by lazy {
        speechHttp.newBuilder().callTimeout(5, java.util.concurrent.TimeUnit.SECONDS).build()
    }
    private val lock = Mutex()
    internal val checking = MutableStateFlow(false)
    internal val failedRevision = MutableStateFlow<Long?>(null)
    private val snapshot = MutableStateFlow<ManagedSpeechSnapshot?>(null)

    val capabilities = combine(settings.observeGateway(), snapshot) { config, verified ->
        verified?.current(config)
    }

    fun isCurrent(config: GatewayConfig): Boolean = settings.observeGateway().value == config

    fun currentStatus(config: GatewayConfig): ManagedSpeechStatus? = snapshot.value?.current(config)

    /** Share one in-flight check with startup and foreground speech actions. */
    suspend fun recentStatus(
        config: GatewayConfig,
        ttlNanos: Long = CACHE_NANOS,
        backgroundWarm: Boolean = false,
    ): ManagedSpeechStatus = lock.withLock {
        check(config.speechReady && isCurrent(config)) { context.getString(R.string.gateway_speech_unavailable) }
        snapshot.value?.fresh(config, System.nanoTime(), ttlNanos) ?: fetchLocked(config, backgroundWarm)
    }

    /** Explicit settings refresh fetches authenticated status; no transcription/audio is uploaded. */
    suspend fun status(config: GatewayConfig): ManagedSpeechStatus = lock.withLock {
        fetchLocked(config, backgroundWarm = false)
    }

    /** A recent positive check can be reused for short-stage TTS chunks; server authorizes every call. */
    suspend fun verify(config: GatewayConfig, feature: ManagedSpeechFeature): ManagedSpeechStatus {
        check(config.speechReady && isCurrent(config)) { context.getString(R.string.gateway_speech_unavailable) }
        // Frequent streaming TTS chunks reuse the authorized snapshot longer; each actual
        // speech request is still independently authorized by the gateway.
        val ttl = if (feature == ManagedSpeechFeature.TTS) TTS_CACHE_NANOS else CACHE_NANOS
        // A background refresh must not queue playback behind a slow GET.
        // Use only an unexpired grant for this exact configuration. The server
        // still authorizes synthesis and explicit denials invalidate replay.
        val cached = if (feature == ManagedSpeechFeature.TTS && checking.value) {
            snapshot.value?.fresh(config, System.nanoTime(), ttl)?.takeIf { it.tts }
        } else null
        val status = cached ?: recentStatus(config, if (currentStatus(config)?.allows(feature) == false) CACHE_NANOS else ttl)
        check(isCurrent(config) && status.allows(feature)) { context.getString(R.string.gateway_speech_not_available) }
        return status
    }

    private suspend fun fetchLocked(config: GatewayConfig, backgroundWarm: Boolean): ManagedSpeechStatus = withContext(Dispatchers.IO) {
        check(config.enabled && config.ready && isCurrent(config)) { context.getString(R.string.gateway_request_blocked) }
        // The small status response serializes every speech startup behind this lock.
        // Bound the entire check, including connection setup, without limiting live streams.
        val client = if (backgroundWarm) warmStatusHttp else statusHttp
        val call = client.newCall(GatewaySpeechRequest.builder(config, "status").get().build())
        checking.value = true
        coroutineScope {
            val cancelCall = launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { call.cancel() }
            }
            val stale = launch(start = CoroutineStart.UNDISPATCHED) {
                settings.observeGateway().first { it != config }
                call.cancel()
            }
            try {
                val status = call.execute().use { res ->
                    check(res.isSuccessful) { "Speech gateway HTTP ${res.code}" }
                    val source = res.body?.source() ?: error("Missing speech gateway status")
                    check(!source.request(4097)) { "Speech gateway status too large" }
                    ManagedSpeechStatus.parse(source.readUtf8(), json)
                }
                check(isCurrent(config)) { context.getString(R.string.gateway_request_blocked) }
                snapshot.value = ManagedSpeechSnapshot(config, status, System.nanoTime())
                failedRevision.value = null
                status
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isCurrent(config)) {
                    snapshot.value = null
                    failedRevision.value = config.revision
                }
                throw error
            } finally {
                checking.value = false
                stale.cancel()
                cancelCall.cancel()
            }
        }
    }

    private companion object {
        const val CACHE_NANOS = 5_000_000_000L
        const val TTS_CACHE_NANOS = 90_000_000_000L
    }
}
