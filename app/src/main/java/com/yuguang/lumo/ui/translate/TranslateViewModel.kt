package com.yuguang.lumo.ui.translate

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yuguang.lumo.R
import com.yuguang.lumo.data.PhotoTranslator
import com.yuguang.lumo.data.TranslationPhotoFiles
import com.yuguang.lumo.data.SpeechReader
import com.yuguang.lumo.data.SpeechRouter
import com.yuguang.lumo.data.TranslateSeedBus
import com.yuguang.lumo.data.local.TranslationDao
import com.yuguang.lumo.data.local.TranslationEntity
import com.yuguang.lumo.data.remote.AstEvent
import com.yuguang.lumo.data.remote.DoubaoAsrClient
import com.yuguang.lumo.data.remote.DoubaoAstClient
import com.yuguang.lumo.data.remote.DoubaoTranslateClient
import com.yuguang.lumo.data.remote.free.FreeAsrClient
import com.yuguang.lumo.data.remote.free.FreeInterpreterClient
import com.yuguang.lumo.data.remote.free.FreeTranslateClient
import com.yuguang.lumo.domain.SettingsRepository
import com.yuguang.lumo.domain.model.DEFAULT_TRANSLATION_MODEL
import com.yuguang.lumo.domain.model.GatewayConfig
import com.yuguang.lumo.data.remote.GatewaySpeechClient
import com.yuguang.lumo.data.remote.MemberClient
import com.yuguang.lumo.data.remote.ManagedSpeechFeature
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.SpeechPreferences
import com.yuguang.lumo.domain.model.VoiceChoice
import com.yuguang.lumo.domain.model.freeLivePairError
import com.yuguang.lumo.domain.model.FaceDirection
import com.yuguang.lumo.domain.model.FaceTurn
import com.yuguang.lumo.domain.model.livePairError
import com.yuguang.lumo.ui.chat.VoicePhase
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import java.io.File

enum class TranslateTab { Text, Live, Photo, Face }

enum class LivePhase { Idle, Connecting, Listening, Ended }

data class TranslateUiState(
    val tab: TranslateTab = TranslateTab.Text,
    val textSource: String = "zh",
    val textTarget: String = "en",
    val model: String = DEFAULT_TRANSLATION_MODEL,
    val editor: TextFieldValue = TextFieldValue(),
    val output: String = "",
    internal val onResultDrawn: (() -> Unit)? = null,
    val previewEnabled: Boolean = false,
    val previewLoaded: Boolean = false,
    val previewPending: Boolean = false,
    val translating: Boolean = false,
    val savePending: Boolean = false,
    val saved: Boolean = false,
    val canUndoWord: Boolean = false,
    val deletingRecords: Boolean = false,
    val historyNotice: String? = null,
    val liveSourceLang: String = "zh",
    val liveTargetLang: String = "en",
    val liveVoice: VoiceChoice = VoiceChoice.FEMALE,
    val livePhase: LivePhase = LivePhase.Idle,
    val hearing: Boolean = true,
    val liveSaved: Boolean = false,
    val liveMonitor: LiveMonitor = LiveMonitor(),
    val captionLanguage: String = "",
    val sourceCaption: String = "",
    val targetCaption: String = "",
    val sourcePartial: String = "",
    val targetPartial: String = "",
    val records: List<TranslationEntity> = emptyList(),
    val speakingKey: String? = null,
    val message: String? = null,
    val offerLocalFor: String? = null,
    val voicePhase: VoicePhase = VoicePhase.Idle,
    /** 当前档位；翻译页据此提示免费链路的语种与延迟边界。 */
    val tier: com.yuguang.lumo.domain.model.SpeechTier = com.yuguang.lumo.domain.model.SpeechTier.PAID,
    /** 图片翻译：所选图片、逐行结果与本次使用的模型信息。 */
    val photoUri: android.net.Uri? = null,
    val photoLines: List<com.yuguang.lumo.data.PhotoLine> = emptyList(),
    val photoRunning: Boolean = false,
    val photoPreparing: Boolean = false,
    val photoModel: String = "",
    val photoElapsed: Long = 0,
    val photoFallback: Boolean = false,
    /** 面对面：已定稿的发言对，按发生顺序。 */
    val faceTurns: List<FaceTurn> = emptyList(),
    /** 面对面的会话状态；Listening 表示麦克风正开着。 */
    val facePhase: LivePhase = LivePhase.Idle,
    /** 我方语言：决定每句话归到「我方」还是「对方」卡片。 */
    val faceMyLang: String = "zh",
    /** 本次会话的输入语言（谁在被听）。 */
    val faceFrom: String = "zh",
    /** 本次会话的输出语言；未锁定时恒等于 faceFrom 的另一边。 */
    val faceTo: String = "en",
    /** 锁定目标语言：关闭自动配对后用户可以手选。 */
    val faceLocked: Boolean = false,
    /** 正在识别/翻译、还没定稿的一句。 */
    val facePending: FaceTurn? = null,
) {
    val input: String get() = editor.text
    val composing: Boolean get() = editor.composition != null
}

private fun editorAtEnd(text: String) = TextFieldValue(text, TextRange(text.length))

