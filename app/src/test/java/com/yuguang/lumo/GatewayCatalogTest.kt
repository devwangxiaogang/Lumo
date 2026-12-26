package com.yuguang.lumo

import com.yuguang.lumo.data.remote.ModelCatalogClient
import com.yuguang.lumo.domain.model.ProviderId
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class GatewayCatalogTest {
    private val token = "lumo_" + "c".repeat(43)
    private val json = Json { ignoreUnknownKeys = true }
    private fun fixture(provider: ProviderId, code: Int, body: String): ModelCatalogClient {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("/providers/${provider.name.lowercase()}/v1/models", request.url.encodedPath)
            assertEquals("vps.example", request.url.host)
            if (provider == ProviderId.GEMINI) {
                assertEquals(token, request.header("x-goog-api-key"))
                assertNull(request.header("Authorization"))
            } else {
                assertEquals("Bearer $token", request.header("Authorization"))
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .message("fixture").code(code).body(body.toResponseBody()).build()
        }.build()
        return ModelCatalogClient(http, json)
    }
    private suspend fun fetch(provider: ProviderId, code: Int, body: String, strict: Boolean = true) =
        fixture(provider, code, body).fetch(provider, token,
            "https://vps.example/providers/${provider.name.lowercase()}/v1", strict)

    @Test fun unauthorizedCatalogIsNotAConnectionSuccess() = runBlocking {
        listOf(ProviderId.GEMINI, ProviderId.DEEPSEEK, ProviderId.CUSTOM).forEach {
            assertTrue(runCatching { fetch(it, 401, "{}") }.isFailure)
            assertTrue(runCatching { fetch(it, 200, "{}") }.isFailure)
        }
        assertFalse(fetch(ProviderId.GEMINI, 401, "{}", strict = false).isEmpty())
    }

    @Test fun geminiCatalogDoesNotMergeUnauthorizedBuiltins() = runBlocking {
        val body = """{"models":[{"name":"models/gemini-helium"}]}"""
        assertEquals(listOf("gemini-helium"), fetch(ProviderId.GEMINI, 200, body).map { it.id })
        assertTrue(fetch(ProviderId.GEMINI, 200, """{"models":[]}""").isEmpty())
    }

    @Test fun customCatalogOnlyShowsAllowedServerModels() = runBlocking {
        val body = """{"data":[{"id":"allowed-model","name":"Allowed Model"}]}"""
        assertEquals(listOf("allowed-model"), fetch(ProviderId.CUSTOM, 200, body).map { it.id })
        assertTrue(fetch(ProviderId.DEEPSEEK, 200, """{"data":[]}""").isEmpty())
    }
}
