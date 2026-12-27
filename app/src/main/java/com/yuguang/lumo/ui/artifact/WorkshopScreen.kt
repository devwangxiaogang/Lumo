package com.yuguang.lumo.ui.artifact

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yuguang.lumo.R
import com.yuguang.lumo.domain.artifact.Artifact
import com.yuguang.lumo.domain.artifact.ArtifactKind
import com.yuguang.lumo.domain.artifact.ArtifactShell
import com.yuguang.lumo.ui.components.EmptyState
import com.yuguang.lumo.ui.components.GlassCard
import com.yuguang.lumo.ui.components.GlassChip
import com.yuguang.lumo.ui.components.GlassTopBar
import com.yuguang.lumo.ui.components.GlassTone
import com.yuguang.lumo.ui.components.glass
import com.yuguang.lumo.ui.theme.LocalLumoPalette
import com.yuguang.lumo.ui.theme.LocalSkin
import com.yuguang.lumo.ui.theme.LumoIcons
import com.yuguang.lumo.ui.theme.LumoType
import com.yuguang.lumo.ui.theme.Skin
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun WorkshopScreen(
    onBack: () -> Unit,
    onOpenArtifact: (Long) -> Unit,
    onOpenChat: (Long) -> Unit,
    viewModel: WorkshopViewModel = hiltViewModel(),
) {
    val loaded by viewModel.artifacts.collectAsStateWithLifecycle()
    val all = loaded.orEmpty()
    val starting by viewModel.startingTemplate.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val skin = LocalSkin.current
    val themeTokens = rememberArtifactThemeTokens()

    var filterKind by remember { mutableStateOf<ArtifactKind?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<Artifact?>(null) }
    var deleteTarget by remember { mutableStateOf<Artifact?>(null) }
    var showActions by remember { mutableStateOf(false) }
    var clearMarks by remember { mutableStateOf(false) }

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
                is WorkshopNav.OpenChat -> onOpenChat(event.conversationId)
            }
        }
    }

    val filtered = remember(all, filterKind, query) {
        WorkshopViewModel.filter(all, filterKind, query)
    }

    val tplMortgage = stringResource(R.string.workshop_tpl_mortgage)
    val tplMortgagePrompt = stringResource(R.string.workshop_tpl_mortgage_prompt)
    val tplPomodoro = stringResource(R.string.workshop_tpl_pomodoro)
    val tplPomodoroPrompt = stringResource(R.string.workshop_tpl_pomodoro_prompt)
    val tpl2048 = stringResource(R.string.workshop_tpl_2048)
    val tpl2048Prompt = stringResource(R.string.workshop_tpl_2048_prompt)

    Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { TopNoticeHost(snackbar) },
        topBar = {
            GlassTopBar(
                title = stringResource(R.string.workshop_title),
                onBack = onBack,
                actions = {
                    Box {
                        IconButton(onClick = { showActions = true }) {
                            Icon(LumoIcons.More, contentDescription = stringResource(R.string.more_actions))
                        }
                        DropdownMenu(expanded = showActions, onDismissRequest = { showActions = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.ux_artifact_marks_clear_all)) },
                                onClick = { showActions = false; clearMarks = true },
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .navigationBarsPadding(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    text = stringResource(R.string.workshop_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f),
                    modifier = Modifier.padding(horizontal = 2.dp),
                )
            }

            if (all.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .glass(shape = RoundedCornerShape(percent = 50), tone = GlassTone.Paper, level = 0.88f)
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            LumoIcons.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            decorationBox = { inner ->
                                Box {
                                    if (query.isEmpty()) {
                                        Text(
                                            text = stringResource(R.string.workshop_search_hint),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    inner()
                                }
                            },
                        )
                        if (query.isNotEmpty()) {
                            IconButton(
                                onClick = { query = "" },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    LumoIcons.Close,
                                    contentDescription = stringResource(R.string.close),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }

                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            GlassChip(
                                text = stringResource(R.string.workshop_filter_all),
                                selected = filterKind == null,
                                onClick = { filterKind = null },
                            )
                            GlassChip(
                                text = stringResource(R.string.workshop_filter_html),
                                selected = filterKind == ArtifactKind.HTML,
                                onClick = { filterKind = ArtifactKind.HTML },
                            )
                            GlassChip(
                                text = stringResource(R.string.workshop_filter_svg),
                                selected = filterKind == ArtifactKind.SVG,
                                onClick = { filterKind = ArtifactKind.SVG },
                            )
                            GlassChip(
                                text = stringResource(R.string.workshop_filter_mermaid),
                                selected = filterKind == ArtifactKind.MERMAID,
                                onClick = { filterKind = ArtifactKind.MERMAID },
                            )
                        }
                    }
                }

                if (loaded != null) {
                    item {
                        Text(
                            text = stringResource(R.string.workshop_try_templates),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            GlassChip(tplMortgage, false, { viewModel.startFromTemplate(tplMortgagePrompt) },
                                enabled = !starting, leadingIcon = LumoIcons.Craft)
                            GlassChip(tplPomodoro, false, { viewModel.startFromTemplate(tplPomodoroPrompt) },
                                enabled = !starting, leadingIcon = LumoIcons.Clock)
                            GlassChip(tpl2048, false, { viewModel.startFromTemplate(tpl2048Prompt) },
                                enabled = !starting, leadingIcon = LumoIcons.Bolt)
                        }
                        if (starting) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                Text(stringResource(R.string.workflow_starting), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
                if (loaded == null) {
                    item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    } }
                } else if (filtered.isEmpty()) {
                    item {
                        if (all.isEmpty()) EmptyState(
                            icon = LumoIcons.Craft,
                            title = stringResource(R.string.workshop_empty_title),
                            body = stringResource(R.string.workshop_empty_body),
                        ) else EmptyState(
                            icon = LumoIcons.Search,
                            title = stringResource(R.string.workflow_workshop_no_matches),
                            actions = { TextButton(onClick = { query = ""; filterKind = null }) {
                                Text(stringResource(R.string.workflow_workshop_clear_filters))
                            } },
                        )
                    }
                } else {
                    items(filtered, key = { it.id }, contentType = { "artifact" }) { artifact ->
                        ArtifactCard(
                            artifact = artifact,
                            skin = skin,
                            onOpen = { onOpenArtifact(artifact.id) },
                            onTogglePin = { viewModel.togglePinned(artifact) },
                            onRename = { renameTarget = artifact },
                            onShortcut = { viewModel.pinToHomeScreen(artifact, skin) },
                            onExport = {
                                viewModel.prepareExport(ArtifactShell.wrap(artifact.kind, artifact.code, themeTokens))
                                val name = artifact.title.replace(Regex("""[\\/:*?"<>|]"""), "_").take(32).ifBlank { "artifact" }
                                exportLauncher.launch("$name.html")
                            },
                            onOpenChat = if (artifact.conversationId > 0L) {
                                { onOpenChat(artifact.conversationId) }
                            } else {
                                null
                            },
                            onDelete = { deleteTarget = artifact },
                        )
                    }
                }
            }
        }

    if (clearMarks) {
        AlertDialog(
            onDismissRequest = { clearMarks = false },
            title = { Text(stringResource(R.string.ux_artifact_marks_clear_all)) },
            text = { Text(stringResource(R.string.ux_artifact_marks_clear_confirm)) },
            confirmButton = {
                TextButton(onClick = { clearMarks = false; viewModel.clearAllMarks() }) {
                    Text(stringResource(R.string.ux_artifact_marks_clear))
                }
            },
            dismissButton = {
                TextButton(onClick = { clearMarks = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    renameTarget?.let { target ->
        var draft by remember(target.id) { mutableStateOf(target.title) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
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
                        viewModel.rename(target.id, draft, skin)
                        renameTarget = null
                    },
                    enabled = draft.isNotBlank(),
                ) { Text(stringResource(R.string.save)) }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(stringResource(R.string.artifact_delete_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.artifact_delete_body, target.title))
                    Text(stringResource(R.string.ux_artifact_delete_note))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.delete(target.id)
                        deleteTarget = null
                    },
                ) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun ArtifactCard(
    artifact: Artifact,
    skin: Skin,
    onOpen: () -> Unit,
    onTogglePin: () -> Unit,
    onRename: () -> Unit,
    onShortcut: () -> Unit,
    onExport: () -> Unit,
    onOpenChat: (() -> Unit)?,
    onDelete: () -> Unit,
) {
    val palette = LocalLumoPalette.current
    val arcane = skin == Skin.Arcane
    var menuOpen by remember { mutableStateOf(false) }

    val kindLabelRes = when (artifact.kind) {
        ArtifactKind.HTML -> R.string.artifact_kind_html
        ArtifactKind.SVG -> R.string.artifact_kind_svg
        ArtifactKind.MERMAID -> R.string.artifact_kind_mermaid
    }
    val dateLabel = remember(artifact.updatedAt) {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(artifact.updatedAt))
    }

    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        tone = GlassTone.Paper,
        level = 0.92f,
        onClick = onOpen,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(if (arcane) 12.dp else 10.dp))
                    .background(if (arcane) Color(0xFF1B2242) else palette.cinnabar)
                    .then(
                        if (arcane) {
                            Modifier.border(1.dp, palette.gold.copy(alpha = 0.8f), RoundedCornerShape(12.dp))
                        } else {
                            Modifier
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (arcane) {
                    Icon(
                        LumoIcons.Craft,
                        contentDescription = null,
                        tint = palette.gold,
                        modifier = Modifier.size(22.dp),
                    )
                } else {
                    Text(
                        text = when (artifact.kind) {
                            ArtifactKind.HTML -> "器"
                            ArtifactKind.SVG -> "画"
                            ArtifactKind.MERMAID -> "图"
                        },
                        style = LumoType.seal.copy(fontSize = 18.sp, letterSpacing = 0.sp),
                        color = palette.sealInk,
                    )
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = artifact.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (artifact.pinned) {
                        Icon(
                            LumoIcons.Pin,
                            contentDescription = null,
                            tint = palette.cinnabar,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(kindLabelRes),
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.cinnabar,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(palette.cinnabar.copy(alpha = 0.12f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                    Text(
                        text = dateLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(34.dp)) {
                    Icon(
                        LumoIcons.More,
                        contentDescription = stringResource(R.string.more_actions),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(
                                    if (artifact.pinned) R.string.artifact_unpin_top else R.string.artifact_pin_top,
                                ),
                            )
                        },
                        leadingIcon = { Icon(LumoIcons.Pin, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onTogglePin()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.artifact_rename)) },
                        leadingIcon = { Icon(LumoIcons.Brush, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onRename()
                        },
                    )
                    DropdownMenuItem(
                        enabled = remember(artifact.id, artifact.kind, artifact.code) { ArtifactRules.canPin(artifact) },
                        text = { Text(stringResource(R.string.artifact_pin_shortcut)) },
                        leadingIcon = { Icon(LumoIcons.Craft, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onShortcut()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.artifact_export_html)) },
                        leadingIcon = { Icon(LumoIcons.Doc, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onExport()
                        },
                    )
                    if (onOpenChat != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.artifact_open_chat)) },
                            leadingIcon = { Icon(LumoIcons.Chat, contentDescription = null) },
                            onClick = {
                                menuOpen = false
                                onOpenChat()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.delete)) },
                        leadingIcon = { Icon(LumoIcons.Close, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}