@HiltViewModel
class TranslateViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val translations: TranslationDao,
    private val translator: DoubaoTranslateClient,
    private val interpreter: DoubaoAstClient,
    private val speechGateway: GatewaySpeechClient,
    private val memberClient: MemberClient,
    private val speechRecognizer: DoubaoAsrClient,
    private val freeRecognizer: FreeAsrClient,
    private val freeTranslator: FreeTranslateClient,
    private val freeInterpreter: FreeInterpreterClient,
    private val photoTranslator: PhotoTranslator,
    private val translateSeedBus: TranslateSeedBus,
    private val speechReader: SpeechReader,
) : ViewModel() {
    var state by mutableStateOf(TranslateUiState())
        private set
    private var replySource by mutableStateOf<TranslationReplySource?>(null)
    internal val pendingReply: TranslationReplySource?
        get() = replySource?.takeIf { it.matches(memberClient.sessionRevision.value, speechRouteRevision()) }

    internal var liveSelection by mutableStateOf<LiveSelection?>(null)
        private set
    private var closingLive: Job? = null
    private var liveJob: Job? = null
    @Volatile private var liveAudio: LiveDuplexAudio? = null
    @Volatile private var liveRecorder: LiveCaptionRecorder? = null
    private var liveGateway: GatewayConfig? = null
    private var autoTranslateJob: Job? = null
    /** 在飞的文字翻译；换输入/清空时取消，结果回写前还要比一次代次。 */
    private var textJob: Job? = null
    private val queue = TranslationQueue()
    private val cadence = TranslationCadence()
    private var lastTranslation: TranslationKey? = null
    private val previews = TranslationPreviewCache()
    private var textRoute = settingsRepository.observeGateway().value
    private var textSession = memberClient.sessionRevision.value
    private var directProviders = settingsRepository.observeDirectAll().value
    private var manualDirection = false
    private var undoWord: Pair<String, Boolean>? = null
    private var editorVersion = 0L
    private var inputConfirmedAt = 0L
    private var previewTriggeredAt = 0L
    private var explicitTab = false
    private var editedBeforePreviewLoaded = false
    private val uiPreferences by lazy { context.getSharedPreferences("translation_ui", Context.MODE_PRIVATE) }
    private fun key(text: String) = TranslationKey(
        text, state.textSource, state.textTarget, state.model, state.tier, speechRouteRevision(),
        memberClient.sessionRevision.value,
    )
    private val photoRequests = LatestPhotoRequest()
    private val photoFiles = TranslationPhotoFiles(context)
    private var photoPreparation: Job? = null
    private var photoSelection = 0L
    private var preparedPhoto: File? = null
    private var faceJob: Job? = null
    @Volatile private var faceAudio: Channel<ByteArray>? = null
    private var faceGateway: GatewayConfig? = null
    private val player = LivePlayer()
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var previousAudioMode = AudioManager.MODE_NORMAL
    private var routeChanged = false

    init {
        state = state.copy(liveMonitor = LiveMonitor(
            managed = settingsRepository.observeGateway().value.enabled,
            captionsOnly = uiPreferences.getBoolean("live_captions_only", false),
        ))
        viewModelScope.launch { photoFiles.sweepExpired() }
        viewModelScope.launch {
            val (enablePreview, restoredTab) = withContext(Dispatchers.IO) {
                val stored = uiPreferences.getString("last_tab", null)
                uiPreferences.getBoolean("preview", true) to TranslateTab.entries.find { it.name == stored }
            }
            // An explicit tab tap, camera action or /translate must win over a slow preferences read.
            val restore = !explicitTab && state.input.isBlank() && state.voicePhase == VoicePhase.Idle
            state = state.copy(
                previewEnabled = enablePreview,
                previewLoaded = true,
                tab = if (restore) restoredTab ?: state.tab else state.tab,
            )
            if (state.tab == TranslateTab.Live) warmLiveGateway()
            if (editedBeforePreviewLoaded && !state.translating && state.output.isBlank()) {
                scheduleAutoTranslate()
            }
        }
        viewModelScope.launch {
            settingsRepository.observeGateway().collect { gateway ->
                refreshTextRoute()
                if (liveGateway?.let { it != gateway } == true) {
                    stopLive()
                    state = state.copy(message = context.getString(R.string.gateway_speech_changed))
                }
                if (state.liveMonitor.managed != gateway.enabled) {
                    state = state.copy(liveMonitor = state.liveMonitor.copy(managed = gateway.enabled, continuous = false))
                }
                if (faceGateway?.let { it != gateway } == true) {
                    stopFace()
                    state = state.copy(message = context.getString(R.string.gateway_speech_changed))
                }
            }
        }
        viewModelScope.launch {
            settingsRepository.observeDirectAll().collect { refreshTextRoute() }
        }
        viewModelScope.launch {
            memberClient.sessionRevision.collect { refreshTextRoute() }
        }
        val seed = translateSeedBus.consume()
        if (!seed.isNullOrBlank()) explicitTab = true
        viewModelScope.launch {
            var first = true
            settingsRepository.observeSpeech().collect { preferences ->
                if (preferences.textTarget != state.textTarget) invalidatePhotoResult()
                if (preferences.tier != state.tier || preferences.translationModel != state.model ||
                    preferences.textSource != state.textSource || preferences.textTarget != state.textTarget) {
                    invalidateText()
                }
                state = state.copy(
                    tier = preferences.tier,
                    textSource = preferences.textSource,
                    textTarget = preferences.textTarget,
                    model = preferences.translationModel,
                    liveSourceLang = preferences.liveSource,
                    liveTargetLang = preferences.liveTarget,
                    liveVoice = preferences.liveVoice,
                )
                if (first) {
                    first = false
                    // Resolve the current speech tier and direction before consuming the command.
                    if (!seed.isNullOrBlank() && state.input.isBlank()) {
                        inputConfirmedAt = SystemClock.elapsedRealtime()
                        state = state.copy(tab = TranslateTab.Text, editor = editorAtEnd(seed), message = null)
                        translate(save = true)
                    }
                }
            }
        }
        viewModelScope.launch {
            translations.observeAll().collect { state = state.copy(records = it) }
        }
        viewModelScope.launch {
            speechReader.speaking.collect { state = state.copy(speakingKey = it) }
        }
    }

    fun selectTab(tab: TranslateTab, rememberChoice: Boolean = true) {
        if (state.livePhase.active || state.facePhase.active) {
            state = state.copy(message = context.getString(R.string.end_live_first))
            return
        }
        explicitTab = true
        if (state.tab != tab) {
            closeReply()
            if (state.liveMonitor.continuous) state = state.copy(liveMonitor = state.liveMonitor.copy(continuous = false))
        }
        if (rememberChoice) uiPreferences.edit().putString("last_tab", tab.name).apply()
        if (tab != TranslateTab.Text && state.tab == TranslateTab.Text) {
            closeReply()
            pausePreview()
        }
        if (tab != TranslateTab.Photo && state.tab == TranslateTab.Photo) clearPhoto()
        state = state.copy(tab = tab, message = null)
        if (tab == TranslateTab.Live) warmLiveGateway()
    }

    private fun warmLiveGateway() {
        val gateway = settingsRepository.observeGateway().value
        if (!gateway.enabled || !gateway.speechReady) return
        viewModelScope.launch {
            runCatching { speechGateway.recentStatus(gateway, ttlNanos = 90_000_000_000L, backgroundWarm = true) }
        }
    }

    /** Gallery selection prepares a preview only; a camera action explicitly requests translation. */
    fun selectPhoto(uri: android.net.Uri?) {
        if (uri != null) {
            selectTab(TranslateTab.Photo, rememberChoice = false)
            if (state.tab != TranslateTab.Photo) return
            preparePhoto(uri, captured = false)
        }
    }

    fun newCaptureUri(): android.net.Uri = photoFiles.newCapture()
    fun discardCapture(uri: android.net.Uri?) { if (uri != null) photoFiles.deleteCapture(uri) }
    fun acceptCapture(uri: android.net.Uri) {
        selectTab(TranslateTab.Photo)
        preparePhoto(uri, captured = true)
    }

    private fun preparePhoto(uri: android.net.Uri, captured: Boolean) {
        clearPhoto()
        if (state.tab != TranslateTab.Photo) {
            if (captured) photoFiles.deleteCapture(uri)
            return
        }
        val token = photoSelection
        val destination = photoFiles.newPreview()
        state = state.copy(photoPreparing = true, message = null)
        photoPreparation = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                if (!photoFiles.prepare(uri, destination)) error(context.getString(R.string.photo_image_missing))
                if (token != photoSelection) return@launch
                preparedPhoto = destination
                state = state.copy(photoUri = android.net.Uri.fromFile(destination), photoPreparing = false)
                if (captured) translatePhoto()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (token == photoSelection) {
                    state = state.copy(photoPreparing = false, message = context.getString(R.string.photo_image_missing))
                }
            } finally {
                if (preparedPhoto != destination) destination.delete()
                if (captured) photoFiles.deleteCapture(uri)
            }
        }
    }

    fun clearPhoto() {
        ++photoSelection
        photoPreparation?.cancel()
        photoPreparation = null
        invalidatePhotoResult()
        preparedPhoto?.delete()
        preparedPhoto = null
        state = state.copy(photoUri = null, photoPreparing = false, message = null)
    }

    fun cancelPhoto() {
        if (state.photoPreparing) clearPhoto()
        else invalidatePhotoResult()
    }

    private fun invalidatePhotoResult() {
        if (state.tab == TranslateTab.Photo) closeReply()
        photoRequests.invalidate()
        state = state.copy(
            photoRunning = false,
            photoLines = emptyList(),
            photoModel = "",
            photoElapsed = 0,
            photoFallback = false,
        )
    }

    /** 图片翻译：发起一次视觉模型请求，并把结果写入翻译记录。 */
    fun translatePhoto() {
        val photo = preparedPhoto
        if (photo == null) {
            state = state.copy(message = context.getString(R.string.photo_need_image))
            return
        }
        if (state.photoRunning || state.photoPreparing) return
        val target = state.textTarget.ifBlank { "en" }
        val label = languageLabel(target)
        invalidatePhotoResult()
        state = state.copy(photoRunning = true, message = null)
        photoRequests.start(viewModelScope, load = { photoTranslator.translate(photo, label) }) { response ->
            response.fold(
                onSuccess = { result ->
                    state = state.copy(
                        photoRunning = false,
                        photoLines = result.lines,
                        photoModel = result.model,
                        photoElapsed = result.elapsedMs,
                        photoFallback = result.fallback,
                    )
                    runCatching {
                        insertTranslation(
                            TranslationEntity(
                                kind = "PHOTO",
                                // 空串表示「自动检测」，记录详情按语言表显示为「自动」。
                                sourceLang = "",
                                targetLang = target,
                                sourceText = result.sourceText,
                                targetText = result.targetText,
                                option = result.model,
                                createdAt = System.currentTimeMillis(),
                            ),
                        )
                    }
                },
                onFailure = { error ->
                    if (error is CancellationException) throw error
                    state = state.copy(
                        photoRunning = false,
                        message = error.message?.takeIf { it.isNotBlank() }
                            ?: context.getString(R.string.photo_translate_failed),
                    )
                },
            )
        }
    }

    private fun languageLabel(code: String): String {
        val entry = com.yuguang.lumo.domain.model.textLanguages.firstOrNull { it.code == code }
        return if (entry != null) context.getString(entry.labelRes) else code
    }

    fun leaveLive() {
        pausePreview()
        stopLive()
        if (state.facePhase.active) stopFace()
        // 对话页的朗读（手动与流式）不属于翻译页，离开时不要顺手掐掉。
        val speaking = speechReader.speaking.value
        val ownedByChat = speaking?.startsWith("chat:") == true || speaking?.startsWith("stream:") == true
        if (!ownedByChat) speechReader.stop()
    }

    /** Direct credential swaps also invalidate a translation even though gateway revision stays at zero. */
    private fun refreshTextRoute() {
        val route = settingsRepository.observeGateway().value
        val providers = settingsRepository.observeDirectAll().value
        val session = memberClient.sessionRevision.value
        val identityChanged = session != textSession ||
            (textRoute.ready && route.ready && (textRoute.origin != route.origin || textRoute.token != route.token))
        val changed = route != textRoute || (!route.enabled && providers != directProviders)
        textSession = session
        directProviders = providers
        textRoute = route
        if (!identityChanged && !changed) return
        previews.clear()
        if (state.liveMonitor.continuous) state = state.copy(liveMonitor = state.liveMonitor.copy(continuous = false))
        if (changed && !identityChanged && state.livePhase.active) stopLive()
        if (identityChanged) {
            if (state.livePhase.active) stopLive()
            if (state.facePhase.active) stopFace()
            if (state.tab == TranslateTab.Photo) clearPhoto()
            state = state.copy(
                livePhase = LivePhase.Idle, liveSaved = false, sourceCaption = "", targetCaption = "",
                sourcePartial = "", targetPartial = "", facePhase = LivePhase.Idle, faceTurns = emptyList(),
                facePending = null,
            )
            clearInput()
        } else {
            if (state.tab == TranslateTab.Photo) invalidatePhotoResult()
            invalidateText()
        }
    }

    private fun stopTextSpeech() {
        val key = speechReader.speaking.value
        if (key == "text-output" || (state.tab == TranslateTab.Text && key == "local-once")) speechReader.stop()
    }

    fun stopPresentationAudio() {
        speechReader.stop()
        state = state.copy(message = null, offerLocalFor = null)
    }

    fun openReply() {
        refreshTextRoute()
        if (state.tab != TranslateTab.Text || state.input.isBlank() || state.output.isBlank() ||
            state.composing || state.translating || state.voicePhase != VoicePhase.Idle) return
        stopTextSpeech()
        replySource = TranslationReplySource(
            state.input.trim(), state.textSource, memberClient.sessionRevision.value, speechRouteRevision(),
        )
    }

    /** Stop first. A frozen picker never grows when a late server event arrives. */
    internal fun pickLiveReply() {
        if (state.tab != TranslateTab.Live || state.sourceCaption.isBlank() || liveSelection != null) return
        val session = memberClient.sessionRevision.value
        val route = speechRouteRevision()
        val transcript = state.sourceCaption
        val language = state.captionLanguage.ifBlank { state.liveSourceLang }
        val selection = LiveSelection.latest(transcript, language) ?: return
        if (state.livePhase.active) stopLive()
        stopPresentationAudio()
        viewModelScope.launch {
            closingLive?.join()
            if (state.tab == TranslateTab.Live && state.livePhase == LivePhase.Ended &&
                state.sourceCaption == transcript && memberClient.sessionRevision.value == session &&
                speechRouteRevision() == route && liveSelection == null && replySource == null) {
                liveSelection = selection
            }
        }
    }

    internal fun useLiveSelection(selection: LiveSelection, mask: Int) {
        if (selection !== liveSelection || state.tab != TranslateTab.Live || state.livePhase.active) return
        val selected = selection.source(mask)
        if (selected.isBlank() || selected.length > 8_000) return
        refreshTextRoute()
        if (selection !== liveSelection) return
        liveSelection = null
        replySource = TranslationReplySource(
            selected, selection.language, memberClient.sessionRevision.value, speechRouteRevision(),
        )
    }

    internal fun usePhotoLine(line: com.yuguang.lumo.data.PhotoLine, intent: String) {
        refreshTextRoute()
        if (state.tab != TranslateTab.Photo || state.photoRunning || state.photoPreparing ||
            line.source.isBlank() || state.photoLines.none { it === line }) return
        stopPresentationAudio()
        replySource = TranslationReplySource(
            line.source.trim(), "", memberClient.sessionRevision.value, speechRouteRevision(), initialIntent = intent,
        )
    }

    fun closeReply() {
        replySource = null
        liveSelection = null
    }

    private fun invalidateText() {
        closeReply()
        autoTranslateJob?.cancel()
        queue.invalidate()
        textJob?.cancel()
        stopTextSpeech()
        editorVersion++
        inputConfirmedAt = 0L
        lastTranslation = null
        undoWord = null
        state = state.copy(
            output = "", onResultDrawn = null, translating = false, previewPending = false, savePending = false,
            saved = false, canUndoWord = false, offerLocalFor = null,
        )
    }

    fun pausePreview() {
        autoTranslateJob?.cancel()
        if (queue.active?.saveRequested == false) invalidateText()
        if (state.previewPending) state = state.copy(previewPending = false)
    }

    fun setPreviewEnabled(enabled: Boolean) {
        if (!state.previewLoaded || state.previewEnabled == enabled) return
        state = state.copy(previewEnabled = enabled)
        uiPreferences.edit().putBoolean("preview", enabled).apply()
        if (enabled) scheduleAutoTranslate() else pausePreview()
    }

    fun cancelTranslation() {
        if (queue.active != null || state.previewPending) invalidateText()
    }

    fun updateInput(text: String) = editInput(editorAtEnd(text))

    fun editInput(value: TextFieldValue) {
        val acceptedAt = SystemClock.elapsedRealtime()
        val old = state.editor
        if (value == old) return
        val change = TranslationInputChange.classify(
            old.text, old.composition != null, value.text, value.composition != null,
        )
        if (change == TranslationInputChange.Selection) {
            state = state.copy(editor = value)
            return
        }
        if (change != TranslationInputChange.Composing || old.composition == null) invalidateText()
        state = state.copy(editor = value, message = null)
        if (change == TranslationInputChange.Cleared) manualDirection = false
        if (change != TranslationInputChange.Committed) return
        inputConfirmedAt = acceptedAt
        if (!state.previewLoaded) editedBeforePreviewLoaded = true
        scheduleAutoTranslate()
    }

    fun clearInput() {
        invalidateText()
        manualDirection = false
        state = state.copy(editor = TextFieldValue(), message = null)
    }

    fun setVoicePhase(phase: VoicePhase) {
        if (phase != VoicePhase.Idle) pausePreview()
        state = state.copy(voicePhase = phase)
    }

    fun denyTextMicrophone() {
        state = state.copy(message = context.getString(R.string.need_mic_text), voicePhase = VoicePhase.Idle)
    }

    fun reportVoiceError(message: String) {
        state = state.copy(message = message, voicePhase = VoicePhase.Idle)
    }

    /** 录音识别结果：填入原文、按文字脚本匹配语种，并立即翻译。 */
    fun applyVoiceInput(spoken: String) {
        val text = spoken.trim()
        if (text.isEmpty()) return
        invalidateText()
        inputConfirmedAt = SystemClock.elapsedRealtime()
        state = state.copy(
            editor = editorAtEnd(text),
            message = null,
            offerLocalFor = null,
            voicePhase = VoicePhase.Idle,
        )
        translate(save = true)
    }

    /** 按输入文本脚本自动匹配源/目标语；目标语与源语冲突时回落到中↔英。 */
    private fun matchLanguagesFromText(text: String) {
        if (manualDirection) return
        val sample = text.trim()
        if (sample.isEmpty() || !hasLanguageSignal(sample)) return
        val detected = detectScriptLanguage(sample)
        val target = when {
            state.textTarget.isBlank() || state.textTarget == detected ->
                if (detected.startsWith("zh")) "en" else "zh"
            else -> state.textTarget
        }
        if (detected == state.textSource && target == state.textTarget) return
        state = state.copy(textSource = detected, textTarget = target, message = null)
        updateSpeech { it.copy(textSource = detected, textTarget = target) }
    }

    fun speechRouteRevision(): Long = settingsRepository.observeGateway().value.revision

    fun recognize(wav: ByteArray, onSuccess: (String) -> Unit, onFailure: (String) -> Unit) {
        val gateway = settingsRepository.observeGateway().value
        viewModelScope.launch {
            try {
                if (!speechGateway.isCurrent(gateway)) return@launch
                if (gateway.enabled && !gateway.speechReady) {
                    onFailure(context.getString(R.string.gateway_speech_unavailable))
                    return@launch
                }
                val preferences = settingsRepository.speech()
                if (!speechGateway.isCurrent(gateway)) return@launch
                if (SpeechRouter.asr(preferences) == SpeechRouter.AsrRoute.FREE) {
                    val lang = if (state.textSource.isBlank()) "zh" else state.textSource
                    val result = freeRecognizer.transcribe(wav, lang)
                    if (speechGateway.isCurrent(gateway)) onSuccess(result)
                    return@launch
                }
                val config = settingsRepository.get(ProviderId.DOUBAO)
                if (!speechGateway.isCurrent(gateway)) return@launch
                val apiKey = config.speechApiKey.trim()
                val appId = config.speechAppId.trim()
                val accessToken = config.speechAccessToken.trim()
                if (apiKey.isEmpty() && (appId.isEmpty() || accessToken.isEmpty())) {
                    onFailure(context.getString(R.string.asr_key_missing))
                } else {
                    // 优先自动语种；服务端若要求明确语种，再回退中文识别。
                    val spoken = if (gateway.enabled) speechRecognizer.transcribe(
                        apiKey = apiKey, wav = wav, language = "", appId = appId, accessToken = accessToken,
                        expectedGateway = gateway,
                    ) else runCatching {
                        speechRecognizer.transcribe(
                            apiKey = apiKey,
                            wav = wav,
                            language = "",
                            appId = appId,
                            accessToken = accessToken,
                            expectedGateway = gateway,
                        )
                    }.getOrElse {
                        if (it is CancellationException || !speechGateway.isCurrent(gateway)) throw it
                        speechRecognizer.transcribe(
                            apiKey = apiKey,
                            wav = wav,
                            language = "zh-CN",
                            appId = appId,
                            accessToken = accessToken,
                            expectedGateway = gateway,
                        )
                    }
                    if (speechGateway.isCurrent(gateway)) onSuccess(spoken)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                onFailure(error.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.asr_failed))
            }
        }
    }

    fun swapTextLanguages() {
        if (state.textSource.isEmpty()) return
        val source = state.textSource
        val target = state.textTarget
        val old = state
        val hasOutput = old.output.isNotBlank()
        invalidateText()
        manualDirection = true
        state = state.copy(
            editor = if (hasOutput) editorAtEnd(old.output) else old.editor,
            output = if (hasOutput) old.input else "",
            textSource = target,
            textTarget = source,
            message = null,
        )
        if (hasOutput) lastTranslation = key(state.input.trim())
        updateSpeech { it.copy(textSource = target, textTarget = source) }
    }

    fun selectTextLanguage(source: Boolean, code: String) {
        if (source) manualDirection = true
        if (code == (if (source) state.textSource else state.textTarget)) return
        invalidateText()
        if (!source) invalidatePhotoResult()
        state = if (source) state.copy(textSource = code, message = null)
            else state.copy(textTarget = code, message = null)
        updateSpeech {
            if (source) it.copy(textSource = code) else it.copy(textTarget = code)
        }
        scheduleAutoTranslate()
    }

    fun selectModel(id: String) {
        if (id.trim() == state.model) return
        invalidateText()
        state = state.copy(model = id.trim(), message = null)
        updateSpeech { it.copy(translationModel = id.trim()) }
        scheduleAutoTranslate()
    }

    fun selectLiveLanguage(source: Boolean, code: String) {
        if (state.livePhase.active) return
        updateSpeech {
            if (source) it.copy(liveSource = code) else it.copy(liveTarget = code)
        }
    }

    fun selectLiveVoice(voice: VoiceChoice) {
        if (state.livePhase.active) return
        updateSpeech { it.copy(liveVoice = voice) }
    }

    fun swapLiveLanguages() {
        if (state.livePhase.active) return
        updateSpeech { current ->
            current.copy(liveSource = current.liveTarget, liveTarget = current.liveSource)
        }
    }

    fun translate(save: Boolean = true) {
        if (state.composing || state.voicePhase != VoicePhase.Idle) return
        val triggeredAt = if (save) SystemClock.elapsedRealtime() else previewTriggeredAt
        refreshTextRoute()
        val text = state.input.trim()
        if (text.isEmpty()) return
        autoTranslateJob?.cancel()
        state = state.copy(previewPending = false)
        matchLanguagesFromText(text)
        if (state.textTarget.isBlank() || state.textSource == state.textTarget) {
            state = state.copy(message = context.getString(R.string.choose_different_target))
            return
        }
        val currentKey = key(text)
        if (currentKey == lastTranslation && state.output.isNotBlank()) {
            if (save) saveCurrentResult(currentKey)
            return
        }
        val running = queue.active
        if (running == null && showCachedPreview(currentKey, triggeredAt, save)) {
            if (save) saveCurrentResult(currentKey)
            return
        }
        val ticket = queue.acquire(currentKey, save)
        if (running === ticket) {
            if (save) state = state.copy(savePending = true)
            return
        }
        startTranslation(ticket, triggeredAt)
    }

    /** Overlap a throttled, text-free permission GET with translation, including
     * auto-translation. Synthesis still requires a tap and a current grant. */
    private suspend fun warmReadAloud(route: GatewayConfig) {
        try {
            val prefs = settingsRepository.speech()
            if (SpeechRouter.playbackRoute(prefs, route, settingsRepository.observeGateway().value, false)
                == SpeechRouter.TtsRoute.DOUBAO) {
                speechGateway.recentStatus(route, 12_000_000_000L, backgroundWarm = true)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A foreground action can recheck. Do not fail a valid translation.
        }
    }

    // Cancel the previous network request and reject any late result.
    private fun startTranslation(ticket: TranslationQueue.Ticket, triggeredAt: Long) {
        textJob?.cancel()
        stopTextSpeech()
        val request = ticket.request
        val requested = ticket.key
        lastTranslation = null
        undoWord = null
        editorVersion++
        state = state.copy(
            translating = true,
            savePending = ticket.saveRequested,
            saved = false,
            canUndoWord = false,
            message = null,
            offerLocalFor = null,
            output = "",
            onResultDrawn = null,
        )
        val route = textRoute
        val confirmedAt = inputConfirmedAt
        textJob = viewModelScope.launch {
            try {
                val preferences = settingsRepository.speech()
                refreshTextRoute()
                if (queue.active !== ticket) return@launch
                if (preferences.tier != requested.tier) {
                    invalidateText()
                    return@launch
                }
                if (!request.save) cadence.dispatched(SystemClock.elapsedRealtime())
                if (route.speechReady && request.text.isNotBlank() && request.text.length <= 60 &&
                    speechGateway.currentStatus(route)?.tts != false) {
                    launch { warmReadAloud(route) }
                }
                val dispatchedAt: Long
                val translated = when (SpeechRouter.translate(preferences)) {
                    SpeechRouter.TranslateRoute.FREE -> {
                        dispatchedAt = SystemClock.elapsedRealtime()
                        freeTranslator.translate(
                            text = request.text,
                            sourceLanguage = request.source,
                            targetLanguage = request.target,
                        )
                    }
                    else -> {
                        val doubao = settingsRepository.get(ProviderId.DOUBAO)
                        refreshTextRoute()
                        if (queue.active !== ticket) return@launch
                        if (doubao.apiKey.isBlank()) error(context.getString(R.string.need_ark_key))
                        dispatchedAt = SystemClock.elapsedRealtime()
                        translator.translate(
                            apiKey = doubao.apiKey,
                            baseUrl = doubao.baseUrl,
                            model = request.model,
                            text = request.text,
                            sourceLanguage = request.source,
                            targetLanguage = request.target,
                        )
                    }
                }
                val receivedAt = SystemClock.elapsedRealtime()
                refreshTextRoute()
                if (translated.isBlank()) error(context.getString(R.string.translate_failed))
                if (!queue.finish(ticket)) return@launch
                if (route != textRoute || key(state.input.trim()) != requested || state.composing) {
                    state = state.copy(translating = false, savePending = false)
                    return@launch
                }
                lastTranslation = requested
                if (route.enabled && route.ready) previews.put(requested, translated, SystemClock.elapsedRealtime())
                state = state.copy(
                    output = translated, translating = false, savePending = false,
                    onResultDrawn = translationDrawProbe(
                        confirmedAt, triggeredAt, dispatchedAt, receivedAt,
                        explicit = request.save, promoted = !request.save && ticket.saveRequested,
                    ),
                )
                if (ticket.saveRequested) saveCurrentResult(requested)
            } catch (cancelled: CancellationException) {
                if (queue.finish(ticket)) state = state.copy(translating = false, savePending = false)
                throw cancelled
            } catch (error: Exception) {
                if (!queue.finish(ticket)) return@launch
                state = state.copy(
                    translating = false,
                    savePending = false,
                    message = error.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.translate_failed),
                )
            }
        }
    }

    private fun showCachedPreview(current: TranslationKey, triggeredAt: Long, explicit: Boolean): Boolean {
        if (!textRoute.enabled || !textRoute.ready) return false
        val output = previews.get(current, SystemClock.elapsedRealtime()) ?: return false
        // Never bypass auto-detection by reusing a manual translation in the wrong direction.
        if (!manualDirection && hasLanguageSignal(current.text) &&
            detectScriptLanguage(current.text) != current.source) return false
        lastTranslation = current
        state = state.copy(
            output = output, translating = false, previewPending = false, message = null,
            onResultDrawn = translationDrawProbe(
                inputConfirmedAt, triggeredAt, null, SystemClock.elapsedRealtime(), explicit,
            ),
        )
        return true
    }

    private fun scheduleAutoTranslate() {
        if (!state.previewEnabled || state.tab != TranslateTab.Text || state.composing ||
            state.voicePhase != VoicePhase.Idle || state.translating || state.output.isNotBlank()) return
        refreshTextRoute()
        val trimmed = state.input.trim()
        if (trimmed.isEmpty()) return
        autoTranslateJob?.cancel()
        val current = key(trimmed)
        previewTriggeredAt = SystemClock.elapsedRealtime()
        if (showCachedPreview(current, previewTriggeredAt, explicit = false)) return
        val wait = cadence.delayMs(trimmed, SystemClock.elapsedRealtime())
        state = state.copy(previewPending = true)
        autoTranslateJob = viewModelScope.launch {
            delay(wait)
            refreshTextRoute()
            if (!state.previewPending || !state.previewEnabled || state.composing ||
                key(state.input.trim()) != current || state.tab != TranslateTab.Text) return@launch
            autoTranslateJob = null
            translate(save = false)
        }
    }

    /** A visible save affordance can promote an existing request, never start another paid call. */
    fun saveDisplayedTranslation() {
        refreshTextRoute()
        val current = key(state.input.trim())
        val ticket = queue.active
        if (ticket != null && ticket.key == current) {
            ticket.saveRequested = true
            state = state.copy(savePending = true)
        } else if (current == lastTranslation) {
            saveCurrentResult(current)
        }
    }

    private fun saveCurrentResult(key: TranslationKey) {
        if (state.saved || state.savePending || state.output.isBlank()) return
        val version = editorVersion
        val output = state.output
        state = state.copy(savePending = true, message = null)
        viewModelScope.launch {
            try {
                saveTextRecord(key, output)
                if (version == editorVersion) state = state.copy(saved = true, savePending = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (version == editorVersion) state = state.copy(
                    savePending = false,
                    message = context.getString(R.string.ux_translation_save_error),
                )
            }
        }
    }

    internal fun replaceWord(edit: TranslationWordEdit) {
        if (state.savePending || state.translating) return
        val next = edit.applyTo(state.output) ?: return
        stopTextSpeech()
        editorVersion++
        undoWord = state.output to state.saved
        lastTranslation = key(state.input.trim())
        state = state.copy(
            output = next, onResultDrawn = null, canUndoWord = true,
            message = null, offerLocalFor = null, saved = false,
        )
    }

    fun undoReplaceWord() {
        val (text, saved) = undoWord ?: return
        if (state.savePending) return
        stopTextSpeech()
        editorVersion++
        undoWord = null
        state = state.copy(
            output = text, onResultDrawn = null, canUndoWord = false,
            message = null, offerLocalFor = null, saved = saved,
        )
    }

    private fun refreshStudyWidget() {
        // A widget update must not turn a successful database write into a failed save.
        runCatching { com.yuguang.lumo.ui.review.StudyWidget.refresh(context) }
    }

    private suspend fun insertTranslation(record: TranslationEntity) {
        translations.insert(record)
        refreshStudyWidget()
    }

    private suspend fun saveTextRecord(request: TranslationKey, translated: String) {
        insertTranslation(
            TranslationEntity(
                kind = "TEXT",
                sourceLang = request.source,
                targetLang = request.target,
                sourceText = request.text,
                targetText = translated,
                option = request.model,
                createdAt = System.currentTimeMillis(),
            ),
        )
    }

    // An absent startup snapshot is not a denial. Both entry points verify
    // against the captured configuration before opening the microphone.
    fun canCheckAst(revision: Long): Boolean {
        val config = settingsRepository.observeGateway().value
        return config.revision == revision && config.speechReady &&
            speechGateway.currentStatus(config)?.ast != false
    }

    private suspend fun authorizeAst(config: GatewayConfig): String? {
        try {
            if (!speechGateway.isCurrent(config)) return context.getString(R.string.gateway_speech_changed)
            if (config.enabled) speechGateway.verify(config, ManagedSpeechFeature.AST)
            if (!speechGateway.isCurrent(config)) return context.getString(R.string.gateway_speech_changed)
            return null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return context.getString(if (config.speechReady && speechGateway.currentStatus(config) == null)
                R.string.speech_check_failed else R.string.gateway_speech_not_available)
        }
    }

    fun setCaptionsOnly(enabled: Boolean) {
        liveAudio?.setCaptionsOnly(enabled)
        state = state.copy(liveMonitor = state.liveMonitor.copy(captionsOnly = enabled, playing = false))
        uiPreferences.edit().putBoolean("live_captions_only", enabled).apply()
    }

    fun setContinuous(enabled: Boolean) {
        if (state.livePhase.active || !state.liveMonitor.managed) return
        state = state.copy(liveMonitor = state.liveMonitor.copy(continuous = enabled))
    }

    fun toggleLive() {
        if (state.livePhase.active || liveJob?.isActive == true) {
            stopLive(graceful = state.livePhase == LivePhase.Listening)
            return
        }
        if (state.facePhase.active) return
        closeReply()
        stopRecordSpeech()
        val opening = settingsRepository.observeGateway().value
        val owner = memberClient.sessionRevision.value
        val previous = closingLive
        val start = SystemClock.elapsedRealtime()
        val timing = LiveTiming(start)
        val recorder = LiveCaptionRecorder()
        val snapshot = state
        val longer = opening.enabled && snapshot.liveMonitor.continuous
        liveRecorder = recorder
        liveGateway = opening
        state = snapshot.copy(
            livePhase = LivePhase.Connecting, hearing = false, liveSaved = false,
            liveMonitor = LiveMonitor(
                managed = opening.enabled, continuous = longer,
                captionsOnly = snapshot.liveMonitor.captionsOnly,
            ),
            captionLanguage = snapshot.liveSourceLang, message = null,
            sourceCaption = "", targetCaption = "", sourcePartial = "", targetPartial = "",
        )
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            var sound: LiveDuplexAudio? = null
            var firstSource = false
            var firstTarget = false
            var receivedAudio = false
            var nextSession = 0
            fun trace(stage: String) {
                if (com.yuguang.lumo.BuildConfig.DEBUG) {
                    android.util.Log.d("LumoAst", "stage=$stage socket=$nextSession elapsedMs=${SystemClock.elapsedRealtime() - start}")
                }
            }
            trace("START")
            fun ownerCurrent() = liveRecorder === recorder && memberClient.sessionRevision.value == owner &&
                speechGateway.isCurrent(opening)
            try {
                previous?.join()
                if (!ownerCurrent()) return@launch
                val prefs = settingsRepository.speech()
                val freeLane = SpeechRouter.live(prefs) == SpeechRouter.LiveRoute.FREE_PIPELINE
                val source = snapshot.liveSourceLang
                val target = snapshot.liveTargetLang
                val speaker = snapshot.liveVoice
                val blocked = if (freeLane) freeLivePairError(source, target, speaker)
                    else livePairError(source, target, speaker)
                if (blocked != null) error(context.getString(blocked))
                val config = settingsRepository.get(ProviderId.DOUBAO)
                if (!ownerCurrent()) return@launch
                val key = config.speechApiKey.trim()
                val appId = config.speechAppId.trim()
                val token = config.speechAccessToken.trim()
                if (!freeLane && key.isEmpty() && (appId.isEmpty() || token.isEmpty())) {
                    error(context.getString(R.string.need_speech_key))
                }
                if (opening.enabled && !opening.speechReady) error(context.getString(R.string.gateway_speech_not_available))
                val audio = LiveDuplexAudio(context, state.liveMonitor.captionsOnly, timing)
                sound = audio
                liveAudio = audio
                fun current() = liveAudio === audio && ownerCurrent()
                val connection = LiveConnection(
                    window = audio.window, managed = opening.enabled, continuous = longer,
                    elapsed = { SystemClock.elapsedRealtime() - start }, current = ::current,
                    onBoundary = { retry, renewing ->
                        recorder.seal()
                        trace(if (renewing) "RENEW" else "RETRY")
                        state = state.copy(
                            livePhase = LivePhase.Connecting, hearing = false,
                            sourcePartial = "", targetPartial = "",
                            liveMonitor = state.liveMonitor.copy(reconnecting = !renewing, renewing = renewing,
                                retry = retry, unstable = !renewing),
                        )
                    },
                    onAudio = { audio.offer(it) },
                    onEvent = { event ->
                        val now = SystemClock.elapsedRealtime()
                        when (event) {
                            AstEvent.Started -> {
                                nextSession++
                                trace("READY")
                                timing.connected(now)
                                state = state.copy(liveMonitor = state.liveMonitor.copy(
                                    reconnecting = false, renewing = false, retry = 0, unstable = false,
                                ))
                            }
                            is AstEvent.SourcePartial, is AstEvent.SourceFinal -> {
                                timing.source(now)
                                if (!firstSource) { trace("SOURCE"); firstSource = true }
                            }
                            is AstEvent.TargetPartial, is AstEvent.TargetFinal -> {
                                timing.target(now)
                                if (!firstTarget) { trace("TARGET"); firstTarget = true }
                            }
                            else -> Unit
                        }
                        recorder.accept(event)
                        applyLiveNow(event)
                    },
                )
                kotlinx.coroutines.coroutineScope {
                    // Recording is local and bounded until authorization and the provider's 150.
                    val capture = launch(Dispatchers.IO) { audio.capture() }
                    val playback = launch(Dispatchers.IO) { audio.play() }
                    val updates = launch {
                        var warned = false
                        while (current()) {
                            val now = SystemClock.elapsedRealtime()
                            audio.checkRoute(now)
                            val trouble = audio.degraded
                            val old = state.liveMonitor
                            val silent = timing.lastVoice?.let { now - it > 1_600L } ?: true
                            val monitor = timing.report(old.copy(
                                inputLevel = audio.level, micReady = audio.micReady, playing = audio.playing,
                                waitingForSpeech = silent, onHeadphones = audio.personal, captionsOnly = audio.muted,
                                unstable = audio.unstable(now) || old.reconnecting ||
                                    (state.livePhase == LivePhase.Connecting && !old.renewing && now - start >= 3_000),
                            ))
                            if (!old.micReady && monitor.micReady) trace("MIC_READY")
                            if (!receivedAudio && monitor.firstAudioMs != null) { trace("PLAY"); receivedAudio = true }
                            if (old != monitor) state = state.copy(liveMonitor = monitor)
                            if (trouble && !warned) state = state.copy(message = context.getString(R.string.live_audio_fallback))
                            warned = trouble
                            delay(125)
                        }
                    }
                    try {
                        authorizeAst(opening)?.let { error(it) }
                        if (!current()) return@coroutineScope
                        if (kotlinx.coroutines.withTimeoutOrNull(3_500L) { audio.ready.await() } == null) {
                            error(context.getString(R.string.mic_unavailable))
                        }
                        val limit = if (longer) LiveLimits.MAX_SESSION_MS else if (opening.enabled) 300_000L else Long.MAX_VALUE
                        val complete = kotlinx.coroutines.withTimeoutOrNull(limit - (SystemClock.elapsedRealtime() - start)) {
                            connection.run { input, sink ->
                                if (freeLane) {
                                    freeInterpreter.interpret(
                                        sourceLanguage = source, targetLanguage = target, voice = speaker,
                                        audio = input, isAudible = { false }, allowSpeech = { !audio.muted }, onEvent = sink,
                                    )
                                } else {
                                    interpreter.interpret(
                                        apiKey = key, sourceLanguage = source, targetLanguage = target,
                                        speakerId = speaker.speakerId, audio = input, appId = appId, accessToken = token,
                                        expectedGateway = opening, onAudioDropped = {}, muteDownlink = { audio.muted },
                                        onEvent = sink,
                                    )
                                }
                            }
                            true
                        }
                        if (complete == null && current()) {
                            state = state.copy(message = context.getString(R.string.live_time_limit))
                        }
                    } finally {
                        audio.stop()
                        updates.cancel()
                        capture.cancel()
                        playback.cancel()
                    }
                }
            } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                if (ownerCurrent()) state = state.copy(message = context.getString(R.string.live_timeout_keep))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (ownerCurrent()) {
                    val message = when (error) {
                        is com.yuguang.lumo.data.remote.AstTransportFailure -> {
                            trace(error.problem.name)
                            error.message
                        }
                        is IllegalStateException -> error.message?.takeIf { it.isNotBlank() }
                        else -> null
                    }
                    state = state.copy(message = message ?: context.getString(R.string.live_failed))
                }
            } finally {
                sound?.stop()
                trace("STOP")
                if (liveRecorder === recorder) {
                    liveAudio = null
                    liveJob = null
                    liveGateway = null
                    finishLiveSession()
                }
            }
        }
        liveJob = job
        job.start()
    }

    fun stopLive() = stopLive(graceful = false)

    private fun stopLive(graceful: Boolean) {
        if (!state.livePhase.active) return
        val audio = liveAudio
        val job = liveJob
        liveAudio = null
        liveGateway = null
        liveJob = null
        closingLive = job
        audio?.stop(finish = graceful)
        finishLiveSession()
        if (graceful && job != null && audio != null) {
            // Microphone and playback stop synchronously. Bound shutdown of the old socket.
            viewModelScope.launch {
                delay(1_000)
                if (job.isActive) job.cancel()
            }
        } else job?.cancel()
    }

    private fun finishLiveSession() {
        val recorder = liveRecorder ?: return
        liveRecorder = null
        recorder.seal()
        val record = recorder.archive()
        val keep = record.source.isNotBlank() || record.target.isNotBlank()
        if (keep) saveLiveRecord(record)
        state = state.copy(
            livePhase = if (keep) LivePhase.Ended else LivePhase.Idle, liveSaved = keep,
            liveMonitor = state.liveMonitor.afterStop(), hearing = false,
        )
    }

    /**
     * 面对面：开始一轮双向同传。
     *
     * 与 [toggleLive] 共用同传引擎。面对面保留轮流说话的采播策略：这里把每句定稿拆成
     * 「我方 / 对方」两张卡片，并在结束时写成一条 kind = "FACE" 的历史记录。
     * 方向在一段会话内固定（同传流是单向的），换方向用 [swapFace]，会重启这一段流。
     */
    fun startFace() {
        if (state.facePhase == LivePhase.Listening || state.facePhase == LivePhase.Connecting) {
            stopFace()
            return
        }
        val myLang = state.liveSourceLang
        val to = FaceDirection.autoTarget(myLang, state.faceLocked, state.liveTargetLang)
        state = state.copy(
            faceMyLang = myLang,
            faceFrom = myLang,
            faceTo = to,
            faceTurns = emptyList(),
            facePending = null,
            message = null,
        )
        launchFace(myLang, to)
    }

    /** 停止面对面：保存记录，清掉未定稿的一句。 */
    fun stopFace() {
        if (!state.facePhase.active && faceJob == null && faceAudio == null) return
        val audio = faceAudio
        faceAudio = null
        faceGateway = null
        audio?.close()
        val job = faceJob
        faceJob = null
        job?.cancel()
        finishFaceSession()
    }

    private fun finishFaceSession() {
        val pending = state.facePending
        val turns = if (pending != null && (pending.sourceText.isNotBlank() || pending.targetText.isNotBlank())) {
            state.faceTurns + pending.copy(pending = false)
        } else {
            state.faceTurns
        }
        state = state.copy(facePhase = if (turns.isEmpty()) LivePhase.Idle else LivePhase.Ended, facePending = null, faceTurns = turns)
        player.stop()
        restoreAudioRoute()
        if (turns.isNotEmpty()) saveFaceRecord(turns)
    }

    /** 换方向：中文进英文出 ↔ 英文进中文出。运行中会重启这一段流。 */
    fun swapFace() {
        val from = FaceDirection.swap(state.faceFrom)
        val to = FaceDirection.autoTarget(from, state.faceLocked, state.liveTargetLang)
        // 方向一换，正在听的那半句就再也收不到译文了：先按当前方向定格，
        // 免得用户说完一句就点交换、这句话凭空消失。
        val pending = state.facePending
        val keptTurns = if (pending != null && (pending.sourceText.isNotBlank() || pending.targetText.isNotBlank())) {
            FaceDirection.append(state.faceTurns, pending.copy(pending = false))
        } else {
            state.faceTurns
        }
        state = state.copy(
            faceFrom = from,
            faceTo = to,
            faceLocked = true,
            faceTurns = keptTurns,
            facePending = null,
        )
        if (state.facePhase == LivePhase.Listening || state.facePhase == LivePhase.Connecting) {
            val audio = faceAudio
            faceAudio = null
            audio?.close()
            faceJob?.cancel()
            faceJob = null
            launchFace(from, to)
        }
    }

    /** 锁定/解锁自动配对：解锁时立刻按我方语言重算目标语言。 */
    fun toggleFaceLock() {
        val locked = !state.faceLocked
        val to = FaceDirection.autoTarget(state.faceFrom, locked, state.liveTargetLang)
        state = state.copy(faceLocked = locked, faceTo = to)
    }

    fun clearFaceTurns() {
        state = state.copy(faceTurns = emptyList(), facePending = null, facePhase = LivePhase.Idle)
    }

    private fun launchFace(from: String, to: String) {
        val opening = settingsRepository.observeGateway().value
        faceGateway = opening
        state = state.copy(facePhase = LivePhase.Connecting, message = null)
        faceJob = viewModelScope.launch {
            authorizeAst(opening)?.let { problem ->
                if (faceGateway == opening) {
                    faceGateway = null
                    faceJob = null
                    finishFaceSession()
                    state = state.copy(message = problem)
                }
                return@launch
            }
            val preferences = settingsRepository.speech()
            val freeLane = SpeechRouter.live(preferences) == SpeechRouter.LiveRoute.FREE_PIPELINE
            val blocked = if (freeLane) {
                freeLivePairError(from, to, state.liveVoice)
            } else {
                livePairError(from, to, state.liveVoice)
            }
            if (blocked != null) {
                faceGateway = null
                faceJob = null
                finishFaceSession()
                state = state.copy(message = context.getString(blocked))
                return@launch
            }
            val config = settingsRepository.get(ProviderId.DOUBAO)
            if (!speechGateway.isCurrent(opening)) {
                faceGateway = null
                faceJob = null
                finishFaceSession()
                state = state.copy(message = context.getString(R.string.gateway_speech_changed))
                return@launch
            }
            val key = config.speechApiKey.trim()
            val appId = config.speechAppId.trim()
            val accessToken = config.speechAccessToken.trim()
            if (!freeLane && key.isEmpty() && (appId.isEmpty() || accessToken.isEmpty())) {
                faceGateway = null
                faceJob = null
                finishFaceSession()
                state = state.copy(message = context.getString(R.string.need_speech_key))
                return@launch
            }
            val audio = Channel<ByteArray>(capacity = 32)
            faceAudio = audio
            useSpeakerForTranslation()
            state = state.copy(facePhase = LivePhase.Connecting, facePending = null, message = null)
            val opened = kotlinx.coroutines.CompletableDeferred<AudioRecord>()
            val startMic = kotlinx.coroutines.CompletableDeferred<Unit>()
            if (!opening.enabled) startMic.complete(Unit)
            val capture = launch(Dispatchers.IO) { capture(audio, opened, startMic) }
            try {
                val record = opened.await()
                try {
                    if (freeLane) {
                        freeInterpreter.interpret(
                            sourceLanguage = from,
                            targetLanguage = to,
                            voice = state.liveVoice,
                            audio = audio,
                            isAudible = { player.isAudible() },
                        ) { event -> if (faceAudio === audio && speechGateway.isCurrent(opening)) applyFace(event, from, to) }
                    } else {
                        interpreter.interpret(
                            apiKey = key,
                            sourceLanguage = from,
                            targetLanguage = to,
                            speakerId = state.liveVoice.speakerId,
                            audio = audio,
                            appId = appId,
                            accessToken = accessToken,
                            expectedGateway = opening,
                        ) { event ->
                            if (faceAudio === audio && speechGateway.isCurrent(opening)) {
                                if (event == AstEvent.Started) startMic.complete(Unit)
                                applyFace(event, from, to)
                            }
                        }
                    }
                } finally {
                    audio.close()
                    runCatching { record.stop() }
                }
            } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                state = state.copy(message = context.getString(R.string.live_failed))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                state = state.copy(message = error.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.face_failed))
            } finally {
                audio.close()
                startMic.cancel()
                withContext(NonCancellable) { capture.join() }
                if (faceAudio === audio) {
                    faceAudio = null
                    faceJob = null
                    faceGateway = null
                    finishFaceSession()
                }
            }
        }
    }

    /** 同传事件 → 两张卡片。定稿句按语言判定归到「我方」或「对方」。 */
    private fun applyFace(event: AstEvent, from: String, to: String) {
        // PCM 每 20 ms 来一块，和 UI 状态无关：先摘出去，别让每秒几十次的
        // withMutableSnapshot 只为把一段音频丢给播放器。
        if (event is AstEvent.Audio) {
            player.write(event.pcm)
            return
        }
        androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
            when (event) {
                AstEvent.Started -> state = state.copy(facePhase = LivePhase.Listening)
                AstEvent.Finished -> Unit
                AstEvent.Quiet -> Unit
                is AstEvent.SourcePartial -> {
                    val current = state.facePending
                    val side = current?.side ?: FaceDirection.sideOf(event.text, state.faceMyLang)
                    state = state.copy(
                        facePending = (current ?: FaceTurn(side, "", "", from, to, System.currentTimeMillis(), pending = true))
                            .copy(sourceText = event.text),
                    )
                }
                is AstEvent.SourceFinal -> {
                    val side = FaceDirection.sideOf(event.text, state.faceMyLang)
                    val current = state.facePending
                    state = state.copy(
                        facePending = FaceTurn(
                            side = side,
                            sourceText = event.text,
                            targetText = current?.targetText.orEmpty(),
                            from = from,
                            to = to,
                            createdAt = current?.createdAt ?: System.currentTimeMillis(),
                            pending = true,
                        ),
                    )
                }
                is AstEvent.TargetPartial -> {
                    val current = state.facePending
                        ?: FaceTurn(FaceDirection.OTHER, "", "", from, to, System.currentTimeMillis(), pending = true)
                    state = state.copy(facePending = current.copy(targetText = event.text))
                }
                is AstEvent.TargetFinal -> {
                    val current = state.facePending
                    if (current != null) {
                        val done = current.copy(targetText = event.text, pending = false)
                        state = state.copy(
                            faceTurns = FaceDirection.append(state.faceTurns, done),
                            facePending = null,
                        )
                    }
                }
                is AstEvent.Audio -> Unit
            }
        }
    }

    private fun saveFaceRecord(turns: List<FaceTurn>) {
        viewModelScope.launch {
            turns.groupBy { it.side }.forEach { (side, group) ->
                insertTranslation(
                    TranslationEntity(
                        kind = "FACE",
                        sourceLang = group.first().from,
                        targetLang = group.first().to,
                        sourceText = group.joinToString("\n") { it.sourceText },
                        targetText = group.joinToString("\n") { it.targetText },
                        option = if (side == FaceDirection.ME) "ME" else "OTHER",
                        createdAt = System.currentTimeMillis(),
                    ),
                )
            }
        }
    }
    fun reuseTextRecord(record: TranslationEntity) {
        if (record.kind != "TEXT") return
        invalidateText()
        manualDirection = true
        explicitTab = true
        state = state.copy(
            tab = TranslateTab.Text,
            textSource = record.sourceLang,
            textTarget = record.targetLang,
            editor = editorAtEnd(record.sourceText),
            output = record.targetText,
            saved = true,
            message = null,
            offerLocalFor = null,
        )
        lastTranslation = key(record.sourceText.trim())
        updateSpeech { it.copy(textSource = record.sourceLang, textTarget = record.targetLang) }
    }

    fun deleteRecord(id: Long) {
        deleteRecords(setOf(id))
    }

    fun openHistory() {
        closeReply()
        pausePreview()
        state = state.copy(historyNotice = null)
    }

    fun deleteRecords(ids: Set<Long>) {
        if (state.deletingRecords || ids.isEmpty()) return
        val kind = state.tab.name.uppercase(java.util.Locale.ROOT)
        val rows = state.records.filter { it.kind == kind && it.id in ids }
        if (rows.isEmpty()) return
        val playing = speechReader.speaking.value?.removePrefix("record:")?.toLongOrNull()
        if (playing != null && playing in ids) stopRecordSpeech()
        state = state.copy(deletingRecords = true, historyNotice = null)
        viewModelScope.launch {
            try {
                val count = translations.deleteSelected(kind, rows.map { it.id })
                if (count > 0) refreshStudyWidget()
                if (kind == "TEXT") {
                    previews.clear()
                    if (rows.any { it.sourceText == state.input.trim() && it.targetText == state.output }) {
                        state = state.copy(saved = false)
                    }
                }
                state = state.copy(
                    deletingRecords = false,
                    historyNotice = context.getString(R.string.ux_translation_removed, count),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                state = state.copy(
                    deletingRecords = false,
                    historyNotice = context.getString(R.string.ux_translation_remove_failed),
                )
            }
        }
    }

    fun speak(key: String, text: String, forceLocal: Boolean = false) {
        speechReader.toggle(viewModelScope, key, text, forceLocal) { failure ->
            state = state.copy(
                message = failure.message,
                offerLocalFor = if (failure.canUseLocal) text else null,
            )
        }
    }

    fun stopRecordSpeech() {
        if (speechReader.speaking.value?.startsWith("record:") == true) speechReader.stop()
    }

    fun denyMicrophone() {
        state = state.copy(message = context.getString(R.string.need_mic_live))
    }

    fun dismissMessage() {
        state = state.copy(message = null, offerLocalFor = null)
    }

    override fun onCleared() {
        closeReply()
        queue.invalidate()
        previews.clear()
        faceAudio?.close()
        faceJob?.cancel()
        clearPhoto()
        liveAudio?.stop()
        liveAudio = null
        liveRecorder = null
        liveJob?.cancel()
        closingLive?.cancel()
        restoreAudioRoute()
        if (speechReader.speaking.value?.startsWith("chat:") != true) speechReader.stop()
        player.release()
    }

    private fun applyLiveNow(event: AstEvent) {
        // All caption events are serialized on Main. PCM writes never enter this path.
        state = when (event) {
            AstEvent.Started -> state.copy(livePhase = LivePhase.Listening, hearing = true)
            AstEvent.Finished -> state
            AstEvent.Quiet -> state.copy(hearing = false)
            is AstEvent.SourcePartial -> state.copy(sourcePartial = event.text, hearing = true)
            is AstEvent.SourceFinal -> state.copy(
                sourceCaption = commitLine(state.sourceCaption, event.text),
                sourcePartial = "",
                hearing = true,
            )
            is AstEvent.TargetPartial -> state.copy(targetPartial = event.text, hearing = true)
            is AstEvent.TargetFinal -> state.copy(
                targetCaption = commitLine(state.targetCaption, event.text),
                targetPartial = "",
                hearing = true,
            )
            is AstEvent.Audio -> state
        }
    }

    private fun saveLiveRecord(record: LiveArchive) {
        val snapshot = state
        viewModelScope.launch {
            insertTranslation(
                TranslationEntity(
                    kind = "LIVE",
                    sourceLang = snapshot.captionLanguage.ifBlank { snapshot.liveSourceLang },
                    targetLang = snapshot.liveTargetLang,
                    sourceText = record.source,
                    targetText = record.target,
                    option = LiveTranscript.option(snapshot.liveVoice.name, record.confirmedEnd, record.gaps),
                    createdAt = System.currentTimeMillis(),
                ),
            )
        }
    }

    private fun updateSpeech(transform: (SpeechPreferences) -> SpeechPreferences) {
        viewModelScope.launch {
            settingsRepository.editSpeech(transform)
        }
    }

    // 录音权限由界面层在进入同传/面对面之前用 ActivityResultContracts.RequestPermission
    // 申请并拦截（TranslateScreen 的 permission launcher），未授权时不会走到这里；
    // 因此这里的 AudioRecord 调用点是「已有权限」的受控路径。
    @SuppressLint("MissingPermission")
    private suspend fun capture(
        audio: Channel<ByteArray>,
        opened: kotlinx.coroutines.CompletableDeferred<AudioRecord>,
        startMic: kotlinx.coroutines.Deferred<Unit>,
    ) {
        val min = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            min.coerceAtLeast(CHUNK_BYTES * 2),
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            opened.completeExceptionally(IllegalStateException(context.getString(R.string.mic_unavailable)))
            return
        }
        opened.complete(record)
        val echo = AcousticEchoCanceler.create(record.audioSessionId)?.also { it.enabled = true }
        val noise = NoiseSuppressor.create(record.audioSessionId)?.also { it.enabled = true }
        player.useSession(record.audioSessionId)
        try {
            // Validate the recorder before opening a paid session, but never burst
            // handshake audio into the gateway's two-second input allowance.
            startMic.await()
            record.startRecording()
            val buffer = ByteArray(CHUNK_BYTES)
            while (currentCoroutineContext().isActive && !audio.isClosedForSend) {
                val read = record.read(buffer, 0, buffer.size)
                if (read > 0) {
                    val outgoing = if (player.isAudible()) ByteArray(read) else buffer.copyOf(read)
                    try {
                        audio.send(outgoing)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        break
                    }
                }
            }
        } finally {
            runCatching { record.stop() }
            // A cancelled handshake may stop before startRecording. Always release the recorder.
            runCatching { record.release() }
            runCatching { echo?.release() }
            runCatching { noise?.release() }
        }
    }

    private fun useSpeakerForTranslation() {
        if (routeChanged) return
        previousAudioMode = audioManager.mode
        routeChanged = true
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val speaker = audioManager.availableCommunicationDevices
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            if (speaker != null) audioManager.setCommunicationDevice(speaker)
        } else {
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = true
        }
    }

    private fun restoreAudioRoute() {
        if (!routeChanged) return
        routeChanged = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = false
        }
        audioManager.mode = previousAudioMode
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val CHUNK_BYTES = 2560
    }
}

