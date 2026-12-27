package com.yuguang.lumo.ui.meeting

import android.content.ClipData
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.dp
import com.yuguang.lumo.R
import com.yuguang.lumo.domain.meeting.MeetingNotes
import com.yuguang.lumo.domain.meeting.MeetingOutline
import com.yuguang.lumo.domain.meeting.NoteExcerpt
import com.yuguang.lumo.domain.meeting.NoteKind
import com.yuguang.lumo.ui.components.SyncDialogBars
import com.yuguang.lumo.ui.theme.LumoIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** All text is supplied by the caller. Never start a recording, translate or persist notes here. */
@Composable
fun MeetingNotesDialog(transcript: String, onDismiss: () -> Unit) {
    val outline by produceState<MeetingOutline?>(null, transcript) {
        value = null
        value = withContext(Dispatchers.Default) { MeetingNotes.extract(transcript) }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
    )) {
        SyncDialogBars()
        Surface(modifier = Modifier.fillMaxSize()) {
            Box(
                Modifier.fillMaxSize().safeDrawingPadding(),
                contentAlignment = Alignment.TopCenter,
            ) {
                val data = outline
                if (data == null) {
                    CircularProgressIndicator(Modifier.align(Alignment.Center))
                } else {
                    key(transcript) {
                        Notebook(data, onDismiss, Modifier.widthIn(max = 760.dp).fillMaxSize())
                    }
                }
            }
        }
    }
}

@Composable
private fun Notebook(notes: MeetingOutline, onDismiss: () -> Unit, modifier: Modifier) {
    val labels = mapOf(
        NoteKind.DECISION to stringResource(R.string.minutes_decisions),
        NoteKind.TASK to stringResource(R.string.minutes_tasks),
        NoteKind.REVIEW to stringResource(R.string.minutes_review),
        NoteKind.HIGHLIGHT to stringResource(R.string.minutes_key),
    )
    val tabs = listOf(R.string.minutes_notes, R.string.minutes_map, R.string.minutes_sources)
    val scrollNotes = rememberLazyListState()
    val scrollSources = rememberLazyListState()
    val scrollMap = androidx.compose.foundation.rememberScrollState()
    var page by rememberSaveable { mutableIntStateOf(0) }
    var source by rememberSaveable { mutableIntStateOf(0) }
    var previous by rememberSaveable { mutableIntStateOf(0) }
    var expanded by rememberSaveable { mutableIntStateOf(notes.sections.keys.firstOrNull()?.ordinal ?: -1) }
    val selected = remember { mutableStateMapOf<NoteExcerpt, Boolean>() }
    var copied by remember { mutableStateOf(false) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val title = stringResource(R.string.minutes_title)
    fun locate(excerpt: NoteExcerpt) {
        previous = page
        source = excerpt.line
        page = 2
    }
    fun back() {
        if (page == 2 && source > 0) { page = previous; source = 0 } else onDismiss()
    }
    LaunchedEffect(page, source) {
        if (page == 2 && source in 1..notes.sources.size) scrollSources.scrollToItem(source - 1)
    }
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = ::back) {
                Icon(LumoIcons.Back, stringResource(R.string.back))
            }
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(
                onClick = {
                    val checks = selected.filterValues { it }.keys
                    scope.launch {
                        val text = withContext(Dispatchers.Default) { notes.copyText(labels, checks) }
                        clipboard.setClipEntry(ClipData.newPlainText(title, text).toClipEntry())
                        copied = true
                    }
                },
                enabled = notes.items.isNotEmpty(),
            ) {
                Icon(if (copied) LumoIcons.Check else LumoIcons.Copy, null, Modifier.size(16.dp))
                Spacer(Modifier.width(5.dp))
                Text(stringResource(if (copied) R.string.minutes_copied else R.string.minutes_copy))
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            tabs.forEachIndexed { i, label ->
                FilterChip(
                    selected = i == page,
                    onClick = { if (i != page) { page = i; source = 0 } },
                    label = { Text(stringResource(label)) },
                    modifier = Modifier.testTag("meetingTab$i"),
                )
            }
        }
        Text(
            stringResource(when (page) {
                1 -> R.string.minutes_map_hint
                2 -> R.string.minutes_source_hint
                else -> R.string.minutes_notice
            }),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 17.dp, end = 17.dp, top = 3.dp, bottom = 10.dp),
        )
        HorizontalDivider()
        if (notes.items.isEmpty()) {
            Text(stringResource(R.string.minutes_empty), modifier = Modifier.padding(20.dp))
            return@Column
        }
        when (page) {
            0 -> LazyColumn(
                Modifier.weight(1f).fillMaxWidth(), state = scrollNotes,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(16.dp),
            ) {
                notes.sections.forEach { (kind, group) ->
                    item {
                        Text(
                            labels.getValue(kind) + "   " + group.size,
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 4.dp),
                        )
                    }
                    items(group) { point ->
                        Surface(
                            shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow,
                            onClick = { locate(point) }, modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (kind == NoteKind.TASK) {
                                    Checkbox(
                                        checked = selected[point] == true,
                                        onCheckedChange = { selected[point] = it; copied = false },
                                    )
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(point.text, style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        stringResource(R.string.minutes_source_link, point.line),
                                        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                                Icon(LumoIcons.ChevronRight, null, Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
            1 -> MeetingBranchMap(
                notes = notes, labels = labels, scroll = scrollMap, open = expanded,
                onOpen = { expanded = if (expanded == it) -1 else it },
                onSource = ::locate, modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            else -> LazyColumn(
                Modifier.weight(1f).fillMaxWidth(), state = scrollSources,
                verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(16.dp),
            ) {
                items(notes.sources.size, key = { it }) { index ->
                    val active = source == index + 1
                    Surface(
                        color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().testTag("meetingSource" + (index + 1)),
                    ) {
                        Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text("#" + (index + 1), style = MaterialTheme.typography.labelMedium)
                            SelectionContainer { Text(notes.sources[index], style = MaterialTheme.typography.bodyLarge) }
                        }
                    }
                }
            }
        }
    }
}
