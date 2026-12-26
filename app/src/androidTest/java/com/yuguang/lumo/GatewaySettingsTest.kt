package com.yuguang.lumo

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.yuguang.lumo.data.SettingsRepositoryImpl
import com.yuguang.lumo.data.SpeechRouter
import com.yuguang.lumo.data.prefs.InMemorySharedPreferences
import com.yuguang.lumo.domain.model.GatewayConfig
import com.yuguang.lumo.domain.model.ProviderConfig
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.SpeechPreferences
import com.yuguang.lumo.domain.model.SpeechTier
import com.yuguang.lumo.domain.model.TtsEngine
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import okhttp3.ResponseBody.Companion.toResponseBody

@RunWith(AndroidJUnit4::class)
class GatewaySettingsTest {
    private val token = "lumo_" + "b".repeat(43)
    private val prefs = InMemorySharedPreferences()
    private val repo = SettingsRepositoryImpl(prefs)

    @Test fun sharedSettingsSummariesReflectSavedValuesWithoutRecreatingRepository() = runBlocking {
        val savedProviders = repo.observeDirectAll()
        val memory = repo.observeMemoryEnabled()
        val autoTitle = repo.observeAutoTitleEnabled()
        val rag = repo.observeRagEnabled()
        val provider = ProviderId.DEEPSEEK
        assertTrue(savedProviders.value.getValue(provider).apiKey.isEmpty())
        repo.save(savedProviders.value.getValue(provider).copy(apiKey = " synthetic-key ", model = "model-a"))
        assertEquals("synthetic-key", savedProviders.value.getValue(provider).apiKey)
        assertEquals("model-a", savedProviders.value.getValue(provider).model)
        repo.editSpeech { it.copy(engine = TtsEngine.LOCAL) }
        assertEquals(TtsEngine.LOCAL, repo.observeSpeech().first().engine)
        repo.setMemoryEnabled(true)
        repo.setAutoTitleEnabled(false)
        repo.setRagEnabled(true)
        assertTrue(memory.value)
        assertFalse(autoTitle.value)
        assertTrue(rag.value)
        repo.saveGateway(GatewayConfig(true, "https://192.0.2.1:9443", token))
        assertTrue(repo.observeGateway().value.ready)
        assertEquals(token, repo.get(provider).apiKey)
        assertEquals("synthetic-key", savedProviders.value.getValue(provider).apiKey)
        repo.clearDirectCredentials()
        assertTrue(savedProviders.value.getValue(provider).apiKey.isEmpty())
        val reopened = SettingsRepositoryImpl(prefs)
        assertTrue(reopened.observeGateway().value.ready)
        assertTrue(reopened.observeMemoryEnabled().value)
        assertFalse(reopened.observeAutoTitleEnabled().value)
        assertTrue(reopened.observeRagEnabled().value)
    }

    @Test fun migrationKeepsDirectSettingsIsolatedUntilExplicitRemoval() = runBlocking {
        val provider = ProviderId.DOUBAO
        val direct = ProviderConfig(provider, "real-ark", "https://real.example/v3", "model-a",
            "real-speech", "app", "real-access")
        repo.save(direct)
        repo.saveGateway(GatewayConfig(true, "https://vps.example", token))
        assertEquals(token, repo.get(provider).apiKey)
        assertEquals("", repo.get(provider).speechApiKey)
        assertEquals(direct, repo.getDirect(provider))
        repo.save(repo.get(provider).copy(model = "model-b"))
        assertEquals("real-ark", repo.getDirect(provider).apiKey)
        assertEquals("model-b", repo.getDirect(provider).model)
        val reopened = SettingsRepositoryImpl(prefs)
        assertTrue(reopened.observeGateway().value.enabled)
        assertEquals(token, reopened.get(provider).apiKey)
        reopened.clearDirectCredentials()
        assertTrue(reopened.getDirect(provider).apiKey.isEmpty())
        assertTrue(reopened.getDirect(provider).speechAccessToken.isEmpty())
        assertEquals(token, reopened.get(provider).apiKey)
        reopened.saveGateway(GatewayConfig())
        assertEquals("https://real.example/v3", reopened.get(provider).baseUrl)
        assertTrue(reopened.get(provider).apiKey.isEmpty())
    }