private val LivePhase.active: Boolean
    get() = this == LivePhase.Connecting || this == LivePhase.Listening

/** 按文字脚本粗判语种，用于录音/键盘输入后自动匹配翻译方向。 */
internal fun detectScriptLanguage(text: String): String {
    val sample = text.take(240)
    if (sample.isBlank()) return "zh"
    val hangul = sample.count { it in '\uac00'..'\ud7af' }
    val kana = sample.count { it in '\u3040'..'\u30ff' }
    val cjk = sample.count { it in '\u4e00'..'\u9fff' }
    val cyrillic = sample.count { it in '\u0400'..'\u04ff' }
    val arabic = sample.count { it in '\u0600'..'\u06ff' }
    val thai = sample.count { it in '\u0e00'..'\u0e7f' }
    val letters = sample.count { it.isLetter() }.coerceAtLeast(1)
    return when {
        hangul * 5 >= letters -> "ko"
        kana >= 2 -> "ja"
        arabic * 5 >= letters -> "ar"
        thai * 5 >= letters -> "th"
        cyrillic * 5 >= letters -> "ru"
        cjk >= 2 || cjk * 5 >= letters -> "zh"
        else -> "en"
    }
}

/** 过短或几乎没有字母/文字时不改语种，避免输入中途乱跳。 */
private fun hasLanguageSignal(text: String): Boolean {
    val letters = text.count { it.isLetter() }
    val cjk = text.count { it in '\u4e00'..'\u9fff' || it in '\u3040'..'\u30ff' || it in '\uac00'..'\ud7af' }
    return letters + cjk >= 2
}

