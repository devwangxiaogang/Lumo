package com.yuguang.lumo.data.remote

import android.content.Context
import android.util.Base64
import com.yuguang.lumo.R
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Gemini Nano Banana 图片生成 / 编辑客户端（Interactions REST API v1）。
 *
 * 复用现有 OkHttpClient 并派生 180s 读取超时，与 [SeedreamClient] 返回同构 [GeneratedImage]。
 */
@Singleton
class GeminiImageClient @Inject constructor(
    @ApplicationContext private val context: Context,
    baseHttp: OkHttpClient,
    private val json: Json,
) {
    private val http: OkHttpClient = baseHttp.newBuilder()
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    suspend fun generate(
        apiKey: String,
        baseUrl: String,
        model: String,
        prompt: String,
        referenceDataUrls: List<String> = emptyList(),
    ): GeneratedImage = withContext(Dispatchers.IO) {
        val body = GeminiInteractionsProtocol.buildImageRequestBody(
            model = model.ifBlank { DEFAULT_IMAGE_MODEL },
            prompt = prompt,
            referenceDataUrls = referenceDataUrls,
        )
        val request = Request.Builder()
            .url(EndpointUrls.geminiInteractions(baseUrl))
            .header("x-goog-api-key", apiKey.trim())
            .header("Content-Type", "application/json")
            .post(body.toString().toRequestBody(JSON_MEDIA))
            .build()
        http.newCall(request).useCancellable { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = GeminiInteractionsProtocol.parseErrorMessage(raw, json)
                error(detail ?: context.getString(R.string.request_failed_code, response.code))
            }
            val payload = GeminiInteractionsProtocol.extractGeneratedImagePayload(raw, json)
                ?: error(context.getString(R.string.image_gen_empty))
            val bytes = Base64.decode(payload.base64, Base64.DEFAULT)
            GeneratedImage(bytes = bytes, url = null, mime = payload.mimeType)
        }
    }

    companion object {
        const val DEFAULT_IMAGE_MODEL = "gemini-nano-banana-2.1"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
