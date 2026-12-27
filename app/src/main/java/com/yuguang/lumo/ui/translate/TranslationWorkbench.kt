package com.yuguang.lumo.ui.translate

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yuguang.lumo.R
import com.yuguang.lumo.ui.assist.showPrivatePhrase
import com.yuguang.lumo.ui.chat.VoicePhase
import com.yuguang.lumo.ui.components.GlassTone
import com.yuguang.lumo.ui.components.InkDivider
import com.yuguang.lumo.ui.components.glass
import com.yuguang.lumo.ui.theme.LocalLumoPalette
import com.yuguang.lumo.ui.theme.LumoIcons

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TranslationWorkbench(
    state: TranslateUiState,
    onEdit: (TextFieldValue) -> Unit,
    onPreview: (Boolean) -> Unit,
    onCancel: () -> Unit,
    onReplaceWord: (TranslationWordEdit) -> Unit,
    onUndoWord: () -> Unit,
    onClear: () -> Unit,
    onTranslate: () -> Unit,
    onCopy: () -> Unit,
    onSpeak: () -> Unit,
    onPaste: () -> Unit,
    onPresent: () -> Unit,
    onReply: () -> Unit,
) {
    val idle = state.voicePhase == VoicePhase.Idle
    val focus = LocalFocusManager.current
    val context = LocalContext.current
    val submit = {
        if (state.composing) {
            // Some keyboards keep the last Latin word composing indefinitely.
            // Explicitly finish the edit first. The regular preview preference still applies.
            onEdit(state.editor.copy(composition = null))
        } else {
            onTranslate()
        }
        focus.clearFocus()
    }
    val speaking = state.speakingKey == "text-output"
    val hasResult = state.output.isNotBlank()
    val palette = LocalLumoPalette.current
    val shape = RoundedCornerShape(22.dp)
    val border by animateColorAsState(
        targetValue = if (idle) palette.glassBorder else MaterialTheme.colorScheme.primary,
        label = "translationWorkBorder",
    )
    var editing by remember(state.output) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(shape = shape, tone = GlassTone.Paper, level = 1f)
            .border(1.dp, border, shape),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.source_label),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                enabled = state.previewLoaded && idle,
                onClick = { onPreview(!state.previewEnabled) },
                contentPadding = PaddingValues(horizontal = 6.dp),
            ) {
                Icon(
                    if (state.previewEnabled) LumoIcons.CheckOn else LumoIcons.CheckOff,
                    contentDescription = null,
                    modifier = Modifier.size(17.dp),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    stringResource(
                        if (state.previewEnabled) R.string.ux_translation_preview_on
                        else R.string.ux_translation_preview_off,
                    ),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            IconButton(onClick = onPaste, enabled = idle) {
                Icon(LumoIcons.Doc, stringResource(R.string.paste_input), Modifier.size(20.dp))
            }
            IconButton(onClick = onClear, enabled = idle && state.input.isNotEmpty()) {
                Icon(LumoIcons.Close, stringResource(R.string.clear_input), Modifier.size(20.dp))
            }
        }
        BasicTextField(
            value = state.editor,
            onValueChange = onEdit,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
            minLines = 2,
            maxLines = 6,
            enabled = idle,
            textStyle = MaterialTheme.typography.bodyLarge.copy(
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 17.sp,
                lineHeight = 26.sp,
            ),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            decorationBox = { inner ->
                Box {
                    if (state.input.isEmpty()) {
                        Text(
                            stringResource(
                                when (state.voicePhase) {
                                    VoicePhase.Listening -> R.string.listening_ellipsis
                                    VoicePhase.Recognizing -> R.string.recognizing
                                    VoicePhase.Idle -> R.string.text_input_hint
                                },
                            ),
                            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, lineHeight = 26.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    inner()
                }
            },
        )
        InkDivider(modifier = Modifier.padding(horizontal = 16.dp), alpha = 0.55f)
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.target_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                if (state.translating) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else if (hasResult) {
                    TextButton(
                        onClick = onTranslate,
                        enabled = idle && !state.saved && !state.savePending,
                        contentPadding = PaddingValues(horizontal = 6.dp),
                    ) {
                        Icon(
                            if (state.saved) LumoIcons.Check else LumoIcons.Clock,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            stringResource(
                                when {
                                    state.saved -> R.string.ux_translation_saved
                                    state.savePending -> R.string.ux_translation_saving
                                    state.canUndoWord -> R.string.ux_translation_save_copy
                                    else -> R.string.ux_translation_save
                                },
                            ),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
            if (hasResult) {
                val probe = state.onResultDrawn
                SelectionContainer {
                    Text(
                        state.output,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                            .then(if (probe == null) Modifier else Modifier.drawWithContent {
                                drawContent()
                                probe()
                            }),
                        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 20.sp, lineHeight = 30.sp),
                    )
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    TextButton(onClick = { editing = true }, enabled = idle && !state.savePending) {
                        Text(stringResource(R.string.ux_translation_replace))
                    }
                    if (state.canUndoWord) {
                        TextButton(onClick = onUndoWord, enabled = idle && !state.savePending) {
                            Text(stringResource(R.string.ux_translation_undo))
                        }
                    }
                    TextButton(
                        enabled = idle,
                        onClick = {
                            focus.clearFocus()
                            onPresent()
                            showPrivatePhrase(context, state.output)
                        },
                    ) {
                        Icon(LumoIcons.Expand, null, Modifier.size(17.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.ux_translation_show))
                    }
                }
            } else {
                Text(
                    stringResource(
                        when {
                            state.composing -> R.string.ux_translation_composing
                            state.translating && state.savePending -> R.string.ux_translation_working_save
                            state.translating -> R.string.translating
                            state.previewPending -> R.string.ux_translation_waiting
                            !state.previewEnabled && state.previewLoaded -> R.string.ux_translation_manual_hint
                            else -> R.string.output_placeholder
                        },
                    ),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        InkDivider(modifier = Modifier.padding(horizontal = 16.dp), alpha = 0.55f)
        if (hasResult) {
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TextButton(onClick = onCopy, contentPadding = PaddingValues(horizontal = 6.dp)) {
                    Icon(LumoIcons.Copy, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(stringResource(R.string.copy_translation))
                }
                IconButton(onClick = onSpeak, enabled = idle || speaking) {
                    Icon(
                        if (speaking) LumoIcons.Stop else LumoIcons.Speaker,
                        stringResource(if (speaking) R.string.stop_reading else R.string.read_translation),
                        Modifier.size(21.dp),
                    )
                }
                Button(
                    enabled = idle && state.input.isNotBlank(),
                    onClick = {
                        focus.clearFocus()
                        onReply()
                    },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Icon(LumoIcons.Chat, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.ux_translation_reply))
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (state.translating || state.previewPending) {
                    TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
                }
                if (!state.savePending) {
                    Button(
                        enabled = idle && state.input.isNotBlank(),
                        onClick = submit,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(LumoIcons.Translate, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stringResource(
                                when {
                                    state.composing -> R.string.ux_translation_accept_input
                                    state.translating -> R.string.ux_translation_save
                                    else -> R.string.translate
                                },
                            ),
                        )
                    }
                }
            }
        }
    }
    if (editing && hasResult) TranslationWordDialog(
        original = state.output,
        onApply = { onReplaceWord(it); editing = false },
        onDismiss = { editing = false },
    )
}

@Composable
private fun TranslationWordDialog(
    original: String,
    onApply: (TranslationWordEdit) -> Unit,
    onDismiss: () -> Unit,
) {
    var word by remember(original) { mutableStateOf("") }
    var replacement by remember(original) { mutableStateOf("") }
    var index by remember(original, word) { mutableIntStateOf(0) }
    val matches = remember(original, word) { translationMatches(original, word) }
    val start = matches.getOrNull(index)
    val edit = start?.let { TranslationWordEdit(original, it, word, replacement) }
    val sensitive = remember(word, replacement) {
        word.any(Char::isDigit) || replacement.any(Char::isDigit)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ux_translation_replace)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    stringResource(R.string.ux_translation_replace_hint),
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = word,
                    onValueChange = { word = it },
                    label = { Text(stringResource(R.string.ux_translation_find)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    isError = word.isNotBlank() && start == null,
                )
                if (start != null && matches.size > 1) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { index-- }, enabled = index > 0) {
                            Icon(LumoIcons.ChevronLeft, stringResource(R.string.ux_translation_prev))
                        }
                        Text(stringResource(R.string.ux_translation_occurrence, index + 1, matches.size))
                        IconButton(onClick = { index++ }, enabled = index + 1 < matches.size) {
                            Icon(LumoIcons.ChevronRight, stringResource(R.string.ux_translation_next))
                        }
                    }
                } else if (word.isNotBlank() && start == null) {
                    Text(
                        stringResource(R.string.ux_translation_no_match),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                OutlinedTextField(
                    value = replacement,
                    onValueChange = { replacement = it },
                    label = { Text(stringResource(R.string.ux_translation_new_word)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                val highlight = MaterialTheme.colorScheme.primary
                SelectionContainer {
                    Text(
                        buildAnnotatedString {
                            if (start == null) {
                                append(original)
                            } else {
                                val before = (start - 36).coerceAtLeast(0)
                                val after = (start + word.length + 36).coerceAtMost(original.length)
                                if (before > 0) append("…")
                                append(original.substring(before, start))
                                withStyle(SpanStyle(color = highlight, fontWeight = FontWeight.Bold)) {
                                    append(replacement.ifBlank { word })
                                }
                                append(original.substring(start + word.length, after))
                                if (after < original.length) append("…")
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (sensitive && edit != null) {
                    Text(
                        stringResource(R.string.ux_translation_numeric),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = edit != null && replacement.isNotBlank() && replacement != word,
                onClick = { if (edit != null) onApply(edit) },
            ) {
                Text(stringResource(if (sensitive) R.string.ux_translation_confirm_number else R.string.ux_translation_apply))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
