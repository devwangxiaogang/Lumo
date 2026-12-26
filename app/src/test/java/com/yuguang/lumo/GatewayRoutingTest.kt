package com.yuguang.lumo

import com.yuguang.lumo.data.remote.AccountRoute
import com.yuguang.lumo.data.remote.EndpointUrls
import com.yuguang.lumo.data.remote.GatewayExternalRequest
import com.yuguang.lumo.data.remote.GatewayNetworkGuard
import com.yuguang.lumo.data.remote.GatewayRequestPolicy
import com.yuguang.lumo.domain.model.GatewayConfig
import com.yuguang.lumo.domain.model.ProviderConfig
import com.yuguang.lumo.domain.model.ProviderId
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

class GatewayRoutingTest {
    private val token = "lumo_" + "a".repeat(43)
    private val active = GatewayConfig(true, "https://vps.example:8443", token)
    private val direct = GatewayConfig()
    private val body = "{}".toRequestBody("application/json".toMediaType())

    @Test fun validatesOnlyHttpsOriginAndDeviceToken() {
        assertEquals("https://vps.example:8443", GatewayConfig.normalizedOrigin("https://vps.example:8443/"))
        listOf("http://vps.example", "https://u:p@vps.example", "https://vps.example/api",
            "https://vps.example/?key=s", "https://vps.example/#a", "https://vps.example/../",
            "https://vps.example/./", "https://vps.example\\evil").forEach {
            assertNull(it, GatewayConfig.normalizedOrigin(it))
        }
        assertFalse(GatewayConfig.validToken("real-provider-key"))
        assertFalse(active.copy(token = "$token ").ready)
        assertTrue(active.ready)
        assertFalse(active.toString().contains(token))
    }

    @Test fun gatewayOverlayNeverReusesOldProviderCredentials() {
        ProviderId.entries.forEach { provider ->
            val stored = ProviderConfig(provider, "real-key", "https://old.example", "my-model",
                "real-speech", "app", "real-access-token")
            val routed = active.effective(stored)
            assertEquals("my-model", routed.model)
            assertEquals("https://vps.example:8443/providers/${provider.name.lowercase()}/v1", routed.baseUrl)
            assertEquals(token, routed.apiKey)
            assertEquals("", routed.speechApiKey)
            assertEquals("", routed.speechAccessToken)
            assertEquals("", routed.speechAppId)
            assertEquals(stored, direct.effective(stored))
        }
    }

    @Test fun managedSpeechOptInUsesOnlyDeviceTokenAndFixedRoutes() {
        val cfg = active.copy(speechEnabled = true)
        val directVoice = ProviderConfig(ProviderId.DOUBAO, "paid-key", "https://ark.example", "model",
            "old-speech-key", "old-app", "old-access")
        assertEquals("", active.effective(directVoice).speechApiKey)
        assertEquals(token, cfg.effective(directVoice).speechApiKey)
        assertEquals("", cfg.effective(directVoice).speechAppId)
        assertEquals("", cfg.effective(directVoice).speechAccessToken)
        for (cap in listOf("tts","asr","ast","realtime","status")) {
            val builder = com.yuguang.lumo.data.remote.GatewaySpeechRequest.builder(cfg, cap)
            if (cap == "tts") builder.post(body)
            val request = builder.build()
            assertTrue(GatewayRequestPolicy.allows(cfg, request))
            assertEquals("/providers/speech/v1/$cap", request.url.encodedPath)
            assertEquals("Bearer $token", request.header("Authorization"))
            assertFalse(request.headers.names().any { it.startsWith("X-Api-", ignoreCase = true) })
            assertFalse(GatewayRequestPolicy.allows(cfg.copy(revision = cfg.revision + 1), request))
            assertFalse(GatewayRequestPolicy.allows(cfg, request.newBuilder()
                .header("X-Api-Key", "not-a-gateway-credential").build()))
            assertFalse(GatewayRequestPolicy.allows(direct, request))
            if (cap != "status") assertFalse(GatewayRequestPolicy.allows(active, request))
        }
        val asr = com.yuguang.lumo.data.remote.GatewaySpeechRequest.builder(cfg,"asr").build()
        assertFalse(GatewayRequestPolicy.allows(cfg, asr.newBuilder()
            .url("https://openspeech.bytedance.com/api/v3/sauc/bigmodel_nostream").build()))
        assertFalse(GatewayRequestPolicy.allows(cfg, asr.newBuilder()
            .url("https://vps.example:8443/providers/speech/v1/ast").build()))
        val rt = com.yuguang.lumo.data.remote.GatewaySpeechRequest.builder(cfg, "realtime").build()
        assertFalse(GatewayRequestPolicy.allows(cfg, rt.newBuilder().post(body).build()))
        assertFalse(GatewayRequestPolicy.allows(cfg, rt.newBuilder()
            .url("https://vps.example:8443/providers/speech/v1/realtime?token=bad").build()))
        assertFalse(GatewayRequestPolicy.allows(cfg, rt.newBuilder().header("X-Api-Connect-Id", "vendor-id").build()))
        assertFalse(GatewayRequestPolicy.allows(cfg, rt.newBuilder().header("x-goog-api-key", token).build()))
    }

