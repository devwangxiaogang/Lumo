package com.yuguang.lumo.data.remote

import com.yuguang.lumo.domain.model.GatewayConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import javax.inject.Inject
import javax.inject.Singleton

/** Gateway tokens are never sent as vendor X-Api-Key; all routes are fixed. */
internal object GatewaySpeechRequest {
    fun builder(config: GatewayConfig, capability: String): Request.Builder {
        require(config.enabled && config.ready && (capability == "status" || config.speechReady))
        require(capability in setOf("status", "tts", "asr"))
        val origin = requireNotNull(GatewayConfig.normalizedOrigin(config.origin))
        val root = if (capability == "asr") origin.replaceFirst("https://", "wss://") else origin
        return Request.Builder().url("$root/providers/speech/v1/$capability")
            .header("Authorization", "Bearer ${config.token}")
    }
}

data class ManagedSpeechStatus(val tts: Boolean, val asr: Boolean)

@Singleton
class GatewaySpeechClient @Inject constructor(private val http: OkHttpClient, private val json: Json) {
    suspend fun status(config: GatewayConfig): ManagedSpeechStatus = withContext(Dispatchers.IO) {
        val client = http.newBuilder().followRedirects(false).followSslRedirects(false).build()
        client.newCall(GatewaySpeechRequest.builder(config, "status").get().build()).execute().use { res ->
            check(res.isSuccessful) { "Speech gateway HTTP ${res.code}" }
            val obj = json.parseToJsonElement(res.body?.string().orEmpty()).jsonObject
            ManagedSpeechStatus(obj["tts"]?.jsonPrimitive?.booleanOrNull == true,
                obj["asr"]?.jsonPrimitive?.booleanOrNull == true)
        }
    }
}
