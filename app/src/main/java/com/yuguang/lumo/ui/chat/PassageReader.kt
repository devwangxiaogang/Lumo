package com.yuguang.lumo.ui.chat

import android.content.ClipData
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yuguang.lumo.R
import com.yuguang.lumo.ui.theme.LumoIcons
import kotlinx.coroutines.launch

/** Keystrokes and partial answers in the reader never mutate or recompose the main thread of messages. */
@Composable
internal fun PassageReader(viewModel: ChatViewModel, gatewayRevision: Long, memberRevision: Long) {
    val state by viewModel.reading.collectAsStateWithLifecycle()
    val active = state ?: return
    if (active.source.session != memberRevision || active.source.revision != gatewayRevision) return
    var choosing by remember(active.source) { mutableStateOf(false) }
    val dismiss: () -> Unit = {
        if (choosing) choosing = false else viewModel.closeReading()
    }
    Dialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnClickOutside = false,
        ),
    ) {
        Box(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth().testTag("chat_reader"),
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(if (choosing) R.string.chat_choose_passage else R.string.chat_ask_heading),
                            fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = dismiss) {
                            Icon(
                                if (choosing) LumoIcons.Back else LumoIcons.Close,
                                stringResource(R.string.chat_close_reader),
                            )
                        }
                    }
                    if (choosing) {
                        PassagePicker(active, modifier = Modifier.weight(1f, fill = false)) {
                            viewModel.selectPassage(it)
                            choosing = false
                        }
                    } else {
                        ReadingBody(
                            state = active,
                            modifier = Modifier.weight(1f, fill = false),
                            choose = { choosing = true },
                            onQuestion = viewModel::updateQuestion,
                        )
                        ReaderFooter(active, viewModel)
                    }
                }
            }
        }
    }
}

@Composable
private fun PassagePicker(state: ReadingSession, modifier: Modifier, onPick: (Int) -> Unit) {
    val list = rememberLazyListState(initialFirstVisibleItemIndex = state.selected)
    LazyColumn(modifier = modifier, state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(state.passages, key = { _, section -> section.start }) { index, section ->
            val selected = index == state.selected
            Surface(
                onClick = { onPick(index) },
                shape = RoundedCornerShape(14.dp),
                color = if (selected) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text((index + 1).toString(), color = MaterialTheme.colorScheme.primary)
                    Text(
                        section.extract(state.source.content),
                        modifier = Modifier.weight(1f),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (selected) Icon(LumoIcons.Check, stringResource(R.string.chat_passage_selected))
                }
            }
        }
    }
}

@Composable
private fun ReadingBody(
    state: ReadingSession,
    modifier: Modifier,
    choose: () -> Unit,
    onQuestion: (String) -> Unit,
) {
    val body = rememberLazyListState()
    val source = state.source
    val selected = remember(source, state.selected) { state.passage }
    val long = remember(selected) { selected.length > 130 || selected.count { it == '\n' } > 3 }
    var expanded by remember(source, state.selected) { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val showResult = state.answer.isNotBlank() || state.error != null || state.running
    LaunchedEffect(body, state.selected, state.running, state.answer, state.error) {
        when {
            showResult -> body.scrollToItem(2)
            else -> body.scrollToItem(0)
        }
    }
    LazyColumn(
        state = body,
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "source") {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.chat_passage_number, state.selected + 1, state.passages.size),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        if (state.passages.size > 1) {
                            TextButton(
                                enabled = !state.running,
                                onClick = {
                                    focusManager.clearFocus()
                                    keyboard?.hide()
                                    choose()
                                },
                            ) { Text(stringResource(R.string.chat_choose_passage)) }
                        }
                    }
                    Text(
                        text = selected,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = if (long && !expanded) 4 else Int.MAX_VALUE,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(vertical = 6.dp),
                    )
                    if (long) {
                        TextButton(onClick = { expanded = !expanded }) {
                            Text(stringResource(if (expanded) R.string.chat_fewer_lines else R.string.chat_full_passage))
                        }
                    }
                }
            }
        }
        item(key = "question") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(
                        R.string.chat_ask_scope,
                        source.model.ifBlank { stringResource(source.provider.nameRes) },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = state.question,
                    onValueChange = onQuestion,
                    readOnly = state.running,
                    label = { Text(stringResource(R.string.chat_ask_hint)) },
                    minLines = 2,
                    maxLines = 5,
                    shape = RoundedCornerShape(16.dp),
                    isError = state.question.length > MAX_QUESTION,
                    modifier = Modifier.fillMaxWidth().testTag("chat_passage_input"),
                )
                if (state.question.length > MAX_QUESTION) {
                    Text(
                        stringResource(R.string.chat_question_limit, MAX_QUESTION),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
        if (showResult) {
            item(key = "answer") {
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(vertical = 8.dp),
                ) {
                    when {
                        state.running -> {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Text(
                                stringResource(R.string.chat_asking),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                        state.error != null -> Text(
                            state.error, color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        else -> {
                            Text(
                                stringResource(R.string.chat_ask_answer),
                                color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.labelLarge,
                            )
                            SelectionContainer { Text(state.answer, style = MaterialTheme.typography.bodyLarge) }
                            Text(
                                stringResource(R.string.chat_ask_note_scope),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReaderFooter(state: ReadingSession, viewModel: ChatViewModel) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val clipboard = LocalClipboard.current
    val copyLabel = stringResource(R.string.copy_message)
    val scope = rememberCoroutineScope()
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (state.answer.isNotBlank()) {
            IconButton(
                onClick = { scope.launch { clipboard.setClipEntry(ClipData.newPlainText(copyLabel, state.answer).toClipEntry()) } },
            ) { Icon(LumoIcons.Copy, copyLabel) }
            Button(modifier = Modifier.weight(1f), onClick = viewModel::keepAnswer) {
                Text(stringResource(R.string.chat_keep_note))
            }
        } else if (state.running) {
            TextButton(modifier = Modifier.weight(1f), onClick = viewModel::cancelQuestion) {
                Text(stringResource(R.string.chat_stop_ask))
            }
        } else {
            Button(
                enabled = state.question.isNotBlank() && state.question.length <= MAX_QUESTION,
                onClick = {
                    focus.clearFocus()
                    keyboard?.hide()
                    viewModel.askPassage(state)
                },
                modifier = Modifier.weight(1f).testTag("chat_passage_ask"),
            ) { Text(stringResource(R.string.chat_ask_button)) }
        }
    }
}

@Composable
internal fun ReadingNoteRow(note: ReadingNote, onOpen: () -> Unit, onRemove: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = .48f),
        shape = RoundedCornerShape(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(
                modifier = Modifier.weight(1f).clickable(onClick = onOpen).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    stringResource(R.string.chat_note_title, note.section + 1, note.question),
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    note.answer,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            IconButton(onClick = onRemove) {
                Icon(LumoIcons.Close, stringResource(R.string.chat_remove_note))
            }
        }
    }
}
