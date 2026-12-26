package com.yuguang.lumo.ui.voice

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yuguang.lumo.BuildConfig
import com.yuguang.lumo.R
import com.yuguang.lumo.data.SpeechReader
import com.yuguang.lumo.data.SpeechRouter
import com.yuguang.lumo.data.local.AppDatabase
import com.yuguang.lumo.data.remote.DoubaoAsrClient
import com.yuguang.lumo.data.remote.DoubaoVoiceChatClient
import com.yuguang.lumo.data.remote.GatewaySpeechClient
import com.yuguang.lumo.data.remote.VoiceChatEvent
import com.yuguang.lumo.data.remote.VoiceSession
import com.yuguang.lumo.data.remote.free.FreeAsrClient
import com.yuguang.lumo.domain.LlmProvider
import com.yuguang.lumo.domain.ModelCatalogRepository
import com.yuguang.lumo.domain.SettingsRepository
import com.yuguang.lumo.domain.model.ChatRequest
import com.yuguang.lumo.domain.model.GatewayConfig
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
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class VoiceChatUiState(
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val holding: Boolean = false,
    val micReady: Boolean = false,
    val waitingForAnswer: Boolean = false,
    val recoveryEnabled: Boolean = false,
    val recovering: Boolean = false,
    val speaking: Boolean = false,
    /** 当前音频电平 0..1，用来驱动光球与声波。 */
    val amplitude: Float = 0f,
    val turns: List<Pair<Role, String>> = emptyList(),
    val partialUserText: String = "",
    val partialAnswer: String = "",
    val error: String? = null,
    val voice: VoiceChoice = VoiceChoice.FEMALE,
    val speed: Int = 0,
    val durationSec: Int = 0,
    /** 直连实时语音不可用时，切换到识别、对话和朗读。私有网关保持原路由。 */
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
    private val recoveryPrefs: SharedPreferences,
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
    private val microphone = VoiceMicrophone(context)
    private val captureSlot = Mutex()
    private var micTurn: MicrophoneTurn? = null
    private var exchange: VoiceReply? = null
    private val commits = VoiceCommits()
    private var responseTimer: Job? = null
    private var recoveryJob: Job? = null
    private var recoveryTurn = 0
    private var readingRecovered = false
    private var lastProgress = 0L
    private var localJob: Job? = null
    private val player = VoicePlayback(viewModelScope) { success ->
        state = state.copy(
            speaking = false, amplitude = 0f,
            error = if (success) state.error else context.getString(R.string.voice_output_failed),
        )
    }
    /** 递增后丢弃迟到的 connect / 事件，避免挂断后会话「复活」。 */
    private var sessionGeneration = 0

    private var reply = ""
    private var tickerJob: Job? = null
    private val history = mutableListOf<WireMessage>()
    private val transcript get() = state.turns
    private var transcriptSaved = false
    private var finalSaveQueued = false
    private var rememberedSavedId: Long? = null
    private var lastRealtimeUserLogged = ""
    private var frameCaptureProvider: (() -> String?)? = null

    init {
        viewModelScope.launch {
            settingsRepository.observeGateway().collect { gateway ->
                state = state.copy(recoveryEnabled = gateway.speechReady &&
                    recoveryPrefs.getBoolean(recoveryPreference(gateway), false))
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

    private fun recoveryPreference(gateway: GatewayConfig): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest((gateway.origin + "\u0000" + gateway.token).toByteArray())
        return "voice_assist_" + android.util.Base64.encodeToString(digest, android.util.Base64.NO_WRAP)
    }

    fun setRecovery(enabled: Boolean) {
        val route = settingsRepository.observeGateway().value
        if (!route.speechReady || state.connected || state.connecting) return
        recoveryPrefs.edit { putBoolean(recoveryPreference(route), enabled) }
        state = state.copy(recoveryEnabled = enabled)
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
        transcriptSaved = false
        state = state.copy(
            turns = transcript + (role to clean),
            partialUserText = if (role == Role.USER) "" else state.partialUserText,
            partialAnswer = if (role == Role.ASSISTANT) "" else state.partialAnswer,
        )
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
            turns = emptyList(),
            partialUserText = "",
            partialAnswer = "",
            fallback = false,
            durationSec = 0,
            savedConversationId = null,
            savedTurnCount = 0,
            transcriptSaveFailed = false,
            openSavedConversationId = null,
        )
        reply = ""
        history.clear()
        transcriptSaved = false
        finalSaveQueued = false
        rememberedSavedId = null
        lastRealtimeUserLogged = ""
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
                    recoverMisses = state.recoveryEnabled && openingGateway.enabled &&
                        recoveryPrefs.getBoolean(recoveryPreference(openingGateway), false),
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
                    // No microphone frames are sent between presses.
                    check(created.mute()) { context.getString(R.string.voice_connect_failed) }
                    session = created
                    pendingSession = null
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
                        holding = false, micReady = false,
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
                        holding = false, micReady = false,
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

    fun hangUp() = stopSession(userRequested = true)

    fun stopSession() = stopSession(userRequested = false)

    private fun stopSession(userRequested: Boolean) {
        commitVisibleAnswer()
        val shouldPersist = transcript.isNotEmpty() && !transcriptSaved
        sessionGeneration++
        commits.clear()
        sessionGateway = null
        connectJob?.cancel()
        connectJob = null
        stopCapture()
        clearExchange()
        stopTicker()
        localJob?.cancel()
        localJob = null
        speechReader.stop()
        if (userRequested) session?.hangUp() else session?.close()
        session = null
        player.cancel()
        state = state.copy(
            connected = false,
            connecting = false,
            holding = false, micReady = false,
            waitingForAnswer = false,
            speaking = false,
            partialUserText = "",
            durationSec = 0,
            error = if (userRequested) null else state.error,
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

    private fun clearExchange() {
        recoveryJob?.cancel()
        recoveryJob = null
        recoveryTurn = 0
        readingRecovered = false
        if (state.recovering) state = state.copy(recovering = false)
        responseTimer?.cancel()
        responseTimer = null
        exchange = null
    }

    private fun commitVisibleAnswer() {
        // Retain the part already shown when a new press interrupts playback.
        val shown = state.partialAnswer.trim()
        if (shown.isNotEmpty()) recordTurn(Role.ASSISTANT, shown)
    }

    private fun beginExchange(current: VoiceSession, fromMic: Boolean): Boolean {
        commitVisibleAnswer()
        val interrupted = exchange?.expectingOutput == true
        clearExchange()
        player.cancel()
        if (!current.cancelResponse()) {
            failTransport()
            return false
        }
        exchange = VoiceReply(fromMic, interrupted)
        reply = ""
        lastRealtimeUserLogged = ""
        state = state.copy(
            holding = fromMic, micReady = false, speaking = false, waitingForAnswer = !fromMic,
            partialUserText = "", amplitude = 0f, error = null,
        )
        return true
    }

    fun pressStart(): Boolean {
        val current = session ?: return false
        if (micTurn != null || !current.active() || sessionGateway != settingsRepository.observeGateway().value) return false
        if (!beginExchange(current, fromMic = true)) return false
        player.hold()
        startCapture(current)
        return true
    }

    fun cancelHold() {
        if (micTurn == null) return
        val end = stopCapture()
        player.cancel()
        clearExchange()
        if (end == MicrophoneTurn.End.FAILED) {
            failTransport()
            return
        }
        state = state.copy(
            holding = false, micReady = false, speaking = false,
            waitingForAnswer = false, partialUserText = "", amplitude = 0f,
        )
    }

    fun pressEnd() {
        if (micTurn == null) return
        if (BuildConfig.DEBUG) Log.d("LumoVoice", "press released")
        // The full-duplex provider can decide that the question ended before
        // the finger is lifted. Mute then, without submitting the same speech twice.
        val end = stopCapture(submit = exchange?.answered != true)
        state = state.copy(holding = false, micReady = false, amplitude = 0f)
        when (end) {
            MicrophoneTurn.End.SUBMITTED, MicrophoneTurn.End.CANCELLED -> {
                val turn = exchange ?: return
                player.unhold()
                commits.submitted(turn, sentCommit = end == MicrophoneTurn.End.SUBMITTED)
                publishTranscript(turn)
                if (reply.isNotEmpty()) showReply()
                if (turn.expectingOutput) waitForResponse() else finishAnswer(final = !turn.open)
            }
            MicrophoneTurn.End.EMPTY -> {
                player.cancel()
                clearExchange()
                state = state.copy(error = context.getString(R.string.voice_press_longer))
            }
            MicrophoneTurn.End.FAILED -> failTransport()
            else -> Unit
        }
    }

    private fun waitForResponse() {
        val turn = exchange ?: return
        if (!turn.expectingOutput) return
        state = state.copy(waitingForAnswer = turn.waiting, speaking = player.playing)
        lastProgress = SystemClock.elapsedRealtime()
        responseTimer?.cancel()
        responseTimer = viewModelScope.launch {
            while (exchange === turn && turn.expectingOutput) {
                val remaining = RESPONSE_IDLE_MS - (SystemClock.elapsedRealtime() - lastProgress)
                if (remaining > 0) {
                    delay(remaining)
                    continue
                }
                if (session?.cancelResponse() == false) {
                    failTransport()
                    return@launch
                }
                exchange = null
                player.cancel()
                state = state.copy(
                    waitingForAnswer = false, speaking = false, partialUserText = "", amplitude = 0f,
                    error = context.getString(R.string.voice_reply_timeout),
                )
                return@launch
            }
        }
    }

    private fun failTransport() {
        stopSession()
        state = state.copy(error = context.getString(R.string.voice_connect_failed))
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
        if (micTurn != null || !beginExchange(current, fromMic = false)) return false
        if (!current.sendText(content)) {
            failTransport()
            return false
        }
        lastRealtimeUserLogged = content
        recordTurn(Role.USER, content)
        state = state.copy(
            partialUserText = "",
            error = null,
        )
        waitForResponse()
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
        commitVisibleAnswer()
        localJob?.cancel()
        speechReader.stop()
        recordTurn(Role.USER, content)
        history += WireMessage(Role.USER, content)
        while (history.size > HISTORY_LIMIT) history.removeAt(0)
        state = state.copy(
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
                            state = state.copy(partialAnswer = reply, speaking = true)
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

    private fun publishTranscript(turn: VoiceReply) {
        val text = turn.takeTranscript() ?: return
        if (text != lastRealtimeUserLogged) {
            lastRealtimeUserLogged = text
            recordTurn(Role.USER, text)
        }
        state = state.copy(partialUserText = "")
    }

    private fun showReply() {
        state = state.copy(partialAnswer = reply, waitingForAnswer = false)
    }

    private fun finishAnswer(final: Boolean) {
        player.finish()
        if (state.holding) return
        // The text tail may follow output_audio.done. Keep it in one bubble
        // until response.done, a new question, or a hang-up commits it.
        if (final) commitVisibleAnswer()
        state = state.copy(speaking = player.playing, waitingForAnswer = false, amplitude = 0f)
    }

    private fun requestRecovery(): Boolean {
        val current = session ?: return false
        if (!state.recoveryEnabled || !current.canRecover || state.holding || state.visionEyeEnabled ||
            state.fallback || sessionGateway != settingsRepository.observeGateway().value) return false
        val id = current.recoverOnce() ?: return false
        recoveryTurn = id
        state = state.copy(recovering = true, waitingForAnswer = true, partialUserText = "", error = null)
        recoveryJob = viewModelScope.launch {
            delay(8_500)
            if (recoveryTurn == id && session === current) failRecovery()
        }
        return true
    }

    private fun failRecovery() {
        recoveryTurn = 0
        state = state.copy(
            recovering = false, waitingForAnswer = false, partialUserText = "",
            error = context.getString(R.string.voice_no_speech),
        )
    }

    /** The realtime text command speaks a supplied answer. Generate the answer
     * first, on the authenticated gateway, without switching to a free route. */
    private fun answerRecovered(question: String) {
        val current = session ?: return failRecovery()
        val route = sessionGateway ?: return failRecovery()
        val original = exchange ?: return failRecovery()
        if (!route.speechReady || !current.active() || !speechGateway.isCurrent(route)) return failRecovery()
        val prompt = currentPersonaPrompt() + if (isEnglishLocale()) {
            " Answer conversationally in one or two concise sentences without Markdown."
        } else {
            " 用一两句简短的口语直接回答最后一个问题，不用 Markdown。"
        }
        recordTurn(Role.USER, question)
        val messages = listOf(WireMessage(Role.SYSTEM, prompt)) +
            transcript.takeLast(7).map { (role, text) -> WireMessage(role, text.take(800)) }
        val valid = { exchange === original && session === current && current.active() &&
            speechGateway.isCurrent(route) && state.connected && state.recovering }
        recoveryJob = viewModelScope.launch {
            try {
                val answer = withTimeout(14_000L) {
                    val chosen = settingsRepository.startingModel()
                    val provider = if (chosen.provider == ProviderId.DEEPSEEK) ProviderId.DEEPSEEK else ProviderId.DOUBAO
                    val config = settingsRepository.get(provider)
                    check(valid() && config.apiKey == route.token)
                    val preferred = if (provider == chosen.provider) chosen.model else config.model
                    val visible = modelCatalog.observe(provider).first().filterNot { it.imageGen }
                    val model = visible.firstOrNull { it.id == preferred }?.id
                        ?: visible.firstOrNull { it.id == provider.defaultModel }?.id
                        ?: visible.firstOrNull()?.id ?: preferred.ifBlank { provider.defaultModel }
                    val output = StringBuilder()
                    val llm = checkNotNull(providers[provider])
                    llm.stream(
                        apiKey = config.apiKey, baseUrl = config.baseUrl,
                        request = ChatRequest(model = model, messages = messages, maxOutputTokens = 256),
                    ).collect { delta ->
                        check(valid())
                        when (delta) {
                            is StreamEvent.Delta -> {
                                output.append(delta.text)
                                check(output.length <= 4096)
                                state = state.copy(partialAnswer = output.toString())
                            }
                            is StreamEvent.Failed -> error("Recovery chat failed")
                            else -> Unit
                        }
                    }
                    output.toString().trim().take(950).also { check(it.isNotBlank()) }
                }
                if (!valid()) return@launch
                state = state.copy(partialAnswer = "")
                recordTurn(Role.ASSISTANT, answer)
                readingRecovered = true
                reply = ""
                exchange = VoiceReply(microphone = false, interrupted = false).also { it.acceptText() }
                state = state.copy(recovering = false, waitingForAnswer = false)
                if (!current.sendText(answer)) failTransport() else {
                    if (BuildConfig.DEBUG) Log.d("LumoVoice", "recovery answer sent")
                    waitForResponse()
                }
            } catch (_: TimeoutCancellationException) {
                if (valid()) recoveryAnswerFailed()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (valid()) recoveryAnswerFailed()
            }
        }
    }

    private fun recoveryAnswerFailed() {
        state = state.copy(
            recovering = false, waitingForAnswer = false, partialAnswer = "",
            error = context.getString(R.string.voice_recovery_failed),
        )
    }

    private fun finishExchange(turn: VoiceReply) {
        val outcome = turn.finish() ?: return
        session?.responseEnded()
        responseTimer?.cancel()
        finishAnswer(final = true)
        if (outcome == VoiceReply.Outcome.NO_SPEECH && turn.microphone && requestRecovery()) return
        val message = when (outcome) {
            VoiceReply.Outcome.COMPLETE -> state.error
            VoiceReply.Outcome.NO_SPEECH -> context.getString(R.string.voice_no_speech)
            VoiceReply.Outcome.NO_ANSWER -> context.getString(R.string.voice_no_answer)
        }
        if (!state.holding) state = state.copy(error = message, partialUserText = "")
    }

    private fun handleOnMain(event: VoiceChatEvent) {
        val turn = exchange
        when (event) {
            VoiceChatEvent.SessionStarted -> Unit
            is VoiceChatEvent.Recovered -> {
                if (recoveryTurn == 0 || event.turn != recoveryTurn || !state.recovering) return
                recoveryTurn = 0
                recoveryJob?.cancel()
                if (event.text.isEmpty()) failRecovery() else answerRecovered(event.text)
            }
            VoiceChatEvent.RecognitionStarted -> turn?.recognitionStarted()
            VoiceChatEvent.ResponseCancelled -> turn?.cancellationReceived()
            VoiceChatEvent.AudioCommitted -> {
                if (!commits.acknowledge(turn)) return
                if (turn?.pendingEmptyEnd == true) {
                    viewModelScope.launch {
                        delay(EMPTY_REPLY_GRACE_MS)
                        if (exchange === turn && turn.pendingEmptyEnd) finishExchange(turn)
                    }
                }
            }
            is VoiceChatEvent.UserText -> {
                if (turn?.open != true || !turn.microphone) return
                val spoken = event.text.ifBlank { state.partialUserText }.trim()
                if (!turn.transcript(spoken, event.final)) return
                lastProgress = SystemClock.elapsedRealtime()
                state = state.copy(partialUserText = spoken)
                if (event.final) publishTranscript(turn)
            }
            is VoiceChatEvent.AssistantText -> {
                if (readingRecovered || turn?.acceptText() != true) return
                lastProgress = SystemClock.elapsedRealtime()
                reply += event.text
                if (!state.holding) showReply()
            }
            is VoiceChatEvent.Audio -> {
                if (turn?.acceptAudio() != true) return
                lastProgress = SystemClock.elapsedRealtime()
                player.write(event.pcm)
                if (!state.holding) {
                    state = state.copy(speaking = player.playing, waitingForAnswer = false,
                        amplitude = if (player.playing) levelOf(event.pcm) else 0f)
                }
            }
            VoiceChatEvent.AssistantAudioDone -> if (turn?.endAudio() == true) {
                responseTimer?.cancel()
                finishAnswer(final = false)
            }
            VoiceChatEvent.ResponseDone -> if (turn != null) finishExchange(turn)
            VoiceChatEvent.Ended -> stopSession()
            is VoiceChatEvent.Recoverable -> {
                if (state.holding || turn?.acceptsEvents == false) return
                session?.responseEnded()
                player.cancel()
                clearExchange()
                state = state.copy(error = event.message, waitingForAnswer = false, speaking = false, partialUserText = "")
            }
            is VoiceChatEvent.Failed -> {
                if (sessionGateway?.enabled == true) {
                    stopSession()
                    state = state.copy(error = event.message)
                    return
                }
                stopCapture()
                commits.clear()
                clearExchange()
                player.cancel()
                val current = session
                session = null
                current?.close()
                stopTicker()
                state = state.copy(
                    connected = true,
                    connecting = false,
                    holding = false, micReady = false,
                    speaking = false,
                    fallback = true,
                    waitingForAnswer = false,
                    error = event.message,
                )
            }
        }
    }

    private fun startCapture(current: VoiceSession) {
        val turn = MicrophoneTurn(current)
        micTurn = turn
        captureJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                captureSlot.withLock {
                    microphone.capture(turn) { level ->
                        // Do not make the 20 ms recording loop wait on rendering.
                        launch(Dispatchers.Main.immediate) {
                            if (micTurn === turn) state = state.copy(micReady = true, amplitude = level)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                withContext(Dispatchers.Main.immediate) {
                    if (micTurn !== turn) return@withContext
                    micTurn = null
                    captureJob = null
                    player.cancel()
                    clearExchange()
                    if (turn.finish(submit = false) == MicrophoneTurn.End.FAILED) {
                        failTransport()
                    } else {
                        state = state.copy(holding = false, micReady = false, amplitude = 0f, waitingForAnswer = false,
                            error = context.getString(R.string.mic_unavailable))
                    }
                }
            }
        }
    }

    private fun stopCapture(submit: Boolean = false): MicrophoneTurn.End? {
        val turn = micTurn
        micTurn = null
        captureJob?.cancel()
        captureJob = null
        return turn?.finish(submit)
    }

    private fun levelOf(pcm: ByteArray): Float = (rmsPcm16(pcm) / 6000f).coerceIn(0f, 1f)

    override fun onCleared() {
        sessionGeneration++
        connectJob?.cancel()
        connectJob = null
        stopCapture()
        clearExchange()
        stopTicker()
        localJob?.cancel()
        speechReader.stop()
        session?.close()
        session = null
        player.cancel()
    }

    private companion object {
        const val EMPTY_REPLY_GRACE_MS = 1_500L
        const val RESPONSE_IDLE_MS = 15_000L
        const val HISTORY_LIMIT = 12
    }
}
