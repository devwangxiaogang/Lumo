package com.yuguang.lumo.data.remote

import com.yuguang.lumo.domain.model.ModelCapabilities
import com.yuguang.lumo.domain.model.ModelChoice
import com.yuguang.lumo.domain.model.ModelGroup
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.freeFallbackChain
import com.yuguang.lumo.domain.model.freeModelBlocklist
import com.yuguang.lumo.domain.model.modelChoices
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.OkHttpClient
import okhttp3.Request
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ModelCatalogClient @Inject constructor(
    private val http: OkHttpClient,
    private val json: Json,
) {
    // A slow catalog must not hold up chat, image or translation traffic.
    private val catalogs = http.newBuilder()
        .connectionPool(okhttp3.ConnectionPool(2, 15, java.util.concurrent.TimeUnit.SECONDS))
        .connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    suspend fun fetch(
        provider: ProviderId, apiKey: String, baseUrl: String, strict: Boolean = false,
    ): List<ModelChoice> =
        withContext(Dispatchers.IO) {
            // 免费车道与自定义端点不要求 Key：前者公开免密，后者常指向本地网关。
            // First-class OpenAI direct setup also checks the real catalog instead of returning
            // a builtin list on 401/403 or invalid responses.
            val verified = strict || provider == ProviderId.OPENAI
            if (verified && apiKey.isBlank()) error("Gateway credential not configured")
            if (apiKey.isBlank() && provider.requiresKey) return@withContext provider.modelChoices()
            if (provider.defaultBaseUrl.isBlank() && baseUrl.isBlank()) {
                return@withContext provider.modelChoices()
            }
            if (provider == ProviderId.GEMINI) {
                return@withContext fetchGemini(apiKey, baseUrl, strict)
            }
            val request = Request.Builder()
                .url(EndpointUrls.models(baseUrl, provider))
                .apply { if (apiKey.isNotBlank()) header("Authorization", "Bearer $apiKey") }
                .get()
                .build()
            val modelHttp = if (provider == ProviderId.OPENAI) catalogs.newBuilder()
                .followRedirects(false).followSslRedirects(false).build() else catalogs
            val raw = modelHttp.newCall(request).useCancellable { response ->
                if (!response.isSuccessful) {
                    if (verified) error("Model catalog HTTP ${response.code}")
                    return@withContext provider.modelChoices()
                }
                response.body?.string().orEmpty()
            }
            val parsed = runCatching {
                json.decodeFromString<ModelsListResponse>(raw)
            }.getOrNull() ?: if (verified) error("Invalid model catalog") else return@withContext provider.modelChoices()
            if (verified) {
                if (!hasModelArray(raw, "data")) error("Missing gateway model catalog")
                return@withContext mapManagedCompatible(provider, parsed.data)
            }
            val mapped = when (provider) {
                ProviderId.DEEPSEEK -> mapDeepSeek(parsed.data)
                ProviderId.DOUBAO -> mapArk(parsed.data)
                ProviderId.GEMINI -> provider.modelChoices()
                ProviderId.FREE -> mapKilo(parsed.data)
                ProviderId.CUSTOM -> mapCustom(parsed.data)
                ProviderId.OPENAI -> mapManagedCompatible(provider, parsed.data)
            }
            mapped.ifEmpty { provider.modelChoices() }
        }

    private fun hasModelArray(raw: String, field: String): Boolean = runCatching {
        val obj = json.parseToJsonElement(raw) as kotlinx.serialization.json.JsonObject
        obj[field] is kotlinx.serialization.json.JsonArray
    }.getOrDefault(false)

    /** 拉取 Google Gemini 原生模型列表并与内置推荐项融合（剔除已废弃的 1.5/2.0/2.5 与非对话模型）。 */
    private suspend fun fetchGemini(apiKey: String, baseUrl: String, strict: Boolean): List<ModelChoice> {
        val request = Request.Builder()
            .url(EndpointUrls.models(baseUrl, ProviderId.GEMINI))
            .header("x-goog-api-key", apiKey.trim())
            .get()
            .build()
        val raw = runCatching {
            catalogs.newCall(request).useCancellable { response ->
                if (!response.isSuccessful) {
                    if (strict) error("Gateway model catalog HTTP ${response.code}")
                    return@useCancellable ""
                }
                response.body?.string().orEmpty()
            }
        }.getOrElse { if (strict || it is kotlinx.coroutines.CancellationException) throw it else "" }
        if (raw.isBlank()) {
            if (strict) error("Empty gateway model catalog")
            return ProviderId.GEMINI.modelChoices()
        }
        val parsed = runCatching {
            json.decodeFromString<GeminiModelsResponse>(raw)
        }.getOrNull() ?: if (strict) error("Invalid gateway model catalog") else return ProviderId.GEMINI.modelChoices()
        if (strict) {
            if (!hasModelArray(raw, "models")) error("Missing gateway model catalog")
            return mapManagedGemini(parsed.models)
        }
        val excluded = listOf(
            "gemini-1.5", "gemini-2.0", "gemini-2.5", "embedding", "aqa",
            "imagen", "veo", "lyria", "transcribe", "tts", "live", "decision", "genie",
            "robotics", "bisect", "learnlm",
        )
        val curated = ProviderId.GEMINI.modelChoices()
        val curatedIds = curated.map { it.id }.toSet()
        val remoteExtras = parsed.models.mapNotNull { item ->
            val id = item.name.removePrefix("models/").trim()
            if (id.isBlank() || id in curatedIds) return@mapNotNull null
            val lower = id.lowercase()
            if (excluded.any { lower.contains(it) }) return@mapNotNull null
            if (!lower.startsWith("gemini-") && !lower.startsWith("gemma-4")) return@mapNotNull null
            val imageGen = ModelCapabilities.inferImageGen(id)
            ModelChoice(
                provider = ProviderId.GEMINI,
                id = id,
                label = item.displayName?.takeIf { it.isNotBlank() } ?: id,
                vision = !imageGen && ModelCapabilities.inferVision(ProviderId.GEMINI, id),
                imageGen = imageGen,
                groupRes = if (imageGen) ModelGroup.GEMINI_IMAGE.labelRes else ModelGroup.GEMINI.labelRes,
                contextWindow = item.inputTokenLimit ?: 0,
                maxOutput = item.outputTokenLimit ?: 0,
                reasoning = !imageGen,
            )
        }.sortedBy { it.id }
        return curated + remoteExtras
    }

    /**
     * The server is the model entitlement authority in managed mode. Keep every compatible
     * ID it returns (including older versions and private aliases), never merge curated IDs.
     * Metadata wins over name hints; only clearly unsupported non-chat/image routes are removed.
     */
    private fun mapManagedCompatible(provider: ProviderId, items: List<RemoteModelDto>): List<ModelChoice> =
        items.mapNotNull { item ->
            val id = item.id
            if (id.isBlank() || unsupportedType(item.type)) return@mapNotNull null
            // Legacy non-chat completion engines and specialized image endpoints are not Responses models.
            if (provider == ProviderId.OPENAI && id in setOf("babbage-002", "davinci-002", "gpt-3.5-turbo-instruct")) return@mapNotNull null
            val input = modalities(item.resolvedInputModalities)
            val output = modalities(item.resolvedOutputModalities)
            if (input.isNotEmpty() && input.none { it == "text" || it == "image" }) return@mapNotNull null
            val textOutput = "text" in output
            val imageOutput = "image" in output
            if (output.isNotEmpty() && !textOutput && !imageOutput) return@mapNotNull null
            val imageGen = imageOutput && !textOutput || (output.isEmpty() || imageOutput) && knownImageModel(id)
            if (imageGen && provider != ProviderId.DOUBAO) return@mapNotNull null
            if (!textOutput && !imageOutput && unsupportedName(id)) return@mapNotNull null
            val known = provider.modelChoices().firstOrNull { it.id == id }
            val vision = !imageGen && if (input.isNotEmpty()) "image" in input else
                known?.vision ?: ModelCapabilities.inferVision(provider, id)
            ModelChoice(
                provider = provider,
                id = id,
                label = item.name?.takeIf { it.isNotBlank() } ?: known?.label ?: id,
                vision = vision,
                imageGen = imageGen,
                groupRes = when (provider) {
                    ProviderId.DOUBAO -> when {
                        imageGen -> ModelGroup.SEEDREAM.labelRes
                        id.startsWith("deepseek", ignoreCase = true) -> ModelGroup.ARK_DEEPSEEK.labelRes
                        id.startsWith("glm", ignoreCase = true) -> ModelGroup.ARK_GLM.labelRes
                        else -> ModelGroup.SEED.labelRes
                    }
                    ProviderId.CUSTOM -> ModelGroup.CUSTOM.labelRes
                    ProviderId.FREE -> ModelGroup.FREE.labelRes
                    ProviderId.OPENAI -> ModelGroup.OPENAI.labelRes
                    else -> ModelGroup.OFFICIAL.labelRes
                },
                contextWindow = item.contextLength ?: item.topProvider?.contextLength ?: known?.contextWindow ?: 0,
                maxOutput = item.maxCompletionTokens ?: known?.maxOutput ?: 0,
                reasoning = !imageGen && (item.supportsReasoning() || known?.reasoning == true ||
                    provider == ProviderId.OPENAI && ModelCapabilities.supportsOpenAiReasoningSummary(id)),
            )
        }.distinctBy { it.id }.sortedWith(compareBy<ModelChoice> { it.groupRes }.thenBy { it.id })

    private fun mapManagedGemini(items: List<GeminiModelDto>): List<ModelChoice> =
        items.mapNotNull { item ->
            val id = item.name.removePrefix("models/")
            if (id.isBlank()) return@mapNotNull null
            val methods = item.supportedGenerationMethods?.map { it.lowercase() }.orEmpty()
            val generation = methods.any { it in setOf("generatecontent", "streamgeneratecontent",
                "createinteraction", "interactions", "interactions.create") }
            // Models declaring only embedding, prediction, caching, or bidi/live methods do not
            // expose the generation route Lumo actually calls.
            if (methods.isNotEmpty() && !generation) return@mapNotNull null
            val input = modalities(item.inputModalities.orEmpty())
            val output = modalities(item.outputModalities.orEmpty())
            if (input.isNotEmpty() && input.none { it == "text" || it == "image" }) return@mapNotNull null
            val textOutput = "text" in output
            val imageOutput = "image" in output
            if (output.isNotEmpty() && !textOutput && !imageOutput) return@mapNotNull null
            if (!generation && !textOutput && !imageOutput && unsupportedName(id)) return@mapNotNull null
            val known = ProviderId.GEMINI.modelChoices().firstOrNull { it.id == id }
            val imageGen = imageOutput && !textOutput || (output.isEmpty() || imageOutput) &&
                (known?.imageGen == true || ModelCapabilities.inferImageGen(id))
            // Imagen/predict-only families use a different API; do not classify them as Interactions.
            if (id.substringAfterLast('/').startsWith("imagen-", ignoreCase = true)) return@mapNotNull null
            val vision = !imageGen && if (input.isNotEmpty()) "image" in input else
                known?.vision ?: ModelCapabilities.inferVision(ProviderId.GEMINI, id)
            ModelChoice(
                provider = ProviderId.GEMINI,
                id = id,
                label = item.displayName?.takeIf { it.isNotBlank() } ?: known?.label ?: id,
                vision = vision,
                imageGen = imageGen,
                groupRes = if (imageGen) ModelGroup.GEMINI_IMAGE.labelRes else ModelGroup.GEMINI.labelRes,
                contextWindow = item.inputTokenLimit ?: known?.contextWindow ?: 0,
                maxOutput = item.outputTokenLimit ?: known?.maxOutput ?: 0,
                reasoning = !imageGen && (known?.reasoning ?: id.startsWith("gemini-", ignoreCase = true)),
            )
        }.distinctBy { it.id }.sortedBy { it.id }

    private fun modalities(values: List<String>): Set<String> = values.map {
        when (val value = it.trim().lowercase()) {
            "chat", "completion" -> "text"
            "images", "vision" -> "image"
            else -> value
        }
    }.filter { it.isNotBlank() }.toSet()

    private fun unsupportedType(type: String?): Boolean =
        type?.lowercase() in setOf("embedding", "embeddings", "rerank", "moderation", "speech",
            "tts", "asr", "transcription", "video", "audio", "realtime", "live")

    // Avoid a chat-family whitelist: this is a fallback for obvious specialized APIs when a
    // provider offers no modality metadata. An unknown/private alias remains a valid text choice.
    private fun unsupportedName(id: String): Boolean {
        val name = id.substringAfterLast('/').lowercase()
        return Regex("""(^|[-_.])(?:embedding(?:s)?|embed|rerank(?:er)?|moderation|realtime|live-preview|live-api|tts|stt|asr|transcribe|transcription|native-audio|audio-preview|text-to-video|image-to-video|video-generation)(?:[-_.]|$)""")
            .containsMatchIn(name) ||
            (name.startsWith("gemini-") && name.endsWith("-live")) ||
            listOf("whisper", "sora", "veo", "imagen", "lyria", "seedance").any {
                name == it || name.startsWith("$it-") || name.startsWith("$it.")
            }
    }

    private fun knownImageModel(id: String): Boolean {
        val name = id.substringAfterLast('/').lowercase()
        return ModelCapabilities.inferImageGen(name) ||
            listOf("gpt-image", "dall-e", "imagen", "flux", "stable-diffusion", "seededit").any {
                name == it || name.startsWith("$it-") || name.startsWith("$it.")
            }
    }

    private fun mapDeepSeek(items: List<RemoteModelDto>): List<ModelChoice> =
        items.map { item ->
            val vision = item.resolvedInputModalities.any { it.equals("image", ignoreCase = true) } ||
                ModelCapabilities.inferVision(ProviderId.DEEPSEEK, item.id)
            ModelChoice(
                provider = ProviderId.DEEPSEEK,
                id = item.id,
                label = item.name?.takeIf { it.isNotBlank() } ?: item.id,
                vision = vision,
                imageGen = false,
                groupRes = ModelGroup.OFFICIAL.labelRes,
            )
        }.sortedBy { it.id }

    private fun mapArk(items: List<RemoteModelDto>): List<ModelChoice> {
        val kept = items
            .map { it.id }
            .filter { ModelCapabilities.arkKeep(it) }
            .distinct()
        val latestByFamily = kept
            .groupBy { ModelCapabilities.familyKey(it) }
            .mapValues { (_, ids) ->
                ids.maxWithOrNull(
                    compareBy<String> { ModelCapabilities.versionKey(it) }
                        .thenBy { it },
                )!!
            }
            .values
            .toSet()
        return latestByFamily.map { id ->
            val imageGen = ModelCapabilities.inferImageGen(id)
            val vision = !imageGen && ModelCapabilities.inferVision(ProviderId.DOUBAO, id)
            ModelChoice(
                provider = ProviderId.DOUBAO,
                id = id,
                label = prettyLabel(id),
                vision = vision,
                imageGen = imageGen,
                groupRes = when {
                    imageGen -> ModelGroup.SEEDREAM.labelRes
                    id.startsWith("deepseek", ignoreCase = true) -> ModelGroup.ARK_DEEPSEEK.labelRes
                    id.startsWith("glm", ignoreCase = true) -> ModelGroup.ARK_GLM.labelRes
                    else -> ModelGroup.SEED.labelRes
                },
            )
        }.sortedWith(
            compareBy<ModelChoice> { it.groupRes }
                .thenByDescending { it.imageGen }
                .thenByDescending { it.vision }
                .thenBy { it.label },
        )
    }

    /**
     * Kilo 公共池：只保留 `isFree` 项（老响应没有该字段时用 `:free` 后缀兜底）。
     *
     * `kilo-auto/free` 是自动路由，能力按最宽松处理；其余按上游声明映射。
     */
    private fun mapKilo(items: List<RemoteModelDto>): List<ModelChoice> {
        val free = items.filter { item ->
            val freeTagged = item.free == true || item.id.endsWith(":free") || item.id == "kilo-auto/free"
            // 远端只保证「声明免费」，不保证「现在能调」：实测不可用的进黑名单。
            freeTagged && item.id !in freeModelBlocklist
        }
        return free.map { item ->
            val vision = item.resolvedInputModalities
                .any { it.equals("image", ignoreCase = true) || it.equals("video", ignoreCase = true) }
            ModelChoice(
                provider = ProviderId.FREE,
                id = item.id,
                label = prettyFreeLabel(item),
                vision = vision,
                imageGen = false,
                groupRes = ModelGroup.FREE.labelRes,
                contextWindow = item.contextLength ?: 0,
                maxOutput = item.maxCompletionTokens ?: 0,
                reasoning = item.supportsReasoning(),
            )
        }.sortedWith(
            // 顺序按 freeFallbackChain 的实测优先级；链外的按上下文从大到小。
            compareBy<ModelChoice> { model ->
                freeFallbackChain.indexOf(model.id).let { if (it < 0) freeFallbackChain.size else it }
            }.thenByDescending { it.contextWindow },
        )
    }

    /** 自定义端点：上游怎么列就怎么列，统一放进「自定义端点」分组。 */
    private fun mapCustom(items: List<RemoteModelDto>): List<ModelChoice> =
        items.map { item ->
            ModelChoice(
                provider = ProviderId.CUSTOM,
                id = item.id,
                label = item.name?.takeIf { it.isNotBlank() } ?: item.id,
                vision = item.resolvedInputModalities.any { it.equals("image", ignoreCase = true) },
                imageGen = false,
                groupRes = ModelGroup.CUSTOM.labelRes,
                contextWindow = item.contextLength ?: 0,
                maxOutput = item.maxCompletionTokens ?: 0,
            )
        }.sortedBy { it.id }

    private fun prettyFreeLabel(item: RemoteModelDto): String {
        val raw = item.name?.takeIf { it.isNotBlank() } ?: item.id
        return raw.removeSuffix(" (free)").trim()
    }

    private fun RemoteModelDto.supportsReasoning(): Boolean =
        supportedParameters.orEmpty().any { it.equals("reasoning", ignoreCase = true) } ||
            reasoning != null

    private fun prettyLabel(id: String): String {
        val withoutDate = id.replace(Regex("""-\d{6}$"""), "")
        return withoutDate
            .removePrefix("doubao-")
            .replace('-', ' ')
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
    }
}

