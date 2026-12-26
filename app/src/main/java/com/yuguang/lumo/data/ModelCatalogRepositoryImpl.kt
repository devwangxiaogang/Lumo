package com.yuguang.lumo.data

import android.content.Context
import com.yuguang.lumo.R
import com.yuguang.lumo.data.remote.ModelCatalogClient
import com.yuguang.lumo.domain.ModelCatalogRepository
import com.yuguang.lumo.domain.SettingsRepository
import com.yuguang.lumo.domain.model.GatewayConfig
import com.yuguang.lumo.domain.model.ModelCapabilities
import com.yuguang.lumo.domain.model.ModelChoice
import com.yuguang.lumo.domain.model.ModelGroup
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.defaultImageGenModel
import com.yuguang.lumo.domain.model.freeModelBlocklist
import com.yuguang.lumo.domain.model.modelChoices
import com.yuguang.lumo.domain.model.staticSupportsVision
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ModelCatalogRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val client: ModelCatalogClient,
    private val settingsRepository: SettingsRepository,
    private val json: Json,
) : ModelCatalogRepository {
    private val directLock = Mutex()
    private val providerLocks = ProviderId.entries.associateWith { Mutex() }
    private val catalogSlots = Semaphore(2)

    private suspend fun serialized(provider: ProviderId, block: suspend () -> String?): String? {
        val route = settingsRepository.observeGateway().value
        suspend fun runCurrent(): String? = if (route == settingsRepository.observeGateway().value) block()
            else context.getString(R.string.gateway_request_blocked)
        return if (route.enabled) {
            providerLocks.getValue(provider).withLock { catalogSlots.withPermit { runCurrent() } }
        } else directLock.withLock { runCurrent() }
    }
    private val prefs = context.getSharedPreferences("model_catalog", Context.MODE_PRIVATE)
    private val cache = MutableStateFlow(loadCache())
    // Gateway catalogs are scoped to the live credential and never persisted with a token.
    private val gatewayCatalog = MutableStateFlow<Pair<GatewayConfig, Map<ProviderId, List<ModelChoice>>>?>(null)
    private fun activeGatewayModels(): Map<ProviderId, List<ModelChoice>>? {
        val active = settingsRepository.observeGateway().value
        return if (active.enabled) gatewayCatalog.value?.takeIf { it.first == active }?.second.orEmpty() else null
    }

    override fun observe(provider: ProviderId): Flow<List<ModelChoice>> =
        combine(cache, gatewayCatalog, settingsRepository.observeGateway()) { map, gateway, config ->
            val remote = map[provider]?.takeIf { it.isNotEmpty() }
            if (config.enabled) {
                gateway?.takeIf { it.first == config }?.second?.get(provider).orEmpty()
            } else if (provider == ProviderId.OPENAI && map.containsKey(provider)) {
                map.getValue(provider)
            } else if (remote == null) {
                provider.modelChoices()
            } else if (provider == ProviderId.FREE) {
                remote.filterNot { it.id in freeModelBlocklist }
            } else {
                remote
            }
        }

    override fun supportsVision(provider: ProviderId, modelId: String): Boolean {
        val managed = activeGatewayModels()
        val remote = (managed ?: cache.value)[provider]?.firstOrNull { it.id == modelId }
        if (remote != null) return remote.vision
        return managed == null && provider.staticSupportsVision(modelId)
    }

    /** 免费车道的首选生图模型不存在，返回豆包的（免费档不提供生图）。 */
    override fun preferredImageGenModel(): String {
        val fromRemote = (activeGatewayModels() ?: cache.value)[ProviderId.DOUBAO]
            ?.filter { it.imageGen }
            ?.maxWithOrNull(compareBy { ModelCapabilities.versionKey(it.id) })
            ?.id
        return fromRemote ?: ProviderId.DOUBAO.defaultImageGenModel()
    }

    override suspend fun refresh(provider: ProviderId): String? = serialized(provider) {
        refreshLocked(provider)
    }

    override suspend fun refreshAll(): String? {
        val mode = settingsRepository.observeGateway().value
        val providers = ProviderId.entries.filter { provider ->
            (mode.enabled || provider != ProviderId.CUSTOM) &&
                (!provider.requiresKey || settingsRepository.get(provider).apiKey.isNotBlank())
        }
        val results = if (mode.enabled) coroutineScope {
            val initial = settingsRepository.startingModel().provider
            providers.sortedBy { it != initial }.map { provider ->
                async {
                    if (settingsRepository.observeGateway().value != mode) context.getString(R.string.gateway_request_blocked)
                    else refresh(provider)
                }
            }.awaitAll()
        } else providers.map { refresh(it) }
        val failed = results.count { it != null }
        val succeeded = results.size - failed
        return if (mode.enabled && mode == settingsRepository.observeGateway().value && succeeded > 0 && failed > 0) {
            context.getString(R.string.gateway_catalog_partial, succeeded, failed)
        } else results.filterNotNull().lastOrNull()
    }

    private fun updateCatalog(gateway: GatewayConfig, provider: ProviderId, models: List<ModelChoice>?) {
        gatewayCatalog.update { snapshot ->
            if (settingsRepository.observeGateway().value != gateway) return@update snapshot
            val current = snapshot?.takeIf { it.first == gateway }?.second.orEmpty()
            gateway to if (models == null) current - provider else current + (provider to models)
        }
    }

    /** 若缓存仍有效则跳过网络；force 时强制拉取。 */
    override suspend fun refreshIfStale(provider: ProviderId, force: Boolean): String? = serialized(provider) {
        val gateway = activeGatewayModels()
        if (!force && (if (gateway != null) gateway.containsKey(provider)
                else cache.value[provider].orEmpty().isNotEmpty() && !isExpired())) {
            return@serialized null
        }
        refreshLocked(provider)
    }

    private suspend fun refreshLocked(provider: ProviderId): String? {
        val gateway = settingsRepository.observeGateway().value
        val config = settingsRepository.get(provider)
        if (gateway.enabled && !gateway.ready) {
            return context.getString(R.string.gateway_request_blocked)
        }
        if (config.apiKey.isBlank() && provider.requiresKey) {
            if (!gateway.enabled && provider == ProviderId.OPENAI) clearOpenAiCatalog()
            return context.getString(R.string.need_provider_key, context.getString(provider.nameRes))
        }
        if (provider == ProviderId.CUSTOM && config.baseUrl.isBlank()) {
            return context.getString(R.string.custom_endpoint_missing)
        }
        return try {
            val models = client.fetch(provider, config.apiKey, config.baseUrl, strict = gateway.enabled)
            if (gateway != settingsRepository.observeGateway().value) {
                return context.getString(R.string.gateway_request_blocked)
            }
            if (gateway.enabled) {
                updateCatalog(gateway, provider, models)
            } else {
                cache.update { it + (provider to models) }
                persist(cache.value)
            }
            null
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (!gateway.enabled && provider == ProviderId.OPENAI &&
                gateway == settingsRepository.observeGateway().value) clearOpenAiCatalog()
            if (gateway.enabled && provider == ProviderId.FREE && gateway == settingsRepository.observeGateway().value) {
                updateCatalog(gateway, provider, null)
            }
            error.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.model_refresh_failed)
        }
    }

    private fun clearOpenAiCatalog() {
        cache.update { it + (ProviderId.OPENAI to emptyList()) }
        persist(cache.value)
    }

    private fun isExpired(): Boolean {
        val raw = prefs.getString(CACHE_KEY, null) ?: return true
        val parsed = runCatching { json.decodeFromString<CatalogCacheDto>(raw) }.getOrNull() ?: return true
        return System.currentTimeMillis() - parsed.savedAt > TTL_MS
    }

    private fun loadCache(): Map<ProviderId, List<ModelChoice>> {
        val raw = prefs.getString(CACHE_KEY, null) ?: return emptyMap()
        val parsed = runCatching {
            json.decodeFromString<CatalogCacheDto>(raw)
        }.getOrNull() ?: return emptyMap()
        if (System.currentTimeMillis() - parsed.savedAt > TTL_MS) return emptyMap()
        return parsed.entries.mapNotNull { entry ->
            val provider = runCatching { ProviderId.valueOf(entry.provider) }.getOrNull() ?: return@mapNotNull null
            // 旧缓存里可能还留着已剔除的免费模型，读取时统一过滤，避免升级后仍显示。
            provider to entry.models.filterNot { dto ->
                provider == ProviderId.FREE && dto.id in freeModelBlocklist
            }.map { dto ->
                ModelChoice(
                    provider = provider,
                    id = dto.id,
                    label = dto.label,
                    vision = dto.vision,
                    imageGen = dto.imageGen,
                    groupRes = ModelGroup.fromKey(dto.groupKey).labelRes,
                    contextWindow = dto.contextWindow,
                    maxOutput = dto.maxOutput,
                    reasoning = dto.reasoning,
                )
            }
        }.toMap()
    }

    private fun persist(map: Map<ProviderId, List<ModelChoice>>) {
        val dto = CatalogCacheDto(
            savedAt = System.currentTimeMillis(),
            entries = map.map { (provider, models) ->
                CatalogProviderDto(
                    provider = provider.name,
                    models = models.map {
                        CatalogModelDto(
                            id = it.id,
                            label = it.label,
                            vision = it.vision,
                            imageGen = it.imageGen,
                            groupKey = ModelGroup.fromLabelRes(it.groupRes).key,
                            contextWindow = it.contextWindow,
                            maxOutput = it.maxOutput,
                            reasoning = it.reasoning,
                        )
                    },
                )
            },
        )
        prefs.edit().putString(CACHE_KEY, json.encodeToString(dto)).apply()
    }

    private companion object {
        // v4：剔除实测不可用的免费模型后重建缓存，旧目录不再覆盖新清单。
        const val CACHE_KEY = "model_catalog_v4"
        const val TTL_MS = 24L * 60L * 60L * 1000L
    }
}

@Serializable
private data class CatalogCacheDto(
    val savedAt: Long,
    val entries: List<CatalogProviderDto> = emptyList(),
)

@Serializable
private data class CatalogProviderDto(
    val provider: String,
    val models: List<CatalogModelDto> = emptyList(),
)

@Serializable
private data class CatalogModelDto(
    val id: String,
    val label: String,
    val vision: Boolean = false,
    val imageGen: Boolean = false,
    val groupKey: String = ModelGroup.OFFICIAL.key,
    val contextWindow: Int = 0,
    val maxOutput: Int = 0,
    val reasoning: Boolean = false,
)
