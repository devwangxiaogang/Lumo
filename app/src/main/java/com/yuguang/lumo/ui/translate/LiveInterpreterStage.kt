package com.yuguang.lumo.ui.translate

import android.os.BatteryManager
import android.view.WindowManager
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yuguang.lumo.R
import com.yuguang.lumo.data.local.TranslationEntity
import com.yuguang.lumo.domain.model.SpeechTier
import com.yuguang.lumo.domain.model.VoiceChoice
import com.yuguang.lumo.domain.model.freeLivePairError
import com.yuguang.lumo.domain.model.liveLanguages
import com.yuguang.lumo.domain.model.livePairError
import com.yuguang.lumo.ui.components.ErrorCard
import com.yuguang.lumo.ui.components.GlassTone
import com.yuguang.lumo.ui.components.glass
import com.yuguang.lumo.ui.languageLabel
import com.yuguang.lumo.ui.meeting.MeetingNotesDialog
import com.yuguang.lumo.ui.shortLanguageLabel
import com.yuguang.lumo.ui.theme.LocalLumoPalette
import com.yuguang.lumo.ui.theme.LumoIcons

/** Keep the stop control pinned while allowing setup, failed states and diagnostics to scroll. */
@Composable
internal fun LiveStage(
    state: TranslateUiState,
    records: List<TranslationEntity>,
    onPickSource: () -> Unit,
    onPickTarget: () -> Unit,
    onPickVoice: () -> Unit,
    onPickReply: () -> Unit,
    onStopAudio: () -> Unit,
    onSwap: () -> Unit,
    onToggle: () -> Unit,
    onCaptionsOnly: (Boolean) -> Unit,
    onContinuous: (Boolean) -> Unit,
    onCopy: (String) -> Unit,
    onSpeak: (String) -> Unit,
    onSpeakRecord: (TranslationEntity) -> Unit,
    onOpenRecord: (TranslationEntity) -> Unit,
    modifier: Modifier = Modifier,
) {
    val phase = state.livePhase
    val monitor = state.liveMonitor
    val active = phase == LivePhase.Connecting || phase == LivePhase.Listening
    val ended = phase == LivePhase.Ended
    val display = liveDisplay(phase, monitor, state.hearing)
    val free = state.tier == SpeechTier.FREE
    val blocked = if (free) {
        freeLivePairError(state.liveSourceLang, state.liveTargetLang, state.liveVoice)
    } else {
        livePairError(state.liveSourceLang, state.liveTargetLang, state.liveVoice)
    }
    val hasCommittedSource = state.sourceCaption.isNotBlank()
    val hasContent = hasCommittedSource ||
        state.targetCaption.isNotBlank() || state.sourcePartial.isNotBlank() || state.targetPartial.isNotBlank()
    var notesOpen by rememberSaveable { mutableStateOf(false) }
    var details by rememberSaveable { mutableStateOf(false) }
    var showSetup by rememberSaveable { mutableStateOf(false) }
    val setup = !active && (!ended || !hasContent || showSetup)
    val pair = shortLanguageLabel(state.liveSourceLang) + " → " + shortLanguageLabel(state.liveTargetLang)
    LaunchedEffect(active) {
        if (active) {
            notesOpen = false
            showSetup = false
        }
    }

    BoxWithConstraints(modifier) {
        val short = maxHeight < 298.dp
        val minimal = maxHeight < 198.dp
        val tight = maxWidth < 330.dp || LocalDensity.current.fontScale > 1.24f
        val gap = if (short) 3.dp else 8.dp
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(gap)) {
            if (setup) {
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    LanguageCard(
                        source = languageLabel(state.liveSourceLang, liveLanguages),
                        target = languageLabel(state.liveTargetLang, liveLanguages),
                        trailing = stringResource(state.liveVoice.labelRes),
                        onSource = onPickSource, onTarget = onPickTarget,
                        onSwap = onSwap, onTrailing = onPickVoice,
                        hint = if (!monitor.captionsOnly && state.liveVoice == VoiceChoice.CLONE)
                            stringResource(R.string.clone_hint) else null,
                    )
                    SetupControls(monitor, onCaptionsOnly, onContinuous)
                    if (blocked != null) ErrorCard(message = stringResource(blocked))
                    state.message?.let { ErrorCard(message = it) }
                    if (ended && hasContent) {
                        TextButton(
                            onClick = { showSetup = false },
                            modifier = Modifier.fillMaxWidth().testTag("liveBackToResult"),
                        ) {
                            Icon(LumoIcons.Back, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.ux_live_back))
                        }
                    } else {
                        ReadyCard(free, monitor.captionsOnly, monitor.onHeadphones, short)
                        if (records.isNotEmpty()) {
                            LastRecordHint(
                                records = records, onOpen = onOpenRecord, onSpeak = onSpeakRecord, onTry = {},
                            )
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                }
            } else {
                val keep = rememberSaveableStateHolder()
                StatusStrip(
                    phase = phase, monitor = monitor, display = display,
                    compact = short, details = details, onDetails = { details = !details },
                    onCaptionsOnly = onCaptionsOnly, onSettings = { showSetup = true },
                )
                if (!minimal && !details) {
                    DisplayControls(
                        pair = pair,
                        saved = ended && state.liveSaved, target = state.targetCaption,
                        reading = state.speakingKey == "live-caption",
                        onCopy = onCopy, onSpeak = onSpeak,
                        compact = tight || short,
                    )
                }
                Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    when {
                        details -> SessionDetails(
                            monitor = monitor, phase = phase, error = state.message,
                            onClose = { details = false },
                        )
                        !hasContent -> WaitingForInput(display, monitor, short)
                        else -> keep.SaveableStateProvider("columns") {
                            LiveCaptions(
                                source = state.sourceCaption, sourcePartial = state.sourcePartial,
                                target = state.targetCaption, targetPartial = state.targetPartial,
                                ended = ended, modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
                if (state.message != null && !details && !short) {
                    Text(
                        state.message, color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().clickable { details = true },
                    )
                }
            }
            val stopLabel = when (display) {
                LiveDisplay.CONNECTING, LiveDisplay.PREPARING -> R.string.ux_live_cancel_connect
                LiveDisplay.RENEWING -> R.string.ux_live_stop_renew
                LiveDisplay.RECOVERING -> R.string.ux_live_stop_reconnect
                else -> R.string.end_live
            }
            val offer = !setup && hasCommittedSource
            Row(
                Modifier.fillMaxWidth().navigationBarsPadding(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (ended && offer) {
                    IconButton(
                        modifier = Modifier.testTag("liveNotes"),
                        onClick = {
                            onStopAudio()
                            notesOpen = true
                        },
                    ) { Icon(LumoIcons.MindMap, stringResource(R.string.minutes_title)) }
                }
                if (offer) {
                    OutlinedButton(
                        onClick = onPickReply,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("livePick"),
                    ) {
                        Text(stringResource(if (active) R.string.ux_live_pick else R.string.minutes_choose),
                            style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
                    }
                }
                val label = when {
                    active && offer && (tight || short) -> R.string.ux_live_stop
                    active -> stopLabel
                    ended && !setup -> R.string.ux_live_resume
                    else -> R.string.start_live
                }
                Button(
                    onClick = {
                        if (!active && ended && !setup) {
                            showSetup = true
                            details = false
                        } else {
                            if (!active) {
                                onStopAudio()
                                details = false
                            }
                            onToggle()
                        }
                    },
                    enabled = active || !setup || blocked == null,
                    colors = if (active) ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ) else ButtonDefaults.buttonColors(),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier.weight(if (offer) 1.08f else 1f).heightIn(min = if (short) 48.dp else 54.dp)
                        .testTag("liveMainButton"),
                ) {
                    if (!tight || !offer) {
                        Icon(if (active) LumoIcons.Stop else LumoIcons.Mic, null, Modifier.size(19.dp))
                        Spacer(Modifier.width(7.dp))
                    }
                    Text(stringResource(label), fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                }
            }
        }
    }
    if (notesOpen && ended && hasCommittedSource) {
        MeetingNotesDialog(state.sourceCaption) { notesOpen = false }
    }
}

@Composable
internal fun SetupControls(
    monitor: LiveMonitor,
    onCaptionsOnly: (Boolean) -> Unit,
    onContinuous: (Boolean) -> Unit,
) {
    var askRenewal by remember(monitor.managed) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    Column(Modifier.fillMaxWidth().glass(shape, level = .95f).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            listOf(true, false).forEach { only ->
                val selected = monitor.captionsOnly == only
                Row(
                    Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                        .background(if (selected) colors.primaryContainer else colors.surface)
                        .selectable(selected = selected, role = Role.RadioButton, onClick = {
                            if (!selected) onCaptionsOnly(only)
                        })
                        .heightIn(min = 48.dp).padding(horizontal = 6.dp, vertical = 4.dp)
                        .testTag(if (only) "liveOnly" else "liveRead"),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
                ) {
                    val ink = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant
                    Icon(if (only) LumoIcons.TextLines else LumoIcons.Speaker, null, Modifier.size(17.dp), tint = ink)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(if (only) R.string.ux_live_captions else R.string.ux_live_read),
                        style = MaterialTheme.typography.labelLarge, color = ink, textAlign = TextAlign.Center)
                }
            }
        }
        if (monitor.captionsOnly || !monitor.onHeadphones) {
            Text(
                stringResource(if (monitor.captionsOnly) R.string.ux_live_caption_hint else R.string.ux_live_speaker_tip),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        }
        if (monitor.managed) {
            HorizontalDivider(Modifier.padding(horizontal = 6.dp))
            Row(
                Modifier.fillMaxWidth().testTag("liveContinuous")
                    .toggleable(value = monitor.continuous, role = Role.Switch, onValueChange = { value ->
                        if (value) askRenewal = true else onContinuous(false)
                    }).heightIn(min = 48.dp).padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(LumoIcons.Clock, null, Modifier.size(18.dp), tint = colors.primary)
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.ux_live_long_toggle), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(if (monitor.continuous) R.string.ux_live_thirty else R.string.ux_live_five),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                Switch(checked = monitor.continuous, onCheckedChange = null)
            }
        }
    }
    if (askRenewal && monitor.managed && !monitor.continuous) {
        val context = LocalContext.current
        val low = remember(context) {
            runCatching {
                val battery = context.getSystemService(BatteryManager::class.java)
                battery != null && battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) in 0..19 && !battery.isCharging
            }.getOrDefault(false)
        }
        AlertDialog(
            onDismissRequest = { askRenewal = false },
            title = { Text(stringResource(R.string.ux_live_confirm_long)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.ux_live_long_notice))
                    Text(stringResource(R.string.ux_live_long_power), color = colors.onSurfaceVariant)
                    if (low) Text(stringResource(R.string.ux_live_low_battery), color = colors.error)
                }
            },
            confirmButton = {
                TextButton(modifier = Modifier.testTag("liveConfirmContinuous"), onClick = {
                    if (askRenewal) {
                        askRenewal = false
                        onContinuous(true)
                    }
                }) {
                    Text(stringResource(R.string.ux_live_accept))
                }
            },
            dismissButton = {
                TextButton(onClick = { askRenewal = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
internal fun statusText(display: LiveDisplay, retry: Int): String = when (display) {
    LiveDisplay.CONNECTING -> stringResource(R.string.ux_live_wait_connection)
    LiveDisplay.PREPARING -> stringResource(R.string.ux_live_premic)
    LiveDisplay.RENEWING -> stringResource(R.string.ux_live_renewing)
    LiveDisplay.RECOVERING -> if (retry > 0) stringResource(R.string.ux_live_reconnect_num, retry)
        else stringResource(R.string.ux_live_reconnect)
    LiveDisplay.READY -> stringResource(R.string.ux_live_can_speak)
    LiveDisplay.LISTENING -> stringResource(R.string.hearing)
    LiveDisplay.PLAYING -> stringResource(R.string.ux_live_playing)
    LiveDisplay.ENDED -> stringResource(R.string.ux_live_finished)
    LiveDisplay.IDLE -> stringResource(R.string.live_status_idle)
}

@Composable
private fun StatusStrip(
    phase: LivePhase,
    monitor: LiveMonitor,
    display: LiveDisplay,
    compact: Boolean,
    details: Boolean,
    onDetails: () -> Unit,
    onCaptionsOnly: (Boolean) -> Unit,
    onSettings: () -> Unit,
) {
    val ended = phase == LivePhase.Ended
    val status = statusText(display, monitor.retry)
    val colors = MaterialTheme.colorScheme
    val waiting = display == LiveDisplay.RECOVERING || display == LiveDisplay.RENEWING
    val liveColor = if (waiting || monitor.unstable && !ended) colors.error else colors.primary
    val more = stringResource(if (details) R.string.ux_live_hide_info else R.string.ux_live_info)
    Row(
        Modifier.fillMaxWidth().glass(RoundedCornerShape(18.dp), level = .97f)
            .padding(start = 12.dp, end = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).heightIn(min = if (compact) 42.dp else 48.dp).testTag("liveStatus")
                .clickable(role = Role.Button, onClickLabel = more, onClick = onDetails),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            if (!ended && monitor.micReady) {
                InputMeter(inputBars(phase, monitor), compact)
            } else {
                Icon(if (ended) LumoIcons.Check else LumoIcons.Clock, null, Modifier.size(17.dp), tint = liveColor)
            }
            Column(Modifier.weight(1f, fill = false)) {
                Text(status, style = MaterialTheme.typography.labelLarge, color = liveColor,
                    maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                val extra = when {
                    ended -> null
                    monitor.unstable && !waiting -> R.string.ux_live_unstable
                    monitor.continuous && !waiting -> R.string.ux_live_long_badge
                    monitor.onHeadphones && !monitor.captionsOnly -> R.string.ux_live_record_route
                    else -> null
                }
                if (extra != null && !compact) {
                    Text(stringResource(extra), style = MaterialTheme.typography.labelSmall,
                        color = if (monitor.unstable) colors.error else colors.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Icon(if (details) LumoIcons.Collapse else LumoIcons.ChevronDown, null, Modifier.size(15.dp))
        }
        if (ended) {
            TextButton(onClick = onSettings, modifier = Modifier.testTag("liveSetup")) {
                Icon(LumoIcons.Settings, null, Modifier.size(16.dp))
                Spacer(Modifier.width(5.dp))
                Text(stringResource(R.string.ux_live_settings), maxLines = 1)
            }
        } else {
            val hint = stringResource(if (monitor.captionsOnly) R.string.ux_live_turn_audio_on else R.string.ux_live_turn_audio_off)
            Row(
                Modifier.testTag("liveAudioToggle").clip(RoundedCornerShape(15.dp))
                    .semantics { contentDescription = hint }
                    .toggleable(value = !monitor.captionsOnly, role = Role.Switch,
                        onValueChange = { enabled -> onCaptionsOnly(!enabled) })
                    .heightIn(min = 44.dp).padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(if (monitor.captionsOnly) LumoIcons.TextLines else LumoIcons.Speaker, null,
                    Modifier.size(18.dp), tint = colors.primary)
                Text(stringResource(if (monitor.captionsOnly) R.string.ux_live_muted_short else R.string.ux_live_read_on),
                    style = MaterialTheme.typography.labelLarge, color = colors.primary, maxLines = 1)
            }
        }
    }
}

@Composable
private fun InputMeter(level: Int, compact: Boolean) {
    val bars = if (compact) 6 else 10
    val filled = (level * bars + 9) / 10
    val ink = MaterialTheme.colorScheme.primary
    val description = stringResource(R.string.ux_live_level)
    Canvas(
        Modifier.width(if (compact) 27.dp else 43.dp).height(20.dp).testTag("liveMeter")
            .semantics {
                contentDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(level.toFloat(), 0f..10f, 9)
            },
    ) {
        val gap = size.width / bars
        repeat(bars) { i ->
            val height = size.height * (.23f + .77f * (i + 1) / bars)
            drawRoundRect(
                color = ink.copy(alpha = if (i < filled) 1f else .18f),
                topLeft = Offset(i * gap, (size.height - height) / 2),
                size = Size(gap * .62f, height), cornerRadius = CornerRadius(gap * .3f),
            )
        }
    }
}

@Composable
private fun DisplayControls(
    pair: String,
    saved: Boolean,
    target: String,
    reading: Boolean,
    onCopy: (String) -> Unit,
    onSpeak: (String) -> Unit,
    compact: Boolean,
) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(pair, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 6.dp))
        if (saved) {
            if (!compact) Text(stringResource(R.string.saved),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (target.isNotBlank()) {
                IconButton(onClick = { onCopy(target) }) {
                    Icon(LumoIcons.Copy, stringResource(R.string.copy_translation), Modifier.size(19.dp))
                }
                IconButton(onClick = { onSpeak(target) }) {
                    Icon(if (reading) LumoIcons.Stop else LumoIcons.Speaker, stringResource(R.string.read_translation), Modifier.size(19.dp))
                }
            }
        }
    }
}

@Composable
private fun WaitingForInput(display: LiveDisplay, monitor: LiveMonitor, compact: Boolean) {
    val info = when {
        display == LiveDisplay.RENEWING -> R.string.ux_live_renewing_hint
        display == LiveDisplay.RECOVERING -> R.string.ux_live_reconnecting_hint
        display == LiveDisplay.CONNECTING && monitor.micReady -> R.string.ux_live_connect_buffer
        display == LiveDisplay.CONNECTING -> R.string.ux_live_connect_help
        display == LiveDisplay.PREPARING -> R.string.ux_live_premic_help
        monitor.unstable -> R.string.ux_live_unstable_help
        display == LiveDisplay.LISTENING -> R.string.ux_live_listen_help
        else -> R.string.ux_live_waiting_help
    }
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        if (!compact) {
            Icon(
                if (display == LiveDisplay.RENEWING || display == LiveDisplay.RECOVERING) LumoIcons.Refresh
                else if (display == LiveDisplay.CONNECTING) LumoIcons.Clock else LumoIcons.Mic,
                null, Modifier.size(42.dp), tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(10.dp))
        }
        Text(
            stringResource(info), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.glass(RoundedCornerShape(16.dp), level = .94f).padding(horizontal = 18.dp, vertical = 12.dp),
        )
    }
}

@Composable
private fun SessionDetails(monitor: LiveMonitor, phase: LivePhase, error: String?, onClose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize().glass(RoundedCornerShape(18.dp), level = .95f)
            .verticalScroll(rememberScrollState()).padding(15.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(stringResource(R.string.ux_live_details_title), style = MaterialTheme.typography.titleMedium)
        if (error != null) ErrorCard(message = error)
        if (monitor.unstable) Text(stringResource(R.string.ux_live_unstable_help), color = colors.error)
        if (phase != LivePhase.Ended) {
            Text(stringResource(when {
                monitor.captionsOnly -> R.string.ux_live_caption_hint
                monitor.onHeadphones -> R.string.ux_live_record_route
                else -> R.string.ux_live_speaker_tip
            }), style = MaterialTheme.typography.bodyMedium)
            if (monitor.managed) {
                Text(stringResource(if (monitor.continuous) R.string.ux_live_long_notice else R.string.ux_live_five),
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
        val values = listOf(
            R.string.ux_live_connect_ms to monitor.connectionMs,
            R.string.ux_live_source_ms to monitor.firstSourceMs,
            R.string.ux_live_target_ms to monitor.firstTargetMs,
            R.string.ux_live_audio_ms to monitor.firstAudioMs,
        )
        if (values.any { it.second != null }) {
            HorizontalDivider()
            values.forEach { (res, elapsed) ->
                if (elapsed != null) Text(stringResource(res, elapsed), style = MaterialTheme.typography.bodyLarge)
            }
            Text(stringResource(R.string.ux_live_measure_help), style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant)
        }
        TextButton(onClick = onClose, modifier = Modifier.align(Alignment.End)) {
            Text(stringResource(R.string.ux_live_detail_done))
        }
    }
}

@Composable
private fun ReadyCard(free: Boolean, muted: Boolean, headphones: Boolean, compact: Boolean) {
    val colors = MaterialTheme.colorScheme
    val tone = LocalLumoPalette.current
    Column(
        Modifier.fillMaxWidth().glass(RoundedCornerShape(20.dp), tone = GlassTone.Celadon, level = .94f)
            .padding(horizontal = 18.dp, vertical = if (compact) 12.dp else 18.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (!compact) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(LumoIcons.Mic, null, modifier = Modifier.size(21.dp), tint = colors.primary)
                val samples = intArrayOf(4, 9, 16, 7, 20, 30, 12, 5, 17, 23, 14, 8, 4)
                samples.forEachIndexed { i, height ->
                    Spacer(Modifier.width(3.dp).height(height.dp).background(
                        if (i < 7) colors.primary else tone.cinnabar, CircleShape,
                    ))
                }
                Icon(if (muted) LumoIcons.TextLines else LumoIcons.Speaker, null,
                    modifier = Modifier.size(21.dp), tint = tone.cinnabar)
            }
        }
        Text(stringResource(R.string.ux_live_idle), style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Text(stringResource(R.string.ux_live_hint), style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
        if (free || headphones && !muted) {
            Text(stringResource(if (free) R.string.free_live_hint else R.string.ux_live_record_route),
                style = MaterialTheme.typography.labelMedium,
                color = colors.primary, textAlign = TextAlign.Center)
        }
    }
}

/** Only own this flag while the active interpreter is in the foreground. No wake lock. */
@Composable
internal fun KeepInterpreterAwake() {
    val view = LocalView.current
    LifecycleResumeEffect(view) {
        val window = view.context.findActivity().window
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        val owned = window.attributes.flags and flag == 0
        if (owned) window.addFlags(flag)
        onPauseOrDispose { if (owned) window.clearFlags(flag) }
    }
}