    @Test fun invalidGatewayDoesNotReturnDirectBaseUrl() {
        val stored = ProviderConfig(ProviderId.GEMINI, "real", "https://google.example", "")
        val routed = active.copy(origin = "http://unsafe.example").effective(stored)
        assertEquals("https://gateway-disabled.invalid/providers/gemini/v1", routed.baseUrl)
        assertEquals("", routed.apiKey)
        assertFalse(GatewayRequestPolicy.allows(active.copy(origin = ""), models(ProviderId.GEMINI)))
    }

    private fun models(provider: ProviderId): Request {
        val config = active.effective(ProviderConfig(provider, "", "", ""))
        return Request.Builder().url(EndpointUrls.models(config.baseUrl, provider))
            .header(if (provider == ProviderId.GEMINI) "x-goog-api-key" else "Authorization",
                if (provider == ProviderId.GEMINI) config.apiKey else "Bearer ${config.apiKey}")
            .build()
    }

    @Test fun authenticatesOnlyGatewayRoutesAndPreservesNativeGemini() {
        listOf(ProviderId.GEMINI, ProviderId.DOUBAO, ProviderId.DEEPSEEK, ProviderId.CUSTOM, ProviderId.OPENAI).forEach {
            assertTrue(GatewayRequestPolicy.allows(active, models(it)))
        }
        val geminiStream = models(ProviderId.GEMINI).newBuilder()
            .url("https://vps.example:8443/providers/gemini/v1/interactions?alt=sse").post(body).build()
        assertTrue(GatewayRequestPolicy.allows(active, geminiStream))
        assertTrue(GatewayRequestPolicy.allows(active, geminiStream.newBuilder()
            .url("https://vps.example:8443/providers/gemini/v1/interactions").build()))
        val image = models(ProviderId.DOUBAO).newBuilder()
            .url("https://vps.example:8443/providers/doubao/v1/images/generations").post(body).build()
        assertTrue(GatewayRequestPolicy.allows(active, image))
        assertTrue(GatewayRequestPolicy.allows(active, image.newBuilder()
            .url("https://vps.example:8443/providers/doubao/v1/responses").build()))
        assertTrue(GatewayRequestPolicy.allows(active, models(ProviderId.FREE)))
        val free = models(ProviderId.FREE).newBuilder().url("https://vps.example:8443/providers/free/v1/chat/completions").post(body).build()
        assertTrue(GatewayRequestPolicy.allows(active, free))
        assertFalse(GatewayRequestPolicy.allows(active, free.newBuilder().url("https://ai-gateway.kilo.ai/api/v1/chat/completions").build()))
        assertFalse(GatewayRequestPolicy.allows(active, free.newBuilder().url("https://vps.example:8443/providers/free/v1/responses").build()))
        assertFalse(GatewayRequestPolicy.allows(direct, geminiStream))
    }

    @Test fun openAiResponsesEndpointUsesOfficialOrManagedRootExactly() {
        assertEquals("https://api.openai.com/v1/responses", EndpointUrls.openAiResponses(""))
        assertEquals("https://api.openai.com/v1/responses", EndpointUrls.openAiResponses("https://api.openai.com/v1/models"))
        val gateway = active.effective(ProviderConfig(ProviderId.OPENAI, "real", "https://old.example", "gpt-6-luna"))
        assertEquals(token, gateway.apiKey)
        val response = models(ProviderId.OPENAI).newBuilder().url(EndpointUrls.openAiResponses(gateway.baseUrl)).post(body).build()
        assertEquals("https://vps.example:8443/providers/openai/v1/responses", response.url.toString())
        assertTrue(GatewayRequestPolicy.allows(active, response))
        assertFalse(GatewayRequestPolicy.allows(active, response.newBuilder().header("Authorization", "Bearer real-provider-key").build()))
        assertFalse(GatewayRequestPolicy.allows(active, response.newBuilder().url("https://api.openai.com/v1/responses").build()))
        val official = response.newBuilder().url(EndpointUrls.openAiResponses(""))
            .header("Authorization", "Bearer sk-synthetic-fixture").build()
        assertTrue(GatewayRequestPolicy.allows(direct, official))
        assertFalse(GatewayRequestPolicy.allows(direct, response))
    }

