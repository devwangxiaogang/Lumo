package com.yuguang.lumo.ui.translate

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalClipboard
import com.yuguang.lumo.ui.meeting.MeetingNotesDialog
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import com.yuguang.lumo.R
import com.yuguang.lumo.data.local.TranslationEntity
import com.yuguang.lumo.domain.model.SpeechLanguage
import com.yuguang.lumo.domain.model.VoiceChoice
import com.yuguang.lumo.domain.model.liveLanguages
import com.yuguang.lumo.domain.model.textLanguages
import com.yuguang.lumo.domain.model.translationModels
import com.yuguang.lumo.ui.assist.ReplyAssistantDialog
import coil.compose.AsyncImage
import com.yuguang.lumo.ui.chat.SpeechInput
import com.yuguang.lumo.ui.chat.VoicePhase
import com.yuguang.lumo.ui.components.ErrorCard
import com.yuguang.lumo.ui.components.GlassCard
import com.yuguang.lumo.ui.components.GlassChip
import com.yuguang.lumo.ui.components.GlassTone
import com.yuguang.lumo.ui.components.glass
import com.yuguang.lumo.ui.languageLabel
import com.yuguang.lumo.ui.shell.AppSection
import com.yuguang.lumo.ui.shell.SectionScaffold
import com.yuguang.lumo.ui.shortLanguageLabel
import com.yuguang.lumo.ui.theme.LocalSkin
import com.yuguang.lumo.ui.theme.LocalLumoPalette
import com.yuguang.lumo.ui.theme.LocalMotionEnabled
import com.yuguang.lumo.ui.theme.LumoIcons
import com.yuguang.lumo.ui.theme.SceneryCatalog
import com.yuguang.lumo.ui.storedVoiceLabel
import com.yuguang.lumo.ui.translationModelLabel
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TranslateScreen(
    onNavigate: (AppSection) -> Unit,
    viewModel: TranslateViewModel = hiltViewModel(),
    initialTab: TranslateTab? = null,
    onInitialTabConsumed: () -> Unit = {},
) {
    val state = viewModel.state
    // A late permission result must not default to opening a live (possibly paid) session.
    var pendingMicrophone by remember { mutableStateOf<MicRequest?>(null) }
    var upperFlipped by rememberSaveable { mutableStateOf(true) }
    var largeFaceText by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(initialTab) {
        initialTab?.let { requested ->
            viewModel.selectTab(requested, rememberChoice = false)
            onInitialTabConsumed()
        }
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_PAUSE) {
        viewModel.pausePreview()
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) {
        // Leaving the visible screen is an explicit capture boundary. Never auto-reconnect.
        pendingMicrophone = null
        viewModel.stopLive()
        viewModel.stopFace()
    }
    val gatewayMode = com.yuguang.lumo.ui.model.LocalGatewayMode.current
    val managedSpeech = com.yuguang.lumo.ui.model.LocalManagedSpeech.current
    val gatewayRevision = com.yuguang.lumo.ui.model.LocalGatewayRevision.current
    val speechCheck = com.yuguang.lumo.ui.model.LocalSpeechCheck.current
    val gatewaySpeechMessage = stringResource(when (speechCheck?.busy) {
        true -> R.string.speech_checking
        false -> R.string.speech_check_failed
        null -> R.string.gateway_speech_unavailable
    })
    val clipboard = LocalClipboard.current
    val clipLabel = stringResource(R.string.clip_translation)
    val scope = rememberCoroutineScope()
    var picking by remember { mutableStateOf<PickTarget?>(null) }
    var browse by remember { mutableStateOf<RecordBrowse?>(null) }
    val liveActive = state.livePhase == LivePhase.Connecting || state.livePhase == LivePhase.Listening
    val faceActive = state.facePhase == LivePhase.Connecting || state.facePhase == LivePhase.Listening
    val typing = state.tab == TranslateTab.Text && WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val recordKind = when (state.tab) {
        TranslateTab.Live -> "LIVE"
        TranslateTab.Text -> "TEXT"
        TranslateTab.Photo -> "PHOTO"
        TranslateTab.Face -> "FACE"
    }
    val tabRecords = remember(state.records, recordKind) { state.records.filter { it.kind == recordKind } }
    LaunchedEffect(state.tab) { browse = null }
    LaunchedEffect(state.livePhase) {
        if (liveActive) browse = null
    }
    BackHandler(enabled = browse != null || liveActive || faceActive) {
        when {
            browse != null -> {
                browse = when (val current = browse) {
                    is RecordBrowse.Detail -> if (current.fromAll) RecordBrowse.All else null
                    else -> null
                }
            }
            faceActive -> viewModel.stopFace()
            liveActive -> viewModel.stopLive()
        }
    }
    val openRecordId = (browse as? RecordBrowse.Detail)?.id
    DisposableEffect(openRecordId) {
        onDispose { if (openRecordId != null) viewModel.stopRecordSpeech() }
    }
    val pickPhoto = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri -> viewModel.selectPhoto(uri) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val needCameraText = stringResource(R.string.vision_need_camera)
    val cameraUnavailableText = stringResource(R.string.photo_camera_unavailable)
    val photoCopiedText = stringResource(R.string.photo_copied)
    var pendingCaptureUri by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<android.net.Uri?>(null) }
    val takePhoto = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture(),
    ) { success ->
        val uri = pendingCaptureUri
        pendingCaptureUri = null
        if (success && uri != null) viewModel.acceptCapture(uri)
        else viewModel.discardCapture(uri)
    }
    val launchCameraCapture: () -> Unit = capture@{
        if (pendingCaptureUri != null) return@capture
        runCatching {
            val uri = viewModel.newCaptureUri()
            pendingCaptureUri = uri
            takePhoto.launch(uri)
        }.onFailure {
            viewModel.discardCapture(pendingCaptureUri)
            pendingCaptureUri = null
            android.widget.Toast.makeText(context, cameraUnavailableText, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    val cameraPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) launchCameraCapture()
        else android.widget.Toast.makeText(context, needCameraText, android.widget.Toast.LENGTH_SHORT).show()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val request = pendingMicrophone
        pendingMicrophone = null
        val now = viewModel.state
        if (request != null && request.matches(now, viewModel.speechRouteRevision()) && browse == null) {
            when {
                request.revision != gatewayRevision || (gatewayMode && !(if (request.tab == TranslateTab.Text) {
                    managedSpeech
                } else {
                    viewModel.canCheckAst(gatewayRevision)
                })) -> viewModel.reportVoiceError(gatewaySpeechMessage)
                !granted && request.tab == TranslateTab.Text -> viewModel.denyTextMicrophone()
                !granted -> viewModel.denyMicrophone()
                request.tab == TranslateTab.Face -> viewModel.startFace()
                request.tab == TranslateTab.Live -> viewModel.toggleLive()
                else -> Unit // Text input still requires another physical press.
            }
        }
    }
    fun requestMicrophone(tab: TranslateTab) {
        val request = MicRequest(tab, gatewayRevision)
        if (pendingMicrophone != null || browse != null || !request.matches(viewModel.state, viewModel.speechRouteRevision())) return
        pendingMicrophone = request
        permission.launch(Manifest.permission.RECORD_AUDIO)
    }
    val view = LocalView.current
    if (liveActive || faceActive) KeepInterpreterAwake()
    DisposableEffect(Unit) {
        onDispose {
            viewModel.leaveLive()
            if (!view.context.findActivity().isChangingConfigurations) viewModel.clearPhoto()
        }
    }
    SectionScaffold(
        section = AppSection.Translate,
        title = stringResource(R.string.nav_translate),
        onNavigate = { section ->
            if (section != AppSection.Translate) {
                    viewModel.closeReply()
                viewModel.leaveLive()
                viewModel.clearPhoto()
            }
            onNavigate(section)
        },
        actions = {
            if (browse == null) {
                IconButton(
                        onClick = {
                            viewModel.openHistory()
                            browse = RecordBrowse.All
                        },
                        enabled = !liveActive && !faceActive,
                ) {
                    Icon(LumoIcons.Clock, contentDescription = stringResource(R.string.history))
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .then(if (state.tab == TranslateTab.Text || browse != null) Modifier.imePadding() else Modifier)
                .padding(horizontal = if (liveActive) 12.dp else 16.dp, vertical = if (liveActive) 4.dp else 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (browse == null && !typing && !liveActive) {
                TranslateModeSwitcher(
                    selected = state.tab,
                    onSelect = { viewModel.selectTab(it) },
                )
            }
            AnimatedVisibility(
                visible = true,
                enter = fadeIn(tween(150)),
                exit = fadeOut(tween(150)),
            ) {
                if (browse != null) {
                    RecordBrowser(
                        browse = browse!!,
                        records = tabRecords,
                        speakingKey = state.speakingKey,
                        message = state.message,
                        offerLocalFor = state.offerLocalFor,
                        onBack = {
                            browse = when (val current = browse) {
                                is RecordBrowse.Detail -> if (current.fromAll) RecordBrowse.All else null
                                else -> null
                            }
                        },
                        onOpen = { record ->
                            viewModel.openHistory()
                            browse = RecordBrowse.Detail(record.id, fromAll = browse is RecordBrowse.All)
                        },
                        onCopy = { text ->
                            scope.launch {
                                clipboard.setClipEntry(ClipData.newPlainText(clipLabel, text).toClipEntry())
                            }
                        },
                        onSpeak = { record -> viewModel.speak("record:${record.id}", record.targetText) },
                        onUseLocal = { text ->
                            viewModel.speak("local-once", text, forceLocal = true)
                            viewModel.dismissMessage()
                        },
                        onDelete = viewModel::deleteRecord,
                        onDeleteSelected = viewModel::deleteRecords,
                        onStopAudio = viewModel::stopRecordSpeech,
                        deleting = state.deletingRecords,
                        notice = state.historyNotice,
                        onRetakePhoto = {
                            // 回到图片翻译页并直接拉起选图器：用户点「重新选一张」就是想马上再拍。
                            browse = null
                            viewModel.selectTab(TranslateTab.Photo)
                            pickPhoto.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                            )
                        },
                        onReuse = { record ->
                            viewModel.reuseTextRecord(record)
                            browse = null
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else if (state.tab == TranslateTab.Live) {
                    LiveStage(
                        state = state,
                        records = tabRecords,
                        onPickSource = { picking = PickTarget.LiveSource },
                        onPickTarget = { picking = PickTarget.LiveTarget },
                        onPickVoice = { picking = PickTarget.Voice },
                        onPickReply = viewModel::pickLiveReply,
                        onStopAudio = viewModel::stopPresentationAudio,
                        onSwap = viewModel::swapLiveLanguages,
                        onToggle = {
                            if (liveActive) {
                                when (viewModel.state.livePhase) {
                                    LivePhase.Listening -> viewModel.toggleLive()
                                    LivePhase.Connecting -> viewModel.stopLive()
                                    else -> Unit // a late stop tap must not start another session
                                }
                            } else if (gatewayMode && !viewModel.canCheckAst(gatewayRevision)) {
                                viewModel.reportVoiceError(gatewaySpeechMessage)
                            } else {
                                requestMicrophone(TranslateTab.Live)
                            }
                        },
                        onCopy = { text ->
                            scope.launch {
                                clipboard.setClipEntry(ClipData.newPlainText(clipLabel, text).toClipEntry())
                            }
                        },
                        onSpeak = { text -> viewModel.speak("live-caption", text) },
                        onSpeakRecord = { record -> viewModel.speak("record:${record.id}", record.targetText) },
                        onOpenRecord = { record ->
                            viewModel.openHistory()
                            browse = RecordBrowse.Detail(record.id, fromAll = false)
                        },
                        onCaptionsOnly = viewModel::setCaptionsOnly,
                        onContinuous = viewModel::setContinuous,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else if (state.tab == TranslateTab.Photo) {
                    PhotoStage(
                        state = state,
                        message = state.message,
                        onPick = {
                            pickPhoto.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                            )
                        },
                        onCapture = {
                            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                                PackageManager.PERMISSION_GRANTED
                            ) {
                                launchCameraCapture()
                            } else {
                                cameraPermission.launch(Manifest.permission.CAMERA)
                            }
                        },
                        onTranslate = viewModel::translatePhoto,
                        onCancel = viewModel::cancelPhoto,
                        onClear = viewModel::clearPhoto,
                        onPickTarget = { picking = PickTarget.TextTarget },
                        onCopy = { text ->
                            scope.launch {
                                clipboard.setClipEntry(ClipData.newPlainText(clipLabel, text).toClipEntry())
                            }
                            android.widget.Toast.makeText(context, photoCopiedText, android.widget.Toast.LENGTH_SHORT).show()
                        },
                        onSpeak = { text -> viewModel.speak("photo-line", text) },
                        onReply = viewModel::usePhotoLine,
                        onStopAudio = viewModel::stopPresentationAudio,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else if (state.tab == TranslateTab.Face) {
                    FaceToFaceStage(
                        state = state,
                        onStart = {
                            if (gatewayMode && !viewModel.canCheckAst(gatewayRevision)) {
                                viewModel.reportVoiceError(gatewaySpeechMessage)
                            } else if (ContextCompat.checkSelfPermission(view.context, Manifest.permission.RECORD_AUDIO) ==
                                PackageManager.PERMISSION_GRANTED
                            ) {
                                viewModel.startFace()
                            } else {
                                requestMicrophone(TranslateTab.Face)
                            }
                        },
                        onStop = viewModel::stopFace,
                        onSwap = viewModel::swapFace,
                        onToggleLock = viewModel::toggleFaceLock,
                        upperFlipped = upperFlipped,
                        largeText = largeFaceText,
                        onFlip = { upperFlipped = !upperFlipped },
                        onTextSize = { largeFaceText = !largeFaceText },
                        onSpeak = { text -> viewModel.speak("face-line", text) },
                        onCopy = { text ->
                            scope.launch {
                                clipboard.setClipEntry(ClipData.newPlainText(clipLabel, text).toClipEntry())
                            }
                        },
                        onClear = viewModel::clearFaceTurns,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    TextStage(
                        state = state,
                        records = tabRecords,
                        onPickSource = { picking = PickTarget.TextSource },
                        onPickTarget = { picking = PickTarget.TextTarget },
                        onSwap = viewModel::swapTextLanguages,
                        onPickModel = { picking = PickTarget.Model },
                        onInput = viewModel::updateInput,
                        onEdit = viewModel::editInput,
                        onPreview = viewModel::setPreviewEnabled,
                        onPresent = viewModel::stopPresentationAudio,
                        onReply = viewModel::openReply,
                        typing = typing,
                        onCancel = viewModel::cancelTranslation,
                        onReplaceWord = viewModel::replaceWord,
                        onUndoWord = viewModel::undoReplaceWord,
                        onClear = viewModel::clearInput,
                        onTranslate = {
                            if (state.translating || state.output.isNotBlank()) {
                                viewModel.saveDisplayedTranslation()
                            } else {
                                viewModel.translate(save = true)
                            }
                        },
                        onCopy = {
                            scope.launch {
                                if (viewModel.state.output == state.output && state.output.isNotBlank()) {
                                    clipboard.setClipEntry(ClipData.newPlainText(clipLabel, state.output).toClipEntry())
                                }
                            }
                        },
                        onSpeak = {
                            if (viewModel.state.output == state.output && state.output.isNotBlank()) {
                                viewModel.speak("text-output", state.output)
                            }
                        },
                        onUseLocal = { text ->
                            viewModel.speak("local-once", text, forceLocal = true)
                            viewModel.dismissMessage()
                        },
                        onOpenRecord = { record ->
                            viewModel.openHistory()
                            browse = RecordBrowse.Detail(record.id, fromAll = false)
                        },
                        onSpeakRecord = { record -> viewModel.speak("record:${record.id}", record.targetText) },
                        onVoicePhase = viewModel::setVoicePhase,
                        onVoiceResult = viewModel::applyVoiceInput,
                        onVoiceError = viewModel::reportVoiceError,
                        recognize = viewModel::recognize,
                        speechRouteRevision = viewModel::speechRouteRevision,
                        onRequestMic = { requestMicrophone(TranslateTab.Text) },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
    picking?.let { target ->
        OptionSheet(target = target, state = state, onDismiss = { picking = null }, viewModel = viewModel)
    }
    viewModel.liveSelection?.let { current ->
        LiveSelectionDialog(
            selection = current,
            onApply = { viewModel.useLiveSelection(current, it) },
            onDismiss = viewModel::closeReply,
        )
    }
    viewModel.pendingReply?.let { snapshot ->
        ReplyAssistantDialog(
            source = snapshot.original,
            targetLanguage = if (snapshot.sourceLanguage.isBlank()) null
                else languageLabel(snapshot.sourceLanguage, textLanguages).takeIf { it.isNotBlank() },
            initialIntent = snapshot.initialIntent,
            onDismiss = viewModel::closeReply,
        )
    }
}

/** 模式 chip 高度：44dp 够拇指扫到，也给 22dp 图标留出上下各 11dp。 */
private val MODE_CHIP_HEIGHT = 44.dp

/**
 * 四段模式：一行可横滑的玻璃 chip。
 *
 * 原来四段等分整宽，图标与文字被挤在 88dp 里；改成按内容排布 + 横滑后，
 * 每段各自拿到 22dp 图标 + 13sp 短标签的呼吸，选中态用朱砂描边加一道底印点出。
 */
@Composable
private fun TranslateModeSwitcher(
    selected: TranslateTab,
    onSelect: (TranslateTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val apple = LocalSkin.current == com.yuguang.lumo.ui.theme.Skin.Apple
    val tabs = remember {
        listOf(
            Triple(TranslateTab.Live, R.string.tab_live, LumoIcons.Realtime),
            Triple(TranslateTab.Text, R.string.tab_text, LumoIcons.TextLines),
            Triple(TranslateTab.Photo, R.string.tab_photo, LumoIcons.Picture),
            Triple(TranslateTab.Face, R.string.tab_face, LumoIcons.Face),
        )
    }
    if (apple) {
        val isDark = com.yuguang.lumo.ui.theme.LocalIsDarkTheme.current
        val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
        val selectedIndex = tabs.indexOfFirst { it.first == selected }.coerceAtLeast(0)
        val motion = LocalMotionEnabled.current
        val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
        val slide by androidx.compose.animation.core.animateFloatAsState(
            targetValue = selectedIndex.toFloat(),
            animationSpec = if (motion) androidx.compose.animation.core.spring(
                dampingRatio = 0.85f,
                stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow,
            ) else androidx.compose.animation.core.snap(),
            label = "translateSegSlide",
        )
        val trackColor = if (isDark) Color(0xFF1C1C1E) else Color(0xFFE9E9EE)
        val thumbColor = if (isDark) Color(0xFF3A3A3C) else Color.White

        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(42.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(trackColor)
                .padding(3.dp)
                .selectableGroup(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(1f / tabs.size)
                    .fillMaxHeight()
                    .graphicsLayer {
                        val direction = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) -1f else 1f
                        translationX = direction * size.width * slide
                    }
                    .clip(RoundedCornerShape(11.dp))
                    .background(thumbColor),
            )
            Row(modifier = Modifier.fillMaxSize()) {
                tabs.forEach { (tab, labelRes, _) ->
                    val active = tab == selected
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(11.dp))
                            .selectable(
                                selected = active,
                                onClick = {
                                    if (!active) {
                                        haptic.performHapticFeedback(
                                            androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove,
                                        )
                                        onSelect(tab)
                                    }
                                },
                                role = Role.Tab,
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(labelRes),
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontSize = 13.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = if (active) MaterialTheme.colorScheme.onSurface
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        return
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tabs.forEach { (tab, labelRes, icon) ->
            ModeChip(
                label = stringResource(labelRes),
                icon = icon,
                selected = tab == selected,
                onClick = { onSelect(tab) },
            )
        }
    }
}

@Composable
private fun ModeChip(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalLumoPalette.current
    val shape = RoundedCornerShape(22.dp)
    val tint = if (selected) palette.cinnabar else MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = Modifier
            .height(MODE_CHIP_HEIGHT)
            .glass(shape = shape, level = if (selected) 0.9f else 0.72f)
            .background(
                color = if (selected) palette.cinnabar.copy(alpha = 0.10f) else Color.Transparent,
                shape = shape,
            )
            .border(
                width = 1.dp,
                color = if (selected) palette.cinnabar.copy(alpha = 0.85f) else palette.glassBorder,
                shape = shape,
            )
            .clip(shape)
            .selectable(
                selected = selected,
                onClick = onClick,
                role = Role.Tab,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp), tint = tint)
            Spacer(modifier = Modifier.width(7.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = tint,
                maxLines = 1,
            )
        }
        // 选中：底沿一道 1.5dp 朱砂底印，像 chip 下压了半枚印。
        if (selected) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 5.dp)
                    .width(22.dp)
                    .height(1.5.dp)
                    .background(palette.cinnabar, RoundedCornerShape(1.dp)),
            )
        }
    }
}

@Composable
private fun TextStage(
    state: TranslateUiState,
    records: List<TranslationEntity>,
    onPickSource: () -> Unit,
    onPickTarget: () -> Unit,
    onSwap: () -> Unit,
    onPickModel: () -> Unit,
    onInput: (String) -> Unit,
    onEdit: (TextFieldValue) -> Unit,
    onPreview: (Boolean) -> Unit,
    onPresent: () -> Unit,
    onReply: () -> Unit,
    typing: Boolean,
    onCancel: () -> Unit,
    onReplaceWord: (TranslationWordEdit) -> Unit,
    onUndoWord: () -> Unit,
    onClear: () -> Unit,
    onTranslate: () -> Unit,
    onCopy: () -> Unit,
    onSpeak: () -> Unit,
    onUseLocal: (String) -> Unit,
    onOpenRecord: (TranslationEntity) -> Unit,
    onSpeakRecord: (TranslationEntity) -> Unit,
    onVoicePhase: (VoicePhase) -> Unit,
    onVoiceResult: (String) -> Unit,
    onVoiceError: (String) -> Unit,
    recognize: (ByteArray, (String) -> Unit, (String) -> Unit) -> Unit,
    speechRouteRevision: () -> Long,
    onRequestMic: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sampleSentence = stringResource(R.string.translate_sample_sentence)
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val latestVoiceResult by rememberUpdatedState(onVoiceResult)
    val latestVoicePhase by rememberUpdatedState(onVoicePhase)
    val latestVoiceError by rememberUpdatedState(onVoiceError)
    val latestRecognize by rememberUpdatedState(recognize)
    val latestRouteRevision by rememberUpdatedState(speechRouteRevision)
    val speech = remember(context) {
        SpeechInput(
            context = context,
            onText = { latestVoiceResult(it) },
            onPhase = { latestVoicePhase(it) },
            onError = { latestVoiceError(it) },
            recognize = { wav, ok, fail -> latestRecognize(wav, ok, fail) },
            routeVersion = { latestRouteRevision() },
        )
    }
    DisposableEffect(speech) {
        onDispose {
            speech.destroy()
            latestVoicePhase(VoicePhase.Idle)
        }
    }
    val textGatewayRevision = com.yuguang.lumo.ui.model.LocalGatewayRevision.current
    val gatewayInputBlocked = com.yuguang.lumo.ui.model.LocalGatewayMode.current && !com.yuguang.lumo.ui.model.LocalManagedSpeech.current
    LaunchedEffect(textGatewayRevision, gatewayInputBlocked) {
        speech.destroy()
        latestVoicePhase(VoicePhase.Idle)
    }
    val listening = state.voicePhase == VoicePhase.Listening
    val recognizing = state.voicePhase == VoicePhase.Recognizing
    // 粘贴：把剪贴板里的文字接在已输入内容后面。Android 10+ 只允许前台应用读剪贴板，
    // 而这里一定是前台点按，所以直接读系统服务即可，不需要额外权限。
    val paste: () -> Unit = {
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val text = manager?.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
            ?.coerceToText(context)
            ?.toString()
            .orEmpty()
            .trim()
        if (text.isNotBlank()) {
            onInput(if (state.input.isBlank()) text else state.input.trimEnd() + "\n" + text)
        }
    }
    val windowHeightPx = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.height
    val compactHeight = with(LocalDensity.current) { windowHeightPx.toDp() < 480.dp }
    val scroll = rememberScrollState()
    Column(
        modifier = if (compactHeight) modifier.verticalScroll(scroll) else modifier,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            modifier = if (compactHeight) Modifier else Modifier.weight(1f).verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            LanguageCard(
                source = languageLabel(state.textSource, textLanguages),
                target = languageLabel(state.textTarget, textLanguages),
                trailing = translationModelLabel(state.model),
                onSource = onPickSource,
                onTarget = onPickTarget,
                onSwap = onSwap,
                onTrailing = onPickModel,
            )
            TranslationWorkbench(
                state = state,
                onEdit = onEdit,
                onPreview = onPreview,
                onPresent = onPresent,
                onReply = onReply,
                onCancel = onCancel,
                onReplaceWord = onReplaceWord,
                onUndoWord = onUndoWord,
                onClear = onClear,
                onTranslate = onTranslate,
                onCopy = onCopy,
                onSpeak = onSpeak,
                onPaste = paste,
            )
            state.message?.let { message ->
                ErrorCard(message = message)
                if (state.offerLocalFor != null) {
                    TextButton(onClick = { onUseLocal(state.offerLocalFor) }) {
                        Text(stringResource(R.string.use_local_once))
                    }
                }
            }
            LastRecordHint(
                records = records,
                onOpen = onOpenRecord,
                onSpeak = onSpeakRecord,
                onTry = { onInput(sampleSentence) },
            )
        }
        // 「按住说话」贴底：和同传的主按钮同一条基线，navigationBarsPadding 让手势条不压按钮。
        if (typing && !listening && !recognizing) return@Column
        if (gatewayInputBlocked) {
            val check = com.yuguang.lumo.ui.model.LocalSpeechCheck.current
            if (check != null && !check.busy) {
                TextButton(onClick = check.retry, modifier = Modifier.navigationBarsPadding()) {
                    Text(stringResource(R.string.speech_check_retry))
                }
            } else {
                Text(stringResource(if (check != null) R.string.speech_checking else R.string.gateway_speech_unavailable),
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp).navigationBarsPadding())
            }
        } else HoldToTalkButton(
            listening = listening,
            recognizing = recognizing,
            enabled = !state.translating && !state.composing,
            onRequestMic = onRequestMic,
            onStart = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                // 把已有输入作为前缀传进去：边说边接在原句后面，不会把上一句吃掉。
                speech.start(state.input)
            },
            onStop = { speech.stop() },
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
        )
    }
}

@Composable
private fun HoldToTalkButton(
    listening: Boolean,
    recognizing: Boolean,
    enabled: Boolean,
    onRequestMic: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val active = listening || recognizing
    val label = when {
        recognizing -> stringResource(R.string.recognizing)
        listening -> stringResource(R.string.release_to_stop)
        else -> stringResource(R.string.hold_to_talk)
    }
    val palette = LocalLumoPalette.current
    val ringShape = RoundedCornerShape(28.dp)
    // 朱砂环：待按是纸上一圈朱砂，按住才整颗填实。
    Box(
        modifier = modifier
            .height(56.dp)
            .glass(shape = ringShape, level = 0.9f)
            .background(if (listening) palette.cinnabar else Color.Transparent, ringShape)
            .border(
                width = 1.5.dp,
                color = palette.cinnabar.copy(alpha = if (active) 1f else 0.6f),
                shape = ringShape,
            )
            .clip(ringShape)
            .pointerInput(enabled, recognizing) {
                detectTapGestures(
                    onPress = {
                        if (!enabled || recognizing) return@detectTapGestures
                        val granted = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.RECORD_AUDIO,
                        ) == PackageManager.PERMISSION_GRANTED
                        if (!granted) {
                            onRequestMic()
                            return@detectTapGestures
                        }
                        onStart()
                        tryAwaitRelease()
                        onStop()
                    },
                )
            },
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            val content = if (listening) palette.sealInk else palette.cinnabar
            if (recognizing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = palette.cinnabar,
                )
                Spacer(modifier = Modifier.width(8.dp))
            } else {
                Icon(
                    LumoIcons.Mic,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = content,
                )
                Spacer(modifier = Modifier.width(8.dp))
            }
            Text(
                label,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                color = content,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 上次记录：一块 0.9f 的玻璃卡。
 *
 * 有记录 → 译文首行（最多两行）+ 时间 + 右侧播放按钮；
 * 没记录 → 一句「对着手机说」加一枚示例句 chip，点一下把这句填进文本输入。
 * 原来的裸字贴在画心上，既不好读也不好点。
 */
@Composable
internal fun LastRecordHint(
    records: List<TranslationEntity>,
    onOpen: (TranslationEntity) -> Unit,
    onSpeak: (TranslationEntity) -> Unit,
    onTry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sampleSentence = stringResource(R.string.translate_sample_sentence)
    val latest = records.firstOrNull()
    if (latest == null) {
        GlassCard(
            modifier = modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            level = 0.9f,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Text(
                stringResource(R.string.try_hint),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(8.dp))
            GlassChip(
                text = sampleSentence,
                selected = false,
                onClick = onTry,
                modifier = Modifier.align(Alignment.Start),
            )
        }
    } else {
        val preview = latest.targetText.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            .ifBlank { stringResource(R.string.no_target) }
        GlassCard(
            modifier = modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            level = 0.9f,
            onClick = { onOpen(latest) },
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        stringResource(R.string.last_record, preview),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        recordWhen(latest.createdAt, withClock = true),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                // 播放：40dp 玻璃圆钮，点它是朗读这条译文，点卡片其余部分是打开详情。
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .glass(shape = CircleShape, level = 0.9f)
                        .border(1.dp, LocalLumoPalette.current.cinnabar.copy(alpha = 0.5f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    IconButton(onClick = { onSpeak(latest) }, modifier = Modifier.size(40.dp)) {
                        Icon(
                            LumoIcons.Play,
                            contentDescription = stringResource(R.string.read_translation),
                            modifier = Modifier.size(18.dp),
                            tint = LocalLumoPalette.current.cinnabar,
                        )
                    }
                }
            }
        }
    }
}

private sealed interface RecordBrowse {
    data object All : RecordBrowse
    data class Detail(val id: Long, val fromAll: Boolean) : RecordBrowse
}

@Composable
private fun RecordBrowser(
    browse: RecordBrowse,
    records: List<TranslationEntity>,
    speakingKey: String?,
    message: String?,
    offerLocalFor: String?,
    onBack: () -> Unit,
    onOpen: (TranslationEntity) -> Unit,
    onCopy: (String) -> Unit,
    onSpeak: (TranslationEntity) -> Unit,
    onUseLocal: (String) -> Unit,
    onDelete: (Long) -> Unit,
    onDeleteSelected: (Set<Long>) -> Unit,
    onStopAudio: () -> Unit,
    deleting: Boolean,
    notice: String?,
    onReuse: (TranslationEntity) -> Unit,
    modifier: Modifier = Modifier,
    /** 图片翻译记录里的「重新选一张」；由调用方接到选图器上。 */
    onRetakePhoto: (() -> Unit)? = null,
) {
    var query by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    when (browse) {
        RecordBrowse.All -> TranslationHistoryList(
            records = records,
            onBack = onBack,
            onOpen = onOpen,
            query = query,
            onQuery = { query = it },
            list = list,
            deleting = deleting,
            notice = notice,
            onDelete = onDeleteSelected,
            modifier = modifier,
        )
        is RecordBrowse.Detail -> {
            val record = records.firstOrNull { it.id == browse.id }
            if (record == null) {
                LaunchedEffect(browse.id) { onBack() }
            } else {
                RecordDetail(
                    record = record,
                    speaking = speakingKey == "record:${record.id}",
                    message = notice ?: message,
                    offerLocalFor = offerLocalFor,
                    onBack = onBack,
                    onCopy = { onCopy(record.targetText) },
                    onSpeak = { onSpeak(record) },
                    onStopAudio = onStopAudio,
                    onUseLocal = onUseLocal,
                    onDelete = { onDelete(record.id) },
                    onReuse = { onReuse(record) },
                    onRetakePhoto = if (record.kind == "PHOTO") onRetakePhoto else null,
                    modifier = modifier,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecordDetail(
    record: TranslationEntity,
    speaking: Boolean,
    message: String?,
    offerLocalFor: String?,
    onBack: () -> Unit,
    onCopy: () -> Unit,
    onSpeak: () -> Unit,
    onStopAudio: () -> Unit,
    onUseLocal: (String) -> Unit,
    onDelete: () -> Unit,
    onReuse: () -> Unit,
    modifier: Modifier = Modifier,
    /** 图片翻译记录专用的「重新选图」出口；非图片来源时为 null。 */
    onRetakePhoto: (() -> Unit)? = null,
) {
    var confirming by remember(record.id) { mutableStateOf(false) }
    val languages = if (record.kind == "LIVE" || record.kind == "FACE") liveLanguages else textLanguages
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 详情顶部也是一张玻璃卡：时间 / 语言 / 音色三行小字不能直接压山水。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .glass(shape = RoundedCornerShape(20.dp), level = 0.9f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(LumoIcons.Back, contentDescription = stringResource(R.string.back))
            }
            Column(modifier = Modifier.padding(vertical = 10.dp)) {
                Text(recordWhen(record.createdAt, withClock = true), style = MaterialTheme.typography.titleMedium)
                Text(
                    "${languageLabel(record.sourceLang, languages)} → ${languageLabel(record.targetLang, languages)}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    when (record.kind) {
                        "LIVE" -> storedVoiceLabel(LiveTranscript.voice(record.option))
                        "PHOTO" -> record.option
                        "FACE" -> stringResource(
                            if (record.option == "ME") R.string.face_me else R.string.face_other,
                        )
                        else -> translationModelLabel(record.option)
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 图片翻译只存文字：原图在识别完成后就被删掉了，
            // 这里说清楚，并提供「重新选一张」的出口，避免用户以为图丢了是 bug。
            if (record.kind == "PHOTO") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .glass(shape = RoundedCornerShape(12.dp), level = 0.8f),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            stringResource(R.string.photo_record_no_image),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (onRetakePhoto != null) {
                            TextButton(
                                onClick = onRetakePhoto,
                                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp),
                            ) { Text(stringResource(R.string.photo_record_retake)) }
                        }
                    }
                }
            }
            if (record.kind == "LIVE") {
                val stable = remember(record.sourceText, record.option) {
                    LiveTranscript.confirmed(record.sourceText, record.option)
                }
                var viewing by rememberSaveable(record.id) { mutableStateOf(false) }
                if (stable.isNotBlank()) {
                    TextButton(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { onStopAudio(); viewing = true },
                    ) {
                        Icon(LumoIcons.MindMap, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.minutes_title))
                    }
                    if (viewing) MeetingNotesDialog(stable) { viewing = false }
                }
                if (LiveTranscript.legacy(record.option) || stable != record.sourceText) {
                    Text(
                        stringResource(if (LiveTranscript.legacy(record.option)) R.string.minutes_legacy
                            else R.string.minutes_partial),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            CaptionCard(stringResource(R.string.source_label), record.sourceText.ifBlank { stringResource(R.string.no_source) }, "", compact = true)
            CaptionCard(stringResource(R.string.target_label), record.targetText.ifBlank { stringResource(R.string.no_target) }, "", compact = false)
        }
        message?.let {
            ErrorCard(message = it)
            if (offerLocalFor != null) {
                TextButton(onClick = { onUseLocal(offerLocalFor) }) { Text(stringResource(R.string.use_local_once)) }
            }
        }
        if (confirming) {
            Text(stringResource(R.string.delete_record_confirm))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { confirming = false }) { Text(stringResource(R.string.cancel)) }
                TextButton(onClick = onDelete) { Text(stringResource(R.string.delete)) }
            }
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (record.kind == "TEXT") {
                    TextButton(onClick = onReuse) { Text(stringResource(R.string.fill_input)) }
                }
                TextButton(onClick = onCopy, enabled = record.targetText.isNotBlank()) {
                    Text(stringResource(R.string.copy_translation))
                }
                if (record.targetText.isNotBlank()) {
                    TextButton(onClick = onSpeak) {
                        Text(stringResource(if (speaking) R.string.stop_reading else R.string.read_translation))
                    }
                }
                TextButton(onClick = { confirming = true }) { Text(stringResource(R.string.delete)) }
            }
        }
    }
}

@Composable
internal fun RecordSummary(
    record: TranslationEntity,
    selecting: Boolean,
    selected: Boolean,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
) {
    val pair = "${shortLanguageLabel(record.sourceLang)} → ${shortLanguageLabel(record.targetLang)}"
    val palette = LocalLumoPalette.current
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    // 每条记录带一幅「那天的山」缩略图：翻历史先认画，再读字。
    val skin = LocalSkin.current
    val thumb = remember(record.id, skin) {
        SceneryCatalog.daily(record.createdAt / 86_400_000L, skin)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(shape = RoundedCornerShape(20.dp), level = 0.9f)
            .translationRecordSelection(selecting, selected, onTap, onLongPress),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (selecting) {
                Icon(
                    if (selected) LumoIcons.CheckOn else LumoIcons.CheckOff,
                    contentDescription = null,
                    tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            } else {
                AsyncImage(
                    model = if (dark) thumb.nightRes else thumb.dayRes,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(width = 44.dp, height = 58.dp)
                        .clip(RoundedCornerShape(12.dp)),
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier.glass(shape = RoundedCornerShape(8.dp), level = 0.8f),
                    ) {
                        Text(
                            when (record.kind) {
                                "LIVE" -> stringResource(R.string.tab_live)
                                "PHOTO" -> stringResource(R.string.tab_photo)
                                "FACE" -> stringResource(R.string.tab_face)
                                else -> stringResource(R.string.tab_text)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                    Text(
                        recordWhen(record.createdAt, withClock = false),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        pair,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    record.targetText.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                        .ifBlank { stringResource(R.string.no_target) },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    record.sourceText.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                        .ifBlank { stringResource(R.string.no_source) },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!selecting) {
                Icon(
                    LumoIcons.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun recordWhen(createdAt: Long, withClock: Boolean): String {
    val locale = LocalConfiguration.current.locales[0]
    val record = Calendar.getInstance().apply { timeInMillis = createdAt }
    val today = Calendar.getInstance()
    val yesterday = (today.clone() as Calendar).apply { add(Calendar.DATE, -1) }
    val clock = SimpleDateFormat("HH:mm", locale).format(Date(createdAt))
    val chinese = locale.language == "zh"
    return when {
        sameDay(record, today) -> clock
        sameDay(record, yesterday) -> if (withClock) stringResource(R.string.yesterday_time, clock) else stringResource(R.string.yesterday)
        withClock -> SimpleDateFormat(if (chinese) "MM-dd HH:mm" else "MMM d, HH:mm", locale).format(Date(createdAt))
        else -> SimpleDateFormat(if (chinese) "MM-dd" else "MMM d", locale).format(Date(createdAt))
    }
}

@Composable
internal fun recordDayLabel(createdAt: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    val record = Calendar.getInstance().apply { timeInMillis = createdAt }
    val today = Calendar.getInstance()
    val yesterday = (today.clone() as Calendar).apply { add(Calendar.DATE, -1) }
    val chinese = locale.language == "zh"
    return when {
        sameDay(record, today) -> stringResource(R.string.today)
        sameDay(record, yesterday) -> stringResource(R.string.yesterday)
        record.get(Calendar.YEAR) == today.get(Calendar.YEAR) ->
            SimpleDateFormat(if (chinese) "M月d日" else "MMM d", locale).format(Date(createdAt))
        else -> SimpleDateFormat(if (chinese) "yyyy年M月d日" else "MMM d, yyyy", locale).format(Date(createdAt))
    }
}

private fun sameDay(left: Calendar, right: Calendar): Boolean =
    left.get(Calendar.YEAR) == right.get(Calendar.YEAR) &&
        left.get(Calendar.DAY_OF_YEAR) == right.get(Calendar.DAY_OF_YEAR)

@Composable
internal fun LanguageCard(
    source: String,
    target: String,
    trailing: String?,
    onSource: () -> Unit,
    onTarget: () -> Unit,
    onSwap: (() -> Unit)?,
    onTrailing: (() -> Unit)?,
    modifier: Modifier = Modifier,
    hint: String? = null,
) {
    val palette = LocalLumoPalette.current
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .glass(shape = shape, level = 0.9f)
            .border(1.dp, palette.glassBorder, shape),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LanguageChip(source, onSource, Modifier.weight(1f))
            if (onSwap != null) {
                Box(
                    modifier = Modifier
                        .glass(shape = CircleShape, tone = GlassTone.Paper, level = 0.7f)
                        .border(
                            width = 1.dp,
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f),
                            shape = CircleShape,
                        ),
                ) {
                    IconButton(onClick = onSwap, modifier = Modifier.size(40.dp)) {
                        Icon(
                            LumoIcons.Swap,
                            contentDescription = stringResource(R.string.swap_languages),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            LanguageChip(target, onTarget, Modifier.weight(1f))
            if (trailing != null && onTrailing != null) {
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(18.dp)
                        .background(palette.glassBorder),
                )
                Spacer(modifier = Modifier.width(6.dp))
                SettingPill(label = trailing, onClick = onTrailing)
            }
        }
        if (hint != null) {
            Text(
                hint,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 卡右端的小设置 chip：朱砂淡底 + 细边 + 一个小箭头，40dp 高、触达按拇指给足。 */
@Composable
private fun SettingPill(label: String, onClick: () -> Unit) {
    val palette = LocalLumoPalette.current
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier = Modifier
            .heightIn(min = 40.dp)
            .widthIn(max = 100.dp)
            .clip(shape)
            .background(palette.cinnabar.copy(alpha = 0.10f), shape)
            .border(1.dp, palette.cinnabar.copy(alpha = 0.45f), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = palette.cinnabar,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Icon(
            LumoIcons.ChevronDown,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = palette.cinnabar,
        )
    }
}

@Composable
private fun LanguageChip(label: String, onClick: () -> Unit, modifier: Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp),
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CaptionCard(title: String, committed: String, partial: String, compact: Boolean) {
    // 源文是纸白、译文带一层石青：不看标题也知道哪一半是哪一半。
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(
                shape = RoundedCornerShape(22.dp),
                tone = if (compact) GlassTone.Paper else GlassTone.Celadon,
                level = if (compact) 0.85f else 1f,
            ),
    ) {
        Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.labelLarge,
                color = if (compact) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.primary
                },
            )
            if (committed.isNotBlank()) {
                Text(
                    committed,
                    modifier = Modifier.padding(top = 8.dp),
                    style = if (compact) {
                        MaterialTheme.typography.bodyLarge
                    } else {
                        MaterialTheme.typography.titleLarge
                    },
                )
            }
            if (partial.isNotBlank()) {
                Text(
                    partial,
                    modifier = Modifier.padding(top = 8.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
    }
}

private enum class PickTarget { TextSource, TextTarget, LiveSource, LiveTarget, Model, Voice }

private val preferredTextCodes = listOf("zh", "en", "ja", "ko")
private val preferredLiveCodes = listOf("zh", "en", "ja", "ko")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OptionSheet(
    target: PickTarget,
    state: TranslateUiState,
    viewModel: TranslateViewModel,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var custom by remember { mutableStateOf("") }
    var showCustom by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            when (target) {
                PickTarget.Model -> {
                    Text(stringResource(R.string.translation_model), style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    translationModels.forEach { option ->
                        OptionRow(
                            label = stringResource(option.labelRes),
                            detail = option.id,
                            selected = state.model == option.id,
                            onClick = {
                                viewModel.selectModel(option.id)
                                onDismiss()
                            },
                        )
                    }
                    TextButton(onClick = { showCustom = !showCustom }) {
                        Text(stringResource(R.string.other_model))
                    }
                    if (showCustom) {
                        Text(
                            stringResource(R.string.other_model_detail),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedTextField(
                            value = custom,
                            onValueChange = { custom = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text(stringResource(R.string.other_model)) },
                        )
                        Button(
                            onClick = {
                                viewModel.selectModel(custom)
                                onDismiss()
                            },
                            enabled = custom.isNotBlank(),
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(stringResource(R.string.use_this_id)) }
                    }
                }
                PickTarget.Voice -> {
                    Text(stringResource(R.string.choose_voice), style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    VoiceChoice.entries.forEach { voice ->
                        OptionRow(
                            label = stringResource(voice.labelRes),
                            detail = null,
                            selected = state.liveVoice == voice,
                            onClick = {
                                viewModel.selectLiveVoice(voice)
                                onDismiss()
                            },
                        )
                    }
                }
                else -> {
                    val source = target == PickTarget.TextSource || target == PickTarget.LiveSource
                    val languages = when (target) {
                        PickTarget.TextSource -> listOf(SpeechLanguage("", R.string.lang_auto)) + preferLanguages(textLanguages, preferredTextCodes)
                        PickTarget.TextTarget -> preferLanguages(textLanguages, preferredTextCodes)
                        else -> preferLanguages(
                            liveLanguages.filter { language ->
                                source || (language.code != "yue-CN" && language.code != "sh-CN")
                            },
                            preferredLiveCodes,
                        )
                    }
                    val selected = when (target) {
                        PickTarget.TextSource -> state.textSource
                        PickTarget.TextTarget -> state.textTarget
                        PickTarget.LiveSource -> state.liveSourceLang
                        else -> state.liveTargetLang
                    }
                    languages.forEach { language ->
                        OptionRow(
                            label = stringResource(language.labelRes),
                            detail = null,
                            selected = language.code == selected,
                            onClick = {
                                when (target) {
                                    PickTarget.TextSource, PickTarget.TextTarget ->
                                        viewModel.selectTextLanguage(source, language.code)
                                    else -> viewModel.selectLiveLanguage(source, language.code)
                                }
                                onDismiss()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OptionRow(label: String, detail: String?, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                label,
                style = MaterialTheme.typography.bodyLarge,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
            detail?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (selected) {
            Icon(LumoIcons.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        }
    }
}

private fun preferLanguages(languages: List<SpeechLanguage>, preferred: List<String>): List<SpeechLanguage> {
    val head = preferred.mapNotNull { code -> languages.firstOrNull { it.code == code } }
    val rest = languages.filter { it.code !in preferred }
    return head + rest
}

internal tailrec fun Context.findActivity(): Activity = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> error(getString(R.string.activity_missing))
}
