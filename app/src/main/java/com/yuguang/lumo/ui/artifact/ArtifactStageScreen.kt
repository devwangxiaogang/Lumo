package com.yuguang.lumo.ui.artifact

import android.content.ClipData
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import com.yuguang.lumo.ui.components.TopNoticeHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yuguang.lumo.R
import com.yuguang.lumo.domain.artifact.ArtifactShell
import com.yuguang.lumo.ui.components.EmptyState
import com.yuguang.lumo.ui.components.GlassTopBar
import com.yuguang.lumo.ui.components.GlassTone
import com.yuguang.lumo.ui.components.glass
import com.yuguang.lumo.ui.theme.LocalLumoPalette
import com.yuguang.lumo.ui.theme.LocalSkin
import com.yuguang.lumo.ui.theme.LumoIcons
import kotlinx.coroutines.launch

@Composable
fun ArtifactStageScreen(
    onBack: () -> Unit,
    onOpenChat: (Long) -> Unit = {},
    viewModel: ArtifactStageViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val iterating by viewModel.iterating.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    val skin = LocalSkin.current
    val palette = LocalLumoPalette.current
    val themeTokens = rememberArtifactThemeTokens()

    val context = androidx.compose.ui.platform.LocalContext.current
    val owner = state.savedId?.takeIf { it > 0 }?.let { MarkOwner(it, state.createdAt) }
    val viewport = remember(state.sandboxKey) { ArtifactViewport() }
    var showProgress by remember(owner) { mutableStateOf(false) }
    var showSource by remember(state.sandboxKey) { mutableStateOf(false) }
    var showMenu by remember(state.sandboxKey) { mutableStateOf(false) }
    var showRename by remember(owner) { mutableStateOf(false) }
    var showConsole by remember(state.sandboxKey) { mutableStateOf(false) }
    var reloadKey by remember { mutableIntStateOf(0) }
    var iterateDraft by rememberSaveable(state.sandboxKey) { mutableStateOf("") }
    val consoleLogs = remember(state.sandboxKey, state.code, reloadKey) { mutableStateListOf<String>() }

    val copiedLabel = stringResource(R.string.artifact_copied_code)
    val copyActionLabel = stringResource(R.string.artifact_copy_code)
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/html"),
    ) { uri ->
        viewModel.finishExport(uri)
    }

    LaunchedEffect(Unit) {
        viewModel.messages.collect { snackbar.showSnackbar(it) }
    }
    LaunchedEffect(Unit) {
        viewModel.nav.collect { event ->
            when (event) {
                is ArtifactStageNav.OpenChat -> {
                    iterateDraft = ""
                    onOpenChat(event.conversationId)
                }
            }
        }
    }
    if (state.missing) {
        LaunchedEffect(Unit) {
            android.widget.Toast.makeText(context, R.string.ux_artifact_missing, android.widget.Toast.LENGTH_SHORT).show()
            onBack()
        }
        return
    }

    val safeTitle = state.title.ifBlank { stringResource(R.string.artifact_stage_title) }
    val exportName = safeTitle.replace(Regex("""[\\/:*?"<>|]"""), "_").take(32).ifBlank { "lumo-artifact" }

    Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { TopNoticeHost(snackbar) },
            topBar = {
                GlassTopBar(
                    title = safeTitle,
                    onBack = onBack,
                    actions = {
                        if (state.hasArtifact) {
                            IconButton(onClick = { showSource = !showSource }) {
                                Icon(
                                    imageVector = if (showSource) LumoIcons.Play else LumoIcons.Code,
                                    contentDescription = stringResource(
                                        if (showSource) R.string.artifact_mode_preview else R.string.artifact_mode_source,
                                    ),
                                )
                            }
                            IconButton(onClick = { viewModel.saveToWorkshop() }, enabled = state.savedId == null && !state.saving) {
                                if (state.saving) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                else Icon(
                                    imageVector = if (state.savedId != null) LumoIcons.CheckOn else LumoIcons.Craft,
                                    contentDescription = stringResource(
                                        if (state.savedId != null) R.string.artifact_saved else R.string.artifact_save,
                                    ),
                                    tint = if (state.savedId != null) palette.cinnabar else MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            Box {
                                IconButton(onClick = { showMenu = true }) {
                                    Icon(
                                        LumoIcons.More,
                                        contentDescription = stringResource(R.string.more_actions),
                                    )
                                }
                                DropdownMenu(
                                    expanded = showMenu,
                                    onDismissRequest = { showMenu = false },
                                ) {
                                    DropdownMenuItem(
                                        enabled = owner != null && !state.saving,
                                        text = { Text(stringResource(R.string.artifact_pin_shortcut)) },
                                        leadingIcon = { Icon(LumoIcons.Pin, contentDescription = null) },
                                        onClick = {
                                            showMenu = false
                                            viewModel.pinToHomeScreen(skin)
                                        },
                                    )
                                    if (state.savedId != null) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.artifact_rename)) },
                                            leadingIcon = { Icon(LumoIcons.Brush, contentDescription = null) },
                                            onClick = {
                                                showMenu = false
                                                showRename = true
                                            },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.artifact_copy_code)) },
                                        leadingIcon = { Icon(LumoIcons.Copy, contentDescription = null) },
                                        onClick = {
                                            showMenu = false
                                            scope.launch {
                                                clipboard.setClipEntry(
                                                    ClipData.newPlainText(copyActionLabel, state.code).toClipEntry(),
                                                )
                                                snackbar.showSnackbar(copiedLabel)
                                            }
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.artifact_export_html)) },
                                        leadingIcon = { Icon(LumoIcons.Doc, contentDescription = null) },
                                        onClick = {
                                            showMenu = false
                                            viewModel.prepareExport(ArtifactShell.wrap(state.kind, state.code, themeTokens))
                                            exportLauncher.launch("$exportName.html")
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.artifact_reload)) },
                                        leadingIcon = { Icon(LumoIcons.Refresh, contentDescription = null) },
                                        onClick = {
                                            showMenu = false
                                            reloadKey++
                                        },
                                    )
                                    if (state.sourceAvailable) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.artifact_open_chat)) },
                                            leadingIcon = { Icon(LumoIcons.Chat, contentDescription = null) },
                                            onClick = {
                                                showMenu = false
                                                onOpenChat(state.conversationId)
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    },
                )
            },
            bottomBar = {
                if (state.hasArtifact && state.sourceAvailable) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                            .glass(shape = RoundedCornerShape(26.dp), tone = GlassTone.Paper, level = 0.96f)
                            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicTextField(
                            value = iterateDraft,
                            enabled = !iterating,
                            onValueChange = { iterateDraft = it },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                            cursorBrush = SolidColor(palette.cinnabar),
                            decorationBox = { inner ->
                                Box {
                                    if (iterateDraft.isEmpty()) {
                                        Text(
                                            text = stringResource(R.string.artifact_iterate_hint),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    inner()
                                }
                            },
                        )
                        Spacer(Modifier.width(8.dp))
                        val canSend = iterateDraft.isNotBlank() && !iterating
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(
                                    if (canSend) palette.cinnabar else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                                )
                                .clickable(enabled = canSend) {
                                    viewModel.iterateInChat(iterateDraft)
                                }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(if (iterating) R.string.workflow_starting else R.string.artifact_iterate_send),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (canSend) palette.sealInk else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            },
        ) { padding ->
            if (!state.hasArtifact) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .navigationBarsPadding(),
                    contentAlignment = Alignment.Center,
                ) {
                    if (!state.loaded) CircularProgressIndicator()
                    else EmptyState(
                        icon = LumoIcons.Craft,
                        title = stringResource(R.string.artifact_stage_empty),
                    )
                }
                return@Scaffold
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .then(if (!state.sourceAvailable) Modifier.navigationBarsPadding() else Modifier),
            ) {
                // 断网沙盒提示条 + 控制台日志折叠栏
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.artifact_offline_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .glass(shape = RoundedCornerShape(percent = 50), tone = GlassTone.Paper, level = 0.7f)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                    if (!showSource && owner != null) {
                        TextButton(onClick = { showProgress = true }) {
                            Text(stringResource(R.string.ux_artifact_mark))
                        }
                    }
                    if (consoleLogs.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.artifact_console_errors, consoleLogs.size),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier
                                .clip(RoundedCornerShape(percent = 50))
                                .background(MaterialTheme.colorScheme.errorContainer)
                                .clickable { showConsole = !showConsole }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
                AnimatedVisibility(visible = showConsole && consoleLogs.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 4.dp)
                            .heightIn(max = 120.dp)
                            .glass(shape = RoundedCornerShape(14.dp), tone = GlassTone.Paper, level = 0.92f)
                            .verticalScroll(rememberScrollState())
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        consoleLogs.takeLast(12).forEach { line ->
                            Text(
                                text = line,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                ),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }

                if (showSource) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                            .glass(shape = RoundedCornerShape(18.dp), tone = GlassTone.Paper, level = 0.94f)
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                            .padding(14.dp),
                    ) {
                        Text(
                            text = state.code,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                lineHeight = 19.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                } else {
                    ArtifactWebSandbox(
                        kind = state.kind,
                        code = state.code,
                        originKey = state.sandboxKey,
                        viewport = viewport,
                        themeTokens = themeTokens,
                        reloadKey = reloadKey,
                        onConsoleMessage = { msg ->
                            if (consoleLogs.size < 40) consoleLogs += msg
                        },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                            .clip(RoundedCornerShape(18.dp)),
                    )
                }
            }
        }

    if (showProgress && !showSource && owner != null) {
        ProgressDialog(
            owner = owner,
            store = viewModel.progress,
            viewport = viewport,
            onMessage = viewModel::showProgressNotice,
            dismiss = { showProgress = false },
        )
    }

    if (showRename && state.savedId != null) {
        var draft by remember(state.title) { mutableStateOf(state.title) }
        AlertDialog(
            onDismissRequest = { showRename = false },
            title = { Text(stringResource(R.string.artifact_rename_title)) },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.rename(draft, skin)
                        showRename = false
                    },
                    enabled = draft.isNotBlank(),
                ) { Text(stringResource(R.string.save)) }
            },
            dismissButton = {
                TextButton(onClick = { showRename = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}
