package com.yuguang.lumo.data.remote

import com.yuguang.lumo.domain.model.GatewayConfig
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/** Non-inference requests are deliberately tagged; never attach a gateway token to these. */
enum class GatewayExternalRequest { MCP, TOOL_FETCH, IMAGE_DOWNLOAD }

internal class AccountRoute(val gateway: GatewayConfig, val operation: String) {
    companion object {
        val unauthenticated = setOf("register", "login", "access")
        val authenticated = setOf("me", "logout", "delete-account", "verify", "cards", "save", "remove")
    }
}

object GatewayRequestPolicy {
    fun allows(config: GatewayConfig, request: Request): Boolean {
        val gatewayCredential = request.headers.values("Authorization").any {
            GatewayConfig.validToken(it.removePrefix("Bearer "))
        } || request.headers.values("x-goog-api-key").any { GatewayConfig.validToken(it) }
        val account = request.tag(AccountRoute::class.java)
        if (account != null || request.header("X-Lumo-Session") != null) {
            if (account == null || account.gateway != config) return false
            if (!config.enabled) {
                val origin = GatewayConfig.normalizedOrigin(com.yuguang.lumo.BuildConfig.ACCOUNT_ORIGIN) ?: return false
                return account.operation in setOf("register", "login") && request.method == "POST" &&
                    request.url.toString() == "$origin/providers/account/v1/${account.operation}" &&
                    request.header("Authorization") == null && request.header("X-Lumo-Session") == null &&
                    request.header("x-goog-api-key") == null && request.tag(GatewayExternalRequest::class.java) == null
            }
            if (!config.ready) return false
            val expected = GatewayConfig.normalizedOrigin(config.origin) ?: return false
            val op = account.operation
            if (request.method != "POST" || request.url.toString() != "$expected/providers/account/v1/$op" ||
                request.headers.values("Authorization") != listOf("Bearer ${config.token}") ||
                request.header("x-goog-api-key") != null || request.tag(GatewayExternalRequest::class.java) != null
            ) return false
            val sessions = request.headers.values("X-Lumo-Session")
            return when (op) {
                in AccountRoute.unauthenticated -> sessions.isEmpty()
                in AccountRoute.authenticated -> sessions.size == 1 && sessions.first().matches(Regex("[A-Za-z0-9_-]{43}"))
                else -> false
            }
        }
        // Old in-flight work must not use/redirect a gateway token after mode is disabled.
        if (!config.enabled) return !gatewayCredential && request.tag(GatewaySpeechRoute::class.java) == null
        val external = request.tag(GatewayExternalRequest::class.java)
        val token = config.token
        if (external != null) {
            // Keep independently authorized MCP/tool traffic and presigned generated media downloads functional.
            // These must never receive gateway credentials.
            if (gatewayCredential || (token.isNotEmpty() && (
                request.headers.any { (_, value) -> value.contains(token) } ||
                    request.url.toString().contains(token) ||
                    request.url.pathSegments.any { it.contains(token) } ||
                    request.url.queryParameterNames.any { name ->
                        name.contains(token) || request.url.queryParameterValues(name).any { it?.contains(token) == true }
                    }
                ))) return false
            if (external == GatewayExternalRequest.IMAGE_DOWNLOAD) {
                return request.url.isHttps && request.method == "GET" &&
                    request.header("Authorization") == null && request.header("x-goog-api-key") == null
            }
            return true
        }
        if (!config.ready) return false
        val origin = GatewayConfig.normalizedOrigin(config.origin)?.toHttpUrlOrNull() ?: return false
        val url = request.url
        if (!url.isHttps || url.host != origin.host || url.port != origin.port ||
            url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null
        ) return false
        val segments = url.encodedPathSegments
        if (segments.size < 4 || segments[0] != "providers" || segments[2] != "v1") return false
        val provider = segments[1]
        val endpoint = segments.drop(3).joinToString("/")
        if (provider == "speech") {
            val route = request.tag(GatewaySpeechRoute::class.java)
            if (route == null || route.gateway != config || route.capability != endpoint) return false
            if (url.query != null || request.headers.values("Authorization") != listOf("Bearer $token") ||
                request.headers.values("x-goog-api-key").isNotEmpty() ||
                request.headers.any { (name, _) -> name.startsWith("X-Api-", ignoreCase = true) }
            ) return false
            return when (endpoint) {
                "status" -> request.method == "GET"
                "tts" -> config.speechReady && request.method == "POST"
                "asr", "ast", "realtime" -> config.speechReady && request.method == "GET"
                else -> false
            }
        }
        val methods = when (provider) {
            "gemini" -> setOf("interactions")
            "deepseek", "custom", "free" -> setOf("chat/completions")
            "openai" -> setOf("chat/completions", "responses")
            "doubao" -> setOf("chat/completions", "images/generations", "responses")
            else -> return false
        }
        if (endpoint == "models") {
            if (request.method != "GET" || url.query != null) return false
        } else if (request.method != "POST" || endpoint !in methods ||
            (url.query != null && !(provider == "gemini" && endpoint == "interactions" && url.encodedQuery == "alt=sse"))
        ) return false
        return if (provider == "gemini") {
            request.headers.values("x-goog-api-key") == listOf(token) &&
                request.headers.values("Authorization").isEmpty()
        } else {
            request.headers.values("Authorization") == listOf("Bearer $token") &&
                request.headers.values("x-goog-api-key").isEmpty()
        }
    }
}

/**
 * Installed both before connect and at the wire boundary. The latter also rejects a
 * redirect response before OkHttp can replay Gemini's custom authentication header.
 */
class GatewayNetworkGuard(
    private val currentConfig: () -> GatewayConfig,
    private val blockedMessage: String,
    private val redirectedMessage: String,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val config = currentConfig()
        val request = chain.request()
        if (!GatewayRequestPolicy.allows(config, request)) throw IOException(blockedMessage)
        val protectedRequest = config.enabled && request.tag(GatewayExternalRequest::class.java) == null
        val response = chain.proceed(request)
        if (protectedRequest && response.code in 300..399) {
            response.close()
            throw IOException(redirectedMessage)
        }
        return response
    }
}
