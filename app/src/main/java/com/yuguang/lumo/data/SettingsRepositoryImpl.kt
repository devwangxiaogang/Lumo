package com.yuguang.lumo.data

import android.content.SharedPreferences
import com.yuguang.lumo.data.remote.EndpointUrls
import com.yuguang.lumo.domain.SettingsRepository
import com.yuguang.lumo.domain.model.GatewayConfig
import com.yuguang.lumo.domain.model.SpeechTier
import com.yuguang.lumo.domain.model.FreeTtsBackend
import com.yuguang.lumo.domain.model.ProviderConfig
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.SelectedModel
import com.yuguang.lumo.domain.model.SpeechPreferences
import com.yuguang.lumo.domain.model.TtsEngine
import com.yuguang.lumo.domain.model.freeModelBlocklist
import com.yuguang.lumo.domain.model.VoiceChoice
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SettingsRepositoryImpl @Inject constructor(
    private val prefs: SharedPreferences,
    @com.yuguang.lumo.di.GatewayModeMarker private val modeMarker: SharedPreferences,
) : SettingsRepository {
    // Existing instrumented fixtures may use an in-memory non-secret marker.
    constructor(prefs: SharedPreferences) : this(prefs, com.yuguang.lumo.data.prefs.InMemorySharedPreferences())

    private val state = MutableStateFlow(readAll())
    private val speechState = MutableStateFlow(readSpeech())
    private val speechEdit = Mutex()
    private val gatewayState = MutableStateFlow(readGateway())
    private val providerEdit = Mutex()
    private val memoryState = MutableStateFlow(runCatching { prefs.getBoolean(MEMORY_ENABLED, false) }.getOrDefault(false))
    private val autoTitleState = MutableStateFlow(runCatching { prefs.getBoolean(AUTO_TITLE, true) }.getOrDefault(true))
    private val ragState = MutableStateFlow(runCatching { prefs.getBoolean(RAG_ENABLED, false) }.getOrDefault(false))

    override fun observeGateway(): StateFlow<GatewayConfig> = gatewayState

    override suspend fun saveGateway(config: GatewayConfig) = providerEdit.withLock {
        val normalized = GatewayConfig.normalizedOrigin(config.origin)
        require(!config.enabled || (normalized != null && GatewayConfig.validToken(config.token)))
        val safe = config.copy(origin = normalized.orEmpty(), token = config.token.takeIf { GatewayConfig.validToken(it) }.orEmpty(),
            revision = gatewayState.value.revision + 1)
        if (safe.enabled) {
            // Marker first: even a crash/failed encrypted write leaves gateway-only mode blocked.
            check(modeMarker.edit().putBoolean(GATEWAY_ENABLED, true).commit())
            gatewayState.value = GatewayConfig(enabled = true, revision = safe.revision)
        }
        check(prefs.edit()
            .putString(GATEWAY_ORIGIN, safe.origin)
            .putString(GATEWAY_TOKEN, safe.token)
            .putBoolean(GATEWAY_ENABLED, safe.enabled)
            .putBoolean(GATEWAY_SPEECH_ENABLED, safe.speechEnabled)
            .commit())
        if (!safe.enabled) {
            // Only explicit successful disable may clear the fail-closed marker.
            check(modeMarker.edit().putBoolean(GATEWAY_ENABLED, false).commit())
        }
        gatewayState.value = safe
    }

    override suspend fun clearDirectCredentials() = providerEdit.withLock {
        check(gatewayState.value.enabled && gatewayState.value.ready)
        val editor = prefs.edit()
        ProviderId.entries.forEach { provider ->
            listOf("apiKey", "speechApiKey", "speechAppId", "speechAccessToken").forEach {
                editor.remove(key(provider, it))
            }
        }
        check(editor.commit())
        state.value = readAll()
    }

    private fun readGateway(): GatewayConfig = runCatching {
        GatewayConfig(
            enabled = modeMarker.getBoolean(GATEWAY_ENABLED, false) ||
                prefs.getBoolean(GATEWAY_ENABLED, false),
            origin = prefs.getString(GATEWAY_ORIGIN, "").orEmpty(),
            token = prefs.getString(GATEWAY_TOKEN, "").orEmpty(),
            speechEnabled = prefs.getBoolean(GATEWAY_SPEECH_ENABLED, false),
        )
    }.getOrElse { GatewayConfig(enabled = true) }


    override fun observe(provider: ProviderId): Flow<ProviderConfig> =
        combine(state, gatewayState) { configs, gateway -> gateway.effective(configs.getValue(provider)) }

    override suspend fun get(provider: ProviderId): ProviderConfig =
        gatewayState.value.effective(state.value.getValue(provider))

    override suspend fun getDirect(provider: ProviderId): ProviderConfig = state.value.getValue(provider)
    override fun observeDirectAll(): StateFlow<Map<ProviderId, ProviderConfig>> = state

    override suspend fun save(config: ProviderConfig) = providerEdit.withLock {
        // In gateway mode never persist the effective token/URL as a direct provider key.
        if (gatewayState.value.enabled) {
            prefs.edit().putString(key(config.provider, "model"), config.model.trim()).apply()
            state.value = readAll()
            return@withLock
        }
        // A stale effective config captured before explicit disable must not enter direct storage.
        require(!GatewayConfig.validToken(config.apiKey) && !GatewayConfig.validToken(config.speechApiKey))
        prefs.edit()
            .putString(key(config.provider, "apiKey"), config.apiKey.trim())
            .putString(key(config.provider, "baseUrl"),
                if (config.provider == ProviderId.OPENAI) ProviderId.OPENAI.defaultBaseUrl
                else EndpointUrls.normalizeBaseUrl(config.baseUrl))
            .putString(key(config.provider, "model"), config.model.trim())
            .putString(key(config.provider, "speechApiKey"), config.speechApiKey.trim())
            .putString(key(config.provider, "speechAppId"), config.speechAppId.trim())
            .putString(key(config.provider, "speechAccessToken"), config.speechAccessToken.trim())
            .apply()
        state.value = readAll()
    }

    override suspend fun startingModel(): SelectedModel {
        val provider = prefs.getString(RECENT_PROVIDER, null)
            ?.let { name -> runCatching { ProviderId.valueOf(name) }.getOrNull() }
        val model = prefs.getString(RECENT_MODEL, null)?.takeIf { it.isNotBlank() }
        // 记住的模型后来被实测剔除（或上游下线）时，不能继续当默认，否则新建对话直接失败。
        val stillUsable = provider != null && model != null &&
            !(provider == ProviderId.FREE && (
                if (gatewayState.value.enabled) !prefs.getBoolean(RECENT_MANAGED_FREE, false)
                else model in freeModelBlocklist
            ))
        if (stillUsable) return SelectedModel(provider!!, model!!)
        // 没有任何密钥时默认走免费车道：装完就能聊，不让「先去申请 Key」挡住第一次使用。
        val configured = if (gatewayState.value.enabled) {
            ProviderId.DEEPSEEK
        } else {
            ProviderId.entries.firstOrNull { it.requiresKey && get(it).apiKey.isNotBlank() } ?: ProviderId.FREE
        }
        val config = get(configured)
        return SelectedModel(configured, config.model.ifBlank { configured.defaultModel })
    }

    override suspend fun rememberRecent(provider: ProviderId, model: String) {
        val chosen = model.trim()
        if (chosen.isEmpty()) return
        prefs.edit()
            .putString(RECENT_PROVIDER, provider.name)
            .putString(RECENT_MODEL, chosen)
            .putBoolean(RECENT_MANAGED_FREE, gatewayState.value.enabled && provider == ProviderId.FREE)
            .apply()
    }

    override fun observeSpeech(): Flow<SpeechPreferences> =
        combine(speechState, gatewayState) { speech, gateway -> effectiveSpeech(speech, gateway) }

    override suspend fun speech(): SpeechPreferences = effectiveSpeech(speechState.value, gatewayState.value)

    private fun effectiveSpeech(speech: SpeechPreferences, gateway: GatewayConfig): SpeechPreferences =
        // Managed speech is opt-in. Free direct speech and silent cloud fallback remain blocked.
        if (gateway.enabled) speech.copy(tier = SpeechTier.PAID,
            engine = if (gateway.speechReady) speech.engine else TtsEngine.LOCAL) else speech

    override suspend fun saveSpeech(preferences: SpeechPreferences) = speechEdit.withLock {
        writeSpeech(preferences)
    }

    override suspend fun editSpeech(transform: (SpeechPreferences) -> SpeechPreferences) = speechEdit.withLock {
        writeSpeech(transform(speechState.value))
    }

    override fun observeMemoryEnabled(): StateFlow<Boolean> = memoryState
    override suspend fun memoryEnabled(): Boolean = memoryState.value

    override suspend fun setMemoryEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(MEMORY_ENABLED, enabled).apply()
        memoryState.value = enabled
    }

    override fun observeAutoTitleEnabled(): StateFlow<Boolean> = autoTitleState
    override suspend fun autoTitleEnabled(): Boolean = autoTitleState.value

    override suspend fun setAutoTitleEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(AUTO_TITLE, enabled).apply()
        autoTitleState.value = enabled
    }

    override fun observeRagEnabled(): StateFlow<Boolean> = ragState
    override suspend fun ragEnabled(): Boolean = ragState.value

    override suspend fun setRagEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(RAG_ENABLED, enabled).apply()
        ragState.value = enabled
    }

    private fun writeSpeech(preferences: SpeechPreferences) {
        val previous = speechState.value
        val raw = if (gatewayState.value.enabled) preferences.copy(tier = previous.tier, engine = if (gatewayState.value.speechReady) preferences.engine else previous.engine)
            else preferences
        val saved = raw.copy(translationModel = raw.translationModel.trim())
        speechState.value = saved
        prefs.edit()
            .putString(TTS_TIER, saved.tier.name)
            .putString(TTS_ENGINE, saved.engine.name)
            .putString(TTS_SPEAKER, saved.speaker.name)
            .putString(FREE_TTS_BACKEND, saved.freeTtsBackend.name)
            .putString(TRANSLATION_MODEL, saved.translationModel)
            .putString(TEXT_SOURCE, saved.textSource)
            .putString(TEXT_TARGET, saved.textTarget)
            .putString(LIVE_SOURCE, saved.liveSource)
            .putString(LIVE_TARGET, saved.liveTarget)
            .putString(LIVE_VOICE, saved.liveVoice.name)
            .putBoolean(AUTO_READ, saved.autoRead)
            .apply()
    }

    private fun readAll(): Map<ProviderId, ProviderConfig> = runCatching {
        ProviderId.entries.associateWith { provider ->
            ProviderConfig(
                provider = provider,
                apiKey = prefs.getString(key(provider, "apiKey"), "").orEmpty(),
                baseUrl = if (provider == ProviderId.OPENAI) ProviderId.OPENAI.defaultBaseUrl
                    else prefs.getString(key(provider, "baseUrl"), null)
                        ?.takeIf { it.isNotBlank() } ?: provider.defaultBaseUrl,
                model = prefs.getString(key(provider, "model"), null)
                    ?.takeIf { it.isNotBlank() }
                    ?: provider.defaultModel,
                speechApiKey = prefs.getString(key(provider, "speechApiKey"), "").orEmpty(),
                speechAppId = prefs.getString(key(provider, "speechAppId"), "").orEmpty(),
                speechAccessToken = prefs.getString(key(provider, "speechAccessToken"), "").orEmpty(),
            )
        }
    }.getOrElse {
        // 备份恢复到新设备后 Keystore 主密钥已经不同，加密偏好可能解不开。
        // 与其让设置页打不开，不如清空回默认值，让用户重新填写密钥。
        resetPreferences()
        defaultConfigs()
    }

    private fun defaultConfigs(): Map<ProviderId, ProviderConfig> =
        ProviderId.entries.associateWith { provider ->
            ProviderConfig(
                provider = provider,
                apiKey = "",
                baseUrl = provider.defaultBaseUrl,
                model = provider.defaultModel,
                speechApiKey = "",
            )
        }

    private fun readSpeech(): SpeechPreferences {
        val defaults = SpeechPreferences()
        return runCatching {
            SpeechPreferences(
                tier = enumOr(prefs.getString(TTS_TIER, null), defaults.tier),
                engine = enumOr(prefs.getString(TTS_ENGINE, null), defaults.engine),
                speaker = enumOr(prefs.getString(TTS_SPEAKER, null), defaults.speaker).readingVoice(),
                freeTtsBackend = enumOr(prefs.getString(FREE_TTS_BACKEND, null), defaults.freeTtsBackend),
                translationModel = prefs.getString(TRANSLATION_MODEL, null)?.takeIf { it.isNotBlank() }
                    ?: defaults.translationModel,
                textSource = prefs.getString(TEXT_SOURCE, null) ?: defaults.textSource,
                textTarget = prefs.getString(TEXT_TARGET, null)?.takeIf { it.isNotBlank() } ?: defaults.textTarget,
                liveSource = prefs.getString(LIVE_SOURCE, null)?.takeIf { it.isNotBlank() } ?: defaults.liveSource,
                liveTarget = prefs.getString(LIVE_TARGET, null)?.takeIf { it.isNotBlank() } ?: defaults.liveTarget,
                liveVoice = enumOr(prefs.getString(LIVE_VOICE, null), defaults.liveVoice),
                autoRead = prefs.getBoolean(AUTO_READ, defaults.autoRead),
            )
        }.getOrElse {
            resetPreferences()
            defaults
        }
    }

    private fun resetPreferences() {
        runCatching { prefs.edit().clear().apply() }
    }

    private fun VoiceChoice.readingVoice(): VoiceChoice =
        if (this == VoiceChoice.CLONE) VoiceChoice.FEMALE else this

    private inline fun <reified T : Enum<T>> enumOr(name: String?, fallback: T): T =
        name?.let { runCatching { enumValueOf<T>(it) }.getOrNull() } ?: fallback

    private fun key(provider: ProviderId, field: String) = "${provider.name}_$field"

    private companion object {
        const val RECENT_PROVIDER = "recentProvider"
        const val RECENT_MODEL = "recentModel"
        const val TTS_TIER = "ttsTier"
        const val TTS_ENGINE = "ttsEngine"
        const val TTS_SPEAKER = "ttsSpeaker"
        const val FREE_TTS_BACKEND = "freeTtsBackend"
        const val TRANSLATION_MODEL = "translationModel"
        const val TEXT_SOURCE = "textSourceLang"
        const val TEXT_TARGET = "textTargetLang"
        const val LIVE_SOURCE = "liveSourceLang"
        const val LIVE_TARGET = "liveTargetLang"
        const val LIVE_VOICE = "liveVoice"
        const val AUTO_READ = "autoRead"
        const val MEMORY_ENABLED = "memoryEnabled"
        const val AUTO_TITLE = "autoTitleEnabled"
        const val RAG_ENABLED = "ragEnabled"
        const val RECENT_MANAGED_FREE = "recentManagedFree"
        const val GATEWAY_ENABLED = "gatewayEnabled"
        const val GATEWAY_SPEECH_ENABLED = "gatewaySpeechEnabled"
        const val GATEWAY_ORIGIN = "gatewayOrigin"
        const val GATEWAY_TOKEN = "gatewayToken"
    }
}
