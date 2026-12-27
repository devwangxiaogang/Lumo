package com.yuguang.lumo.ui.translate

import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveable
import com.yuguang.lumo.data.PhotoLine
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.yuguang.lumo.R
import com.yuguang.lumo.ui.shortLanguageLabel
import com.yuguang.lumo.ui.components.ErrorCard
import com.yuguang.lumo.ui.components.glass
import com.yuguang.lumo.ui.theme.LumoIcons
import com.yuguang.lumo.ui.theme.LocalLumoPalette
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/**
 * 图片文字翻译：直拍/选图、发起、原位叠译与逐行对照双模式。
 */
@Composable
internal fun PhotoStage(
    state: TranslateUiState,
    message: String?,
    onPick: () -> Unit,
    onCapture: () -> Unit,
    onTranslate: () -> Unit,
    onCancel: () -> Unit,
    onClear: () -> Unit,
    onPickTarget: () -> Unit,
    onCopy: (String) -> Unit,
    onSpeak: (String) -> Unit,
    onReply: (PhotoLine, String) -> Unit,
    onStopAudio: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var selected by rememberSaveable(state.photoUri, state.photoLines) { mutableStateOf<Int?>(null) }
    val select: (PhotoLine) -> Unit = { line ->
        if (line.source.isNotBlank()) {
            onStopAudio()
            selected = state.photoLines.indexOfFirst { it === line }.takeIf { it >= 0 }
        } else if (line.target.isNotBlank()) onCopy(line.target)
    }
    selected?.let { state.photoLines.getOrNull(it) }?.let { line ->
        PhotoSelectionDialog(
            line = line,
            onCopy = { onCopy(line.target.ifBlank { line.source }); selected = null },
            onReply = { intent -> selected = null; onReply(line, intent) },
            onDismiss = { selected = null },
        )
    }
    var prefersOverlay by remember(state.photoUri) { mutableStateOf(true) }
    val hasCoordinates = state.photoLines.isNotEmpty() && state.photoLines.all { it.box != null }
    val overlayMode = prefersOverlay && hasCoordinates
    val working = state.photoPreparing || state.photoRunning
    Column(
        modifier = modifier
            .fillMaxSize()
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(onClick = onPickTarget) {
                Text(stringResource(R.string.photo_target_language, shortLanguageLabel(state.textTarget)))
            }
            if (state.photoUri != null || state.photoPreparing) {
                TextButton(onClick = onClear) { Text(stringResource(R.string.photo_remove)) }
            }
        }
        Text(
            stringResource(R.string.photo_send_notice),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onPick, modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.photo_album_pick))
            }
            OutlinedButton(onClick = onCapture, modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.photo_camera_shot))
            }
        }
        if (message != null) ErrorCard(message = message, modifier = Modifier.fillMaxWidth())
        if (state.photoLines.isEmpty()) {
            PhotoPickerCard(state.photoUri, state.photoPreparing, onPick = onPick, modifier = Modifier.weight(1f))
        }
        Button(
            onClick = if (working) onCancel else onTranslate,
            enabled = working || state.photoUri != null,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (working) {
                CircularProgressIndicator(
                    modifier = Modifier.padding(end = 8.dp).size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
            }
            Text(stringResource(when {
                working -> R.string.photo_cancel_work
                else -> R.string.photo_translate_online
            }))
        }
        // 模型名 / 回退提示合成一条玻璃小条：labelSmall 直接压背景在浅色下不达标
        if (state.photoModel.isNotBlank() || state.photoFallback) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .glass(shape = RoundedCornerShape(14.dp), level = 0.9f)
                    .border(1.dp, LocalLumoPalette.current.glassBorder, RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (state.photoModel.isNotBlank()) {
                    Text(
                        stringResource(R.string.photo_model, state.photoModel, state.photoElapsed),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (state.photoFallback) {
                    Text(
                        stringResource(R.string.photo_fallback),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
        if (state.photoLines.isNotEmpty() && !hasCoordinates) {
            Text(stringResource(R.string.photo_no_positions), style = MaterialTheme.typography.bodySmall)
        }
        if (hasCoordinates) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                com.yuguang.lumo.ui.components.GlassChip(
                    text = stringResource(R.string.photo_mode_overlay),
                    selected = overlayMode,
                    onClick = { prefersOverlay = true },
                )
                com.yuguang.lumo.ui.components.GlassChip(
                    text = stringResource(R.string.photo_mode_list),
                    selected = !overlayMode,
                    onClick = { prefersOverlay = false },
                )
            }
        }
        when {
            state.photoLines.isEmpty() -> {
                Text(
                    stringResource(when {
                        state.photoPreparing -> R.string.photo_preparing
                        state.photoRunning -> R.string.photo_running
                        state.photoUri != null -> R.string.photo_ready
                        else -> R.string.photo_hint
                    }),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            overlayMode && state.photoUri != null -> {
                PhotoOverlayStage(
                    uri = state.photoUri,
                    lines = state.photoLines,
                    onSelect = select,
                    onSpeak = onSpeak,
                    modifier = Modifier.weight(1f),
                )
            }

            else -> {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(state.photoLines, contentType = { "photo-line" }) { line ->
                        PhotoLineCard(
                            source = line.source,
                            target = line.target,
                            onSelect = { select(line) },
                            onCopy = onCopy,
                            onSpeak = onSpeak,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PhotoOverlayStage(
    uri: Uri,
    lines: List<com.yuguang.lumo.data.PhotoLine>,
    onSelect: (PhotoLine) -> Unit,
    onSpeak: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalLumoPalette.current
    val density = LocalDensity.current
    val shape = RoundedCornerShape(18.dp)
    var imageAspect by remember(uri) { mutableStateOf<Float?>(null) }
    var imageFailed by remember(uri) { mutableStateOf(false) }
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            stringResource(R.string.meeting_photo_hint),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .glass(shape = shape, level = 0.9f)
                .border(1.dp, palette.glassBorder, shape)
                .clip(shape),
        ) {
            val containerW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
            val containerH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
            AsyncImage(
                model = uri,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
                onError = { imageAspect = null; imageFailed = true },
                onSuccess = { success ->
                    imageFailed = false
                    val size = success.painter.intrinsicSize
                    if (size.width > 0f && size.height > 0f && size.width.isFinite() && size.height.isFinite()) {
                        imageAspect = size.width / size.height
                    }
                },
            )
            val aspect = imageAspect
            if (aspect == null) {
                Text(
                    stringResource(if (imageFailed) R.string.photo_preview_failed else R.string.photo_preparing),
                    modifier = Modifier.align(Alignment.Center).padding(12.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
                return@BoxWithConstraints
            }
            val fit = fitPhoto(containerW, containerH, aspect)
            val pillW = with(density) { 96.dp.toPx() }.coerceAtMost(fit.width)
            val pillH = with(density) { 48.dp.toPx() }.coerceAtMost(fit.height)
            lines.forEach { line ->
                val label = line.target.ifBlank { line.source }
                val box = line.box ?: return@forEach
                if (label.isBlank()) return@forEach
                val xF = fit.x(box.x).coerceIn(fit.left, (fit.left + fit.width - pillW).coerceAtLeast(fit.left))
                val yF = fit.y(box.y).coerceIn(fit.top, (fit.top + fit.height - pillH).coerceAtLeast(fit.top))
                val availW = (fit.left + fit.width - xF).coerceAtLeast(1f)
                val maxPillW = with(density) { availW.toDp() }
                Box(
                    modifier = Modifier
                        .absoluteOffset { IntOffset(xF.roundToInt(), yF.roundToInt()) }
                        .widthIn(max = maxPillW)
                        .glass(shape = RoundedCornerShape(10.dp), level = 0.92f)
                        .border(1.dp, palette.gold.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                        .combinedClickable(
                            onClick = { onSelect(line) },
                            onClickLabel = stringResource(R.string.meeting_photo_choose),
                            onLongClick = { onSpeak(label) },
                        )
                        .padding(start = 8.dp, end = 4.dp, top = 3.dp, bottom = 3.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onSpeak(label) }
                                .padding(4.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                LumoIcons.Speaker,
                                contentDescription = stringResource(R.string.photo_read),
                                modifier = Modifier.size(14.dp),
                                tint = palette.gold,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PhotoPickerCard(
    uri: Uri?,
    preparing: Boolean,
    onPick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalLumoPalette.current
    val shape = RoundedCornerShape(18.dp)
    var failed by remember(uri) { mutableStateOf(false) }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .glass(shape = shape, level = 0.9f)
            .border(1.dp, palette.glassBorder, shape)
            .clip(shape)
            .clickable(onClick = onPick),
        contentAlignment = Alignment.Center,
    ) {
        when {
            preparing -> CircularProgressIndicator()
            uri == null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    LumoIcons.Picture, contentDescription = null,
                    modifier = Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.photo_pick), style = MaterialTheme.typography.bodyLarge)
            }
            else -> {
                AsyncImage(
                    model = uri,
                    contentDescription = stringResource(R.string.photo_preview_description),
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                    onError = { failed = true },
                    onSuccess = { failed = false },
                )
                if (failed) Text(stringResource(R.string.photo_preview_failed))
            }
        }
    }
}

@Composable
private fun PhotoLineCard(
    source: String,
    target: String,
    onSelect: () -> Unit,
    onCopy: (String) -> Unit,
    onSpeak: (String) -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(shape = shape, level = 0.9f)
            .border(1.dp, LocalLumoPalette.current.glassBorder, shape)
            .clip(shape)
            .clickable(enabled = source.isNotBlank(), onClick = onSelect)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        if (source.isNotBlank()) {
            Text(
                source,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
        }
        Text(
            target,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
        )
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (source.isNotBlank()) {
                androidx.compose.material3.TextButton(onClick = onSelect) {
                    Text(stringResource(R.string.meeting_photo_choose))
                }
                Spacer(Modifier.weight(1f))
            }
            if (target.isNotBlank()) {
                IconButton(onClick = { onCopy(target) }, modifier = Modifier.size(30.dp)) {
                    Icon(
                        LumoIcons.Copy,
                        contentDescription = stringResource(R.string.photo_copy),
                        modifier = Modifier.size(15.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { onSpeak(target) }, modifier = Modifier.size(30.dp)) {
                    Icon(
                        LumoIcons.Speaker,
                        contentDescription = stringResource(R.string.photo_read),
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
