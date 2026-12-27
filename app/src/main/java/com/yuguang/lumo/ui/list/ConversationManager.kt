package com.yuguang.lumo.ui.list

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.yuguang.lumo.R
import com.yuguang.lumo.domain.ConversationShelf
import com.yuguang.lumo.domain.LibraryAction
import com.yuguang.lumo.domain.LibraryFilter
import com.yuguang.lumo.domain.LibrarySearch
import com.yuguang.lumo.domain.model.Conversation
import com.yuguang.lumo.domain.model.knownModelLabel
import com.yuguang.lumo.domain.shelf
import com.yuguang.lumo.ui.theme.LumoIcons
import com.yuguang.lumo.ui.components.SyncDialogBars
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal class LibraryEntry(
    shelf: ConversationShelf = ConversationShelf.INBOX,
    query: String = "",
    selected: Long? = null,
    filter: LibraryFilter = LibraryFilter.ALL,
) {
    val shelfState = mutableStateOf(shelf)
    val queryState = mutableStateOf(query)
    val filterState = mutableStateOf(filter)
    val oldestState = mutableStateOf(false)
    val selectedState = mutableStateOf(setOfNotNull(selected))
}

private data class ConfirmSelection(val action: LibraryAction, val snapshot: List<Conversation>)

@StringRes
private fun LibraryAction.label(): Int = when (this) {
    LibraryAction.ARCHIVE -> R.string.lib_archive
    LibraryAction.UNARCHIVE -> R.string.lib_unarchive
    LibraryAction.PIN -> R.string.lib_pin
    LibraryAction.UNPIN -> R.string.lib_unpin
    LibraryAction.TRASH -> R.string.lib_move_trash
    LibraryAction.RESTORE -> R.string.lib_restore
    LibraryAction.PURGE -> R.string.lib_purge
}

@StringRes
private fun LibraryFilter.label(): Int = when (this) {
    LibraryFilter.ALL -> R.string.lib_all
    LibraryFilter.EMPTY -> R.string.lib_filter_empty
    LibraryFilter.OLD_30 -> R.string.lib_filter_old30
    LibraryFilter.OLD_90 -> R.string.lib_filter_old90
    LibraryFilter.PINNED -> R.string.lib_filter_pin
    LibraryFilter.ATTACHMENTS -> R.string.lib_filter_images
}

@Composable
internal fun rememberModelLabel(): (Conversation) -> String {
    val resources = LocalResources.current
    val locale = LocalConfiguration.current.locales[0]
    return remember(resources, locale) {
        val custom = resources.getString(R.string.model_custom)
        val labels = HashMap<Pair<String, String>, String>()
        val format: (Conversation) -> String = { row ->
            val key = row.provider.name to row.model
            labels.getOrPut(key) {
                resources.getString(R.string.provider_model, resources.getString(row.provider.nameRes),
                    row.provider.knownModelLabel(row.model) ?: custom)
            }
        }
        format
    }
}

