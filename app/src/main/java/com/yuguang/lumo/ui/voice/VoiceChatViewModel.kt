package com.yuguang.lumo.ui.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yuguang.lumo.R
import com.yuguang.lumo.data.SpeechReader
import com.yuguang.lumo.data.SpeechRouter
import com.yuguang.lumo.data.remote.DoubaoAsrClient
import com.yuguang.lumo.data.remote.DoubaoVoiceChatClient
import com.yuguang.lumo.data.remote.VoiceChatEvent
import com.yuguang.lumo.data.remote.VoiceSession
import com.yuguang.lumo.data.remote.free.FreeAsrClient
import com.yuguang.lumo.data.local.AppDatabase
import com.yuguang.lumo.domain.LlmProvider
import com.yuguang.lumo.domain.ModelCatalogRepository
import com.yuguang.lumo.domain.SettingsRepository
import com.yuguang.lumo.domain.model.ChatRequest
import com.yuguang.lumo.domain.model.GatewayConfig
import com.yuguang.lumo.data.remote.GatewaySpeechClient
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.Role
import com.yuguang.lumo.domain.model.SpeechTier
import com.yuguang.lumo.domain.model.StreamEvent
import com.yuguang.lumo.domain.model.VoiceChoice
import com.yuguang.lumo.domain.model.WireMessage
import com.yuguang.lumo.domain.model.freeFallbackChain
import com.yuguang.lumo.domain.model.freeVisionChain
import com.yuguang.lumo.domain.voice.VoicePersonaId
import com.yuguang.lumo.domain.voice.VoicePersonas
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import javax.inject.Inject

data class VoiceChatUiState(
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val holding: Boolean = false,
    val speaking: Boolean = false,
    /** 当前音频电平 0..1，用来驱动光球与声波。 */
    val amplitude: Float = 0f,
    val userText: String = "",
    val partialUserText: String = "",
    val assistantText: String = "",
    val error: String? = null,
    val voice: VoiceChoice = VoiceChoice.FEMALE,
    val speed: Int = 0,
    val durationSec: Int = 0,
    /** 免费链路不可用（未开通/无权限）时，自动切换到识别→对话→朗读的兜底链路。 */
    val fallback: Boolean = false,
    /** 当前会话走的是全链路免费档；用于顶部提示条与配色。 */
    val freeTier: Boolean = false,
    /** 语音角色剧场当前人设。 */
    val persona: VoicePersonaId = VoicePersonaId.DEFAULT,
    /** 语光灵瞳：是否开启实时相机取景视觉问答。 */
    val visionEyeEnabled: Boolean = false,
    /** 前置 / 后置镜头切换。 */
    val lensFront: Boolean = false,
    /** 通话自动沉淀后生成的对话 ID，用于跳转查看完整对话。 */
    val savedConversationId: Long? = null,
    /** 本场通话累计已记录的发言轮次。 */
    val turnCount: Int = 0,
    val savedTurnCount: Int = 0,
    val savingTranscript: Boolean = false,
    val transcriptSaveFailed: Boolean = false,
    val openSavedConversationId: Long? = null,
)

/**
 * 语音对话（含语光灵瞳 + 角色剧场 + 通话自动沉淀）：
 * 1) 首选端到端实时语音（Seeduplex）：整段会话一个 WebSocket，按住说话上行 16k PCM；
 * 2) 开启「语光灵瞳」或实时语音不可用时，走 识别 → 视觉/对话模型 → 流式朗读 链路；
 * 3) 通话结束自动将完整记录沉淀为 Room 对话，可一键跳转继续聊。
 */
