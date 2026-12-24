package com.yuguang.lumo.ui.mindmap

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yuguang.lumo.R
import com.yuguang.lumo.domain.mindmap.MemoryHub
import com.yuguang.lumo.domain.mindmap.MemoryStar
import com.yuguang.lumo.ui.components.EmptyState
import com.yuguang.lumo.ui.components.GlassChip
import com.yuguang.lumo.ui.components.GlassTopBar
import com.yuguang.lumo.ui.components.GlassTone
import com.yuguang.lumo.ui.components.glass
import com.yuguang.lumo.ui.theme.LocalLumoPalette
import com.yuguang.lumo.ui.theme.LocalSkin
import com.yuguang.lumo.ui.theme.LumoIcons
import com.yuguang.lumo.ui.theme.Skin
import kotlin.math.hypot

@Composable
fun MemoryMapScreen(
    onBack: () -> Unit,
    onOpenChat: (Long) -> Unit = {},
    onOpenMindMap: (Long) -> Unit = {},
    onOpenMemorySettings: () -> Unit = {},
    viewModel: MemoryMapViewModel = hiltViewModel(),
) {
    val map by viewModel.starMap.collectAsStateWithLifecycle()
    val skin = LocalSkin.current
    val arcane = skin == Skin.Arcane
    val palette = LocalLumoPalette.current
    val scheme = MaterialTheme.colorScheme
    val textMeasurer = rememberTextMeasurer()

    var panOffset by remember { mutableStateOf(Offset.Zero) }
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var selectedStarId by remember { mutableStateOf<Long?>(null) }
    var selectedHubId by remember { mutableStateOf<Long?>(null) }

    val coreLabel = stringResource(if (arcane) R.string.memory_map_center_arcane else R.string.memory_map_center_lumos)

    val selectedStar: MemoryStar? = selectedStarId?.let { id -> map.stars.firstOrNull { it.memoryId == id } }
    val selectedHub: MemoryHub? = selectedHubId?.let { id -> map.hubs.firstOrNull { it.conversationId == id } }

    Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            GlassTopBar(
                title = stringResource(R.string.memory_map_title),
                onBack = onBack,
            )
        },
    ) { padding ->
        if (map.stars.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                EmptyState(
                    icon = LumoIcons.Sparkles,
                    title = stringResource(R.string.memory_map_empty_title),
                    body = stringResource(R.string.memory_map_empty_body),
                    actions = {
                        Button(onClick = onOpenMemorySettings) {
                            Text(stringResource(R.string.memory_map_go_memory))
                        }
                    },
                )
            }
            return@Scaffold
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            val density = LocalDensity.current
            val wPx = with(density) { maxWidth.toPx() }
            val hPx = with(density) { maxHeight.toPx() }
            val unit = with(density) { 104.dp.toPx() }
            val center = Offset(wPx * 0.5f, hPx * 0.46f)
            val currentMap by rememberUpdatedState(map)
            val currentCenter by rememberUpdatedState(center)
            val currentUnit by rememberUpdatedState(unit)
            val currentPanOffset by rememberUpdatedState(panOffset)
            val currentZoomScale by rememberUpdatedState(zoomScale)

            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures { tap ->
                            val c = currentCenter
                            val pOff = currentPanOffset
                            val z = currentZoomScale
                            val u = currentUnit
                            val m = currentMap
                            val starHit = m.stars.firstOrNull { star ->
                                val p = c + pOff + Offset(star.x * u * z, star.y * u * z)
                                hypot(tap.x - p.x, tap.y - p.y) <= 28.dp.toPx()
                            }
                            if (starHit != null) {
                                selectedStarId = starHit.memoryId
                                selectedHubId = null
                                return@detectTapGestures
                            }
                            val hubHit = m.hubs.firstOrNull { hub ->
                                val p = c + pOff + Offset(hub.x * u * z, hub.y * u * z)
                                hypot(tap.x - p.x, tap.y - p.y) <= 30.dp.toPx()
                            }
                            if (hubHit != null) {
                                selectedHubId = hubHit.conversationId
                                selectedStarId = null
                            } else {
                                selectedStarId = null
                                selectedHubId = null
                            }
                        }
                    }
                    .pointerInput(Unit) {
                        detectTransformGestures { centroid, pan, zoom, _ ->
                            val c = currentCenter
                            val next = (currentZoomScale * zoom).coerceIn(0.45f, 2.5f)
                            val ratio = next / currentZoomScale
                            val origin = c + currentPanOffset
                            val updatedOrigin = centroid + (origin - centroid) * ratio + pan
                            panOffset = updatedOrigin - c
                            zoomScale = next
                        }
                    },
            ) {
                val core = center + panOffset
                val accent = if (arcane) palette.gold else palette.cinnabar
                val labelPillColor = palette.paperGlass.copy(alpha = 0.84f)
                val pillPadH = 5.dp.toPx()
                val pillPadV = 2.dp.toPx()
                val pillCorner = CornerRadius(6.dp.toPx(), 6.dp.toPx())

                // 背景同心星轨
                for (ring in 1..3) {
                    drawCircle(
                        color = (if (arcane) palette.gold else scheme.outline).copy(alpha = if (arcane) 0.12f else 0.25f),
                        radius = unit * (0.8f * ring) * zoomScale,
                        center = core,
                        style = Stroke(width = 1.dp.toPx()),
                    )
                }

                // 连线
                map.links.forEach { link ->
                    val p1 = core + Offset(link.fromX * unit * zoomScale, link.fromY * unit * zoomScale)
                    val p2 = core + Offset(link.toX * unit * zoomScale, link.toY * unit * zoomScale)
                    val col = when {
                        link.isHubLink -> accent.copy(alpha = if (link.enabled) 0.55f else 0.22f)
                        link.enabled -> (if (arcane) palette.spark else scheme.primary).copy(alpha = 0.55f)
                        else -> scheme.outline.copy(alpha = 0.25f)
                    }
                    drawLine(
                        color = col,
                        start = p1,
                        end = p2,
                        strokeWidth = (if (link.isHubLink) 2f else 1.3f).dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }

                // 中心核心
                drawCircle(color = accent.copy(alpha = 0.18f), radius = 38.dp.toPx() * zoomScale, center = core)
                drawCircle(color = if (arcane) Color(0xFF1A223B) else palette.cinnabar, radius = 28.dp.toPx() * zoomScale, center = core)
                drawCircle(
                    color = accent,
                    radius = 28.dp.toPx() * zoomScale,
                    center = core,
                    style = Stroke(width = 1.6.dp.toPx()),
                )
                val coreMeasured = textMeasurer.measure(
                    text = coreLabel,
                    style = TextStyle(
                        fontSize = (11f * zoomScale).coerceIn(8f, 15f).sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (arcane) palette.gold else palette.sealInk,
                    ),
                    maxLines = 1,
                )
                drawText(
                    coreMeasured,
                    topLeft = Offset(core.x - coreMeasured.size.width * 0.5f, core.y - coreMeasured.size.height * 0.5f),
                )

                // 会话星团
                map.hubs.forEach { hub ->
                    val p = core + Offset(hub.x * unit * zoomScale, hub.y * unit * zoomScale)
                    val sel = selectedHubId == hub.conversationId
                    drawCircle(
                        color = (if (arcane) Color(0xFF1F2A4A) else palette.paperGlass).copy(alpha = 0.92f),
                        radius = 18.dp.toPx() * zoomScale,
                        center = p,
                    )
                    drawCircle(
                        color = if (sel) accent else scheme.primary,
                        radius = 18.dp.toPx() * zoomScale,
                        center = p,
                        style = Stroke(width = if (sel) 2.4.dp.toPx() else 1.4.dp.toPx()),
                    )
                    if (zoomScale >= 0.6f) {
                        val label = textMeasurer.measure(
                            text = hub.title.take(10),
                            style = TextStyle(
                                fontSize = (10f * zoomScale).coerceIn(7.5f, 13f).sp,
                                fontWeight = FontWeight.Medium,
                                color = scheme.onSurface,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            constraints = Constraints(maxWidth = 100.dp.toPx().toInt()),
                        )
                        val tx = p.x - label.size.width * 0.5f
                        val ty = p.y + 21.dp.toPx() * zoomScale
                        drawRoundRect(
                            color = labelPillColor,
                            topLeft = Offset(tx - pillPadH, ty - pillPadV),
                            size = Size(label.size.width + pillPadH * 2f, label.size.height + pillPadV * 2f),
                            cornerRadius = pillCorner,
                        )
                        drawText(label, topLeft = Offset(tx, ty))
                    }
                }

                // 记忆星点
                map.stars.forEach { star ->
                    val p = core + Offset(star.x * unit * zoomScale, star.y * unit * zoomScale)
                    val sel = selectedStarId == star.memoryId
                    val starR = (if (sel) 12f else 9f).dp.toPx() * zoomScale
                    if (star.enabled) {
                        drawCircle(color = accent.copy(alpha = 0.25f), radius = starR * 1.7f, center = p)
                        drawCircle(color = accent, radius = starR, center = p)
                    } else {
                        drawCircle(
                            color = scheme.onSurfaceVariant.copy(alpha = 0.5f),
                            radius = starR,
                            center = p,
                            style = Stroke(width = 1.6.dp.toPx()),
                        )
                    }
                    if (zoomScale >= 0.72f) {
                        val text = textMeasurer.measure(
                            text = star.content.take(10),
                            style = TextStyle(
                                fontSize = (9.5f * zoomScale).coerceIn(7.5f, 12f).sp,
                                color = scheme.onSurface,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            constraints = Constraints(maxWidth = 96.dp.toPx().toInt()),
                        )
                        val tx = p.x - text.size.width * 0.5f
                        val ty = p.y + starR + 4.dp.toPx()
                        drawRoundRect(
                            color = labelPillColor,
                            topLeft = Offset(tx - pillPadH, ty - pillPadV),
                            size = Size(text.size.width + pillPadH * 2f, text.size.height + pillPadV * 2f),
                            cornerRadius = pillCorner,
                        )
                        drawText(text, topLeft = Offset(tx, ty))
                    }
                }
            }

            // 底部星点检视卡片
            if (selectedStar != null) {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                        .glass(shape = RoundedCornerShape(22.dp), tone = GlassTone.Paper, level = 0.96f)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = selectedStar.content,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.memory_map_enable),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        Switch(
                            checked = selectedStar.enabled,
                            onCheckedChange = { viewModel.setMemoryEnabled(selectedStar.memoryId, it) },
                        )
                    }
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (selectedStar.sourceConversationId > 0L) {
                            GlassChip(
                                text = stringResource(R.string.memory_map_open_chat),
                                selected = false,
                                onClick = { onOpenChat(selectedStar.sourceConversationId) },
                            )
                        }
                        TextButton(
                            onClick = {
                                viewModel.deleteMemory(selectedStar.memoryId)
                                selectedStarId = null
                            },
                        ) { Text(stringResource(R.string.delete)) }
                    }
                }
            } else if (selectedHub != null) {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                        .glass(shape = RoundedCornerShape(22.dp), tone = GlassTone.Paper, level = 0.96f)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = selectedHub.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(R.string.memory_map_hub_count, selectedHub.memoryCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (selectedHub.conversationId > 0L) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GlassChip(
                                text = stringResource(R.string.memory_map_open_chat),
                                selected = false,
                                onClick = { onOpenChat(selectedHub.conversationId) },
                            )
                            GlassChip(
                                text = stringResource(R.string.memory_map_open_tree),
                                selected = true,
                                leadingIcon = LumoIcons.MindMap,
                                onClick = { onOpenMindMap(selectedHub.conversationId) },
                            )
                        }
                    } else {
                        Spacer(Modifier)
                    }
                }
            }
        }
    }
}
