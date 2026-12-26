package com.yuguang.lumo.domain.model

/** 显式画图与 UI 披露共用同一条路由规则，不在失败后静默换服务商。 */
enum class ImageGenerationRoute {
    GEMINI,
    SEEDREAM;

    companion object {
        fun geminiModel(provider: ProviderId, conversationModel: String): String =
            conversationModel.takeIf {
                provider == ProviderId.GEMINI &&
                    it.startsWith("gemini-", ignoreCase = true) &&
                    ModelCapabilities.inferImageGen(it)
            } ?: ProviderId.GEMINI.defaultImageGenModel()

        fun select(provider: ProviderId, hasGeminiKey: Boolean, hasDoubaoKey: Boolean): ImageGenerationRoute? =
            when {
                hasGeminiKey && (provider == ProviderId.GEMINI || !hasDoubaoKey) -> GEMINI
                hasDoubaoKey -> SEEDREAM
                else -> null
            }
    }
}
