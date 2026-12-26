package com.yuguang.lumo.di

import com.yuguang.lumo.data.ArenaRepositoryImpl
import com.yuguang.lumo.data.ArtifactRepositoryImpl
import com.yuguang.lumo.data.ChatRepositoryImpl
import com.yuguang.lumo.data.CouncilRepositoryImpl
import com.yuguang.lumo.data.ModelCatalogRepositoryImpl
import com.yuguang.lumo.data.SettingsRepositoryImpl
import com.yuguang.lumo.data.remote.CustomProvider
import com.yuguang.lumo.data.remote.DeepSeekProvider
import com.yuguang.lumo.data.remote.DoubaoProvider
import com.yuguang.lumo.data.remote.FreeProvider
import com.yuguang.lumo.data.remote.GeminiProvider
import com.yuguang.lumo.data.remote.OpenAIResponsesProvider
import com.yuguang.lumo.domain.ArenaRepository
import com.yuguang.lumo.domain.ArtifactRepository
import com.yuguang.lumo.domain.ChatRepository
import com.yuguang.lumo.domain.CouncilRepository
import com.yuguang.lumo.domain.LlmProvider
import com.yuguang.lumo.domain.ModelCatalogRepository
import com.yuguang.lumo.domain.SettingsRepository
import com.yuguang.lumo.domain.model.ProviderId
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoMap
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
/** 按服务商把对话实现放进同一个 Map，发送时用会话里的 ProviderId 取出。 */
abstract class BindingModule {
    @Binds
    @Singleton
    abstract fun bindChatRepository(impl: ChatRepositoryImpl): ChatRepository

    @Binds
    @Singleton
    abstract fun bindSettingsRepository(impl: SettingsRepositoryImpl): SettingsRepository

    @Binds
    @Singleton
    abstract fun bindModelCatalogRepository(impl: ModelCatalogRepositoryImpl): ModelCatalogRepository

    @Binds
    @Singleton
    abstract fun bindArenaRepository(impl: ArenaRepositoryImpl): ArenaRepository

    @Binds
    @Singleton
    abstract fun bindArtifactRepository(impl: ArtifactRepositoryImpl): ArtifactRepository

    @Binds
    @Singleton
    abstract fun bindCouncilRepository(impl: CouncilRepositoryImpl): CouncilRepository

    @Binds
    @Singleton
    abstract fun bindMcpRepository(impl: com.yuguang.lumo.data.mcp.McpRepositoryImpl): com.yuguang.lumo.domain.McpRepository

    @Binds
    @Singleton
    abstract fun bindKnowledgeRepository(impl: com.yuguang.lumo.data.rag.KnowledgeRepositoryImpl): com.yuguang.lumo.domain.KnowledgeRepository

    @Binds
    @IntoMap
    @ProviderKey(ProviderId.DEEPSEEK)
    @Singleton
    abstract fun bindDeepSeek(impl: DeepSeekProvider): LlmProvider

    @Binds
    @IntoMap
    @ProviderKey(ProviderId.DOUBAO)
    @Singleton
    abstract fun bindDoubao(impl: DoubaoProvider): LlmProvider

    @Binds
    @IntoMap
    @ProviderKey(ProviderId.GEMINI)
    @Singleton
    abstract fun bindGemini(impl: GeminiProvider): LlmProvider

    @Binds
    @IntoMap
    @ProviderKey(ProviderId.FREE)
    @Singleton
    abstract fun bindFree(impl: FreeProvider): LlmProvider

    @Binds
    @IntoMap
    @ProviderKey(ProviderId.CUSTOM)
    @Singleton
    abstract fun bindCustom(impl: CustomProvider): LlmProvider

    @Binds
    @IntoMap
    @ProviderKey(ProviderId.OPENAI)
    @Singleton
    abstract fun bindOpenAI(impl: OpenAIResponsesProvider): LlmProvider
}
