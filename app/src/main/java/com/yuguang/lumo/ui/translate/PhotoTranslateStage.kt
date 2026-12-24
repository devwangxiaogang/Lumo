package com.yuguang.lumo.ui.translate

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.yuguang.lumo.ui.components.ErrorCard
import com.yuguang.lumo.ui.components.GlassCard
import com.yuguang.lumo.ui.components.glass
import com.yuguang.lumo.ui.theme.LumoIcons
import com.yuguang.lumo.ui.theme.LocalLumoPalette
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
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
    onCopy: (String) -> Unit,
    onSpeak: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var overlayMode by remember(state.photoUri) { mutableStateOf(true) }
    Column(
        modifier = modifier
            .fillMaxSize()
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (state.photoUri == null || state.photoLines.isEmpty() || !overlayMode) {
            PhotoPickerCard(state.photoUri, onPick = onPick, onCapture = onCapture)
        }
        // 提示与错误都收进卡片，不再以裸字铺在画心上
        if (message != null) {
            ErrorCard(message = message, modifier = Modifier.fillMaxWidth())
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onCapture,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Icon(LumoIcons.Camera, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    stringResource(R.string.photo_camera_shot),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Button(
                onClick = onTranslate,
                enabled = state.photoUri != null && !state.photoRunning,
                modifier = Modifier.weight(1.2f),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            ) {
                if (state.photoRunning) {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(end = 8.dp).size(18.dp),
                        strokeWidth = 2.dp,
                    )
                }
                Text(
                    stringResource(
                        if (state.photoRunning) R.string.photo_running else R.string.photo_run,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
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
        if (state.photoLines.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                com.yuguang.lumo.ui.components.GlassChip(
                    text = stringResource(R.string.photo_mode_overlay),
                    selected = overlayMode,
                    onClick = { overlayMode = true },
                )
                com.yuguang.lumo.ui.components.GlassChip(
                    text = stringResource(R.string.photo_mode_list),
                    selected = !overlayMode,
                    onClick = { overlayMode = false },
                )
            }
        }
        when {
            state.photoLines.isEmpty() -> {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    level = 0.9f,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    Text(
                        stringResource(R.string.photo_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        stringResource(R.string.photo_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            overlayMode && state.photoUri != null -> {
                PhotoOverlayStage(
                    uri = state.photoUri,
                    lines = state.photoLines,
                    onCopy = onCopy,
                    onSpeak = onSpeak,
                    modifier = Modifier.weight(1f),
                )
            }

            else -> {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(state.photoLines) { line ->
                        PhotoLineCard(
                            source = line.source,
                            target = line.target,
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
    onCopy: (String) -> Unit,
    onSpeak: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalLumoPalette.current
    val density = LocalDensity.current
    val shape = RoundedCornerShape(18.dp)
    var imageAspect by remember(uri) { mutableStateOf<Float?>(null) }
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            stringResource(R.string.photo_overlay_tap_hint),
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
                onSuccess = { success ->
                    val size = success.painter.intrinsicSize
                    if (size.width > 0f && size.height > 0f && size.width.isFinite() && size.height.isFinite()) {
                        imageAspect = size.width / size.height
                    }
                },
            )
            // 计算 ContentScale.Fit 下图片的真实渲染矩形，避免译文贴纸漂移到留白区域
            val aspect = imageAspect
            val imgW: Float
            val imgH: Float
            val imgLeft: Float
            val imgTop: Float
            if (aspect != null && aspect > 0f) {
                val containerAspect = containerW / containerH
                if (aspect > containerAspect) {
                    imgW = containerW
                    imgH = containerW / aspect
                    imgLeft = 0f
                    imgTop = (containerH - imgH) / 2f
                } else {
                    imgH = containerH
                    imgW = containerH * aspect
                    imgLeft = (containerW - imgW) / 2f
                    imgTop = 0f
                }
            } else {
                imgW = containerW
                imgH = containerH
                imgLeft = 0f
                imgTop = 0f
            }
            val edgePadPx = with(density) { 4.dp.toPx() }
            val minPillWPx = with(density) { 96.dp.toPx() }.coerceAtMost(containerW)
            val minPillHPx = with(density) { 44.dp.toPx() }.coerceAtMost(containerH)
            val total = lines.size.coerceAtLeast(1)
            lines.forEachIndexed { idx, line ->
                val label = line.target.ifBlank { line.source }
                if (label.isBlank()) return@forEachIndexed
                val box = line.box
                val normX = (box?.x ?: 0.04f).coerceIn(0f, 1f)
                val normY = (box?.y ?: (0.06f + (idx.toFloat() / total) * 0.84f)).coerceIn(0f, 1f)
                val maxX = (containerW - minPillWPx - edgePadPx).coerceAtLeast(edgePadPx)
                val maxY = (containerH - minPillHPx - edgePadPx).coerceAtLeast(edgePadPx)
                val xF = (imgLeft + normX * imgW).coerceIn(edgePadPx, maxX)
                val yF = (imgTop + normY * imgH).coerceIn(edgePadPx, maxY)
                val availW = (containerW - xF - edgePadPx).coerceAtLeast(minPillWPx).coerceAtMost(containerW * 0.86f)
                val maxPillW = with(density) { availW.toDp() }
                Box(
                    modifier = Modifier
                        .offset { IntOffset(xF.roundToInt(), yF.roundToInt()) }
                        .widthIn(max = maxPillW)
                        .glass(shape = RoundedCornerShape(10.dp), level = 0.92f)
                        .border(1.dp, palette.gold.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                        .combinedClickable(
                            onClick = { onCopy(label) },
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
    onPick: () -> Unit,
    onCapture: () -> Unit,
) {
    val palette = LocalLumoPalette.current
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 260.dp)
            .glass(shape = shape, level = 0.9f)
            .border(1.dp, palette.glassBorder, shape)
            .clip(shape)
            .clickable(onClick = onPick),
    ) {
        if (uri == null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(160.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    LumoIcons.Picture,
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.photo_pick), style = MaterialTheme.typography.bodyLarge)
            }
        } else {
            Box {
                AsyncImage(
                    model = uri,
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp),
                    contentScale = ContentScale.Fit,
                )
                val overlayBtnColors = ButtonDefaults.outlinedButtonColors(
                    containerColor = palette.paperGlass.copy(alpha = 0.90f),
                )
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OutlinedButton(
                        onClick = onCapture,
                        colors = overlayBtnColors,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(
                            stringResource(R.string.photo_camera_shot),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    OutlinedButton(
                        onClick = onPick,
                        colors = overlayBtnColors,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(
                            stringResource(R.string.photo_retake),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PhotoLineCard(
    source: String,
    target: String,
    onCopy: (String) -> Unit,
    onSpeak: (String) -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(shape = shape, level = 0.9f)
            .border(1.dp, LocalLumoPalette.current.glassBorder, shape)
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
        if (target.isNotBlank()) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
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