@Serializable
private data class ModelsListResponse(
    val data: List<RemoteModelDto> = emptyList(),
)

@Serializable
private data class RemoteModelDto(
    val id: String,
    val name: String? = null,
    val description: String? = null,
    val type: String? = null,
    @SerialName("input_modalities") val inputModalities: List<String>? = null,
    @SerialName("output_modalities") val outputModalities: List<String>? = null,
    @SerialName("context_length") val contextLength: Int? = null,
    @SerialName("isFree") val free: Boolean? = null,
    @SerialName("supported_parameters") val supportedParameters: List<String>? = null,
    val reasoning: JsonElement? = null,
    @SerialName("top_provider") val topProvider: TopProviderDto? = null,
    val architecture: ArchitectureDto? = null,
) {
    /** 兼容两种放置位置：老响应在顶层，新响应在 top_provider；模态也可能在 architecture 里。 */
    val maxCompletionTokens: Int?
        get() = topProvider?.maxCompletionTokens

    val resolvedInputModalities: List<String>
        get() = inputModalities ?: architecture?.inputModalities.orEmpty()
    val resolvedOutputModalities: List<String>
        get() = outputModalities ?: architecture?.outputModalities.orEmpty()
}

@Serializable
private data class TopProviderDto(
    @SerialName("context_length") val contextLength: Int? = null,
    @SerialName("max_completion_tokens") val maxCompletionTokens: Int? = null,
)

@Serializable
private data class ArchitectureDto(
    @SerialName("input_modalities") val inputModalities: List<String>? = null,
    @SerialName("output_modalities") val outputModalities: List<String>? = null,
)

@Serializable
private data class GeminiModelsResponse(
    val models: List<GeminiModelDto> = emptyList(),
)

@Serializable
private data class GeminiModelDto(
    val name: String = "",
    val displayName: String? = null,
    val inputTokenLimit: Int? = null,
    val outputTokenLimit: Int? = null,
    val supportedGenerationMethods: List<String>? = null,
    val inputModalities: List<String>? = null,
    val outputModalities: List<String>? = null,
)
