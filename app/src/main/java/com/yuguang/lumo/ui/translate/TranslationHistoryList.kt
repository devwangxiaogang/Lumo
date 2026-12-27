package com.yuguang.lumo.ui.translate

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yuguang.lumo.R
import com.yuguang.lumo.data.local.TranslationEntity
import com.yuguang.lumo.ui.components.GlassCard
import com.yuguang.lumo.ui.components.SealedSectionTitle
import com.yuguang.lumo.ui.theme.LocalLumoPalette
import com.yuguang.lumo.ui.theme.LumoIcons
import com.yuguang.lumo.ui.theme.LumoType
import java.util.Calendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun translationHistoryMatches(records: List<TranslationEntity>, query: String): List<TranslationEntity> {
    val term = query.trim()
    if (term.isEmpty()) return records
    return records.filter { row ->
        row.sourceText.contains(term, ignoreCase = true) || row.targetText.contains(term, ignoreCase = true)
    }
}

/** A new query, a newly inserted row or an already deleted row cannot enlarge a confirmed selection. */
internal fun selectedHistoryIds(visible: List<TranslationEntity>, checked: Set<Long>): Set<Long> =
    if (checked.isEmpty()) emptySet() else visible.mapNotNullTo(linkedSetOf()) { row ->
        row.id.takeIf { it in checked }
    }

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.translationRecordSelection(
    selecting: Boolean,
    selected: Boolean,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
): Modifier = semantics {
    if (selecting) {
        role = Role.Checkbox
        toggleableState = ToggleableState(selected)
    }
}.combinedClickable(
    onClick = onTap,
    onLongClickLabel = stringResource(R.string.ux_translation_manage),
    onLongClick = onLongPress,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TranslationHistoryList(
    records: List<TranslationEntity>,
    query: String,
    onQuery: (String) -> Unit,
    list: LazyListState,
    onOpen: (TranslationEntity) -> Unit,
    onBack: () -> Unit,
    onDelete: (Set<Long>) -> Unit,
    deleting: Boolean,
    notice: String?,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var selecting by remember { mutableStateOf(false) }
    var checked by remember(query) { mutableStateOf(emptySet<Long>()) }
    var pending by remember(query) { mutableStateOf<Set<Long>?>(null) }
    val term = query.trim()
    var results by remember(records, term) {
        mutableStateOf<List<TranslationEntity>?>(if (term.isEmpty()) records else null)
    }
    LaunchedEffect(records, term) {
        if (term.isNotEmpty()) {
            delay(140)
            results = withContext(Dispatchers.Default) { translationHistoryMatches(records, term) }
        }
    }
    val visible = results.orEmpty()
    val current = remember(visible, checked) { selectedHistoryIds(visible, checked) }
    val allSelected = current.isNotEmpty() && current.size == visible.size
    fun exitSelection() {
        selecting = false
        checked = emptySet()
        pending = null
    }
    fun toggle(id: Long) {
        if (deleting) return
        selecting = true
        checked = if (id in checked) checked - id else checked + id
    }
    fun search(value: String) {
        onQuery(value)
        scope.launch { list.scrollToItem(0) }
    }

    BackHandler(enabled = selecting) { exitSelection() }
    val palette = LocalLumoPalette.current
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            IconButton(onClick = { if (selecting) exitSelection() else onBack() }) {
                Icon(LumoIcons.Back, contentDescription = stringResource(R.string.back))
            }
            if (selecting) {
                Text(
                    stringResource(R.string.ux_translation_selected, current.size),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { exitSelection() }) { Text(stringResource(R.string.cancel)) }
            } else {
                SealedSectionTitle(text = stringResource(R.string.history), modifier = Modifier.weight(1f))
                TextButton(
                    onClick = { selecting = true },
                    enabled = !deleting && visible.isNotEmpty(),
                ) { Text(stringResource(R.string.ux_translation_manage)) }
            }
        }
        if (records.isNotEmpty() || query.isNotEmpty()) {
            OutlinedTextField(
                value = query,
                onValueChange = ::search,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.search_history)) },
                singleLine = true,
                leadingIcon = { Icon(LumoIcons.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { search("") }) {
                        Icon(LumoIcons.Close, stringResource(R.string.clear_input))
                    }
                },
            )
        }
        if (selecting) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TextButton(
                    onClick = {
                        checked = if (allSelected) emptySet() else visible.mapTo(linkedSetOf()) { it.id }
                    },
                    enabled = !deleting && visible.isNotEmpty(),
                ) {
                    Text(
                        stringResource(
                            if (allSelected) R.string.ux_translation_unselect
                            else R.string.ux_translation_select_results,
                            visible.size,
                        ),
                    )
                }
                TextButton(
                    onClick = { pending = current },
                    enabled = !deleting && current.isNotEmpty(),
                ) {
                    Text(
                        stringResource(R.string.delete),
                        color = if (current.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant
                            else MaterialTheme.colorScheme.error,
                    )
                }
            }
        } else if (deleting || notice != null) {
            Text(
                notice ?: stringResource(R.string.ux_translation_deleting),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
        }
        // A transient loading row would reset the held list position when returning from a detail.
        if (results == null) {
            CircularProgressIndicator(Modifier.padding(16.dp))
            return@Column
        }
        LazyColumn(
            state = list,
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (visible.isEmpty()) {
                item(key = "empty", contentType = "empty") {
                    GlassCard(modifier = Modifier.fillMaxWidth(), level = 0.9f) {
                        Text(
                            stringResource(if (term.isEmpty()) R.string.no_history else R.string.no_search_hits),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
            itemsIndexed(
                items = visible,
                key = { _, row -> row.id },
                contentType = { _, _ -> "record" },
            ) { index, row ->
                val previous = visible.getOrNull(index - 1)?.createdAt
                val startsDay = remember(previous, row.createdAt) {
                    previous == null || startsNewDay(previous, row.createdAt)
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (startsDay) {
                        Text(
                            recordDayLabel(row.createdAt),
                            modifier = Modifier.padding(start = 4.dp),
                            style = LumoType.seal.copy(fontSize = 13.sp),
                            color = palette.cinnabar,
                        )
                    }
                    RecordSummary(
                        record = row,
                        selecting = selecting,
                        selected = row.id in current,
                        onTap = { if (selecting) toggle(row.id) else onOpen(row) },
                        onLongPress = { toggle(row.id) },
                    )
                }
            }
        }
    }
    pending?.let { snapshot ->
        val ids = remember(visible, snapshot) { selectedHistoryIds(visible, snapshot) }
        val samples = remember(visible, ids) { visible.asSequence().filter { it.id in ids }.take(3).toList() }
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(stringResource(R.string.ux_translation_remove_title, ids.size)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(
                            if (ids == snapshot) R.string.ux_translation_remove_message
                            else R.string.ux_translation_selection_changed,
                        ),
                    )
                    samples.forEach { row ->
                        Text(
                            row.sourceText.ifBlank { row.targetText }.take(90),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (ids.size > samples.size) {
                        Text(
                            stringResource(R.string.ux_translation_other_records, ids.size - samples.size),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = ids.isNotEmpty() && !deleting && ids == snapshot,
                    onClick = { onDelete(ids); exitSelection() },
                ) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pending = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

private fun startsNewDay(previous: Long, current: Long): Boolean {
    val cal = Calendar.getInstance()
    cal.timeInMillis = previous
    val year = cal[Calendar.YEAR]
    val day = cal[Calendar.DAY_OF_YEAR]
    cal.timeInMillis = current
    return cal[Calendar.YEAR] != year || cal[Calendar.DAY_OF_YEAR] != day
}
