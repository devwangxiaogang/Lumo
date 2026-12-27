package com.yuguang.lumo.ui.voice

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import com.yuguang.lumo.R
import com.yuguang.lumo.domain.model.Role
import com.yuguang.lumo.domain.model.VoiceChoice
import com.yuguang.lumo.domain.voice.VoicePersonaId
import com.yuguang.lumo.ui.assist.ReplyAssistantDialog
import com.yuguang.lumo.ui.camera.CameraEyePreview
import com.yuguang.lumo.ui.camera.rememberCameraEyeController
import com.yuguang.lumo.ui.chat.SpeechInput
import com.yuguang.lumo.ui.chat.VoicePhase
import com.yuguang.lumo.ui.components.glass
import com.yuguang.lumo.ui.theme.AiColors
import com.yuguang.lumo.ui.theme.LocalLumoPalette
import com.yuguang.lumo.ui.theme.LocalMotionEnabled
import com.yuguang.lumo.ui.theme.LocalSkin
import com.yuguang.lumo.ui.theme.LumoIcons
import com.yuguang.lumo.ui.theme.LumoType
import com.yuguang.lumo.ui.theme.Skin
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlinx.coroutines.launch

/** 语音页配色随主题切换：浅色暖白 + 靛紫光晕，深色深空蓝 + 靛紫光晕。 */
private data class VoicePalette(
    val bgTop: Color,
    val bgBottom: Color,
    val glow: Color,
    val card: Color,
    val cardSoft: Color,
    val accent: Color,
    val accentDeep: Color,

    /** 石青：冷色一侧，光球与次要文字。 */
    val celadon: Color,

    /** 鎏金：只在提示与刻度上用一点。 */
    val gold: Color,

    /** 压暗层：页面自己的「更深一层墨」。 */
    val veil: Color,

    /** 宣纸盘：光球的底，比页面纸色再亮一分。 */
    val disc: Color,

    /** 盘上墨色：波形与模型名，不再用白字压色块。 */
    val discInk: Color,
    val text: Color,
    val textDim: Color,
    val online: Color,
    val border: Color,
    val isDark: Boolean,
)

@Composable
private fun rememberVoicePalette(): VoicePalette {
    val cs = MaterialTheme.colorScheme
    val lumo = LocalLumoPalette.current
    val dark = cs.background.luminance() < 0.5f
    val apple = LocalSkin.current == Skin.Apple
    if (apple) {
        return VoicePalette(
            bgTop = Color.Transparent,
            bgBottom = Color.Transparent,
            glow = cs.primary,
            card = lumo.paperGlass,
            cardSoft = lumo.paperGlass,
            accent = cs.primary,
            accentDeep = if (dark) Color(0xFF0055B3) else Color(0xFF0051A8),
            celadon = if (dark) Color(0xFF64D2FF) else Color(0xFF5AC8FA),
            gold = if (dark) Color(0xFFBF5AF2) else Color(0xFFAF52DE),
            text = cs.onBackground,
            textDim = cs.onSurfaceVariant,
            online = if (dark) Color(0xFF30D158) else Color(0xFF34C759),
            border = cs.outlineVariant,
            veil = Color.Transparent,
            disc = if (dark) Color(0xFF1C1C1E) else Color.White,
            discInk = cs.onSurface,
            isDark = dark,
        )
    }
    // 墨线：波形与正文都用它，压暗一层之后依旧读得清。
    val ink = if (dark) AiColors.DarkInk else AiColors.LightInk
    val arcane = LocalSkin.current == Skin.Arcane
    // 弧光不用石青也不用朱砂：光球的呼吸圈走星蓝（primary）、盘面取午夜蓝、盘上字取金。
    val celadon = cs.primary
    val cinnabar = if (arcane) lumo.gold else lumo.cinnabar
    return VoicePalette(
        // 背景交给固定的 falls 山水，这里不再自带渐变。
        bgTop = Color.Transparent,
        bgBottom = Color.Transparent,
        glow = celadon,
        card = lumo.paperGlass.copy(alpha = 0.72f),
        cardSoft = lumo.paperGlass.copy(alpha = 0.86f),
        accent = cinnabar,
        accentDeep = lerp(cinnabar, Color.Black, 0.22f),
        celadon = celadon,
        gold = lumo.gold,
        text = ink,
        textDim = if (dark) AiColors.DarkSub else AiColors.LightSub,
        online = AiColors.Success,
        border = lumo.glassBorder,
        // 青绿山水的色块比水墨重，压暗层留 0.16 才能让中央光球与按钮站住，
        // 又不至于把画压成一块灰。
        veil = ink.copy(alpha = if (arcane) 0.12f else 0.16f),
        disc = when {
            arcane -> if (dark) Color(0xFF141A2E) else Color(0xFFF8F2E3)
            dark -> Color(0xFF1B1915)
            else -> Color(0xFFF5EDDD)
        },
        discInk = when {
            arcane -> if (dark) Color(0xFFF0D793) else Color(0xFF1E2230)
            dark -> Color(0xFFF2EADA)
            else -> Color(0xFF1E1B16)
        },
        isDark = dark,
    )
}

