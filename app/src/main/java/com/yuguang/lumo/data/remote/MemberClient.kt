package com.yuguang.lumo.data.remote

import android.content.SharedPreferences
import androidx.core.content.edit
import com.yuguang.lumo.domain.SettingsRepository
import com.yuguang.lumo.domain.model.GatewayConfig
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

@Serializable
data class StudyCard(val source: String, val target: String, val lang: String, val id: Long = 0)

@Serializable
data class Membership(
    val name: String,
    val expires: Long,
    val plus: Boolean,
    val playId: String,
    val billingEnabled: Boolean,
    val exempt: Boolean,
    val state: String,
)

class MemberError(val status: Int) : IOException("Account request failed")

@Singleton
class MemberClient @Inject constructor(
    private val settings: SettingsRepository,
    private val prefs: SharedPreferences,
    http: OkHttpClient,
    private val json: Json,
) {
    @Serializable private class Access(val exempt: Boolean)
    @Serializable private class SignedIn(val session: String, val name: String)
    @Serializable private class Cards(val cards: List<StudyCard>)

    /** Session switches can keep the same device credential. This process-local stamp contains no identity. */
    private val sessionChanges = MutableStateFlow(0L)
    val sessionRevision: StateFlow<Long> = sessionChanges.asStateFlow()

    private val client = http.newBuilder()
        .followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(16, TimeUnit.SECONDS).build()

    // Device sessions are scoped to the exact configured HTTPS origin and device token.
    private fun key(config: GatewayConfig): String {
        val bytes = (config.origin + "\u0000" + config.token).toByteArray()
        val id = MessageDigest.getInstance("SHA-256").digest(bytes)
        return "member_session_" + android.util.Base64.encodeToString(id, android.util.Base64.NO_WRAP)
    }

    fun signedIn(config: GatewayConfig) = config.enabled && config.ready && prefs.contains(key(config))
    fun accountOrigin(config: GatewayConfig) = GatewayConfig.normalizedOrigin(
        if (config.enabled) config.origin else com.yuguang.lumo.BuildConfig.ACCOUNT_ORIGIN,
    )

    suspend fun exempt(config: GatewayConfig) = json.decodeFromString<Access>(request(config, "access")).exempt

    suspend fun forget(config: GatewayConfig) {
        val session = prefs.getString(key(config), null)
        if (session != null && config.token == "lumo_" + session && config == settings.observeGateway().value) {
            // Only remove the automatically provisioned session. Private device credentials survive logout.
            val previous = GatewayConfig(
                origin = prefs.getString("account_previous_origin", "").orEmpty(),
                token = prefs.getString("account_previous_token", "").orEmpty(),
                speechEnabled = prefs.getBoolean("account_previous_speech", false),
            )
            settings.saveGateway(previous)
        }
        prefs.edit { remove(key(config)) }
        if (session != null) sessionChanges.update { it + 1 }
    }

    private suspend fun request(
        config: GatewayConfig, op: String, body: JsonObject = buildJsonObject {},
    ): String = withContext(Dispatchers.IO) {
        val origin = accountOrigin(config)
        check(origin != null && settings.observeGateway().value == config)
        check(if (config.enabled) config.ready else op == "register" || op == "login")
        val builder = Request.Builder().url("$origin/providers/account/v1/$op")
            .tag(AccountRoute::class.java, AccountRoute(config, op))
            .apply { if (config.enabled) header("Authorization", "Bearer ${config.token}") }
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        if (op in AccountRoute.authenticated) {
            builder.header("X-Lumo-Session", prefs.getString(key(config), null) ?: throw MemberError(401))
        }
        val result = client.newCall(builder.build()).useCancellable { response ->
            if (!response.isSuccessful) throw MemberError(response.code)
            val source = response.body?.source() ?: throw MemberError(502)
            if (source.request(2_097_153)) throw MemberError(502)
            source.readUtf8()
        }
        currentCoroutineContext().ensureActive()
        check(settings.observeGateway().value == config)
        result
    }

    suspend fun signIn(config: GatewayConfig, name: String, password: String, create: Boolean) {
        val response = request(config, if (create) "register" else "login", buildJsonObject {
            put("name", name.trim())
            put("password", password)
        })
        val auth = json.decodeFromString<SignedIn>(response)
        check(auth.session.matches(Regex("[a-zA-Z0-9_-]{43}")))
        check(settings.observeGateway().value == config)
        val effective = if (config.enabled) config else GatewayConfig(
            enabled = true, origin = requireNotNull(accountOrigin(config)), token = "lumo_" + auth.session,
        )
        val sessionKey = key(effective)
        val changed = prefs.getString(sessionKey, null) != auth.session
        prefs.edit {
            if (!config.enabled) {
                putString("account_previous_origin", config.origin)
                putString("account_previous_token", config.token)
                putBoolean("account_previous_speech", config.speechEnabled)
            }
            putString(sessionKey, auth.session)
        }
        if (changed) sessionChanges.update { it + 1 }
        if (!config.enabled) settings.saveGateway(effective)
    }

    suspend fun deleteAccount(config: GatewayConfig, password: String) {
        request(config, "delete-account", buildJsonObject { put("password", password) })
        forget(config)
    }

    suspend fun logout(config: GatewayConfig) {
        try { request(config, "logout") } finally { forget(config) }
    }

    suspend fun status(config: GatewayConfig): Membership =
        json.decodeFromString(request(config, "me"))

    suspend fun verify(config: GatewayConfig, token: String): Membership =
        json.decodeFromString(request(config, "verify", buildJsonObject { put("purchaseToken", token) }))

    suspend fun cards(config: GatewayConfig, card: StudyCard? = null, removeId: Long? = null): List<StudyCard> {
        val route = when {
            card != null -> "save"
            removeId != null -> "remove"
            else -> "cards"
        }
        val body = buildJsonObject {
            if (card != null) put("card", buildJsonObject {
                put("source", card.source)
                put("target", card.target)
                put("lang", card.lang)
            })
            if (removeId != null) put("id", removeId)
        }
        return json.decodeFromString<Cards>(request(config, route, body)).cards
    }
}
