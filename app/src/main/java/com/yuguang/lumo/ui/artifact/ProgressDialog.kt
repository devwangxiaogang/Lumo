package com.yuguang.lumo.ui.artifact

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yuguang.lumo.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ProgressDialog(
    owner: MarkOwner,
    store: ArtifactProgressStore,
    viewport: ArtifactViewport,
    onMessage: (Int) -> Unit,
    dismiss: () -> Unit,
) {
    var mark by remember(owner) { mutableStateOf<ReadingMark?>(null) }
    var note by remember(owner) { mutableStateOf("") }
    var busy by remember(owner) { mutableStateOf(true) }
    var unreadable by remember(owner) { mutableStateOf(false) }
    var error by remember(owner) { mutableStateOf<Int?>(null) }
    val position = remember(owner) { viewport.position() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(owner) {
        try {
            mark = store.load(owner)
            note = mark?.note.orEmpty()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            unreadable = true
            error = R.string.ux_artifact_mark_invalid
        } finally {
            busy = false
        }
    }

    fun commit(clear: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                if (clear) store.clear(owner)
                else if (!store.save(owner, ReadingMark(note.trim(), position))) {
                    error = R.string.ux_artifact_mark_full
                    return@launch
                }
                onMessage(if (clear) R.string.ux_artifact_mark_cleared else R.string.ux_artifact_mark_saved)
                dismiss()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = R.string.ux_artifact_mark_error
            } finally {
                busy = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text(stringResource(R.string.ux_artifact_mark)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.ux_artifact_mark_help))
                OutlinedTextField(
                    value = note,
                    onValueChange = { if (it.length <= ArtifactRules.NOTE_CHARS) note = it },
                    enabled = !busy && !unreadable,
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 5,
                    label = { Text(stringResource(R.string.ux_artifact_mark_note)) },
                    placeholder = { Text(stringResource(R.string.ux_artifact_progress_note_hint)) },
                    supportingText = { Text("${note.length} / ${ArtifactRules.NOTE_CHARS}") },
                )
                if (busy) Text(stringResource(R.string.ux_artifact_mark_load))
                error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                if (mark != null || unreadable) {
                    Row {
                        mark?.let { saved ->
                            TextButton(
                                enabled = !busy,
                                onClick = { viewport.goTo(saved.scrollY); dismiss() },
                            ) { Text(stringResource(R.string.ux_artifact_mark_goto)) }
                        }
                        TextButton(enabled = !busy, onClick = { commit(clear = true) }) {
                            Text(stringResource(R.string.ux_artifact_mark_clear), color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                Text(
                    stringResource(R.string.ux_artifact_mark_scroll_top),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && !unreadable, onClick = { commit(clear = false) }) {
                Text(stringResource(R.string.ux_artifact_mark_save))
            }
        },
        dismissButton = {
            TextButton(onClick = dismiss, enabled = !busy) { Text(stringResource(R.string.cancel)) }
        },
    )
}
