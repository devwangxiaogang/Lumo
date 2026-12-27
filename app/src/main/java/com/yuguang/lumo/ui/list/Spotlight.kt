package com.yuguang.lumo.ui.list

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yuguang.lumo.R
import com.yuguang.lumo.data.local.LibraryHit
import com.yuguang.lumo.ui.assist.ReplyAssistantDialog
import com.yuguang.lumo.ui.theme.LumoIcons

internal data class SpotlightAction(
    @StringRes val label: Int,
    val icon: ImageVector,
    val terms: String,
    val invoke: () -> Unit,
)

internal fun matchesAction(title: String, terms: String, query: String): Boolean =
    query.isBlank() || query.trim().split(Regex("\\s+")).all { token ->
        title.contains(token, ignoreCase = true) || terms.contains(token, ignoreCase = true)
    }

/** Accumulate only unconsumed finger motion at the very top. Never steal a normal scroll or a fling. */
internal class PullForSearch(private val threshold: Float, val trigger: () -> Unit) : NestedScrollConnection {
    private var distance = 0f
    private var fired = false
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source == NestedScrollSource.UserInput && available.y < 0f) distance = 0f
        return Offset.Zero
    }
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source == NestedScrollSource.UserInput && available.y > 0f && !fired) {
            distance += available.y
            if (distance >= threshold) {
                fired = true
                trigger()
            }
        }
        return Offset.Zero
    }
    override suspend fun onPreFling(available: Velocity): Velocity {
        clear()
        return Velocity.Zero
    }
    fun clear() { distance = 0f; fired = false }
}

@Composable
internal fun rememberSearchGesture(enabled: Boolean, open: () -> Unit): PullForSearch {
    val threshold = with(LocalDensity.current) { 66.dp.toPx() }
    val latest by rememberUpdatedState(open)
    return remember(threshold, enabled) { PullForSearch(threshold) { if (enabled) latest() } }
}

@Composable
internal fun ActionShelf(actions: List<SpotlightAction>, query: String) {
    val entries = mutableListOf<Pair<String, SpotlightAction>>()
    for (item in actions) {
        val title = stringResource(item.label)
        if (matchesAction(title, item.terms, query)) entries.add(title to item)
    }
    if (entries.isEmpty()) return
    val focus = LocalFocusManager.current
    val palette = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(if (query.isBlank()) R.string.sp_actions else R.string.sp_functions),
            style = MaterialTheme.typography.labelLarge, color = palette.onSurfaceVariant,
            modifier = Modifier.padding(start = 5.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            entries.forEach { (title, action) ->
                Surface(onClick = { focus.clearFocus(); action.invoke() }, color = palette.surface,
                    shape = RoundedCornerShape(16.dp)) {
                    Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 13.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Icon(action.icon, null, tint = palette.primary, modifier = Modifier.size(18.dp))
                        Text(title, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
        if (query.isBlank()) {
            Text(stringResource(R.string.sp_local_hint), style = MaterialTheme.typography.bodySmall,
                color = palette.onSurfaceVariant, modifier = Modifier.padding(start = 5.dp))
        }
    }
}

@Composable
internal fun LocalResult(row: LibraryHit, onOpen: () -> Unit) {
    val (icon, name) = when (row.area) {
        "translation" -> LumoIcons.Translate to R.string.sp_trans
        "artifact" -> LumoIcons.Craft to R.string.sp_creation
        "memory" -> LumoIcons.Sparkles to R.string.sp_memory
        else -> LumoIcons.Knowledge to R.string.sp_knowledge
    }
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = { focus.clearFocus(); onOpen() }, modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp), color = colors.surface,
    ) {
        Row(Modifier.padding(13.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(modifier = Modifier.widthIn(min = 42.dp, max = 80.dp)
                .background(colors.primary.copy(alpha = .08f), RoundedCornerShape(13.dp)).padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(icon, null, tint = colors.primary, modifier = Modifier.size(18.dp))
                Text(stringResource(name), color = colors.primary, style = MaterialTheme.typography.labelSmall)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(row.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (row.detail.isNotBlank()) Text(row.detail, color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Icon(LumoIcons.ChevronRight, null, tint = colors.onSurfaceVariant, modifier = Modifier.size(16.dp))
        }
    }
}

/** Re-read the actual record so the reply never receives a clipped search snippet. */
@Composable
internal fun TranslationLookup(id: Long, vm: ConversationListViewModel, close: () -> Unit) {
    val record by remember(vm, id) { vm.translation(id) }.collectAsStateWithLifecycle(initialValue = null)
    var replying by remember(id) { mutableStateOf(false) }
    val row = record
    if (replying && row != null) {
        ReplyAssistantDialog(source = row.sourceText, onDismiss = { replying = false })
        return
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.sp_quick_translation)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (row == null) {
                    Text(stringResource(R.string.sp_unavailable))
                } else {
                    Text(stringResource(R.string.sp_quick_original), color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelLarge)
                    SelectionContainer { Text(row.sourceText, style = MaterialTheme.typography.bodyLarge) }
                    HorizontalDivider()
                    Text(stringResource(R.string.sp_quick_translation), color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelLarge)
                    SelectionContainer { Text(row.targetText, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { replying = true }, enabled = row?.sourceText?.isNotBlank() == true) {
                Text(stringResource(R.string.chat_reply_action))
            }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.close)) } },
    )
}
