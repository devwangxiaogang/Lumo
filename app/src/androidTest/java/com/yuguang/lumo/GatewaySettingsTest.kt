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
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GatewaySettingsTest {
    private val token = "lumo_" + "b".repeat(43)
    private val prefs = InMemorySharedPreferences()
    private val repo = SettingsRepositoryImpl(prefs)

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

    @Test fun gatewayOverridesFreeSpeechForTextTranslationAndDeviceReadingOnly() = runBlocking {
        repo.saveSpeech(SpeechPreferences(tier = SpeechTier.FREE, engine = TtsEngine.DOUBAO))
        repo.rememberRecent(ProviderId.FREE, ProviderId.FREE.defaultModel)
        repo.saveGateway(GatewayConfig(true, "https://vps.example", token))
        assertEquals(SpeechRouter.TtsRoute.LOCAL, SpeechRouter.tts(repo.speech()))
        assertEquals(SpeechRouter.TranslateRoute.DOUBAO_SEED, SpeechRouter.translate(repo.speech()))
        assertEquals("", repo.get(ProviderId.DOUBAO).speechApiKey)
        assertNotEquals(ProviderId.FREE, repo.startingModel().provider)
        repo.saveGateway(GatewayConfig())
        assertEquals(SpeechTier.FREE, repo.speech().tier)
        assertEquals(TtsEngine.DOUBAO, repo.speech().engine)
    }
}