    @Test fun nonSecretMarkerRetainsGatewayIsolationWhenKeystoreCredentialsAreLost() = runBlocking {
        val marker = InMemorySharedPreferences()
        val current = SettingsRepositoryImpl(InMemorySharedPreferences(), marker)
        current.saveGateway(GatewayConfig(true, "https://vps.example", token))
        val lostCredentials = SettingsRepositoryImpl(InMemorySharedPreferences(), marker)
        assertTrue(lostCredentials.observeGateway().value.enabled)
        assertFalse(lostCredentials.observeGateway().value.ready)
        assertNotEquals(ProviderId.GEMINI.defaultBaseUrl, lostCredentials.get(ProviderId.GEMINI).baseUrl)
        assertTrue(lostCredentials.get(ProviderId.GEMINI).apiKey.isEmpty())
        lostCredentials.saveGateway(GatewayConfig())
        assertFalse(SettingsRepositoryImpl(InMemorySharedPreferences(), marker).observeGateway().value.enabled)
    }

    @Test fun officialOpenAiStoresItsOwnKeyAndLocksDirectOrigin() = runBlocking {
        val provider = ProviderId.OPENAI
        val direct = ProviderConfig(provider, "synthetic-openai-key", "https://wrong.example", provider.defaultModel)
        repo.save(direct)
        assertEquals("https://api.openai.com/v1", repo.get(provider).baseUrl)
        assertEquals("synthetic-openai-key", repo.get(provider).apiKey)
        assertTrue(repo.get(ProviderId.CUSTOM).apiKey.isEmpty())
        repo.saveGateway(GatewayConfig(true, "https://vps.example", token))
        assertEquals("https://vps.example/providers/openai/v1", repo.get(provider).baseUrl)
        assertEquals(token, repo.get(provider).apiKey)
        assertEquals("synthetic-openai-key", repo.getDirect(provider).apiKey)
        repo.saveGateway(GatewayConfig())
        assertEquals("https://api.openai.com/v1", repo.get(provider).baseUrl)
        assertEquals("synthetic-openai-key", repo.get(provider).apiKey)
    }

    @Test fun gatewayVisionSelectionUsesOnlyAuthorizedCatalogAndNeverPublicFree() = runBlocking {
        repo.saveGateway(GatewayConfig(true, "https://vps.example", token))
        val refreshed = mutableListOf<ProviderId>()
        val catalog = object : com.yuguang.lumo.domain.ModelCatalogRepository {
            override fun observe(provider: ProviderId): kotlinx.coroutines.flow.Flow<List<com.yuguang.lumo.domain.model.ModelChoice>> =
                kotlinx.coroutines.flow.flowOf(if (provider == ProviderId.OPENAI) listOf(
                    com.yuguang.lumo.domain.model.ModelChoice(provider, "private-vision", "Private vision", vision = true)
                ) else emptyList())
            override fun supportsVision(provider: ProviderId, modelId: String): Boolean = false
            override fun preferredImageGenModel(): String = ""
            override suspend fun refresh(provider: ProviderId): String? {
                refreshed.add(provider)
                return if (provider == ProviderId.OPENAI) null else "not configured"
            }
            override suspend fun refreshIfStale(provider: ProviderId, force: Boolean): String? = refresh(provider)
            override suspend fun refreshAll(): String? = null
        }
        val pick = com.yuguang.lumo.domain.selectGatewayVision(repo, catalog)
        assertEquals(ProviderId.OPENAI, pick?.first)
        assertEquals("private-vision", pick?.second)
        assertEquals(token, pick?.third?.apiKey)
        assertFalse(refreshed.contains(ProviderId.FREE))
        // An explicitly selected managed free model never falls back to a paid vision model.
        refreshed.clear()
        repo.rememberRecent(ProviderId.FREE, "fixture/text:free")
        assertNull(com.yuguang.lumo.domain.selectGatewayVision(repo, catalog))
        assertEquals(listOf(ProviderId.FREE), refreshed)
    }

    @Test fun managedSpeechIsExplicitAndRestoresOnlyConfiguredReading() = runBlocking {
        repo.saveSpeech(SpeechPreferences(tier = SpeechTier.FREE, engine = TtsEngine.DOUBAO))
        val active = GatewayConfig(true, "https://vps.example", token)
        repo.saveGateway(active)
        assertEquals(TtsEngine.LOCAL, repo.speech().engine)
        repo.saveGateway(active.copy(speechEnabled = true))
        assertEquals(TtsEngine.DOUBAO, repo.speech().engine)
        assertEquals(SpeechTier.PAID, repo.speech().tier)
        assertEquals(token, repo.get(ProviderId.DOUBAO).speechApiKey)
        assertEquals("",repo.get(ProviderId.GEMINI).speechApiKey)
        assertTrue(SettingsRepositoryImpl(prefs).observeGateway().value.speechEnabled)
        repo.editSpeech { it.copy(engine = TtsEngine.LOCAL) }
        assertEquals(TtsEngine.LOCAL, repo.speech().engine)
        repo.saveGateway(active)
        assertEquals("",repo.get(ProviderId.DOUBAO).speechApiKey)
        repo.saveGateway(GatewayConfig())
        assertEquals(SpeechTier.FREE, repo.speech().tier)
    }