/**
 * 语音对话页（光球 · 电话感）：
 * 顶部状态 + 中央光球 + 字幕层 + 底部按住说话，主题自适应。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceChatScreen(
    onBack: () -> Unit,
    onOpenChat: (Long) -> Unit = {},
    viewModel: VoiceChatViewModel = hiltViewModel(),
) {
    val state = viewModel.state
    LaunchedEffect(state.openSavedConversationId) {
        state.openSavedConversationId?.let { id ->
            viewModel.dismissReply()
            viewModel.consumeOpenSavedConversation()
            onOpenChat(id)
        }
    }
    val palette = rememberVoicePalette()
    val context = LocalContext.current
    // 组合期取一次：回调里读 resources 不会随系统语言切换刷新。
    val needMicText = stringResource(R.string.need_mic_live)
    val gatewayMode = com.yuguang.lumo.ui.model.LocalGatewayMode.current
    val gatewayRevision = com.yuguang.lumo.ui.model.LocalGatewayRevision.current
    val managedAsr = com.yuguang.lumo.ui.model.LocalManagedSpeech.current
    val managedRealtime = com.yuguang.lumo.ui.model.LocalManagedRealtime.current
    val gatewayMicBlocked = gatewayMode && !(if (state.fallback || state.visionEyeEnabled) managedAsr else managedRealtime)
    val speechCheck = com.yuguang.lumo.ui.model.LocalSpeechCheck.current
    val gatewaySpeechMessage = stringResource(when (speechCheck?.busy) {
        true -> R.string.speech_checking
        false -> R.string.speech_check_failed
        null -> R.string.gateway_speech_unavailable
    })
    val needCameraText = stringResource(R.string.vision_need_camera)
    val noFrameText = stringResource(R.string.vision_frame_failed)
    val cameraController = rememberCameraEyeController()
    var input by rememberSaveable(gatewayRevision) { mutableStateOf("") }
    var voicePhase by remember { mutableStateOf(VoicePhase.Idle) }
    var localError by remember { mutableStateOf<String?>(null) }
    var showSettings by remember { mutableStateOf(false) }
    var showRoles by remember { mutableStateOf(false) }
    var reviewHidden by rememberSaveable { mutableStateOf(false) }
    var notesOpen by remember { mutableStateOf(false) }
    var autoConfirm by remember { mutableStateOf(false) }
    val automatic = viewModel.handsFree
    val reviewing = !state.connected && !state.connecting && !reviewHidden && state.turns.isNotEmpty()
    val replySource = if (reviewing) viewModel.replySource(gatewayRevision) else null
    var confirmRedial by remember { mutableStateOf(false) }
    val startCall = {
        localError = null
        reviewHidden = false
        if (state.transcriptSaveFailed && state.turns.isNotEmpty()) confirmRedial = true
        else viewModel.startSession()
    }
    var showTextInput by remember { mutableStateOf(false) }
    var heldStaged by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(gatewayMode, gatewayMicBlocked, speechCheck?.busy) {
        if (gatewayMode && gatewayMicBlocked && speechCheck?.busy != true) showTextInput = true
    }
    var largeText by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) localError = needMicText
    }
    val cameraPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) viewModel.toggleVisionEye(true)
        else localError = needCameraText
    }
    val toggleEye: () -> Unit = {
        viewModel.stopHandsFree()
        if (state.visionEyeEnabled) {
            viewModel.toggleVisionEye(false)
        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            viewModel.toggleVisionEye(true)
        } else {
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }
    val speech = remember(context, viewModel, gatewayRevision) {
        SpeechInput(
            context = context,
            onText = { spoken ->
                if (!viewModel.sendText(spoken)) {
                    input = spoken
                    showTextInput = true
                }
            },
            onPhase = { phase -> voicePhase = phase },
            onError = { message -> localError = message },
            recognize = viewModel::recognize,
            routeVersion = viewModel::speechRouteRevision,
        )
    }
    DisposableEffect(cameraController) {
        viewModel.attachFrameCapturer { cameraController.captureFrameDataUrl() }
        onDispose { viewModel.attachFrameCapturer(null) }
    }
    DisposableEffect(speech) {
        onDispose {
            viewModel.stopHandsFree()
            viewModel.cancelHold()
            speech.destroy()
        }
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_PAUSE) {
        autoConfirm = false
        viewModel.stopHandsFree()
        when (heldStaged) {
            false -> viewModel.cancelHold()
            true -> {
                speech.destroy()
                voicePhase = VoicePhase.Idle
            }
            null -> Unit
        }
        heldStaged = null
    }
    LaunchedEffect(gatewayRevision, gatewayMicBlocked, state.connected) {
        if (!state.connected) localError = null
        if (gatewayMicBlocked || !state.connected || heldStaged != null) {
            speech.destroy()
            viewModel.stopHandsFree()
            if (heldStaged == false) viewModel.cancelHold()
            voicePhase = VoicePhase.Idle
            heldStaged = null
        }
    }
    val speakingNow = state.holding || state.speaking || voicePhase == VoicePhase.Listening
    val motion = LocalMotionEnabled.current
    val level = viewModel.level
    val canSubmitText = state.connected && !state.holding && voicePhase == VoicePhase.Idle && input.isNotBlank()
    BackHandler {
        when {
            automatic -> viewModel.stopHandsFree()
            showTextInput -> showTextInput = false
            state.connected || state.connecting -> viewModel.hangUp()
            reviewing -> { viewModel.dismissReply(); reviewHidden = true }
            else -> { viewModel.dismissReply(); onBack() }
        }
    }
    // 保持待机、通话和回看时的背景与主控位置一致。
    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.veil),
        )
        // 顶部光晕，给光球一个落点
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(520.dp),
        ) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(palette.glow.copy(alpha = if (palette.isDark) 0.16f else 0.10f), Color.Transparent),
                    center = Offset(size.width / 2f, size.height * 0.52f),
                    radius = size.width * 0.62f,
                ),
                radius = size.width * 0.62f,
                center = Offset(size.width / 2f, size.height * 0.52f),
            )
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .imePadding()
                .padding(horizontal = 18.dp),
        ) {
            CompactCallHeader(
                state = state, phase = voicePhase, palette = palette, active = speakingNow, level = level,
                reviewing = reviewing, toggleCamera = toggleEye, settings = { viewModel.stopHandsFree(); showSettings = true },
                save = { viewModel.saveTranscriptNow(openChat = false) },
                interrupt = { viewModel.stopHandsFree(); viewModel.interruptAnswer() },
                openSaved = { viewModel.dismissReply(); state.savedConversationId?.let(onOpenChat) },
                dismissReview = { reviewHidden = true; viewModel.clearSavedBanner() },
                hangUp = viewModel::hangUp,
            )
            Spacer(Modifier.height(6.dp))
            if (state.transcriptSaveConflict && !state.connecting) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.voice_snapshot_changed), color = palette.textDim,
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = viewModel::saveTranscriptAsNew) {
                        Text(stringResource(R.string.voice_save_separately))
                    }
                }
            } else if (state.transcriptSaveFailed && !state.savingTranscript && !state.connecting) {
                com.yuguang.lumo.ui.components.ErrorCard(
                    message = stringResource(R.string.voice_transcript_save_failed),
                    onRetry = { viewModel.saveTranscriptNow(openChat = false) },
                )
            }
            if (state.connected && state.visionEyeEnabled) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (showTextInput) 96.dp else 144.dp)
                        .padding(bottom = 8.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .border(1.5.dp, palette.gold.copy(alpha = 0.7f), RoundedCornerShape(18.dp)),
                ) {
                    CameraEyePreview(
                        controller = cameraController,
                        frontLens = state.lensFront,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(8.dp)
                            .glass(shape = CircleShape, level = 0.85f)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(Modifier.size(7.dp).background(palette.accent, CircleShape))
                        Text(
                            stringResource(if (cameraController.frameReady) R.string.vision_eye_live else R.string.vision_preparing_camera),
                            color = palette.text,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    IconButton(
                        onClick = viewModel::flipLens,
                        enabled = !state.holding && voicePhase == VoicePhase.Idle,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp)
                            .glass(shape = CircleShape, level = 0.85f)
                            .size(34.dp),
                    ) {
                        Icon(
                            LumoIcons.FlipCamera,
                            contentDescription = stringResource(R.string.vision_eye_flip),
                            tint = palette.text,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Text(
                    stringResource(R.string.vision_frame_send_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textDim,
                )
            }
            val error = state.error ?: localError
            val displayMessages = (state.connected || reviewing) &&
                (state.turns.isNotEmpty() || state.partialUserText.isNotBlank() || state.partialAnswer.isNotBlank())
            Crossfade(
                targetState = displayMessages,
                animationSpec = tween(if (motion) 210 else 0),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                label = "voice-content",
            ) { reading ->
                if (reading) {
                    CallTranscript(
                        modifier = Modifier.fillMaxSize(),
                        turns = state.turns,
                        interruptedTurns = state.interruptedTurns,
                        partialUser = state.partialUserText,
                        partialAnswer = state.partialAnswer,
                        palette = palette,
                        largeText = largeText,
                        error = error,
                        onReply = if (reviewing) viewModel::selectReplySource else null,
                        onRetry = if (error == noFrameText && state.visionEyeEnabled && canSubmitText) {
                            { if (viewModel.sendText(input)) { input = ""; localError = null } }
                        } else null,
                    )
                } else {
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            VoiceWelcome(
                                state = state, phase = voicePhase, palette = palette, largeText = largeText, level = level,
                                openRoles = { viewModel.stopHandsFree(); showRoles = true }, settings = { viewModel.stopHandsFree(); showSettings = true },
                            )
                        }
                        if (error != null) {
                            com.yuguang.lumo.ui.components.ErrorCard(
                                message = error,
                                onRetry = when {
                                    !state.connected -> startCall
                                    error == noFrameText && state.visionEyeEnabled && canSubmitText -> {
                                        { if (viewModel.sendText(input)) { input = ""; localError = null } }
                                    }
                                    else -> null
                                },
                            )
                        }
                    }
                }
            }
            if (reviewing) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.voice_review_reply_hint), color = palette.textDim,
                        fontSize = 13.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { notesOpen = true }) {
                        Icon(LumoIcons.MindMap, null, Modifier.size(17.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(stringResource(R.string.sp_session))
                    }
                }
            }
            if (state.connected && !state.fallback && !state.visionEyeEnabled && !gatewayMicBlocked && !showTextInput) {
                if (automatic) {
                    Text(stringResource(if (state.holding && state.micReady) R.string.sp_handsfree_on
                        else R.string.sp_handsfree_wait), color = palette.accentDeep,
                        style = MaterialTheme.typography.labelLarge, modifier = Modifier.align(Alignment.CenterHorizontally))
                } else {
                    TextButton(
                        onClick = {
                            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                                PackageManager.PERMISSION_GRANTED) autoConfirm = true
                            else permission.launch(Manifest.permission.RECORD_AUDIO)
                        },
                        enabled = !state.holding && !state.canInterrupt && voicePhase == VoicePhase.Idle,
                        modifier = Modifier.align(Alignment.CenterHorizontally).heightIn(min = 42.dp),
                    ) { Text(stringResource(R.string.sp_handsfree)) }
                }
            }
            if (showTextInput) {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = {
                        Text(
                            stringResource(when {
                                !state.connected -> R.string.voice_draft_hint
                                state.fallback -> R.string.voice_type_hint
                                else -> R.string.voice_greeting_hint
                            }),
                            color = palette.textDim,
                            fontSize = 13.sp,
                        )
                    },
                    maxLines = 2,
                    shape = RoundedCornerShape(20.dp),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (canSubmitText) {
                                if (viewModel.sendText(input)) input = ""
                            }
                        },
                    ),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = palette.text,
                        unfocusedTextColor = palette.text,
                        focusedBorderColor = palette.accent,
                        unfocusedBorderColor = palette.border,
                        cursorColor = palette.accent,
                    ),
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                if (viewModel.sendText(input)) input = ""
                            },
                            enabled = canSubmitText,
                        ) {
                            Icon(LumoIcons.Send, contentDescription = stringResource(R.string.send), tint = palette.accent)
                        }
                    },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { viewModel.stopHandsFree(); showTextInput = !showTextInput },
                    enabled = !state.holding && voicePhase != VoicePhase.Listening,
                    modifier = Modifier.size(48.dp).background(palette.card, CircleShape),
                ) {
                    Icon(
                        if (showTextInput) LumoIcons.Close else LumoIcons.Keyboard,
                        contentDescription = stringResource(if (showTextInput) R.string.voice_hide_typing else R.string.voice_typing),
                        tint = palette.text,
                    )
                }
                if (automatic) {
                    androidx.compose.material3.Button(
                        onClick = viewModel::stopHandsFree,
                        modifier = Modifier.weight(1f).heightIn(min = 54.dp),
                    ) {
                        Icon(LumoIcons.Stop, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.sp_handsfree_stop))
                    }
                } else CallButton(
                    modifier = Modifier.weight(1f),
                    connected = state.connected,
                    connecting = state.connecting,
                    saving = state.savingTranscript,
                    preparing = state.holding && !state.micReady,
                    onStart = startCall,
                    listening = state.holding || voicePhase == VoicePhase.Listening,
                    recognizing = voicePhase == VoicePhase.Recognizing,
                    palette = palette,
                    onPress = {
                        if (gatewayMicBlocked) {
                            if (speechCheck?.busy == false) speechCheck.retry()
                            localError = gatewaySpeechMessage
                            showTextInput = true
                            false
                        } else if (!state.connected || voicePhase == VoicePhase.Recognizing) {
                            false
                        } else {
                            val granted = ContextCompat.checkSelfPermission(
                                context, Manifest.permission.RECORD_AUDIO,
                            ) == PackageManager.PERMISSION_GRANTED
                            if (!granted) {
                                permission.launch(Manifest.permission.RECORD_AUDIO)
                                false
                            } else {
                                localError = null
                                val staged = state.fallback || state.visionEyeEnabled
                                val started = if (staged) {
                                    if (viewModel.interruptAnswer()) {
                                        speech.start("")
                                        voicePhase == VoicePhase.Listening
                                    } else false
                                } else viewModel.pressStart()
                                if (started) heldStaged = staged
                                started
                            }
                        }
                    },
                    onRelease = { released ->
                        when (heldStaged) {
                            true -> if (released) speech.stop() else {
                                speech.destroy()
                                voicePhase = VoicePhase.Idle
                            }
                            false -> if (released) viewModel.pressEnd() else viewModel.cancelHold()
                            null -> Unit
                        }
                        heldStaged = null
                    },
                )
                val sizeAction = stringResource(if (largeText) R.string.voice_normal_text else R.string.voice_large_text)
                IconButton(
                    onClick = { largeText = !largeText },
                    modifier = Modifier.size(48.dp)
                        .background(if (largeText) palette.accentDeep else palette.card, CircleShape)
                        .semantics { contentDescription = sizeAction },
                ) {
                    Text("Aa", fontSize = 18.sp, fontWeight = FontWeight.Medium,
                        color = if (largeText) Color.White else palette.text)
                }
            }
            if (gatewayMicBlocked && state.connected) {
                Text(gatewaySpeechMessage, color = palette.textDim, fontSize = 12.sp,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp), textAlign = TextAlign.Center)
            }
            Spacer(Modifier.height(12.dp))
        }
    }

    if (reviewing && notesOpen) {
        val mine = stringResource(R.string.sp_speaker_me)
        val bot = stringResource(R.string.app_name)
        val transcript = remember(state.turns, state.interruptedTurns, mine, bot) {
            state.turns.mapIndexedNotNull { index, turn ->
                if (index in state.interruptedTurns || turn.second.isBlank() ||
                    turn.first !in listOf(Role.USER, Role.ASSISTANT)) null
                else (if (turn.first == Role.USER) mine else bot) + " · " + turn.second.trim()
            }.joinToString("\n")
        }
        com.yuguang.lumo.ui.meeting.MeetingNotesDialog(transcript, onDismiss = { notesOpen = false })
    }
    if (autoConfirm && state.connected && !state.fallback && !state.visionEyeEnabled && !gatewayMicBlocked) {
        AlertDialog(
            onDismissRequest = { autoConfirm = false },
            title = { Text(stringResource(R.string.sp_handsfree)) },
            text = { Text(stringResource(R.string.sp_handsfree_intro)) },
            confirmButton = {
                TextButton(onClick = {
                    autoConfirm = false
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED) viewModel.enableHandsFree()
                    else localError = needMicText
                }) { Text(stringResource(R.string.sp_handsfree_confirm)) }
            },
            dismissButton = { TextButton(onClick = { autoConfirm = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    replySource?.let { selected ->
        ReplyAssistantDialog(source = selected, onDismiss = viewModel::dismissReply)
    }
    if (confirmRedial) {
        AlertDialog(
            onDismissRequest = { confirmRedial = false },
            title = { Text(stringResource(R.string.voice_unsaved_title)) },
            text = { Text(stringResource(R.string.voice_unsaved_detail)) },
            confirmButton = {
                TextButton(onClick = { confirmRedial = false; viewModel.startSession() }) {
                    Text(stringResource(R.string.voice_start))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRedial = false }) {
                    Text(stringResource(R.string.voice_keep_reviewing))
                }
            },
        )
    }
    if (showRoles && !state.connected && !state.connecting) {
        VoiceRoleSheet(
            state = state, palette = palette,
            onSelect = { viewModel.selectPersona(it); showRoles = false },
            onDismiss = { showRoles = false },
        )
    }
    if (showSettings) {
        VoiceSettingsSheet(
            recoveryEnabled = state.recoveryEnabled,
            showRecovery = gatewayMode && !state.freeTier,
            onRecovery = viewModel::setRecovery,
            voice = state.voice,
            speed = state.speed,
            connected = state.connected,
            engine = when {
                state.freeTier -> R.string.voice_engine_free
                state.fallback -> R.string.voice_engine_staged
                else -> R.string.voice_engine_realtime
            },
            palette = palette,
            onVoice = viewModel::setVoice,
            onSpeed = viewModel::setSpeed,
            onApply = viewModel::applyAudioSettings,
            onDismiss = { showSettings = false },
        )
    }
}

@Composable
private fun VoiceEnginePill(
    state: VoiceChatUiState,
    palette: VoicePalette,
    onClick: () -> Unit,
    compact: Boolean = false,
) {
    val label = when {
        state.connecting -> stringResource(R.string.voice_connecting)
        state.freeTier -> stringResource(R.string.voice_engine_free)
        state.fallback -> stringResource(R.string.voice_engine_staged)
        else -> stringResource(R.string.voice_engine_realtime)
    }
    val dot = when {
        state.freeTier -> palette.gold
        state.fallback -> palette.accent
        else -> palette.celadon
    }
    // compact 用在状态卡内部，不再套一层玻璃（否则像卡里嵌了个小卡）。
    val base = if (compact) Modifier else Modifier.glass(shape = CircleShape, level = 0.8f)
    Row(
        modifier = base
            .clip(CircleShape)
            .pointerInput(label) { detectTapGestures { onClick() } }
            .padding(horizontal = if (compact) 2.dp else 11.dp, vertical = if (compact) 1.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(Modifier.size(if (compact) 4.dp else 5.dp).background(dot, CircleShape))
        Text(
            label,
            color = if (compact) palette.textDim else palette.text.copy(alpha = 0.86f),
            fontSize = if (compact) 10.sp else 11.sp,
        )
        Icon(
            LumoIcons.ChevronDown,
            contentDescription = stringResource(R.string.voice_engine_open),
            tint = if (compact) palette.textDim else palette.textDim,
            modifier = Modifier.size(if (compact) 10.dp else 12.dp),
        )
    }
}

@Composable
private fun VoiceOrb(active: Boolean, connected: Boolean, size: Dp, level: State<Float>, palette: VoicePalette) {
    val apple = LocalSkin.current == Skin.Apple
    val motion = LocalMotionEnabled.current
    val amplitude = animateFloatAsState(
        if (motion && active) level.value else 0f, tween(if (motion) 120 else 0), label = "voice-level",
    )
    if (apple) {
        AppleLiquidOrb(active = active, connected = connected, size = size, amplitude = amplitude, motion = motion, palette = palette)
        return
    }
    val transition = if (motion && connected) rememberInfiniteTransition(label = "orb") else null
    val pulse = transition?.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(animation = tween(1400), repeatMode = RepeatMode.Restart),
        label = "pulse",
    )
    val barPhase = transition?.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(animation = tween(1100, easing = LinearEasing), repeatMode = RepeatMode.Restart),
        label = "barPhase",
    )
    // 朱砂细环：待机是七分朱砂，说话时满色并随音量加粗。
    val ring = if (active && connected) palette.accent else palette.accent.copy(alpha = 0.72f)
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val intensity = amplitude.value
            val r = this.size.minDimension / 2f
            val drift = pulse?.value ?: 0.5f
            // 外圈呼吸光晕：石青 12% 起，只在发声时更亮 —— 不抢宣纸盘的墨。
            val glow = if (active && connected) {
                0.12f + 0.10f * (1f - drift) + 0.10f * intensity
            } else {
                0.12f + 0.05f * (1f - drift)
            }
            drawCircle(palette.celadon.copy(alpha = glow), radius = r * (0.80f + 0.18f * drift))
            // 宣纸圆盘
            drawCircle(palette.disc, radius = r * 0.66f)
            drawCircle(palette.discInk.copy(alpha = 0.06f), radius = r * 0.66f, style = Stroke(width = 1.dp.toPx()))
            val ringWidth = (2f + if (active && connected) intensity * 1.6f else 0f) * density
            drawCircle(ring, radius = r * 0.66f, style = Stroke(width = ringWidth))
            // 音量条：墨线，九道短笔
            val bars = 9
            val centerY = this.size.height * 0.67f
            for (i in 0 until bars) {
                val phase = (barPhase?.value ?: 0f) * 2f * PI.toFloat() + i * 0.9f
                val wave = abs(sin(phase))
                val energy = if (active) (0.45f + intensity * 1.8f) else 0.9f
                val h = r * (0.07f + 0.19f * wave) * energy
                val x = this.size.width / 2f + (i - (bars - 1) / 2f) * r * 0.125f
                drawRoundRect(
                    color = palette.discInk.copy(alpha = if (active) 0.80f else 0.46f),
                    topLeft = Offset(x - r * 0.026f, centerY - h / 2f),
                    size = androidx.compose.ui.geometry.Size(r * 0.052f, h),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(r * 0.026f),
                )
            }
        }
        if (size >= 60.dp) Text(
            stringResource(R.string.voice_assistant),
            color = palette.discInk.copy(alpha = 0.92f),
            style = LumoType.poem.copy(fontSize = if (size > 120.dp) 21.sp else 15.sp),
            modifier = Modifier.offset(y = -(size * 0.11f)),
        )
    }
}

private const val APPLE_ORB_AGSL = """
uniform float2 uRes;
uniform float uTime;
uniform float uEnergy;
layout(color) uniform half4 uColorA;
layout(color) uniform half4 uColorB;
layout(color) uniform half4 uColorC;

half4 main(float2 fragCoord) {
    float2 uv = (fragCoord - 0.5 * uRes) / min(uRes.x, uRes.y) * 2.0;
    float d = length(uv);
    float angle = atan(uv.y, uv.x);
    float wobble = sin(angle * 3.0 + uTime * 1.4) * 0.035 * uEnergy
                 + cos(angle * 2.0 - uTime * 1.1) * 0.025 * uEnergy;
    float r = 0.68 + wobble;
    float sphere = 1.0 - smoothstep(r - 0.04, r + 0.06, d);
    float halo = (1.0 - smoothstep(0.42, 1.02, d)) * (0.28 + 0.22 * uEnergy);

    float w1 = 0.5 + 0.5 * sin(uv.x * 2.6 + uTime * 1.3 + cos(uv.y * 2.2 - uTime * 0.9));
    float w2 = 0.5 + 0.5 * cos(uv.y * 2.9 - uTime * 1.0 + sin(uv.x * 2.1 + uTime * 1.2));
    half3 col = mix(uColorA.rgb, uColorB.rgb, w1);
    col = mix(col, uColorC.rgb, w2 * 0.72);

    // 顶部柔和镜面高光
    float spec = (1.0 - smoothstep(0.0, 0.65, length(uv - float2(-0.18, -0.22)))) * 0.48;
    col = col + spec;

    float alpha = clamp(sphere + halo * (1.0 - sphere), 0.0, 1.0);
    return half4(col * alpha, alpha);
}
"""

private fun orbEnergy(active: Boolean, connected: Boolean, amplitude: Float): Float = when {
    active && connected -> (0.55f + amplitude * 1.45f).coerceIn(0.45f, 1.6f)
    connected -> 0.42f
    else -> 0.28f
}

@Composable
private fun AppleLiquidOrb(
    active: Boolean,
    connected: Boolean,
    size: Dp,
    amplitude: State<Float>,
    motion: Boolean,
    palette: VoicePalette,
) {
    val phase = if (motion && connected) {
        rememberInfiniteTransition(label = "appleOrb").animateFloat(
            initialValue = 0f,
            targetValue = 6.2831855f,
            animationSpec = infiniteRepeatable(animation = tween(6400, easing = LinearEasing), repeatMode = RepeatMode.Restart),
            label = "orbPhase",
        )
    } else null


    val shader = if (android.os.Build.VERSION.SDK_INT >= 33) {
        remember { runCatching { android.graphics.RuntimeShader(APPLE_ORB_AGSL) }.getOrNull() }
    } else null
    if (android.os.Build.VERSION.SDK_INT >= 33 && shader != null) {
        val brush = remember(shader) { androidx.compose.ui.graphics.ShaderBrush(shader) }
        Box(
            modifier = Modifier
                .size(size)
                .graphicsLayer {
                    val breath = if (active && connected) 1f + amplitude.value * 0.08f else 1f
                    scaleX = breath
                    scaleY = breath
                }
                .drawBehind {
                    shader.setFloatUniform("uRes", this.size.width, this.size.height)
                    shader.setFloatUniform("uTime", phase?.value ?: 0f)
                    shader.setFloatUniform("uEnergy", orbEnergy(active, connected, amplitude.value))
                    shader.setColorUniform("uColorA", palette.accent.toArgb())
                    shader.setColorUniform("uColorB", palette.celadon.toArgb())
                    shader.setColorUniform("uColorC", palette.gold.toArgb())
                    drawRect(brush = brush)
                },
        )
    } else {
        Box(
            modifier = Modifier
                .size(size)
                .drawBehind {
                    val r = this.size.minDimension / 2f
                    val p = phase?.value ?: 0f
                    val shift = kotlin.math.sin(p) * r * 0.14f
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                palette.celadon.copy(alpha = 0.28f * orbEnergy(active, connected, amplitude.value)),
                                Color.Transparent,
                            ),
                            center = Offset(center.x, center.y),
                            radius = r * 1.0f,
                        ),
                        radius = r,
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.85f),
                                palette.celadon,
                                palette.accent,
                                palette.gold.copy(alpha = 0.9f),
                            ),
                            center = Offset(center.x - r * 0.18f + shift, center.y - r * 0.2f),
                            radius = r * 0.72f,
                        ),
                        radius = r * 0.68f,
                    )
                },
        )
    }
}

@Composable
private fun CompactCallHeader(
    state: VoiceChatUiState,
    phase: VoicePhase,
    palette: VoicePalette,
    active: Boolean,
    level: State<Float>,
    reviewing: Boolean,
    toggleCamera: () -> Unit,
    settings: () -> Unit,
    save: () -> Unit,
    interrupt: () -> Unit,
    openSaved: () -> Unit,
    dismissReview: () -> Unit,
    hangUp: () -> Unit,
) {
    val busy = active || state.waitingForAnswer || phase == VoicePhase.Recognizing
    val saved = state.turns.isNotEmpty() && state.savedTurnCount == state.turns.size && !state.transcriptSaveFailed
    val title = when {
        reviewing -> stringResource(R.string.voice_last_call)
        state.recovering -> stringResource(recoveryLabel(state.recoveryStep))
        state.connected && busy && (state.turns.isNotEmpty() || state.partialUserText.isNotBlank() ||
            state.partialAnswer.isNotBlank() || state.error != null) -> statusText(state, phase)
        state.connected && state.freeTier -> stringResource(R.string.voice_mode_free)
        state.connected && state.fallback -> stringResource(R.string.voice_mode_staged)
        else -> stringResource(R.string.voice_chat_title)
    }
    val status = when {
        state.connected -> R.string.voice_status_connected
        state.connecting -> R.string.voice_status_connecting
        reviewing -> R.string.voice_call_ended
        else -> R.string.voice_status_offline
    }
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 58.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VoiceOrb(active, connected = state.connected, size = 44.dp, level = level, palette = palette)
        Spacer(Modifier.width(6.dp))
        Column(Modifier.weight(1f)) {
            VoiceFadeText(title, palette.text, 16)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                val dot = when {
                    state.connected -> palette.online
                    state.connecting -> palette.gold
                    else -> palette.textDim
                }
                Box(Modifier.size(6.dp).background(dot, CircleShape))
                Text(stringResource(status), color = palette.textDim, fontSize = 12.sp, maxLines = 1)
                if (state.connected) {
                    Text(formatDuration(state.durationSec), color = palette.textDim, fontSize = 12.sp, maxLines = 1)
                }
            }
        }
        if (state.canInterrupt && phase == VoicePhase.Idle) {
            TextButton(onClick = interrupt, contentPadding = PaddingValues(horizontal = 5.dp)) {
                Text(
                    stringResource(R.string.voice_stop_answer), color = palette.accent,
                    fontSize = 14.sp, maxLines = 1,
                )
            }
        } else if (state.connected && state.turns.isNotEmpty() && !state.transcriptSaveConflict) {
            IconButton(onClick = save, enabled = !state.savingTranscript && !saved, modifier = Modifier.size(42.dp)) {
                Icon(
                    if (saved) LumoIcons.Check else LumoIcons.Archive,
                    contentDescription = stringResource(if (saved) R.string.voice_saved_short else R.string.voice_save_chat),
                    tint = if (saved) palette.online else palette.text,
                )
            }
        }
        if (reviewing && state.savedConversationId != null && !state.savingTranscript) {
            TextButton(onClick = openSaved, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text(stringResource(R.string.voice_view_saved), color = palette.accent, fontSize = 14.sp, maxLines = 1)
            }
        }
        if (state.connected) {
            IconButton(
                onClick = toggleCamera, modifier = Modifier.size(42.dp),
                enabled = !state.holding && phase == VoicePhase.Idle && !state.recovering,
            ) {
                Icon(
                    LumoIcons.Camera,
                    contentDescription = stringResource(if (state.visionEyeEnabled) R.string.vision_eye_on else R.string.vision_eye_off),
                    tint = if (state.visionEyeEnabled) palette.accent else palette.text,
                )
            }
        }
        IconButton(onClick = settings, modifier = Modifier.size(42.dp)) {
            Icon(LumoIcons.Settings, contentDescription = stringResource(R.string.voice_settings_title), tint = palette.text)
        }
        when {
            state.connected || state.connecting -> IconButton(
                onClick = hangUp,
                modifier = Modifier.size(42.dp).background(MaterialTheme.colorScheme.errorContainer, CircleShape),
            ) {
                Icon(LumoIcons.Stop, contentDescription = stringResource(R.string.voice_stop), tint = MaterialTheme.colorScheme.onErrorContainer)
            }
            reviewing -> IconButton(onClick = dismissReview, modifier = Modifier.size(42.dp)) {
                Icon(LumoIcons.Close, contentDescription = stringResource(R.string.voice_close_review), tint = palette.text)
            }
            else -> Spacer(Modifier.width(42.dp))
        }
    }
}

@Composable
private fun VoiceFadeText(value: String, color: Color, size: Int, centered: Boolean = false) {
    val duration = if (LocalMotionEnabled.current) 155 else 0
    Crossfade(targetState = value, animationSpec = tween(duration), label = "voice-phase",
        modifier = Modifier.fillMaxWidth()) { label ->
        Text(
            label, color = color, fontSize = size.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.fillMaxWidth(), maxLines = 1, overflow = TextOverflow.Ellipsis,
            textAlign = if (centered) TextAlign.Center else TextAlign.Start,
        )
    }
}

private fun personaLabel(persona: VoicePersonaId): Int = when (persona) {
    VoicePersonaId.DEFAULT -> R.string.voice_persona_default
    VoicePersonaId.ENGLISH_COACH -> R.string.voice_persona_english
    VoicePersonaId.TECH_INTERVIEWER -> R.string.voice_persona_interview
    VoicePersonaId.SOCRATIC_MENTOR -> R.string.voice_persona_socratic
}

@Composable
private fun VoiceWelcome(
    state: VoiceChatUiState,
    phase: VoicePhase,
    palette: VoicePalette,
    largeText: Boolean,
    level: State<Float>,
    openRoles: () -> Unit,
    settings: () -> Unit,
) {
    val hearing = state.holding || phase == VoicePhase.Listening
    val preparing = state.holding && !state.micReady
    val headline = when {
        state.connecting -> R.string.voice_connecting
        !state.connected -> R.string.voice_idle_title
        preparing -> R.string.voice_mic_start
        hearing -> R.string.voice_listening
        state.recovering -> recoveryLabel(state.recoveryStep)
        state.waitingForAnswer -> R.string.voice_waiting_answer
        state.speaking -> R.string.voice_speaking
        phase == VoicePhase.Recognizing -> R.string.recognizing
        else -> R.string.voice_call_ready
    }
    val detail = when {
        state.connecting -> R.string.voice_lobby_connecting
        !state.connected -> R.string.voice_idle_subtitle
        preparing -> R.string.voice_mic_start_hint
        hearing -> R.string.voice_ready_to_release
        state.waitingForAnswer || state.speaking -> R.string.voice_interrupt_hint
        else -> R.string.voice_hold_hint_short
    }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val tight = maxHeight < 300.dp
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (!tight) {
                VoiceRibbon(
                    state = state, hearing = hearing, palette = palette, level = level,
                    modifier = Modifier.fillMaxWidth().height(138.dp),
                )
                Spacer(Modifier.height(14.dp))
            }
            VoiceFadeText(stringResource(headline), palette.text, if (largeText) 26 else 23, centered = true)
            Spacer(Modifier.height(9.dp))
            Text(
                stringResource(detail),
                color = palette.textDim, fontSize = if (largeText) 16.sp else 14.sp,
                textAlign = TextAlign.Center, lineHeight = 22.sp,
                modifier = Modifier.padding(horizontal = 8.dp).heightIn(min = 44.dp),
            )
            if (!tight) {
                Spacer(Modifier.height(13.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                ) {
                    val canSelect = !state.connected && !state.connecting
                    Row(
                        Modifier.glass(CircleShape, level = 0.9f).clip(CircleShape)
                            .clickable(enabled = canSelect, onClick = openRoles)
                            .padding(horizontal = 13.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(LumoIcons.Person, contentDescription = null, tint = palette.accent, modifier = Modifier.size(17.dp))
                        Text(stringResource(personaLabel(state.persona)), color = palette.text, fontSize = 14.sp)
                        Icon(
                            if (canSelect) LumoIcons.ChevronDown else LumoIcons.Check,
                            contentDescription = null, tint = if (canSelect) palette.textDim else palette.online,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    Row(
                        Modifier.glass(CircleShape, level = 0.9f).clip(CircleShape)
                            .clickable(onClick = settings)
                            .padding(horizontal = 13.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(LumoIcons.Voice, contentDescription = null, tint = palette.accent, modifier = Modifier.size(17.dp))
                        Text(stringResource(state.voice.labelRes), color = palette.text, fontSize = 14.sp)
                        Icon(LumoIcons.ChevronDown, contentDescription = null, tint = palette.textDim, modifier = Modifier.size(14.dp))
                    }
                }
                Spacer(Modifier.height(14.dp))
                VoiceEnginePill(state = state, palette = palette, onClick = settings, compact = true)
            }
        }
    }
}

/** Stays still at rest and responds to the real input/output level, not a second perpetual animation. */
@Composable
private fun VoiceRibbon(
    state: VoiceChatUiState,
    hearing: Boolean,
    palette: VoicePalette,
    level: State<Float>,
    modifier: Modifier = Modifier,
) {
    val motion = LocalMotionEnabled.current
    val intensity by animateFloatAsState(
        if (motion) level.value else 0f, tween(if (motion) 120 else 0), label = "voice-ribbon-level",
    )
    val phase by animateFloatAsState(
        when {
            hearing -> 2.35f
            state.waitingForAnswer || state.speaking -> 3.3f
            state.connected -> 1.45f
            state.connecting -> 0.78f
            else -> 0f
        },
        tween(if (motion) 350 else 0), label = "ribbon-phase",
    )
    val apple = LocalSkin.current == Skin.Apple
    val brush = remember(palette, apple) {
        Brush.horizontalGradient(
            if (apple) listOf(Color(0xFF00C5DF), Color(0xFF2681FF), Color(0xFF7254EE), Color(0xFFD868EC))
            else listOf(palette.celadon, palette.glow, palette.accent, palette.gold),
        )
    }
    val paths = remember { List(18) { Path() } }
    Canvas(modifier) {
        val strength = 0.76f + if (motion) intensity * 0.46f else 0f
        val phaseNow = phase
        val center = size.height * 0.5f
        val width = size.width
        val pi = PI.toFloat()
        paths.forEachIndexed { layer, path ->
            path.reset()
            val weight = layer / (paths.size - 1f)
            for (i in 0..96) {
                val x = i / 96f
                val taper = sin(pi * x)
                val wave = 0.63f * sin(3.9f * pi * x + 1.45f * weight + phaseNow) +
                    0.37f * sin(6.6f * pi * x - 2.5f * weight - phaseNow * 0.56f)
                val y = center + center * strength * taper * (wave + (weight - 0.5f) * 0.54f)
                if (i == 0) path.moveTo(0f, y) else path.lineTo(x * width, y)
            }
            drawPath(path, brush, alpha = 0.4f + weight * 0.4f, style = Stroke(width = 1.25.dp.toPx()))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VoiceRoleSheet(
    state: VoiceChatUiState,
    palette: VoicePalette,
    onSelect: (VoicePersonaId) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = palette.card) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 22.dp).padding(bottom = 24.dp)) {
            Text(stringResource(R.string.voice_persona_label), fontSize = 19.sp, color = palette.text, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(12.dp))
            for (id in VoicePersonaId.entries) {
                Row(
                    Modifier.fillMaxWidth().clickable { onSelect(id) }.padding(vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(personaLabel(id)), fontSize = 17.sp, color = palette.text, modifier = Modifier.weight(1f))
                    if (id == state.persona) Icon(LumoIcons.Check, contentDescription = stringResource(R.string.voice_selected), tint = palette.accent)
                }
            }
        }
    }
}