/**
 * The provider emits partial and final events separately, without a stable sentence ID.
 * Preserve complete distinct finals even if one occurs inside the other, including negation
 * and amounts. Treat only exact replays or added sentence-final punctuation as the same row.
 */
internal fun commitLine(existing: String, incoming: String): String {
    val line = incoming.trim()
    if (line.isBlank()) return existing
    if (existing.isBlank()) return line
    val start = existing.lastIndexOf('\n') + 1
    val last = existing.substring(start)
    if (line == last) return existing
    if (last.isNotBlank() && line.length > last.length && line.startsWith(last) &&
        line.substring(last.length).all { it in "。.!！?？" }) {
        return existing.substring(0, start) + line
    }
    return existing + "\n" + line
}

/** 同传译文是 16 kHz、16 bit 的 PCM，收到就播放。播放期间记下结束时间，避免麦克风把译文再送回去。 */
private class LivePlayer {
    private var track: AudioTrack? = null
    private var released = false
    private var sessionId = AudioManager.AUDIO_SESSION_ID_GENERATE
    @Volatile private var audibleUntil = 0L

    fun useSession(id: Int) {
        synchronized(this) {
            if (sessionId == id) return
            sessionId = id
            track?.release()
            track = null
        }
    }

    fun isAudible(): Boolean = SystemClock.elapsedRealtime() < audibleUntil

