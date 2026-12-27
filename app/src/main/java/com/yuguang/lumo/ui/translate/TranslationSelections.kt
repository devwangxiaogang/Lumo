package com.yuguang.lumo.ui.translate

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.yuguang.lumo.R
import com.yuguang.lumo.data.PhotoLine
import com.yuguang.lumo.ui.assist.showPrivatePhrase

@Composable
internal fun LiveSelectionDialog(
    selection: LiveSelection,
    onApply: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var mask by rememberSaveable(selection) { mutableIntStateOf(0) }
    val length = selection.source(mask).length
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.minutes_choose)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text(stringResource(R.string.minutes_choose_hint))
                selection.lines.forEachIndexed { index, line ->
                    val bit = 1 shl index
                    val checked = mask and bit != 0
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("liveFinal$index")
                            .toggleable(value = checked, role = Role.Checkbox, onValueChange = { mask = mask xor bit }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null)
                        Spacer(Modifier.width(12.dp))
                        Text(line, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    }
                    HorizontalDivider()
                }
                if (length > 8_000) {
                    Text(stringResource(R.string.assist_over_limit), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Button(onClick = { onApply(mask) }, enabled = length in 1..8_000) {
                Text(stringResource(R.string.assist_title))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Works entirely on the OCR rows already returned. A preset opens an editable draft, never sends. */
@Composable
internal fun PhotoSelectionDialog(
    line: PhotoLine,
    onCopy: () -> Unit,
    onReply: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val ingredients = stringResource(R.string.meeting_photo_ingredients_intent)
    val directions = stringResource(R.string.meeting_photo_route_intent)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.meeting_photo_selected)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text(line.source, style = MaterialTheme.typography.titleMedium)
                if (line.target.isNotBlank()) {
                    Text(line.target, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyLarge)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = onCopy, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.photo_copy))
                    }
                    OutlinedButton(
                        onClick = { showPrivatePhrase(context, line.source) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.meeting_photo_show))
                    }
                }
                HorizontalDivider()
                Text(stringResource(R.string.meeting_photo_privacy), style = MaterialTheme.typography.bodySmall)
                FilledTonalButton(
                    onClick = { onReply(ingredients) },
                    modifier = Modifier.fillMaxWidth().testTag("photoAskIngredients"),
                ) { Text(stringResource(R.string.meeting_photo_ingredients)) }
                FilledTonalButton(
                    onClick = { onReply(directions) },
                    modifier = Modifier.fillMaxWidth().testTag("photoAskRoute"),
                ) { Text(stringResource(R.string.meeting_photo_route)) }
            }
        },
        confirmButton = {
            Button(onClick = { onReply("") }) { Text(stringResource(R.string.assist_title)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
