package com.yuguang.lumo.domain

import com.yuguang.lumo.domain.model.GatewayConfig
import com.yuguang.lumo.domain.model.ProviderConfig
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.SelectedModel
import com.yuguang.lumo.domain.model.SpeechPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface SettingsRepository {
    fun observe(provider: ProviderId): Flow<ProviderConfig>

    suspend fun get(provider: ProviderId): ProviderConfig

    /** Raw direct settings are only for the settings editor; never use them for an AI request. */
    suspend fun getDirect(provider: ProviderId): ProviderConfig
    /** Saved direct configuration for settings summaries, not a request credential. */
    fun observeDirectAll(): StateFlow<Map<ProviderId, ProviderConfig>>

    fun observeGateway(): StateFlow<GatewayConfig>
    suspend fun saveGateway(config: GatewayConfig)
    /** Explicit migration step, only after the user has verified server-side credentials. */
    suspend fun clearDirectCredentials()

    suspend fun save(config: ProviderConfig)

    /** 新建对话的默认选择。还没有成功发送记录时，用已填写密钥的服务商默认模型。 */
    suspend fun startingModel(): SelectedModel

    /** 一次回复成功结束后记住模型，供下次新建对话直接使用。 */
    suspend fun rememberRecent(provider: ProviderId, model: String)

    fun observeSpeech(): Flow<SpeechPreferences>

    suspend fun speech(): SpeechPreferences

    suspend fun saveSpeech(preferences: SpeechPreferences)

    /** 连续点选语言或音色时，在同一把锁里读改写，避免后一次覆盖前一次。 */
    suspend fun editSpeech(transform: (SpeechPreferences) -> SpeechPreferences)

    /** 长期记忆总开关。默认关闭：开启意味着把对话内容发给模型提炼。 */
    fun observeMemoryEnabled(): StateFlow<Boolean>
    suspend fun memoryEnabled(): Boolean

    suspend fun setMemoryEnabled(enabled: Boolean)

    /** AI 自动标题总开关。默认开启；关闭后列表沿用首条消息截断标题。 */
    fun observeAutoTitleEnabled(): StateFlow<Boolean>
    suspend fun autoTitleEnabled(): Boolean

    suspend fun setAutoTitleEnabled(enabled: Boolean)

    /** 将检索到的文档片段加入模型请求。默认关闭；不影响单独的本机检索。 */
    fun observeRagEnabled(): StateFlow<Boolean>
    suspend fun ragEnabled(): Boolean

    suspend fun setRagEnabled(enabled: Boolean)
}
