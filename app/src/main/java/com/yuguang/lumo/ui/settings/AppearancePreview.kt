package com.yuguang.lumo.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.yuguang.lumo.R
import com.yuguang.lumo.ui.prefs.ThemeMode
import com.yuguang.lumo.ui.theme.AiTheme
import com.yuguang.lumo.ui.theme.LumoIcons
import com.yuguang.lumo.ui.theme.Scene
import com.yuguang.lumo.ui.theme.SceneryCatalog
import com.yuguang.lumo.ui.theme.Skin

internal data class AppearanceChoice(val skin: Skin, val mode: ThemeMode) {
    fun dark(systemDark: Boolean): Boolean = when (mode) {
        ThemeMode.SYSTEM -> systemDark
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    fun scene(id: String?, translation: Boolean): Scene? = when (skin) {
        Skin.Apple -> null
        else -> SceneryCatalog.byId(id, skin)
            ?: SceneryCatalog.forRoute(if (translation) "translate" else "chat", skin)
    }
}

/** A local sample. No conversation, user data, translation or provider client is opened here. */
@Composable
internal fun AppearancePreview(
    choice: AppearanceChoice,
    pickedSceneId: String?,
    previous: AppearanceChoice?,
    iconWarning: Boolean,
    onUndo: () -> Unit,
    onMode: (ThemeMode) -> Unit,
    retryIcon: () -> Unit,
) {
    var translation by rememberSaveable { mutableStateOf(false) }
    val dark = choice.dark(isSystemInDarkTheme())
    val scene = choice.scene(pickedSceneId, translation)
    val heading = stringResource(R.string.appearance_preview_title)
    val resolved = stringResource(if (dark) R.string.theme_dark else R.string.theme_light)
    val modeLabel = if (choice.mode == ThemeMode.SYSTEM) stringResource(R.string.appearance_system_now, resolved)
        else resolved
    AiTheme(darkTheme = dark, skin = choice.skin) {
        Surface(
            modifier = Modifier.fillMaxWidth().testTag("appearance_preview").semantics { paneTitle = heading },
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 2.dp,
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(
                        modifier = Modifier.weight(1f).padding(horizontal = 4.dp)
                            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                    ) {
                        Text(
                            stringResource(R.string.appearance_current_style, stringResource(choice.skin.labelRes), modeLabel),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            stringResource(if (previous == null) R.string.appearance_autosave else R.string.appearance_stored),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (previous != null) {
                        TextButton(onClick = onUndo, modifier = Modifier.testTag("appearance_undo")) {
                            Text(stringResource(R.string.appearance_undo))
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(false, true).forEach { translate ->
                        val active = translation == translate
                        Row(
                            modifier = Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                                .background(
                                    if (active) MaterialTheme.colorScheme.secondaryContainer
                                    else MaterialTheme.colorScheme.surface,
                                )
                                .selectable(active, role = Role.Tab, onClick = { translation = translate })
                                .testTag(if (translate) "appearance_tab_translate" else "appearance_tab_chat")
                                .heightIn(min = 48.dp)
                                .padding(horizontal = 4.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            val color = if (active) MaterialTheme.colorScheme.onSecondaryContainer
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            Icon(
                                if (translate) LumoIcons.Translate else LumoIcons.Chat,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = color,
                            )
                            Text(
                                stringResource(
                                    if (translate) R.string.appearance_preview_translate else R.string.appearance_preview_chat,
                                ),
                                modifier = Modifier.padding(start = 6.dp),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                color = color,
                            )
                        }
                    }
                }
                Box(
                    modifier = Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.background),
                ) {
                    if (scene != null) {
                        AsyncImage(
                            model = if (dark) scene.nightRes else scene.dayRes,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.matchParentSize(),
                        )
                    }
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (translation) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surface.copy(alpha = .96f),
                                modifier = Modifier.fillMaxWidth().testTag("appearance_translation_sample"),
                            ) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Text(
                                        stringResource(R.string.appearance_preview_original),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        stringResource(R.string.appearance_preview_translation),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        } else {
                            Surface(
                                shape = RoundedCornerShape(15.dp, 15.dp, 4.dp, 15.dp),
                                color = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.align(Alignment.End).testTag("appearance_chat_sample"),
                            ) {
                                Text(
                                    stringResource(R.string.appearance_preview_question),
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(4.dp, 15.dp, 15.dp, 15.dp),
                                color = MaterialTheme.colorScheme.surface.copy(alpha = .96f),
                                contentColor = MaterialTheme.colorScheme.onSurface,
                            ) {
                                Text(
                                    stringResource(R.string.appearance_preview_answer),
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                )
                            }
                        }
                    }
                }
                if (iconWarning) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.appearance_launcher_warning),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        TextButton(onClick = retryIcon) { Text(stringResource(R.string.retry)) }
                    }
                } else if (previous != null && previous.skin != choice.skin &&
                    (previous.skin == Skin.Arcane || choice.skin == Skin.Arcane)
                ) {
                    Text(
                        stringResource(R.string.appearance_launcher_delay),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(R.string.appearance_brightness),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Surface(
            shape = RoundedCornerShape(17.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.selectableGroup().padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                ThemeMode.entries.forEach { mode ->
                    val selected = mode == choice.mode
                    val color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                    Row(
                        modifier = Modifier.weight(1f).clip(RoundedCornerShape(13.dp))
                            .background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface)
                            .selectable(selected, role = Role.RadioButton, onClick = { onMode(mode) })
                            .testTag("appearance_mode_" + mode.name)
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (selected) Icon(
                            LumoIcons.Check,
                            contentDescription = null,
                            tint = color,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            stringResource(mode.labelRes),
                            style = MaterialTheme.typography.labelLarge,
                            color = color,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 3.dp),
                        )
                    }
                }
            }
        }
    }
}