/** An ordinary action in the header, plus shortcuts which never select anything on their own. */
@Composable
internal fun LibraryLauncher(
    rows: List<Conversation>,
    query: String,
    dense: Boolean,
    setDense: (Boolean) -> Unit,
    onOpen: (LibraryEntry) -> Unit,
) {
    val counts = remember(rows) { rows.groupingBy { it.shelf }.eachCount() }
    val empty = remember(rows) {
        rows.count { it.shelf == ConversationShelf.INBOX && it.preview == null && !it.hasAttachments }
    }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.lib_count, counts[ConversationShelf.INBOX] ?: 0),
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f).padding(start = 5.dp),
            )
            TextButton(onClick = { setDense(!dense) }) {
                Icon(if (dense) LumoIcons.Expand else LumoIcons.TextLines, null, Modifier.size(16.dp))
                Spacer(Modifier.width(5.dp))
                Text(stringResource(if (dense) R.string.lib_roomy else R.string.lib_compact))
            }
            TextButton(onClick = { onOpen(LibraryEntry(query = query)) }) {
                Icon(LumoIcons.CheckOn, null, Modifier.size(17.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.lib_manage_short))
            }
        }
        if (query.isBlank() && (empty > 0 || counts.size > 1 || rows.firstOrNull()?.shelf != ConversationShelf.INBOX)) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                if (empty > 0) {
                    AssistChip(
                        onClick = { onOpen(LibraryEntry(filter = LibraryFilter.EMPTY)) },
                        label = { Text(stringResource(R.string.lib_empty_count, empty)) },
                    )
                }
                counts[ConversationShelf.ARCHIVE]?.let {
                    AssistChip(
                        onClick = { onOpen(LibraryEntry(ConversationShelf.ARCHIVE)) },
                        label = { Text(stringResource(R.string.lib_archive_count, it)) },
                    )
                }
                counts[ConversationShelf.TRASH]?.let {
                    AssistChip(
                        onClick = { onOpen(LibraryEntry(ConversationShelf.TRASH)) },
                        label = { Text(stringResource(R.string.lib_trash_count, it)) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun LibraryNotice(vm: ConversationListViewModel) {
    val host = remember { SnackbarHostState() }
    val change = vm.change
    val failed = vm.organizeFailed
    val resources = LocalResources.current
    LaunchedEffect(change, failed, resources) {
        if (failed) {
            host.showSnackbar(resources.getString(R.string.lib_failed))
            vm.clearNotice()
        } else if (change != null) {
            val undo = change.action.inverse()
            val body = buildList {
                if (change.affected > 0) add(resources.getString(R.string.lib_applied,
                    resources.getString(change.action.label()), change.affected))
                if (change.skipped > 0) add(resources.getString(R.string.lib_skipped, change.skipped))
                if (change.cleanupFailures != 0) add(resources.getString(R.string.lib_files_failed, change.cleanupFailures))
            }.joinToString(" · ")
            val clicked = host.showSnackbar(
                body, if (undo != null && change.undoRows.isNotEmpty()) resources.getString(R.string.lib_undo) else null,
                duration = SnackbarDuration.Short,
            )
            if (clicked == SnackbarResult.ActionPerformed && undo != null) vm.organize(undo, change.undoRows)
            else if (vm.change === change) vm.clearNotice()
        }
    }
    com.yuguang.lumo.ui.components.TopNoticeHost(host)
}

private data class ShelfMatches(val search: LibrarySearch, val ids: Set<Long>, val failed: Boolean = false)

@Composable
internal fun ConversationManager(
    entry: LibraryEntry,
    all: List<Conversation>,
    vm: ConversationListViewModel,
    onOpenChat: (Long) -> Unit,
    onClose: () -> Unit,
) {
    var shelf by entry.shelfState
    var filter by entry.filterState
    var query by entry.queryState
    var oldest by entry.oldestState
    var selected by entry.selectedState
    val previousNotice = remember(entry) { vm.change }
    var confirm by remember { mutableStateOf<ConfirmSelection?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    val search = LibrarySearch(shelf, filter, query, oldest)
    val state = rememberLazyListState()
    val now = remember(shelf, filter, all) { System.currentTimeMillis() }
    val label = rememberModelLabel()
    val counts = remember(all) { all.groupingBy { it.shelf }.eachCount() }
    val matches by produceState<ShelfMatches?>(null, search.query.trim(), search.shelf, retry, all) {
        if (search.query.isBlank()) {
            value = null
        } else {
            value = null
            delay(190)
            value = try {
                ShelfMatches(search, vm.matchingBodies(search.query, search.shelf))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ShelfMatches(search, emptySet(), failed = true)
            }
        }
    }
    val current = matches?.takeIf { it.search.query.trim() == query.trim() && it.search.shelf == shelf }
    val failed = current?.failed == true
    val loading = query.isNotBlank() && current == null
    val visible = remember(search, all, current, now, label) {
        if (failed || loading) emptyList() else search.results(all, current?.ids.orEmpty(), now, label)
    }
    val picked = remember(visible, selected) { visible.filter { it.id in selected } }
    val unpinned = remember(visible) { visible.filterNot { it.pinned } }
    val allMarked = remember(unpinned, selected) { unpinned.isNotEmpty() && unpinned.all { it.id in selected } }
    val busy = vm.organizing
    val active = !loading && !failed && !busy
    val hasPins = unpinned.size != visible.size
    var previousSearch by remember { mutableStateOf(search) }
    LaunchedEffect(search) {
        if (previousSearch != search) state.scrollToItem(0)
        previousSearch = search
    }
    LaunchedEffect(visible, loading) {
        if (!loading && selected.isNotEmpty()) selected = picked.mapTo(hashSetOf()) { it.id }
    }
    LaunchedEffect(vm.change) { if (vm.change != null && vm.change !== previousNotice) selected = emptySet() }

    fun apply(action: LibraryAction, rows: List<Conversation>) {
        if (!active || rows.isEmpty()) return
        if (action == LibraryAction.TRASH || action == LibraryAction.PURGE) {
            confirm = ConfirmSelection(action, rows)
        } else {
            vm.organize(action, rows)
        }
    }
    fun reset() {
        query = ""
        filter = LibraryFilter.ALL
        selected = emptySet()
    }
    fun back() {
        when {
            busy -> Unit
            selected.isNotEmpty() -> selected = emptySet()
            query.isNotBlank() -> reset()
            else -> onClose()
        }
    }
    Dialog(onDismissRequest = ::back,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        SyncDialogBars()
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
                val compact = maxHeight < 490.dp
                val focus = LocalFocusManager.current
                Column(Modifier.widthIn(max = 820.dp).fillMaxSize()) {
                    ManagerHeader(
                        compact = compact, query = query, filter = filter, busy = busy, onClose = onClose,
                        onFilter = { if (filter != it) { selected = emptySet(); filter = it } },
                        onQuery = { selected = emptySet(); query = it },
                    )
                    if (!compact || picked.isEmpty()) {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ConversationShelf.entries.forEach { section ->
                                val name = when (section) {
                                    ConversationShelf.INBOX -> R.string.lib_active
                                    ConversationShelf.ARCHIVE -> R.string.lib_archived
                                    ConversationShelf.TRASH -> R.string.lib_trash
                                }
                                FilterChip(selected = section == shelf, enabled = !busy, onClick = {
                                    if (section != shelf) {
                                        focus.clearFocus()
                                        selected = emptySet()
                                        shelf = section
                                        filter = LibraryFilter.ALL
                                    }
                                }, label = { Text(stringResource(name) + "  " + (counts[section] ?: 0)) })
                            }
                        }
                    }
                    if (!compact) {
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            LibraryFilter.entries.forEach { kind ->
                                val currentFilter = filter == kind
                                Surface(
                                    onClick = {
                                        if (!currentFilter) { selected = emptySet(); filter = kind }
                                    }, enabled = !busy, shape = RoundedCornerShape(16.dp),
                                    color = if (currentFilter) MaterialTheme.colorScheme.primaryContainer
                                        else MaterialTheme.colorScheme.surface,
                                ) {
                                    Text(stringResource(kind.label()), modifier = Modifier.padding(horizontal = 11.dp, vertical = 10.dp),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = if (currentFilter) MaterialTheme.colorScheme.onPrimaryContainer
                                            else MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        if (shelf == ConversationShelf.TRASH || hasPins) {
                            Text(stringResource(if (hasPins) R.string.lib_select_pins else R.string.lib_trash_help),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 18.dp, end = 16.dp, top = 5.dp))
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.lib_selected, picked.size, visible.size),
                            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 3.dp, end = 10.dp))
                        if (unpinned.isNotEmpty()) {
                            TextButton(
                                onClick = { focus.clearFocus(); selected = LibrarySearch.toggleAll(visible, selected) },
                                enabled = active,
                            ) {
                                Text(stringResource(when {
                                    allMarked -> R.string.lib_clear_all
                                    hasPins -> R.string.lib_select_all
                                    else -> R.string.lib_pick_current
                                }))
                            }
                        }
                        if (picked.isNotEmpty() && (hasPins || !allMarked)) {
                            TextButton(onClick = { selected = emptySet() }, enabled = !busy) { Text(stringResource(R.string.lib_clear)) }
                        }
                        TextButton(onClick = { oldest = !oldest }, enabled = !busy) {
                            Icon(LumoIcons.Clock, null, Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(stringResource(if (oldest) R.string.lib_oldest else R.string.lib_newest))
                        }
                    }
                    if (busy || loading) LinearProgressIndicator(Modifier.fillMaxWidth()) else HorizontalDivider()
                    LazyColumn(
                        state = state,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        contentPadding = PaddingValues(vertical = 8.dp, horizontal = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        if (visible.isEmpty()) {
                            item {
                                val emptyShelf = counts.getOrDefault(shelf, 0) == 0
                                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 20.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(if (shelf == ConversationShelf.ARCHIVE) LumoIcons.Archive else LumoIcons.TextLines,
                                        null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(36.dp))
                                    Text(stringResource(when {
                                        failed -> R.string.home_search_failed
                                        loading -> R.string.lib_search_wait
                                        emptyShelf && shelf == ConversationShelf.ARCHIVE -> R.string.lib_empty_archive
                                        emptyShelf && shelf == ConversationShelf.TRASH -> R.string.lib_empty_trash
                                        else -> R.string.lib_filter_none
                                    }), style = MaterialTheme.typography.titleMedium)
                                    when {
                                        failed -> TextButton(onClick = { retry++ }) { Text(stringResource(R.string.retry)) }
                                        loading -> Unit
                                        filter != LibraryFilter.ALL || query.isNotEmpty() ->
                                            TextButton(onClick = ::reset) { Text(stringResource(R.string.lib_start_over)) }
                                        shelf != ConversationShelf.INBOX ->
                                            Text(stringResource(if (shelf == ConversationShelf.TRASH) R.string.lib_empty_trash_note
                                                else R.string.lib_empty_archive_note), style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                            }
                        }
                        items(visible, key = { it.id }, contentType = { "managed_conversation" }) { row ->
                            ManagedRow(
                                row = row, checked = row.id in selected, enabled = active, model = label(row),
                                onToggle = {
                                    focus.clearFocus()
                                    selected = if (row.id in selected) selected - row.id else selected + row.id
                                },
                                onOpen = { onClose(); onOpenChat(row.id) },
                            )
                        }
                    }
                    if (picked.isNotEmpty()) {
                        val secondary = when (shelf) {
                            ConversationShelf.INBOX -> LibraryAction.ARCHIVE
                            ConversationShelf.ARCHIVE -> LibraryAction.UNARCHIVE
                            ConversationShelf.TRASH -> LibraryAction.RESTORE
                        }
                        val pin = if (picked.all { it.pinned }) LibraryAction.UNPIN else LibraryAction.PIN
                        val destructive = if (shelf == ConversationShelf.TRASH) LibraryAction.PURGE else LibraryAction.TRASH
                        HorizontalDivider()
                        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            if (shelf != ConversationShelf.TRASH) {
                                TextButton(onClick = { apply(pin, picked.filter(pin::allowed)) }, enabled = active,
                                    contentPadding = PaddingValues(8.dp), modifier = Modifier.weight(.92f)) {
                                    Text(stringResource(pin.label()))
                                }
                            }
                            FilledTonalButton(
                                onClick = { apply(secondary, picked) }, enabled = active,
                                contentPadding = PaddingValues(8.dp), modifier = Modifier.weight(1.05f),
                            ) { Text(stringResource(secondary.label())) }
                            Button(
                                onClick = { apply(destructive, picked) }, enabled = active,
                                modifier = Modifier.weight(1f), contentPadding = PaddingValues(8.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError),
                            ) {
                                Text(stringResource(if (destructive == LibraryAction.PURGE) R.string.lib_purge else R.string.lib_remove))
                            }
                        }
                    }
                }
                LibraryNotice(vm)
            }
        }
        confirm?.let { request ->
            ConfirmRemoval(request, onDismiss = { confirm = null }, onAccept = {
                confirm = null
                vm.organize(request.action, request.snapshot)
            })
        }
    }
}

/**
 * Keep a single text field in the same composition slot. Opening a soft keyboard can cross
 * the compact threshold mid-composition, including while a Pinyin IME owns the text.
 */
@Composable
internal fun ManagerHeader(
    compact: Boolean,
    query: String,
    filter: LibraryFilter,
    busy: Boolean,
    onClose: () -> Unit,
    onFilter: (LibraryFilter) -> Unit,
    onQuery: (String) -> Unit,
) {
    val focus = LocalFocusManager.current
    if (!compact) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose, enabled = !busy) {
                Icon(LumoIcons.Back, stringResource(R.string.lib_close))
            }
            Text(stringResource(R.string.lib_manage), style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            TextButton(onClick = onClose, enabled = !busy) { Text(stringResource(R.string.lib_done)) }
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = if (compact) 8.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (compact) {
            IconButton(onClick = onClose, enabled = !busy) {
                Icon(LumoIcons.Back, stringResource(R.string.lib_close))
            }
        }
        ManagerSearch(query, !busy, Modifier.weight(1f), onQuery)
        if (compact) {
            var menu by remember { mutableStateOf(false) }
            Box {
                TextButton(onClick = { menu = true }, enabled = !busy) {
                    Text(stringResource(filter.label()), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 76.dp))
                    Icon(LumoIcons.ChevronDown, null, Modifier.size(16.dp))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    LibraryFilter.entries.forEach { kind ->
                        DropdownMenuItem(text = { Text(stringResource(kind.label())) }, onClick = {
                            focus.clearFocus()
                            onFilter(kind)
                            menu = false
                        })
                    }
                }
            }
        }
    }
}

@Composable
private fun ManagerSearch(query: String, enabled: Boolean, modifier: Modifier, onValue: (String) -> Unit) {
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value = query, onValueChange = { onValue(it.take(240)) },
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { focus.clearFocus() }),
        modifier = modifier, enabled = enabled, singleLine = true, shape = RoundedCornerShape(19.dp),
        leadingIcon = { Icon(LumoIcons.Search, null) },
        placeholder = { Text(stringResource(R.string.lib_search), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        trailingIcon = if (query.isEmpty()) null else ({
            IconButton(onClick = { onValue("") }) { Icon(LumoIcons.Close, stringResource(R.string.lib_start_over)) }
        }),
    )
}

@Composable
private fun ManagedRow(
    row: Conversation,
    checked: Boolean,
    enabled: Boolean,
    model: String,
    onToggle: () -> Unit,
    onOpen: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    val trash = row.trashedAt != 0L
    Row(
        Modifier.fillMaxWidth().background(if (checked) colors.primaryContainer.copy(alpha = .62f)
            else colors.surfaceContainerLow, shape)
            .toggleable(value = checked, role = Role.Checkbox, enabled = enabled, onValueChange = { onToggle() })
            .padding(start = 12.dp, end = 5.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked, onCheckedChange = null, enabled = enabled)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (row.pinned) {
                    Icon(LumoIcons.Pin, stringResource(R.string.lib_pin), modifier = Modifier.size(16.dp), tint = colors.primary)
                    Spacer(Modifier.width(4.dp))
                }
                Text(row.title.ifBlank { stringResource(R.string.new_chat) }, maxLines = 1,
                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (row.hasAttachments) {
                    Icon(LumoIcons.Picture, stringResource(R.string.lib_file_badge), modifier = Modifier.size(16.dp), tint = colors.primary)
                }
            }
            val preview = remember(row.preview) { row.preview?.let(::plainPreview) }
            Text(preview?.ifBlank { null } ?: stringResource(if (row.hasAttachments) R.string.lib_file_badge else R.string.lib_nocontent),
                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = colors.onSurfaceVariant)
            val time = formatTime(row.trashedAt.takeIf { it > 0 } ?: row.updatedAt)
            val label = if (trash) stringResource(R.string.lib_deleted_time, time) +
                if (row.archived) " · " + stringResource(R.string.lib_restore_archive) else ""
            else "$time · $model"
            Text(label, style = MaterialTheme.typography.labelSmall, color = colors.primary, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        if (!trash) {
            IconButton(onClick = onOpen, enabled = enabled) {
                Icon(LumoIcons.ChevronRight, stringResource(R.string.lib_forward), tint = colors.onSurfaceVariant)
            }
        } else Spacer(Modifier.width(10.dp))
    }
}

@Composable
private fun ConfirmRemoval(request: ConfirmSelection, onDismiss: () -> Unit, onAccept: () -> Unit) {
    val permanent = request.action == LibraryAction.PURGE
    var accepted by remember(request) { mutableStateOf(false) }
    val rows = request.snapshot
    val pins = rows.count { it.pinned }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (permanent) R.string.lib_confirm_purge else R.string.lib_confirm_trash, rows.size)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text(stringResource(if (permanent) R.string.lib_purge_desc else R.string.lib_trash_desc))
                if (pins > 0) Text(stringResource(R.string.lib_includes_pins, pins), color = MaterialTheme.colorScheme.error)
                rows.take(4).forEach { row ->
                    Text("· " + row.title.ifBlank { stringResource(R.string.new_chat) }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (rows.size > 4) Text(stringResource(R.string.lib_and_more, rows.size - 4))
                if (permanent) {
                    Row(Modifier.fillMaxWidth().toggleable(value = accepted, role = Role.Checkbox,
                        onValueChange = { accepted = it }).heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(accepted, onCheckedChange = null)
                        Spacer(Modifier.width(9.dp))
                        Text(stringResource(R.string.lib_purge_check), fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onAccept, enabled = !permanent || accepted, colors = ButtonDefaults.textButtonColors(
                contentColor = MaterialTheme.colorScheme.error,
            )) { Text(stringResource(request.action.label())) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