@Composable
private fun CallTranscript(
    modifier: Modifier,
    turns: List<Pair<Role, String>>,
    interruptedTurns: Set<Int>,
    partialUser: String,
    partialAnswer: String,
    palette: VoicePalette,
    largeText: Boolean,
    error: String?,
    onReply: ((String) -> Unit)?,
    onRetry: (() -> Unit)?,
) {
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val animate = LocalMotionEnabled.current
    val showLatest by remember(list) { derivedStateOf { list.canScrollBackward } }
    val lines = remember(turns, partialUser, partialAnswer) {
        voiceLines(turns, partialUser, partialAnswer)
    }
    Box(modifier) {
        // Index zero stays anchored at the end during streaming. Stable message keys keep a
        // reader's place higher up, even as new speech arrives or the keyboard resizes the list.
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize(),
            reverseLayout = true,
            contentPadding = PaddingValues(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.Top),
        ) {
            item(key = "latest", contentType = "anchor") { Spacer(Modifier.height(1.dp)) }
            if (error != null) {
                item(key = "error", contentType = "error") {
                    com.yuguang.lumo.ui.components.ErrorCard(message = error, onRetry = onRetry)
                }
            }
            items(
                count = lines.size,
                key = { index -> lines.lastIndex - index },
                contentType = { "voice-line" },
            ) { index ->
                val position = lines.lastIndex - index
                val line = lines[position]
                Bubble(
                    label = stringResource(if (line.mine) R.string.voice_you else R.string.voice_assistant),
                    text = line.text, mine = line.mine, palette = palette, streaming = line.draft, largeText = largeText,
                    onReply = if (!line.draft && position !in interruptedTurns) onReply else null,
                )
            }
        }
        if (showLatest) {
            Surface(
                onClick = { scope.launch { if (animate) list.animateScrollToItem(0) else list.scrollToItem(0) } },
                shape = CircleShape,
                color = palette.disc,
                shadowElevation = 4.dp,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(LumoIcons.ChevronDown, contentDescription = null, tint = palette.accent, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.voice_back_to_latest), fontSize = 14.sp, color = palette.text, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
private fun Bubble(
    label: String,
    text: String,
    mine: Boolean,
    palette: VoicePalette,
    streaming: Boolean,
    largeText: Boolean,
    onReply: ((String) -> Unit)?,
) {
    val context = LocalContext.current
    val currentText by rememberUpdatedState(text)
    val currentLabel by rememberUpdatedState(label)
    val currentReply by rememberUpdatedState(onReply)
    val copy: () -> Boolean = {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(currentLabel, currentText))
        Toast.makeText(context, R.string.voice_copy_done, Toast.LENGTH_SHORT).show()
        true
    }
    val copyAction = stringResource(R.string.voice_copy_message)
    val replyAction = stringResource(R.string.voice_reply_selected)
    Box(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.TopEnd else Alignment.TopStart) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(if (largeText) 0.96f else 0.91f)
                .wrapContentWidth(if (mine) Alignment.End else Alignment.Start)
                .semantics {
                    stateDescription = label
                    if (onReply != null) onClick(label = replyAction) {
                        currentReply?.invoke(currentText)
                        true
                    }
                    onLongClick(label = copyAction, action = copy)
                }
                .pointerInput(mine, onReply != null) {
                    detectTapGestures(
                        onTap = if (onReply == null) null else { _ -> currentReply?.invoke(currentText) },
                        onLongPress = { copy() },
                    )
                },
            shape = RoundedCornerShape(
                topStart = 18.dp, topEnd = 18.dp,
                bottomStart = if (mine) 18.dp else 5.dp,
                bottomEnd = if (mine) 5.dp else 18.dp,
            ),
            color = if (mine) palette.accentDeep else palette.card,
            border = if (mine) null else androidx.compose.foundation.BorderStroke(1.dp, palette.border.copy(alpha = 0.55f)),
        ) {
            Text(
                text = if (streaming) "$text ▍" else text,
                color = if (mine) Color.White else palette.text,
                fontSize = if (largeText) 21.sp else 17.sp,
                lineHeight = if (largeText) 31.sp else 25.sp,
                modifier = Modifier.padding(horizontal = 15.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun CallButton(
    modifier: Modifier,
    connected: Boolean,
    connecting: Boolean,
    saving: Boolean,
    listening: Boolean,
    preparing: Boolean,
    recognizing: Boolean,
    palette: VoicePalette,
    onStart: () -> Unit,
    onPress: () -> Boolean,
    onRelease: (Boolean) -> Unit,
) {
    val currentOnPress by rememberUpdatedState(onPress)
    val currentOnRelease by rememberUpdatedState(onRelease)
    val shape = CircleShape
    val filled = !connected || listening
    val duration = if (LocalMotionEnabled.current) 155 else 0
    val background by animateColorAsState(
        if (filled) palette.accentDeep else palette.card, tween(duration), label = "call-action-background",
    )
    val action = when {
        connecting -> R.string.voice_connecting
        !connected && saving -> R.string.voice_saving_transcript
        !connected -> R.string.voice_start
        preparing -> R.string.voice_mic_preparing
        listening -> R.string.voice_release_send
        recognizing -> R.string.recognizing
        else -> R.string.hold_to_talk
    }
    // Only change the gesture when the session changes. Replacing it on
    // "starting -> listening" would cancel a finger that's already down.
    val input = if (connected) {
        Modifier.pointerInput(Unit) {
            detectTapGestures(
                onPress = {
                    if (!currentOnPress()) return@detectTapGestures
                    var released = false
                    try {
                        released = tryAwaitRelease()
                    } finally {
                        currentOnRelease(released)
                    }
                },
            )
        }
    } else {
        Modifier.clickable(enabled = !connecting && !saving, onClick = onStart)
    }
    Box(
        modifier.height(54.dp).background(background, shape)
            .border(1.dp, if (filled) Color.Transparent else palette.border, shape)
            .clip(shape).then(input),
        contentAlignment = Alignment.Center,
    ) {
        Crossfade(targetState = action, animationSpec = tween(duration), label = "call-action") { label ->
            val ink = if (label == R.string.hold_to_talk || label == R.string.recognizing) palette.text else Color.White
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                if (label == R.string.voice_connecting || label == R.string.voice_saving_transcript ||
                    label == R.string.voice_mic_preparing || label == R.string.recognizing) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = ink)
                } else {
                    Icon(LumoIcons.Mic, contentDescription = null, tint = ink, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(7.dp))
                Text(
                    stringResource(label), color = ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VoiceSettingsSheet(
    recoveryEnabled: Boolean,
    showRecovery: Boolean,
    onRecovery: (Boolean) -> Unit,
    voice: VoiceChoice,
    speed: Int,
    connected: Boolean,
    engine: Int,
    palette: VoicePalette,
    onVoice: (VoiceChoice) -> Unit,
    onSpeed: (Int) -> Unit,
    onApply: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = palette.card) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(stringResource(R.string.voice_settings_title), color = palette.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            if (connected) {
                Text(stringResource(engine), color = palette.textDim, fontSize = 14.sp)
                if (engine != R.string.voice_engine_realtime) {
                    Text(stringResource(if (engine == R.string.voice_engine_free) R.string.free_voice_hint
                        else R.string.voice_fallback_hint), color = palette.textDim, fontSize = 13.sp)
                }
            }
            if (showRecovery) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.voice_recovery_title), color = palette.text, fontSize = 16.sp)
                        Text(
                            stringResource(if (connected) R.string.voice_recovery_next_call else R.string.voice_recovery_detail),
                            color = palette.textDim, fontSize = 13.sp, lineHeight = 18.sp,
                        )
                    }
                    val label = stringResource(R.string.voice_recovery_title)
                    androidx.compose.material3.Switch(
                        checked = recoveryEnabled, enabled = !connected, onCheckedChange = onRecovery,
                        modifier = Modifier.semantics { contentDescription = label },
                    )
                }
            }
            Text(stringResource(R.string.voice_settings_tone), color = palette.textDim, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                VoiceChoice.entries.filter { it != VoiceChoice.CLONE }.forEach { choice ->
                    val selected = voice == choice
                    Box(
                        modifier = Modifier
                            .glass(shape = RoundedCornerShape(20.dp), level = if (selected) 0.35f else 0.9f)
                            .background(if (selected) palette.accent else Color.Transparent, RoundedCornerShape(20.dp))
                            .border(
                                1.dp,
                                if (selected) palette.accent else palette.border,
                                RoundedCornerShape(20.dp),
                            )
                            .clip(RoundedCornerShape(20.dp))
                            .pointerInput(choice, connected) {
                                detectTapGestures {
                                    onVoice(choice)
                                    if (connected) onApply()
                                }
                            },
                    ) {
                        Text(
                            stringResource(choice.labelRes),
                            color = if (selected) palette.disc else palette.textDim,
                            fontSize = 14.sp,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 9.dp),
                        )
                    }
                }
            }
            Text(stringResource(R.string.voice_settings_speed, speed), color = palette.textDim, fontSize = 13.sp)
            Slider(
                value = speed.toFloat(),
                onValueChange = { onSpeed(it.toInt()) },
                onValueChangeFinished = { if (connected) onApply() },
                valueRange = -50f..100f,
                steps = 14,
                colors = SliderDefaults.colors(
                    thumbColor = palette.accent,
                    activeTrackColor = palette.accent,
                    inactiveTrackColor = palette.cardSoft,
                ),
            )
            if (connected) {
                Text(stringResource(R.string.voice_settings_applied), color = palette.online, fontSize = 12.sp)
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .glass(shape = RoundedCornerShape(999.dp), level = 0.95f)
                    .border(1.dp, palette.accent.copy(alpha = 0.78f), RoundedCornerShape(999.dp))
                    .clip(RoundedCornerShape(999.dp))
                    .pointerInput(Unit) { detectTapGestures { onDismiss() } },
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.voice_settings_done), color = palette.accent, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

private fun recoveryLabel(step: VoiceRecoveryStep): Int = when (step) {
    VoiceRecoveryStep.TRANSCRIBING -> R.string.voice_recovering
    VoiceRecoveryStep.ANSWERING -> R.string.voice_recovered_generating
    VoiceRecoveryStep.PREPARING_AUDIO -> R.string.voice_preparing_playback
    VoiceRecoveryStep.IDLE -> R.string.voice_waiting_answer
}

@Composable
private fun statusText(state: VoiceChatUiState, voicePhase: VoicePhase): String = when {
    state.connecting -> stringResource(R.string.voice_connecting)
    voicePhase == VoicePhase.Recognizing -> stringResource(R.string.recognizing)
    state.holding && !state.micReady -> stringResource(R.string.voice_mic_start)
    state.holding || voicePhase == VoicePhase.Listening -> stringResource(R.string.voice_listening)
    state.speaking -> stringResource(R.string.voice_speaking)
    state.recovering -> stringResource(recoveryLabel(state.recoveryStep))
    state.waitingForAnswer -> stringResource(R.string.voice_waiting_answer)
    state.fallback -> stringResource(R.string.voice_status_fallback)
    else -> stringResource(R.string.voice_status_connected_hint)
}

private fun formatDuration(seconds: Int): String {
    val m = seconds / 60
    val s = seconds % 60
    return "%02d:%02d".format(m, s)
}
