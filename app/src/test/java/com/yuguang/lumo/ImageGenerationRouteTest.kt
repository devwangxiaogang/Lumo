package com.yuguang.lumo

import com.yuguang.lumo.domain.model.ImageGenerationRoute
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.defaultImageGenModel
import org.junit.Assert.assertEquals
import org.junit.Test

class ImageGenerationRouteTest {
    @Test
    fun sameChoiceForEveryConversationProviderAndKeyCombination() {
        for (provider in ProviderId.entries) {
            assertEquals(null, ImageGenerationRoute.select(provider, false, false))
            assertEquals(ImageGenerationRoute.GEMINI, ImageGenerationRoute.select(provider, true, false))
            assertEquals(ImageGenerationRoute.SEEDREAM, ImageGenerationRoute.select(provider, false, true))
            assertEquals(
                if (provider == ProviderId.GEMINI) ImageGenerationRoute.GEMINI else ImageGenerationRoute.SEEDREAM,
                ImageGenerationRoute.select(provider, true, true),
            )
        }
    }
    @Test
    fun geminiFallbackNeverReusesAnotherProvidersImageModelId() {
        val fallback = ProviderId.GEMINI.defaultImageGenModel()
        assertEquals(fallback, ImageGenerationRoute.geminiModel(ProviderId.DOUBAO, "doubao-seedream-test"))
        assertEquals(fallback, ImageGenerationRoute.geminiModel(ProviderId.CUSTOM, "other-model-image"))
        assertEquals(fallback, ImageGenerationRoute.geminiModel(ProviderId.GEMINI, "gemini-helium"))
        assertEquals("gemini-nano-banana-3", ImageGenerationRoute.geminiModel(ProviderId.GEMINI, "gemini-nano-banana-3"))
    }
}