    fun write(pcm: ByteArray) {
        synchronized(this) {
            if (released || pcm.isEmpty()) return
            val current = track ?: AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(16_000)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(
                    AudioTrack.getMinBufferSize(
                        16_000,
                        AudioFormat.CHANNEL_OUT_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                    ).coerceAtLeast(16_000),
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setSessionId(sessionId)
                .build()
                .also {
                    it.play()
                    track = it
                }
            // Keep a single echo tail across adjacent packets, even when write blocks.
            val now = SystemClock.elapsedRealtime()
            val start = maxOf(audibleUntil - PLAYBACK_TAIL_MS, now)
            audibleUntil = start + pcm.size * 1000L / (16_000 * 2) + PLAYBACK_TAIL_MS
            current.write(pcm, 0, pcm.size)
        }
    }

    fun stop() {
        synchronized(this) {
            audibleUntil = 0L
            pauseTrack()
            track?.release()
            track = null
        }
    }

    fun release() {
        synchronized(this) {
            if (released) return
            released = true
            audibleUntil = 0L
            pauseTrack()
            track?.release()
            track = null
        }
    }

    private fun pauseTrack() {
        runCatching {
            track?.pause()
            track?.flush()
        }
    }

    private companion object {
        const val PLAYBACK_TAIL_MS = 350L
    }
}