    @Test fun rejectsWrongHostsRoutesCredentialsMethodsAndQuery() {
        val req = models(ProviderId.GEMINI)
        listOf("https://other.example/providers/gemini/v1/models",
            "https://vps.example/providers/gemini/v1/models",
            "https://vps.example:8443/admin/models",
            "https://vps.example:8443/providers/gemini/v1/models?key=real",
            "https://vps.example:8443/providers/gemini/v1/models%2Fother",
            "https://vps.example:8443/providers/free/v1/models").forEach { url ->
            assertFalse(url, GatewayRequestPolicy.allows(active, req.newBuilder().url(url).build()))
        }
        assertFalse(GatewayRequestPolicy.allows(active, req.newBuilder().header("x-goog-api-key", "real").build()))
        assertFalse(GatewayRequestPolicy.allows(active, req.newBuilder().header("Authorization", "Bearer $token").build()))
        assertFalse(GatewayRequestPolicy.allows(active, req.newBuilder().addHeader("x-goog-api-key", token).build()))
        assertFalse(GatewayRequestPolicy.allows(active, req.newBuilder().post(body).build()))
        assertFalse(GatewayRequestPolicy.allows(active, req.newBuilder().removeHeader("x-goog-api-key")
            .url("https://openspeech.bytedance.com/api/v3/sauc/bigmodel_nostream").build()))
    }

    @Test fun grantsExplicitIndependentRequestsButNeverLeaksGatewayToken() {
        val image = Request.Builder().url("https://cdn.example/signed-media?sig=other")
            .tag(GatewayExternalRequest::class.java, GatewayExternalRequest.IMAGE_DOWNLOAD).build()
        assertTrue(GatewayRequestPolicy.allows(active, image))
        assertFalse(GatewayRequestPolicy.allows(active, image.newBuilder().header("Authorization", "Bearer $token").build()))
        assertFalse(GatewayRequestPolicy.allows(active, image.newBuilder().url("https://cdn.example/?t=$token").build()))
        assertFalse(GatewayRequestPolicy.allows(active, image.newBuilder().url("http://cdn.example/").build()))
        val mcp = Request.Builder().url("https://mcp.example/rpc")
            .tag(GatewayExternalRequest::class.java, GatewayExternalRequest.MCP)
            .header("Authorization", "Bearer own-mcp-key").post(body).build()
        assertTrue(GatewayRequestPolicy.allows(active, mcp))
        assertFalse(GatewayRequestPolicy.allows(active, mcp.newBuilder().header("x-goog-api-key", token).build()))
        assertTrue(GatewayRequestPolicy.allows(direct, mcp))
    }

    @Test fun guardRejectsCrossHostRedirectBeforeOkHttpCanReplayGeminiHeader() {
        val req = models(ProviderId.GEMINI)
        val guard = GatewayNetworkGuard({ active }, "blocked", "redirected")
        val chain = FakeChain(req, 302)
        val failure = runCatching { guard.intercept(chain) }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals("redirected", failure?.message)
        assertEquals(1, chain.calls)
        val stale = FakeChain(req, 200)
        val disabled = GatewayNetworkGuard({ direct }, "blocked", "redirected")
        assertTrue(runCatching { disabled.intercept(stale) }.exceptionOrNull() is IOException)
        assertEquals(0, stale.calls)
    }

    private class FakeChain(private val req: Request, private val status: Int) : Interceptor.Chain {
        var calls = 0
        override fun request(): Request = req
        override fun proceed(request: Request): Response {
            calls++
            return Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(status).message("fixture").header("Location", "https://other.example/")
                .body("".toResponseBody()).build()
        }
        override fun connection(): Connection? = null
        override fun call(): Call = error("not used")
        override fun connectTimeoutMillis() = 1
        override fun readTimeoutMillis() = 1
        override fun writeTimeoutMillis() = 1
        override fun withConnectTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
        override fun withReadTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
        override fun withWriteTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
    }

    @Test fun playReceiptsCannotLeaveTheActiveAccountRoute() {
        val url = "https://vps.example:8443/providers/account/v1/verify"
        val request = Request.Builder().url(url).post(body)
            .tag(AccountRoute::class.java, AccountRoute(active, "verify"))
            .header("Authorization", "Bearer $token")
            .header("X-Lumo-Session", "a".repeat(43))
            .build()
        assertTrue(GatewayRequestPolicy.allows(active, request))
        assertFalse(GatewayRequestPolicy.allows(active, request.newBuilder().removeHeader("X-Lumo-Session").build()))
        assertFalse(GatewayRequestPolicy.allows(active.copy(revision = 2L), request))
        assertFalse(GatewayRequestPolicy.allows(direct, request))
        assertFalse(GatewayRequestPolicy.allows(active, request.newBuilder().url("$url?next=external").build()))
        assertFalse(GatewayRequestPolicy.allows(active, request.newBuilder().url("https://other.example/providers/account/v1/verify").build()))
    }
}
