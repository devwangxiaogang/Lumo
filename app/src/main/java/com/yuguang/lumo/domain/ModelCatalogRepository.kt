package com.yuguang.lumo.domain

import com.yuguang.lumo.domain.model.ModelChoice
import com.yuguang.lumo.domain.model.ProviderId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

interface ModelCatalogRepository {
    fun observe(provider: ProviderId): Flow<List<ModelChoice>>

    fun observeAllProviders(): Flow<Map<ProviderId, List<ModelChoice>>> {
        val providers = ProviderId.entries.toList()
        return combine(providers.map(::observe)) { catalogs -> providers.zip(catalogs.asList()).toMap() }
    }

    fun supportsVision(provider: ProviderId, modelId: String): Boolean

    fun preferredImageGenModel(): String

    suspend fun refresh(provider: ProviderId): String?

    /** 缓存未过期则跳过网络请求。 */
    suspend fun refreshIfStale(provider: ProviderId, force: Boolean = false): String?

    suspend fun refreshAll(): String?
}