@HiltViewModel
class VoiceChatViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val modelCatalog: ModelCatalogRepository,
    private val database: AppDatabase,
    private val client: DoubaoVoiceChatClient,
    private val speechGateway: GatewaySpeechClient,
    private val speechReader: SpeechReader,
    private val speechRecognizer: DoubaoAsrClient,
    private val freeRecognizer: FreeAsrClient,
    private val providers: Map<ProviderId, @JvmSuppressWildcards LlmProvider>,
) : ViewModel() {
    var state by mutableStateOf(VoiceChatUiState())
        private set

    private var session: VoiceSession? = null
    private var sessionGateway: GatewayConfig? = null
    private var connectJob: Job? = null
    private var captureJob: Job? = null
    private var localJob: Job? = null
    private val player = PcmPlayer()
    /** 递增后丢弃迟到的 connect / 事件，避免挂断后会话「复活」。 */
    private var sessionGeneration = 0

    private var turnBase = ""
    private var reply = ""
    private var tickerJob: Job? = null
    private val history = mutableListOf<WireMessage>()
    private val transcript = mutableListOf<Pair<Role, String>>()
    private var transcriptSaved = false
    private var finalSaveQueued = false
    private var rememberedSavedId: Long? = null
    private var lastRealtimeUserLogged = ""
    private var lastRealtimeReplyLogged = ""
    private var frameCaptureProvider: (() -> String?)? = null

    init {
        viewModelScope.launch {
            settingsRepository.observeGateway().collect { gateway ->
                val active = sessionGateway
                if (active != null && active != gateway) {
                    stopSession()
                    state = state.copy(error = context.getString(R.string.gateway_speech_changed))
                }
            }
        }
        viewModelScope.launch {
            val speech = settingsRepository.speech()
            val saved = speech.liveVoice
            // 进页先把「这台机器会走哪条链路」算出来：免费档没有端到端实时语音，
            // 页面上的引擎行要在开始之前就说实话，不能等连接后才翻转。
            state = state.copy(
                voice = if (saved == VoiceChoice.CLONE) VoiceChoice.FEMALE else saved,
                freeTier = !SpeechRouter.realtimeVoice(speech),
            )
        }
    }

    fun attachFrameCapturer(capturer: (() -> String?)?) {
        frameCaptureProvider = capturer
    }

    fun selectPersona(persona: VoicePersonaId) {
        state = state.copy(persona = persona)
    }

    fun toggleVisionEye(enabled: Boolean) {
        state = state.copy(visionEyeEnabled = enabled)
    }

    fun flipLens() {
        state = state.copy(lensFront = !state.lensFront)
    }

    fun clearSavedBanner() {
        state = state.copy(savedConversationId = null)
    }

    private fun isEnglishLocale(): Boolean =
        context.resources.configuration.locales[0].language.equals("en", ignoreCase = true)

    private fun currentPersonaPrompt(): String =
        VoicePersonas.of(state.persona).systemPrompt(isEnglishLocale())

    private fun recordTurn(role: Role, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        transcript += role to clean
        transcriptSaved = false
        state = state.copy(turnCount = transcript.size)
    }

    /** Manual save still opens a snapshot chat. Auto-save may publish a later snapshot at hangup. */
    fun saveTranscriptNow(openChat: Boolean = true) {
        if (state.savingTranscript) return
        viewModelScope.launch {
            val id = persistTranscriptLocked()
            if (id != null && openChat) state = state.copy(openSavedConversationId = id)
        }
    }

    fun consumeOpenSavedConversation() { state = state.copy(openSavedConversationId = null) }

    private suspend fun persistTranscriptLocked(): Long? {
        if (transcriptSaved) return rememberedSavedId
        if (state.savingTranscript) {
            // Hangup can arrive during a manual save. If another turn arrived, save the final snapshot too.
            finalSaveQueued = true
            return null
        }
        val revision = transcript.size
        val turns = VoicePersonas.normalizeTranscript(transcript.toList())
        if (turns.isEmpty()) return null
        val persona = state.persona
        val personaPrompt = currentPersonaPrompt()
        val personaLabel = if (isEnglishLocale()) persona.badgeEn else persona.badgeZh
        val title = context.getString(R.string.voice_saved_title, personaLabel)
        state = state.copy(savingTranscript = true, transcriptSaveFailed = false)
        var id: Long? = null
        try {
            id = withContext(NonCancellable + Dispatchers.IO) {
                val selected = settingsRepository.startingModel()
                database.persistVoiceSnapshot(
                    title, selected.provider.name, selected.model, personaPrompt, turns,
                )
            }
            rememberedSavedId = id
            transcriptSaved = transcript.size == revision
            state = state.copy(savedConversationId = id, savedTurnCount = revision)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The transaction rolled back and the original transcript remains available for retry.
            state = state.copy(transcriptSaveFailed = true)
        } finally {
            state = state.copy(savingTranscript = false)
        }
        val saveFinal = finalSaveQueued
        finalSaveQueued = false
        if (saveFinal && id != null && !transcriptSaved) {
            // Preserve the existing snapshot semantics, without conferring an incomplete save a success banner.
            persistTranscriptLocked()
        }
        return id
    }

    fun startSession() {
        if (state.connecting || state.savingTranscript || state.connected || session != null) return
        connectJob?.cancel()
        val generation = ++sessionGeneration
        val openingGateway = settingsRepository.observeGateway().value
        sessionGateway = openingGateway
        state = state.copy(
            connecting = true,
            error = null,
            userText = "",
            partialUserText = "",
            assistantText = "",
            fallback = false,
            durationSec = 0,
            savedConversationId = null,
            savedTurnCount = 0,
            transcriptSaveFailed = false,
            openSavedConversationId = null,
            turnCount = 0,
        )
        turnBase = ""
        reply = ""
        history.clear()
        transcript.clear()
        transcriptSaved = false
        finalSaveQueued = false
        rememberedSavedId = null
        lastRealtimeUserLogged = ""
        lastRealtimeReplyLogged = ""
        connectJob = viewModelScope.launch(Dispatchers.IO) {
            var pendingSession: VoiceSession? = null
            try {
                if (openingGateway.enabled) {
                    // Staged text/camera mode remains usable if realtime isn't explicitly authorized.
                    // No direct or paid fallback request is sent after a failed realtime connection.
                    val realtime = if (openingGateway.speechReady) {
                        try { speechGateway.recentStatus(openingGateway).realtime }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { error(context.getString(R.string.speech_check_failed)) }
                    } else false
                    check(speechGateway.isCurrent(openingGateway)) { context.getString(R.string.gateway_speech_changed) }
                    if (!realtime) {
                        withContext(Dispatchers.Main.immediate) {
                            if (generation != sessionGeneration) return@withContext
                            state = state.copy(connecting = false, connected = true, fallback = true,
                                freeTier = false, error = context.getString(R.string.gateway_realtime_staged_note))
                            startTicker()
                        }
                        return@launch
                    }
                }
                val preferences = settingsRepository.speech()
                // 免费档没有端到端实时语音：直接进入逐轮对话，不去尝试 Seeduplex。
                if (!SpeechRouter.realtimeVoice(preferences)) {
                    withContext(Dispatchers.Main.immediate) {
                        if (generation != sessionGeneration) return@withContext
                        state = state.copy(
                            connecting = false,
                            connected = true,
                            fallback = true,
                            freeTier = true,
                            error = null,
                        )
                        startTicker()
                    }
                    return@launch
                }
                check(speechGateway.isCurrent(openingGateway)) { context.getString(R.string.gateway_speech_changed) }
                val config = settingsRepository.get(ProviderId.DOUBAO)
                check(speechGateway.isCurrent(openingGateway)) { context.getString(R.string.gateway_speech_changed) }
                val speaker = (if (state.voice == VoiceChoice.CLONE) VoiceChoice.FEMALE else state.voice).let { it.speakerId ?: it.ttsSpeakerId }
                val created = client.connect(
                    apiKey = config.speechApiKey.trim(),
                    appId = config.speechAppId.trim(),
                    accessToken = config.speechAccessToken.trim(),
                    voice = speaker,
                    instructions = currentPersonaPrompt(),
                    speed = state.speed,
                    expectedGateway = openingGateway,
                ) { event -> dispatchVoiceEvent(generation, event) }
                pendingSession = created
                withContext(Dispatchers.Main.immediate) {
                    if (generation != sessionGeneration || !speechGateway.isCurrent(openingGateway) || !created.active()) {
                        created.close()
                        pendingSession = null
                        if (generation == sessionGeneration) {
                            sessionGateway = null
                            state = state.copy(connecting = false, connected = false,
                                error = context.getString(R.string.voice_connect_failed))
                        }
                        return@withContext
                    }
                    session = created
                    pendingSession = null
                    // 文档要求：麦克风关闭期间不发静音事件，服务端会因收不到音频超时。
                    created.mute()
                    state = state.copy(connecting = false, connected = true, fallback = false, freeTier = false)
                    startTicker()
                }
            } catch (timeout: TimeoutCancellationException) {
                // 建连超时是失败而不是用户取消：必须让用户看见，并落到兜底链路。
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    if (generation != sessionGeneration) return@withContext
                    state = state.copy(
                        connecting = false,
                        connected = !openingGateway.enabled,
                        holding = false,
                        speaking = false,
                        fallback = !openingGateway.enabled,
                        error = context.getString(R.string.voice_connect_timeout),
                    )
                    if (openingGateway.enabled) sessionGateway = null else startTicker()
                }
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    if (generation == sessionGeneration) {
                        state = state.copy(connecting = false)
                    }
                }
                throw cancelled
            } catch (error: Exception) {
                // 实时语音不可用（未开通/无权限/网络）时，不挡用户：切到兜底链路
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    if (generation != sessionGeneration) return@withContext
                    val detail = error.message?.takeIf { it.isNotBlank() }
                    state = state.copy(
                        connecting = false,
                        connected = !openingGateway.enabled,
                        holding = false,
                        speaking = false,
                        fallback = !openingGateway.enabled,
                        error = detail,
                    )
                    if (openingGateway.enabled) sessionGateway = null else startTicker()
                }
            } finally {
                pendingSession?.close()
            }
        }
    }

    fun stopSession() {
        val shouldPersist = transcript.isNotEmpty() && !transcriptSaved
        sessionGeneration++
        sessionGateway = null
        connectJob?.cancel()
        connectJob = null
        stopCapture()
        stopTicker()
        localJob?.cancel()
        localJob = null
        speechReader.stop()
        session?.close()
        session = null
        player.release()
        state = state.copy(
            connected = false,
            connecting = false,
            holding = false,
            speaking = false,
            durationSec = 0,
            amplitude = 0f,
            fallback = false,
            visionEyeEnabled = false,
        )
        if (shouldPersist) {
            viewModelScope.launch { persistTranscriptLocked() }
        }
    }

    fun setVoice(voice: VoiceChoice) {
        val normalized = if (voice == VoiceChoice.CLONE) VoiceChoice.FEMALE else voice
        state = state.copy(voice = normalized)
        viewModelScope.launch { settingsRepository.editSpeech { it.copy(liveVoice = normalized) } }
        applyAudioSettings()
    }

    fun setSpeed(speed: Int) {
        state = state.copy(speed = speed.coerceIn(-50, 100))
        applyAudioSettings()
    }

    /** 已连接时把音色/语速热更新到当前会话（session.update），无需重新开始。 */
    fun applyAudioSettings() {
        val current = session ?: return
        if (state.fallback) return
        val speaker = (if (state.voice == VoiceChoice.CLONE) VoiceChoice.FEMALE else state.voice).let { it.speakerId ?: it.ttsSpeakerId }
        current.updateAudio(speaker, state.speed)
    }

    private fun startTicker() {
        stopTicker()
        tickerJob = viewModelScope.launch {
            while (currentCoroutineContext().isActive) {
                kotlinx.coroutines.delay(1_000)
                if (!state.connected) break
                state = state.copy(durationSec = state.durationSec + 1)
            }
        }
    }

    private fun stopTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }

    /** 按住：打断当前播报，开始上行音频（实时语音模式）。 */
    fun pressStart(): Boolean {
        val current = session ?: return false
        if (!current.active() || sessionGateway != settingsRepository.observeGateway().value) return false
        player.flush()
        current.cancelResponse()
        current.unmute()
        state = state.copy(holding = true, error = null)
        startCapture(current)
        return true
    }

    /** If authorization/route changes while held, stop capture without committing old audio. */
    fun cancelHold() {
        stopCapture()
        session?.takeIf { it.active() }?.let {
            it.mute()
            it.cancelResponse()
        }
        state = state.copy(holding = false, amplitude = 0f)
    }

    /** 松开：停止采集并让服务端立刻判停。 */
    fun pressEnd() {
        stopCapture()
        val current = session ?: return
        current.commitAudio()
        current.mute()
        state = state.copy(holding = false, amplitude = 0f)
    }

    /** Returns false when no message was sent, so the UI can preserve the draft. */
    fun sendText(text: String): Boolean {
        val content = text.trim()
        if (content.isEmpty()) return false
        if (!state.connected || sessionGateway != settingsRepository.observeGateway().value) {
            state = state.copy(error = context.getString(R.string.voice_need_start))
            return false
        }
        if (state.visionEyeEnabled) {
            val frame = frameCaptureProvider?.invoke()
            if (frame == null) {
                state = state.copy(error = context.getString(R.string.vision_frame_failed))
                return false // Never silently send a text-only question when vision was requested.
            }
            sendLocal(content, frameDataUrl = frame)
            return true
        }
        if (state.fallback) {
            sendLocal(content, frameDataUrl = null)
            return true
        }
        val current = session
        if (current == null || !current.active()) {
            state = state.copy(error = context.getString(R.string.voice_need_start))
            return false
        }
        turnBase = state.assistantText
        reply = ""
        lastRealtimeUserLogged = content
        recordTurn(Role.USER, content)
        state = state.copy(
            userText = appendLine(state.userText, content),
            partialUserText = "",
            error = null,
        )
        current.sendText(content)
        return true
    }

    fun dismissError() { state = state.copy(error = null) }

    /** 兜底链路：豆包识别（返回 WAV 文本）；免费档走免费识别。 */
    fun speechRouteRevision(): Long = settingsRepository.observeGateway().value.revision

    fun recognize(wav: ByteArray, onSuccess: (String) -> Unit, onFailure: (String) -> Unit) {
        val openingGateway = settingsRepository.observeGateway().value
        val generation = sessionGeneration
        viewModelScope.launch {
            try {
                if (!speechGateway.isCurrent(openingGateway) || openingGateway.enabled && !openingGateway.speechReady) {
                    onFailure(context.getString(R.string.gateway_speech_unavailable))
                    return@launch
                }
                val preferences = settingsRepository.speech()
                if (SpeechRouter.asr(preferences) == SpeechRouter.AsrRoute.FREE) {
                    state = state.copy(partialUserText = context.getString(R.string.free_asr_checking))
                    val text = freeRecognizer.transcribe(wav, "zh")
                    state = state.copy(partialUserText = "")
                    if (generation == sessionGeneration && speechGateway.isCurrent(openingGateway)) onSuccess(text)
                    return@launch
                }
                val config = settingsRepository.get(ProviderId.DOUBAO)
                if (!speechGateway.isCurrent(openingGateway)) return@launch
                val apiKey = config.speechApiKey.trim()
                val appId = config.speechAppId.trim()
                val accessToken = config.speechAccessToken.trim()
                if (apiKey.isEmpty() && (appId.isEmpty() || accessToken.isEmpty())) {
                    onFailure(context.getString(R.string.asr_key_missing))
                    return@launch
                }
                state = state.copy(partialUserText = context.getString(R.string.recognizing))
                val text = speechRecognizer.transcribe(
                    apiKey = apiKey,
                    wav = wav,
                    appId = appId,
                    accessToken = accessToken,
                    expectedGateway = openingGateway,
                )
                if (generation == sessionGeneration && speechGateway.isCurrent(openingGateway)) {
                    state = state.copy(partialUserText = "")
                    onSuccess(text)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (generation == sessionGeneration && speechGateway.isCurrent(openingGateway)) {
                    state = state.copy(partialUserText = "")
                    onFailure(error.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.asr_failed))
                }
            }
        }
    }

    private suspend fun pickVisualModel(): Triple<ProviderId, String, com.yuguang.lumo.domain.model.ProviderConfig>? {
        if (settingsRepository.observeGateway().value.enabled) {
            return com.yuguang.lumo.domain.selectGatewayVision(settingsRepository, modelCatalog)
        }
        val speech = settingsRepository.speech()
        val freeLane = speech.tier == SpeechTier.FREE
        val candidates = listOf(ProviderId.GEMINI, ProviderId.DOUBAO, ProviderId.DEEPSEEK, ProviderId.OPENAI)
        if (!freeLane) {
            for (pid in candidates) {
                val cfg = settingsRepository.get(pid)
                if (cfg.apiKey.isBlank()) continue
                val baseModel = cfg.model.ifBlank { pid.defaultModel }
                val visionModel = if (modelCatalog.supportsVision(pid, baseModel)) {
                    baseModel
                } else {
                    pid.models.firstOrNull { it.vision }?.id ?: continue
                }
                return Triple(pid, visionModel, cfg)
            }
        }
        val freeCfg = settingsRepository.get(ProviderId.FREE)
        val freeModel = freeVisionChain.firstOrNull() ?: return null
        return Triple(ProviderId.FREE, freeModel, freeCfg)
    }

    /** 兜底 / 语光灵瞳链路：文本（+可选相机画面帧） → 对话/视觉模型 → 边生成边朗读。 */
    private fun sendLocal(content: String, frameDataUrl: String?) {
        localJob?.cancel()
        speechReader.stop()
        recordTurn(Role.USER, content)
        history += WireMessage(Role.USER, content)
        while (history.size > HISTORY_LIMIT) history.removeAt(0)
        val base = state.assistantText
        state = state.copy(
            userText = appendLine(state.userText, content),
            partialUserText = "",
            error = null,
            speaking = false,
        )
        reply = ""
        val requestMessages = buildList {
            add(WireMessage(Role.SYSTEM, currentPersonaPrompt()))
            val prior = history.dropLast(1)
            addAll(prior)
            add(
                WireMessage(
                    role = Role.USER,
                    text = content,
                    imageDataUrls = listOfNotNull(frameDataUrl),
                ),
            )
        }
        localJob = viewModelScope.launch {
            var failed = false
            val streamSpeaker = speechReader.beginStreaming(
                scope = viewModelScope,
                key = "voice-chat",
                lang = if (isEnglishLocale()) "en" else "zh",
            ) { failure ->
                state = state.copy(error = failure.message, speaking = false)
            }
            try {
                val (provider, model, config) = if (frameDataUrl != null) {
                    pickVisualModel() ?: run {
                        state = state.copy(error = context.getString(R.string.vision_no_model))
                        streamSpeaker.cancel()
                        return@launch
                    }
                } else {
                    val selected = settingsRepository.startingModel()
                    Triple(selected.provider, selected.model, settingsRepository.get(selected.provider))
                }
                if (config.apiKey.isBlank() && provider.requiresKey) {
                    state = state.copy(error = context.getString(R.string.error_api_key_invalid))
                    streamSpeaker.cancel()
                    return@launch
                }
                val llm = providers[provider]
                if (llm == null) {
                    state = state.copy(error = context.getString(R.string.voice_failed))
                    streamSpeaker.cancel()
                    return@launch
                }
                val fallbacks = when {
                    provider != ProviderId.FREE -> emptyList()
                    frameDataUrl != null -> freeVisionChain.filter { it != model }
                    else -> freeFallbackChain.filter { it != model }
                }
                var fed = 0
                llm.stream(
                    apiKey = config.apiKey,
                    baseUrl = config.baseUrl,
                    request = ChatRequest(
                        model = model,
                        messages = requestMessages,
                        fallbackModels = fallbacks,
                        maxOutputTokens = 1_024,
                    ),
                ).catch { error ->
                    failed = true
                    state = state.copy(
                        error = error.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.voice_failed),
                    )
                }.collect { event ->
                    when (event) {
                        is StreamEvent.Delta -> {
                            reply += event.text
                            val shown = if (base.isBlank()) reply else "$base\n$reply"
                            state = state.copy(assistantText = shown, speaking = true)
                            if (reply.length > fed) {
                                streamSpeaker.push(reply.substring(fed))
                                fed = reply.length
                            }
                        }
                        is StreamEvent.Failed -> {
                            failed = true
                            state = state.copy(error = event.message)
                        }
                        else -> Unit
                    }
                }
                if (!failed && reply.isNotBlank()) {
                    recordTurn(Role.ASSISTANT, reply)
                    history += WireMessage(Role.ASSISTANT, reply)
                    while (history.size > HISTORY_LIMIT) history.removeAt(0)
                    streamSpeaker.finish()
                } else {
                    streamSpeaker.cancel()
                    state = state.copy(speaking = false)
                }
            } catch (cancelled: CancellationException) {
                streamSpeaker.cancel()
                throw cancelled
            } catch (error: Exception) {
                streamSpeaker.cancel()
                state = state.copy(
                    error = error.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.voice_failed),
                    speaking = false,
                )
            }
        }
    }

    private fun dispatchVoiceEvent(generation: Int, event: VoiceChatEvent) {
        viewModelScope.launch(Dispatchers.Main.immediate) {
            if (generation != sessionGeneration || sessionGateway != settingsRepository.observeGateway().value) return@launch
            handleOnMain(event)
        }
    }

    private fun handleOnMain(event: VoiceChatEvent) {
        when (event) {
            VoiceChatEvent.SessionStarted -> Unit // connect() publishes the owned session after its terminal gate
            is VoiceChatEvent.UserText -> {
                if (event.final) {
                    turnBase = state.assistantText
                    reply = ""
                    if (event.text.isNotBlank() && event.text.trim() != lastRealtimeUserLogged) {
                        lastRealtimeUserLogged = event.text.trim()
                        recordTurn(Role.USER, event.text)
                    }
                    state = state.copy(
                        userText = appendLine(state.userText, event.text),
                        partialUserText = "",
                    )
                } else {
                    state = state.copy(partialUserText = event.text)
                }
            }
            is VoiceChatEvent.AssistantText -> {
                reply += event.text
                val shown = if (turnBase.isBlank()) reply else "$turnBase\n$reply"
                state = state.copy(assistantText = shown)
            }
            is VoiceChatEvent.Audio -> {
                player.write(event.pcm)
                state = state.copy(speaking = true, amplitude = levelOf(event.pcm))
            }
            VoiceChatEvent.AssistantAudioDone -> {
                val finished = reply.trim()
                if (finished.isNotEmpty() && finished != lastRealtimeReplyLogged) {
                    lastRealtimeReplyLogged = finished
                    recordTurn(Role.ASSISTANT, finished)
                }
                state = state.copy(speaking = false, amplitude = 0f)
            }
            VoiceChatEvent.Ended -> stopSession()
            is VoiceChatEvent.Recoverable -> state = state.copy(error = event.message)
            is VoiceChatEvent.Failed -> {
                if (sessionGateway?.enabled == true) {
                    stopSession()
                    state = state.copy(error = event.message)
                    return
                }
                stopCapture()
                player.release()
                val current = session
                session = null
                current?.close()
                stopTicker()
                state = state.copy(
                    connected = true,
                    connecting = false,
                    holding = false,
                    speaking = false,
                    fallback = true,
                    error = event.message,
                )
            }
        }
    }

    // 录音权限由语音页在开始通话前申请（VoiceChatScreen）；未授权时进入的是
    // 降级的「识别 → 对话 → 朗读」链路，不会到这里开麦。
    @SuppressLint("MissingPermission")
    private fun startCapture(current: VoiceSession) {
        if (captureJob != null) return
        captureJob = viewModelScope.launch(Dispatchers.IO) {
            val min = AudioRecord.getMinBufferSize(
                INPUT_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            val record = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                INPUT_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                min.coerceAtLeast(FRAME_BYTES * 4),
            )
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                withContext(Dispatchers.Main.immediate) {
                    state = state.copy(error = context.getString(R.string.mic_unavailable), holding = false)
                }
                return@launch
            }
            val echo = AcousticEchoCanceler.create(record.audioSessionId)?.also { it.enabled = true }
            val noise = NoiseSuppressor.create(record.audioSessionId)?.also { it.enabled = true }
            try {
                record.startRecording()
                val buffer = ByteArray(FRAME_BYTES)
                var lastLevelAt = 0L
                while (currentCoroutineContext().isActive && current.active()) {
                    val read = record.read(buffer, 0, buffer.size)
                    if (read > 0) {
                        current.appendAudio(buffer.copyOf(read))
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - lastLevelAt >= 80) {
                            lastLevelAt = now
                            val level = levelOf(buffer, read)
                            withContext(Dispatchers.Main.immediate) {
                                state = state.copy(amplitude = level)
                            }
                        }
                    }
                }
            } finally {
                runCatching {
                    record.stop()
                    record.release()
                }
                runCatching { echo?.release() }
                runCatching { noise?.release() }
            }
        }
    }

    private fun stopCapture() {
        captureJob?.cancel()
        captureJob = null
    }

    /** 16bit 单声道 PCM 的 RMS 电平，归一化到 0..1。 */
    private fun levelOf(pcm: ByteArray, length: Int = pcm.size): Float {
        if (length < 2) return 0f
        var sum = 0.0
        var i = 0
        while (i + 1 < length) {
            val sample = ((pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)).toShort().toInt()
            sum += sample.toDouble() * sample
            i += 2
        }
        val rms = kotlin.math.sqrt(sum / (length / 2))
        return (rms / 6000.0).coerceIn(0.0, 1.0).toFloat()
    }

    private fun appendLine(current: String, incoming: String): String {
        val line = incoming.trim()
        if (line.isEmpty()) return current
        return if (current.isEmpty()) line else "$current\n$line"
    }

    override fun onCleared() {
        sessionGeneration++
        connectJob?.cancel()
        connectJob = null
        stopCapture()
        stopTicker()
        localJob?.cancel()
        speechReader.stop()
        session?.close()
        session = null
        player.release()
    }

    /** 24kHz / 单声道 / 16bit 的 PCM 播放器；AudioTrack 调用会阻塞，统一在这条线程上串行执行。 */
    private class PcmPlayer {
        private val lock = Any()
        private var track: AudioTrack? = null
        private val worker = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "voice-playback").apply { isDaemon = true }
        }

        fun write(pcm: ByteArray) {
            if (pcm.isEmpty()) return
            worker.execute { synchronized(lock) { writeNow(pcm) } }
        }

        fun flush() {
            worker.execute {
                synchronized(lock) {
                    runCatching {
                        track?.pause()
                        track?.flush()
                        track?.play()
                    }
                }
            }
        }

        fun release() {
            worker.execute {
                synchronized(lock) {
                    runCatching {
                        track?.pause()
                        track?.flush()
                        track?.stop()
                    }
                    runCatching { track?.release() }
                    track = null
                }
            }
        }

        private fun writeNow(pcm: ByteArray) {
            val current = track ?: AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(OUTPUT_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(
                    AudioTrack.getMinBufferSize(
                        OUTPUT_RATE,
                        AudioFormat.CHANNEL_OUT_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                    ).coerceAtLeast(OUTPUT_RATE),
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
                .also {
                    it.play()
                    track = it
                }
            current.write(pcm, 0, pcm.size)
        }
    }

    private companion object {
        const val INPUT_RATE = 16_000
        const val OUTPUT_RATE = 24_000
        const val HISTORY_LIMIT = 12

        /** 20ms 一包：16000 × 0.02 × 2 字节。 */
        const val FRAME_BYTES = 640
    }
}
