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
    private val officialKey = "sk-synthetic-fixture-not-an-api-key"
    private val json = Json { ignoreUnknownKeys = true }
    private fun fixture(provider: ProviderId, code: Int, body: String, official: Boolean = false): ModelCatalogClient {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals(if (official) "/v1/models" else "/providers/${provider.name.lowercase()}/v1/models", request.url.encodedPath)
            assertEquals(if (official) "api.openai.com" else "vps.example", request.url.host)
            if (provider == ProviderId.GEMINI) {
                assertEquals(token, request.header("x-goog-api-key"))
                assertNull(request.header("Authorization"))
            } else {
                assertEquals("Bearer ${if (official) officialKey else token}", request.header("Authorization"))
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

    @Test fun arkManagedCatalogPreservesEveryAuthorizedVersionAndPrivateAliases() = runBlocking {
        val body = """{"data":[
            {"id":"doubao-seed-2-0-lite-260101"},
            {"id":"doubao-seed-2-0-lite-260428"},
            {"id":"ep-private-vision","architecture":{"input_modalities":["text","image"],"output_modalities":["text"]}},
            {"id":"project-x-2027"},
            {"id":"private-live-chat"},
            {"id":"type-only-vector","type":"embedding","output_modalities":["text"]},
            {"id":"vector-index","output_modalities":["embedding"]},
            {"id":"speech-engine","output_modalities":["audio"]},
            {"id":"video-engine","output_modalities":["video"]},
            {"id":"doubao-seedream-4-0","output_modalities":["image"]}
        ]}"""
        val managed = fetch(ProviderId.DOUBAO, 200, body)
        assertEquals(setOf("doubao-seed-2-0-lite-260101","doubao-seed-2-0-lite-260428",
            "ep-private-vision","project-x-2027","private-live-chat","doubao-seedream-4-0"), managed.map { it.id }.toSet())
        assertTrue(managed.first { it.id == "ep-private-vision" }.vision)
        assertTrue(managed.first { it.id == "doubao-seedream-4-0" }.imageGen)
        val direct = fetch(ProviderId.DOUBAO, 200, body, strict = false)
        assertFalse(direct.any { it.id == "ep-private-vision" || it.id == "doubao-seed-2-0-lite-260101" })
    }

    @Test fun geminiManagedCatalogUsesRealMethodsNotCuratedModelNames() = runBlocking {
        val body = """{"models":[
            {"name":"models/gemini-2.5-flash","supportedGenerationMethods":["generateContent"]},
            {"name":"models/private-alias-77","supportedGenerationMethods":["createInteraction"],"inputModalities":["text","image"]},
            {"name":"models/odd-model"},
            {"name":"models/gemini-live-preview","supportedGenerationMethods":["bidiGenerateContent"]},
            {"name":"models/private-vector","supportedGenerationMethods":["embedContent","countTokens"]},
            {"name":"models/private-voice","supportedGenerationMethods":["generateContent"],"outputModalities":["audio"]},
            {"name":"models/imagen-4","supportedGenerationMethods":["predict"]},
            {"name":"models/gemini-nano-banana-3","supportedGenerationMethods":["generateContent"]}
        ]}"""
        val managed = fetch(ProviderId.GEMINI, 200, body)
        assertEquals(setOf("gemini-2.5-flash","private-alias-77","odd-model","gemini-nano-banana-3"),
            managed.map { it.id }.toSet())
        assertTrue(managed.first { it.id == "private-alias-77" }.vision)
        assertTrue(managed.first { it.id == "gemini-nano-banana-3" }.imageGen)
        assertFalse(managed.any { it.id == "gemini-helium" }) // not returned by server
        assertFalse(fetch(ProviderId.GEMINI, 200, body, strict = false).any { it.id == "private-alias-77" })
    }

    @Test fun openAiDirectAndGatewayCatalogKeepAuthorizedTextModelsOnly() = runBlocking {
        val body = """{"data":[
            {"id":"gpt-6-luna"},
            {"id":"gpt-6.3-astra"},
            {"id":"ft:gpt-4.1-mini:private-org"},
            {"id":"private-openai-model"},
            {"id":"gpt-image-2.6-flare"},
            {"id":"text-embedding-3-small"},
            {"id":"gpt-4o-realtime-preview"},
            {"id":"whisper-1"},
            {"id":"babbage-002"}
        ]}"""
        val expected = setOf("gpt-6-luna","gpt-6.3-astra","ft:gpt-4.1-mini:private-org","private-openai-model")
        assertEquals(expected, fetch(ProviderId.OPENAI, 200, body).map { it.id }.toSet())
        val direct = fixture(ProviderId.OPENAI, 200, body, official = true).fetch(
            ProviderId.OPENAI, officialKey, ProviderId.OPENAI.defaultBaseUrl,
        )
        assertEquals(expected, direct.map { it.id }.toSet())
        assertTrue(direct.first { it.id == "gpt-6-luna" }.vision)
        assertTrue(direct.first { it.id == "gpt-6-luna" }.reasoning)
        assertTrue(runCatching {
            fixture(ProviderId.OPENAI, 401, "{}", official = true).fetch(
                ProviderId.OPENAI, officialKey, ProviderId.OPENAI.defaultBaseUrl,
            )
        }.isFailure)
    }

    @Test fun freeCatalogIsOnlyServerAuthorizedAndNeverFallsBackToBuiltins() = runBlocking {
        val body = """{"data":[{"id":"fixture/new:free","architecture":{"input_modalities":["text","image"],"output_modalities":["text"]}}]}"""
        val managed = fetch(ProviderId.FREE, 200, body)
        assertEquals(listOf("fixture/new:free"), managed.map { it.id })
        assertTrue(managed.single().vision)
        assertTrue(fetch(ProviderId.FREE, 200, """{"data":[]}""").isEmpty())
        assertTrue(runCatching { fetch(ProviderId.FREE, 403, "{}") }.isFailure)
    }

    @Test fun customCatalogOnlyShowsAllowedServerModels() = runBlocking {
        val body = """{"data":[{"id":"allowed-model","name":"Allowed Model"}]}"""
        assertEquals(listOf("allowed-model"), fetch(ProviderId.CUSTOM, 200, body).map { it.id })
        assertTrue(fetch(ProviderId.DEEPSEEK, 200, """{"data":[]}""").isEmpty())
    }
}
