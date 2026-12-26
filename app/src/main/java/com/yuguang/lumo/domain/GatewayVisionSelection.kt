package com.yuguang.lumo.domain

import com.yuguang.lumo.domain.model.ProviderConfig
import com.yuguang.lumo.domain.model.ProviderId
import kotlinx.coroutines.flow.first

/**
 * Choose a visible, server-authorized vision model before sending any image. Catalog discovery
 * carries no image/audio content; a failed inference is never retried with another provider.
 */
suspend fun selectGatewayVision(
    settings: SettingsRepository,
    catalog: ModelCatalogRepository,
): Triple<ProviderId, String, ProviderConfig>? {
    val gateway = settings.observeGateway().value
    if (!gateway.enabled || !gateway.ready) return null
    val selected = settings.startingModel()
    // A selected free model may fall back to another authorized free vision model,
    // but must never select a paid provider. Paid selections retain their existing policy.
    val candidates = if (selected.provider == ProviderId.FREE) listOf(ProviderId.FREE) else
        listOf(selected.provider, ProviderId.GEMINI, ProviderId.DOUBAO,
            ProviderId.DEEPSEEK, ProviderId.OPENAI, ProviderId.CUSTOM).distinct()
    for (provider in candidates) {
        if (settings.observeGateway().value != gateway) return null
        // Only gateway-authorized catalog rows qualify; no static default fallback.
        if (catalog.refreshIfStale(provider) != null) continue
        val models = catalog.observe(provider).first().filter { it.vision && !it.imageGen }
        val config = settings.get(provider)
        val preferred = if (provider == selected.provider) selected.model else config.model
        val model = models.firstOrNull { it.id == preferred } ?: models.firstOrNull() ?: continue
        if (settings.observeGateway().value != gateway) return null
        return Triple(provider, model.id, config)
    }
    return null
}
