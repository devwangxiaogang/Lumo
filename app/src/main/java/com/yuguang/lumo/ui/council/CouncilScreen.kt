package com.yuguang.lumo.ui.council

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yuguang.lumo.R
import com.yuguang.lumo.domain.council.CouncilEntry
import com.yuguang.lumo.domain.council.CouncilEntryKind
import com.yuguang.lumo.domain.council.CouncilSeat
import com.yuguang.lumo.domain.model.MessageStatus
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.VoiceChoice
import com.yuguang.lumo.ui.chat.MarkdownText
import com.yuguang.lumo.ui.components.GlassCard
import com.yuguang.lumo.ui.components.GlassChip
import com.yuguang.lumo.ui.components.GlassTopBar
import com.yuguang.lumo.ui.components.SealBadge
import com.yuguang.lumo.ui.components.glass
import com.yuguang.lumo.ui.localizedSummary
import com.yuguang.lumo.ui.model.ModelPickerDialog
import com.yuguang.lumo.ui.theme.LocalLumoPalette
import com.yuguang.lumo.ui.theme.LumoIcons

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CouncilScreen(
    onBack: () -> Unit,
    onOpenArtifactLive: () -> Unit,
    viewModel: CouncilViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var showHistory by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<Long?>(null) }

    DisposableEffect(viewModel) {
        onDispose { viewModel.leaveScreen() }
    }
    var pickingSeatId by remember { mutableStateOf<String?>(null) }
    var pickingJudge by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.messages.collect { snackbar.showSnackbar(it) }
    }
    LaunchedEffect(Unit) {
        viewModel.openArtifact.collect { event -> if (viewModel.openGeneratedBoard(event)) onOpenArtifactLive() }
    }

    Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            GlassTopBar(
                title = stringResource(R.string.council_title),
                onBack = onBack,
                actions = {
                    if (state.selectedSessionId > 0L) {
                        TextButton(
                            onClick = viewModel::newSession,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text(stringResource(R.string.council_new_session), maxLines = 1)
                        }
                    }
                    IconButton(onClick = { showHistory = true }) {
                        Icon(
                            LumoIcons.Clock,
                            contentDescription = stringResource(R.string.council_history),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                },
            )
        },
        bottomBar = {
            val session = state.activeSession
            if (session != null) {
                CouncilControlBar(
                    state = state,
                    onInterjectionChange = viewModel::updateInterjection,
                    onNextRound = viewModel::nextRound,
                    onVerdict = viewModel::runVerdict,
                    onStop = viewModel::stopDebate,
                    onTogglePodcast = {
                        if (state.podcastPlaying) viewModel.stopPodcast() else viewModel.startPodcast()
                    },
                    onNextSpeaker = viewModel::nextPodcastSpeaker,
                    onGenerateBoard = viewModel::generateDecisionBoard,
                    onCancelBoard = viewModel::cancelDecisionBoard,
                )
            }
        },
    ) { padding ->
        val session = state.activeSession
        if (state.loadingSession || (state.selectedSessionId > 0L && session == null)) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                if (state.loadingSession) CircularProgressIndicator()
                else Text(stringResource(R.string.council_missing))
            }
        } else if (session == null) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .navigationBarsPadding()
                    .imePadding(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        level = 0.92f,
                        contentPadding = PaddingValues(16.dp),
                    ) {
                        Text(
                            stringResource(R.string.council_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = state.topic,
                            onValueChange = viewModel::updateTopic,
                            label = { Text(stringResource(R.string.council_topic_label)) },
                            placeholder = { Text(stringResource(R.string.council_topic_hint)) },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 2,
                            maxLines = 4,
                        )
                        Spacer(Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${stringResource(R.string.council_judge_label)}：${state.judgeProvider.localizedSummary(state.judgeModel)}",
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { pickingJudge = true },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Text(stringResource(R.string.council_pick_model), maxLines = 1)
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Button(
                            onClick = viewModel::startDebate,
                            enabled = !state.startingSession && state.topic.isNotBlank() && state.seats.size >= 2,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (state.startingSession) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            else Icon(LumoIcons.Council, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(if (state.startingSession) R.string.workflow_starting else R.string.council_start), maxLines = 1)
                        }
                    }
                }

                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.council_seats_title, state.seats.size),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        if (state.seats.size < 4) {
                            TextButton(
                                onClick = viewModel::addSeat,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Text(stringResource(R.string.council_add_seat), maxLines = 1)
                            }
                        }
                    }
                }

                items(state.seats, key = { it.id }, contentType = { "seat" }) { seat ->
                    SeatEditorCard(
                        seat = seat,
                        canRemove = state.seats.size > 2,
                        onNameChange = { viewModel.updateSeatName(seat.id, it) },
                        onRoleChange = { viewModel.updateSeatRole(seat.id, it) },
                        onPickModel = { pickingSeatId = seat.id },
                        onToggleVoice = { viewModel.toggleSeatVoice(seat.id) },
                        onRemove = { viewModel.removeSeat(seat.id) },
                    )
                }
            }
        } else {
            val grouped = remember(session.entries) {
                session.entries.groupBy { it.round }.toSortedMap()
            }
            val listState = rememberLazyListState()
            val totalItems = 1 + grouped.size + session.entries.size
            LaunchedEffect(session.id, session.entries.size) {
                if (session.entries.isNotEmpty() && totalItems > 1) {
                    listState.animateScrollToItem(totalItems - 1)
                }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item {
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        level = 0.92f,
                        contentPadding = PaddingValues(14.dp),
                    ) {
                        Text(
                            session.topic,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "${stringResource(R.string.council_judge_label)}：${session.judgeModel}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                if (session.entries.isEmpty()) {
                    item {
                        Text(
                            stringResource(if (state.isStreaming) R.string.workflow_starting else R.string.workflow_council_no_entries),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }

                grouped.forEach { (round, entries) ->
                    item(key = "round-$round") {
                        val headerText = when {
                            entries.all { it.kind == CouncilEntryKind.VERDICT } ->
                                stringResource(R.string.council_verdict_header)
                            round == 1 -> stringResource(R.string.council_opening_header)
                            else -> stringResource(R.string.council_round_header, round)
                        }
                        Text(
                            headerText,
                            style = MaterialTheme.typography.labelLarge,
                            color = LocalLumoPalette.current.gold,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 6.dp, start = 4.dp),
                        )
                    }
                    items(entries, key = { "entry-${it.id}" }, contentType = { "entry" }) { entry ->
                        CouncilEntryCard(
                            entry = entry,
                            speakingNow = state.podcastPlaying && state.podcastActiveEntryId == entry.id,
                            onPlayFromHere = { viewModel.startPodcast(fromEntryId = entry.id) },
                        )
                    }
                }
            }
        }
    }

    pickingSeatId?.let { seatId ->
        val seat = state.seats.firstOrNull { it.id == seatId }
        if (seat != null) {
            ModelPickerDialog(
                title = seat.name,
                providers = ProviderId.entries,
                selectedProvider = seat.provider,
                selectedId = seat.model,
                catalogByProvider = state.catalogs,
                includeImageGen = false,
                onSelect = { provider, model ->
                    pickingSeatId = null
                    viewModel.updateSeatModel(seatId, provider, model)
                },
                onDismiss = { pickingSeatId = null },
            )
        }
    }

    if (pickingJudge) {
        ModelPickerDialog(
            title = stringResource(R.string.council_judge_label),
            providers = ProviderId.entries,
            selectedProvider = state.judgeProvider,
            selectedId = state.judgeModel,
            catalogByProvider = state.catalogs,
            includeImageGen = false,
            onSelect = { provider, model ->
                pickingJudge = false
                viewModel.selectJudge(provider, model)
            },
            onDismiss = { pickingJudge = false },
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(stringResource(R.string.workflow_council_delete_title)) },
            text = { Text(stringResource(R.string.workflow_council_delete_body)) },
            confirmButton = {
                TextButton(onClick = { deleteTarget = null; viewModel.deleteSession(target) }) {
                    Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (showHistory && deleteTarget == null) {
        AlertDialog(
            onDismissRequest = { showHistory = false },
            title = { Text(stringResource(R.string.council_history)) },
            text = {
                if (state.sessions.isEmpty()) {
                    Text(
                        stringResource(R.string.council_history_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        state.sessions.take(12).forEach { s ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        viewModel.openSession(s.id)
                                        showHistory = false
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    s.topic,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    onClick = { deleteTarget = s.id },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                ) {
                                    Text(
                                        stringResource(R.string.council_delete),
                                        color = MaterialTheme.colorScheme.error,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showHistory = false }) {
                    Text(stringResource(android.R.string.ok))
                }
            },
        )
    }
}

@Composable
private fun SeatEditorCard(
    seat: CouncilSeat,
    canRemove: Boolean,
    onNameChange: (String) -> Unit,
    onRoleChange: (String) -> Unit,
    onPickModel: () -> Unit,
    onToggleVoice: () -> Unit,
    onRemove: () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(shape = shape, level = 0.9f)
            .border(1.dp, LocalLumoPalette.current.glassBorder, shape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SealBadge(text = seat.name.take(1).ifBlank { "席" }, size = 26.dp)
            OutlinedTextField(
                value = seat.name,
                onValueChange = onNameChange,
                placeholder = { Text(stringResource(R.string.council_seat_name_hint)) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            if (canRemove) {
                TextButton(
                    onClick = onRemove,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text(
                        stringResource(R.string.council_remove_seat),
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 1,
                    )
                }
            }
        }
        OutlinedTextField(
            value = seat.roleTitle,
            onValueChange = onRoleChange,
            placeholder = { Text(stringResource(R.string.council_seat_role_hint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassChip(
                text = seat.provider.localizedSummary(seat.model),
                selected = true,
                onClick = onPickModel,
                modifier = Modifier.weight(1f),
            )
            GlassChip(
                text = stringResource(
                    if (seat.voice == VoiceChoice.MALE) R.string.council_voice_male else R.string.council_voice_female,
                ),
                selected = false,
                onClick = onToggleVoice,
            )
        }
    }
}

@Composable
private fun CouncilEntryCard(
    entry: CouncilEntry,
    speakingNow: Boolean,
    onPlayFromHere: () -> Unit,
) {
    val palette = LocalLumoPalette.current
    val shape = RoundedCornerShape(18.dp)
    val borderColor = when {
        speakingNow -> palette.gold
        entry.kind == CouncilEntryKind.VERDICT -> MaterialTheme.colorScheme.primary
        entry.kind == CouncilEntryKind.INTERJECTION -> palette.cinnabar
        else -> palette.glassBorder
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(shape = shape, level = 0.92f)
            .border(if (speakingNow || entry.kind == CouncilEntryKind.VERDICT) 1.5.dp else 1.dp, borderColor, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SealBadge(
                text = when (entry.kind) {
                    CouncilEntryKind.VERDICT -> "裁"
                    CouncilEntryKind.INTERJECTION -> "插"
                    else -> entry.speakerName.take(1).ifBlank { "议" }
                },
                size = 24.dp,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "${entry.speakerName} · ${entry.roleTitle}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (entry.model.isNotBlank()) {
                    Text(
                        entry.model,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (entry.status == MessageStatus.STREAMING) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            } else if (entry.status == MessageStatus.DONE && entry.content.isNotBlank()) {
                IconButton(onClick = onPlayFromHere, modifier = Modifier.size(36.dp)) {
                    Icon(
                        LumoIcons.Speaker,
                        contentDescription = stringResource(R.string.council_podcast_play),
                        modifier = Modifier.size(18.dp),
                        tint = if (speakingNow) palette.gold else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (entry.status == MessageStatus.FAILED && entry.error.isNotBlank()) {
            Text(
                entry.error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (entry.content.isNotBlank()) {
            MarkdownText(
                text = entry.content,
                color = MaterialTheme.colorScheme.onSurface,
                streaming = entry.status == MessageStatus.STREAMING,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CouncilControlBar(
    state: CouncilUiState,
    onInterjectionChange: (String) -> Unit,
    onNextRound: () -> Unit,
    onVerdict: () -> Unit,
    onStop: () -> Unit,
    onTogglePodcast: () -> Unit,
    onNextSpeaker: () -> Unit,
    onGenerateBoard: () -> Unit,
    onCancelBoard: () -> Unit,
) {
    val palette = LocalLumoPalette.current
    val compactBtnPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
    val compactTextPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
    val playable = state.activeSession?.entries?.any { it.status == MessageStatus.DONE && it.content.isNotBlank() } == true
    val readyForRound = !state.isStreaming && !state.submittingRound && !state.generatingBoard
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp), level = 0.96f)
            .border(1.dp, palette.glassBorder, RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AnimatedVisibility(visible = state.podcastPlaying) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.gold.copy(alpha = 0.14f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val activeName = state.activeSession?.entries
                    ?.firstOrNull { it.id == state.podcastActiveEntryId }?.speakerName.orEmpty()
                Text(
                    stringResource(R.string.council_podcast_playing, activeName),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                TextButton(onClick = onNextSpeaker, contentPadding = compactTextPadding) {
                    Text(stringResource(R.string.council_podcast_next), maxLines = 1)
                }
                TextButton(onClick = onTogglePodcast, contentPadding = compactTextPadding) {
                    Text(
                        stringResource(R.string.council_podcast_stop),
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 1,
                    )
                }
            }
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (state.isStreaming) {
                OutlinedButton(onClick = onStop, contentPadding = compactBtnPadding) {
                    Text(stringResource(R.string.council_stop), fontSize = 12.sp, maxLines = 1)
                }
            } else {
                FilledTonalButton(onClick = onVerdict, enabled = readyForRound && playable, contentPadding = compactBtnPadding) {
                    Text(stringResource(if (state.submittingRound) R.string.workflow_starting else R.string.council_verdict_btn), fontSize = 12.sp, maxLines = 1)
                }
            }
            OutlinedButton(onClick = onTogglePodcast, enabled = playable || state.podcastPlaying, contentPadding = compactBtnPadding) {
                Icon(LumoIcons.Speaker, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    stringResource(
                        if (state.podcastPlaying) R.string.council_podcast_stop else R.string.council_podcast_play,
                    ),
                    fontSize = 12.sp,
                    maxLines = 1,
                )
            }
            OutlinedButton(
                onClick = if (state.generatingBoard) onCancelBoard else onGenerateBoard,
                enabled = state.generatingBoard || (readyForRound && playable),
                contentPadding = compactBtnPadding,
            ) {
                if (state.generatingBoard) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                } else {
                    Icon(LumoIcons.Craft, contentDescription = null, modifier = Modifier.size(14.dp))
                }
                Spacer(Modifier.width(4.dp))
                Text(
                    stringResource(
                        if (state.generatingBoard) R.string.workflow_council_cancel_board else R.string.council_decision_board,
                    ),
                    fontSize = 12.sp,
                    maxLines = 1,
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = state.interjection,
                onValueChange = onInterjectionChange,
                placeholder = { Text(stringResource(R.string.council_interjection_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = { if (readyForRound) onNextRound() },
                ),
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = onNextRound,
                enabled = readyForRound,
                contentPadding = compactBtnPadding,
            ) {
                Text(stringResource(R.string.council_next_round), fontSize = 12.sp, maxLines = 1)
            }
        }
    }
}