    @Test fun speechStatusAndClientsRejectUnauthorizedAndStaleRoutesBeforeAnyAudio() = runBlocking {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        repo.saveGateway(GatewayConfig(true, "https://vps.example", token, speechEnabled = true))
        val current = repo.observeGateway().value
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val paths = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            val request = chain.request()
            paths.add(request.url.encodedPath)
            assertEquals("/providers/speech/v1/status", request.url.encodedPath)
            assertEquals("Bearer $token", request.header("Authorization"))
            assertFalse(request.headers.names().any { it.startsWith("X-Api-", ignoreCase = true) })
            okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200).message("fixture")
                .body("""{"tts":true,"asr":true,"ast":false,"realtime":false}""".toResponseBody())
                .build()
        }.build()
        val gateway = com.yuguang.lumo.data.remote.GatewaySpeechClient(context, http,
            kotlinx.serialization.json.Json, repo)
        assertTrue(gateway.status(current).tts)
        val ast = com.yuguang.lumo.data.remote.DoubaoAstClient(context, http, repo, gateway)
        val audio = kotlinx.coroutines.channels.Channel<ByteArray>(1)
        audio.close()
        assertTrue(runCatching {
            ast.interpret(token, "zh", "en", null, audio, expectedGateway = current) { error("unexpected audio event") }
        }.isFailure)
        val rt = com.yuguang.lumo.data.remote.DoubaoVoiceChatClient(context, http,
            kotlinx.serialization.json.Json, repo, gateway, this)
        assertTrue(runCatching {
            rt.connect(token, "", "", "fixture", "fixture", expectedGateway = current) {
                error("unexpected realtime event")
            }
        }.isFailure)
        assertTrue(paths.isNotEmpty() && paths.all { it == "/providers/speech/v1/status" })
        val statusCalls = calls.get() // Both native clients failed before dialing.
        repo.saveGateway(current.copy(origin = "https://different.example"))
        val tts = com.yuguang.lumo.data.remote.DoubaoTtsClient(context, http, kotlinx.serialization.json.Json, repo, gateway)
        assertTrue(runCatching {
            tts.synthesize(token, "fixture", "fixture", expectedGateway = current) { error("unexpected PCM") }
        }.isFailure)
        assertEquals(statusCalls, calls.get())
    }

    @Test fun gatewayRevisionInvalidatesOldSpeechEvenWhenCredentialsReappear() = runBlocking {
        val config = GatewayConfig(true, "https://vps.example", token, speechEnabled = true)
        repo.saveGateway(config)
        val first = repo.observeGateway().value
        repo.saveGateway(GatewayConfig())
        repo.saveGateway(config)
        val next = repo.observeGateway().value
        assertNotEquals(first, next)
        assertTrue(next.revision > first.revision)
        assertEquals(first.token, next.token)
        assertTrue(next.speechReady)
    }

    @Test fun gatewayOverridesFreeSpeechForTextTranslationAndDeviceReadingOnly() = runBlocking {
        repo.saveSpeech(SpeechPreferences(tier = SpeechTier.FREE, engine = TtsEngine.DOUBAO))
        repo.rememberRecent(ProviderId.FREE, ProviderId.FREE.defaultModel)
        repo.saveGateway(GatewayConfig(true, "https://vps.example", token))
        assertEquals(SpeechRouter.TtsRoute.LOCAL, SpeechRouter.tts(repo.speech()))
        assertEquals(SpeechRouter.TranslateRoute.DOUBAO_SEED, SpeechRouter.translate(repo.speech()))
        assertEquals("", repo.get(ProviderId.DOUBAO).speechApiKey)
        assertNotEquals(ProviderId.FREE, repo.startingModel().provider)
        repo.rememberRecent(ProviderId.FREE, "fixture/managed:free")
        assertEquals(ProviderId.FREE, repo.startingModel().provider)
        assertEquals("fixture/managed:free", repo.startingModel().model)
        assertEquals(token, repo.get(ProviderId.FREE).apiKey)
        repo.saveGateway(GatewayConfig())
        assertEquals(SpeechTier.FREE, repo.speech().tier)
        assertEquals(TtsEngine.DOUBAO, repo.speech().engine)
    }
}
