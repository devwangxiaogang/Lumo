package com.yuguang.lumo.ui.mindmap

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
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
import com.yuguang.lumo.domain.mindmap.MergeMode
import com.yuguang.lumo.domain.mindmap.MindMapLayoutResult
import com.yuguang.lumo.domain.mindmap.MindMapNode
import com.yuguang.lumo.domain.model.Role
import com.yuguang.lumo.ui.components.EmptyState
import com.yuguang.lumo.ui.components.GlassChip
import com.yuguang.lumo.ui.components.GlassTopBar
import com.yuguang.lumo.ui.components.GlassTone
import com.yuguang.lumo.ui.components.glass
import com.yuguang.lumo.ui.theme.LocalLumoPalette
import com.yuguang.lumo.ui.theme.LocalSkin
import com.yuguang.lumo.ui.theme.LumoIcons
import com.yuguang.lumo.ui.theme.Skin
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

private const val UNIT_X_DP = 166f
private const val UNIT_Y_DP = 112f
private const val NODE_W_DP = 138f
private const val NODE_H_DP = 64f

@Composable
fun MindMapScreen(
    onBack: () -> Unit,
    onOpenArtifactLive: () -> Unit = {},
    viewModel: MindMapViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val actionError by viewModel.actionError.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val skin = LocalSkin.current
    val arcane = skin == Skin.Arcane
    val palette = LocalLumoPalette.current
    val layout = state.layout

    var selectedNodeId by remember { mutableStateOf<Long?>(null) }
    var mergeMode by remember { mutableStateOf(false) }
    var mergeBranchA by remember { mutableStateOf<Long?>(null) }
    var mergeBranchB by remember { mutableStateOf<Long?>(null) }
    var showMergeDialog by remember { mutableStateOf(false) }
    var showNodeList by remember { mutableStateOf(false) }
    var forkTarget by remember { mutableStateOf<MindMapNode?>(null) }

    var panOffset by remember { mutableStateOf(Offset.Zero) }
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var centeredOnce by remember { mutableStateOf(false) }
    var invalidMergeSignal by remember { mutableStateOf(0) }

    val sameBranchMsg = stringResource(R.string.mindmap_merge_same_branch)

    LaunchedEffect(invalidMergeSignal) {
        if (invalidMergeSignal > 0) snackbar.showSnackbar(sameBranchMsg)
    }
    LaunchedEffect(Unit) {
        viewModel.errors.collect { snackbar.showSnackbar(it) }
    }
    LaunchedEffect(Unit) {
        viewModel.nav.collect { event ->
            when (event) {
                MindMapNav.BackToChat -> {
                    forkTarget = null
                    showMergeDialog = false
                    mergeMode = false
                    mergeBranchA = null
                    mergeBranchB = null
                    onBack()
                }
                MindMapNav.ArtifactLive -> onOpenArtifactLive()
            }
        }
    }

    val nodesById = remember(layout.nodes) { layout.nodes.associateBy { it.message.id } }
    val selectedNode = selectedNodeId?.let { nodesById[it] }
    val canMergeTwo = mergeBranchA != null && mergeBranchB != null

    fun selectNode(tappedId: Long) {
        if (state.submitting) return
        if (mergeMode) {
            when {
                mergeBranchA == null -> mergeBranchA = tappedId
                mergeBranchA == tappedId -> {
                    mergeBranchA = null
                    mergeBranchB = null
                }
                mergeBranchB == tappedId -> mergeBranchB = null
                else -> {
                    if (viewModel.canMerge(mergeBranchA!!, tappedId)) {
                        mergeBranchB = tappedId
                    } else {
                        mergeBranchB = null
                        invalidMergeSignal++
                    }
                }
            }
        } else {
            selectedNodeId = if (selectedNodeId == tappedId) null else tappedId
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            GlassTopBar(
                title = stringResource(if (arcane) R.string.mindmap_title_arcane else R.string.mindmap_title),
                onBack = onBack,
                actions = {
                    if (layout.nodes.isNotEmpty()) TextButton(onClick = { showNodeList = true }, enabled = !state.submitting) {
                        Text(stringResource(R.string.workflow_mindmap_nodes))
                    }
                },
            )
        },
    ) { padding ->
        if (layout.nodes.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                if (!state.loaded) CircularProgressIndicator()
                else EmptyState(
                    icon = LumoIcons.MindMap,
                    title = stringResource(if (state.conversation == null) R.string.conversation_missing else R.string.mindmap_empty_title),
                    body = if (state.conversation == null) null else stringResource(R.string.mindmap_empty_body),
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
            val canvasW = with(density) { maxWidth.toPx() }
            val canvasH = with(density) { maxHeight.toPx() }
            val topReserve = with(density) { 104.dp.toPx() }
            val unitX = with(density) { UNIT_X_DP.dp.toPx() }
            val unitY = with(density) { UNIT_Y_DP.dp.toPx() }
            val nodeW = with(density) { NODE_W_DP.dp.toPx() }
            val nodeH = with(density) { NODE_H_DP.dp.toPx() }

            fun centerOnNode(node: MindMapNode, targetScale: Float = 1f) {
                zoomScale = targetScale.coerceIn(0.35f, 2.6f)
                panOffset = Offset(
                    x = canvasW * 0.5f - node.x * unitX * zoomScale,
                    y = canvasH * 0.44f - node.y * unitY * zoomScale,
                )
            }

            fun fitAll() {
                val usableH = (canvasH - topReserve).coerceAtLeast(nodeH * 2f)
                val spanX = max(1f, layout.bounds.maxX - layout.bounds.minX) * unitX + nodeW * 1.6f
                val spanY = max(1f, layout.bounds.maxY - layout.bounds.minY) * unitY + nodeH * 2.4f
                val fit = min(canvasW / spanX, usableH / spanY).coerceIn(0.35f, 1.35f)
                val midX = (layout.bounds.minX + layout.bounds.maxX) * 0.5f * unitX
                val midY = (layout.bounds.minY + layout.bounds.maxY) * 0.5f * unitY
                zoomScale = fit
                panOffset = Offset(
                    x = canvasW * 0.5f - midX * fit,
                    y = topReserve + usableH * 0.48f - midY * fit,
                )
            }

                LaunchedEffect(layout.activeLeafId, canvasW, canvasH) {
                    if (!centeredOnce && canvasW > 0f && canvasH > 0f) {
                        val activeNode = nodesById[layout.activeLeafId] ?: layout.nodes.lastOrNull()
                        if (activeNode != null) {
                            centerOnNode(activeNode, targetScale = 0.96f)
                            centeredOnce = true
                        }
                    }
                }

                // 2D 交互画布
                MindMapCanvas(
                    layout = layout,
                    nodesById = nodesById,
                    panOffset = panOffset,
                    zoomScale = zoomScale,
                    unitX = unitX,
                    unitY = unitY,
                    nodeW = nodeW,
                    nodeH = nodeH,
                    selectedNodeId = selectedNodeId,
                    mergeBranchA = mergeBranchA,
                    mergeBranchB = mergeBranchB,
                    arcane = arcane,
                    onTransform = { centroid, pan, zoom ->
                        val nextScale = (zoomScale * zoom).coerceIn(0.35f, 2.6f)
                        val ratio = nextScale / zoomScale
                        panOffset = centroid + (panOffset - centroid) * ratio + pan
                        zoomScale = nextScale
                    },
                    onTapNode = { selectNode(it) },
                    onTapEmpty = {
                        if (!mergeMode) selectedNodeId = null
                    },
                    modifier = Modifier.fillMaxSize(),
                )

                // 顶部统计与工具栏
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(
                                R.string.mindmap_stats,
                                layout.nodes.size,
                                layout.branchCount,
                                layout.artifactNodeCount,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .glass(shape = RoundedCornerShape(percent = 50), tone = GlassTone.Paper, level = 0.85f)
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        GlassChip(
                            text = stringResource(R.string.mindmap_fit_all),
                            selected = false,
                            onClick = { fitAll() },
                        )
                        GlassChip(
                            text = stringResource(R.string.mindmap_center_active),
                            selected = false,
                            onClick = {
                                (nodesById[layout.activeLeafId] ?: layout.nodes.lastOrNull())
                                    ?.let { centerOnNode(it, 1f) }
                            },
                        )
                        if (layout.branchCount >= 2) {
                            GlassChip(
                                text = stringResource(
                                    if (mergeMode) R.string.mindmap_merge_exit else R.string.mindmap_merge_mode,
                                ),
                                selected = mergeMode,
                                leadingIcon = LumoIcons.Merge,
                                onClick = {
                                    mergeMode = !mergeMode
                                    if (!mergeMode) {
                                        mergeBranchA = null
                                        mergeBranchB = null
                                    } else {
                                        selectedNodeId = null
                                    }
                                },
                            )
                        }
                    }
                    if (mergeMode) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .glass(shape = RoundedCornerShape(16.dp), tone = GlassTone.Cinnabar, level = 0.9f)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(
                                    when {
                                        mergeBranchA == null -> R.string.mindmap_merge_hint_a
                                        mergeBranchB == null -> R.string.mindmap_merge_hint_b
                                        else -> R.string.mindmap_merge_ready
                                    },
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            if (canMergeTwo) {
                                Spacer(Modifier.width(8.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(percent = 50))
                                        .background(palette.cinnabar)
                                        .clickable(enabled = !state.submitting && !state.generating) {
                                    viewModel.clearActionError()
                                    showMergeDialog = true
                                }
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.mindmap_merge_open_sheet),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = palette.sealInk,
                                    )
                                }
                            }
                        }
                    }
                }

                // 底部节点检视卡片
                if (!mergeMode && selectedNode != null) {
                    NodeInspectorCard(
                        node = selectedNode,
                        canSetMerge = layout.branchCount >= 2,
                        actionsEnabled = !state.submitting && !state.generating,
                        previewEnabled = !state.submitting,
                        onSwitch = { viewModel.switchTo(selectedNode.message.id) },
                        onFork = { viewModel.clearActionError(); forkTarget = selectedNode },
                        onRunArtifact = if (selectedNode.artifactCount > 0) {
                            { viewModel.openNodeArtifact(selectedNode) }
                        } else {
                            null
                        },
                        onPickMerge = {
                            mergeMode = true
                            mergeBranchA = selectedNode.message.id
                            mergeBranchB = null
                            selectedNodeId = null
                        },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    )
                }
            }
        }

    forkTarget?.let { target ->
        ForkNodeDialog(
            catalog = state.catalog,
            currentModel = state.conversation?.model.orEmpty(),
            submitting = state.submitting,
            error = actionError,
            onConfirm = { prompt, model -> viewModel.forkFrom(target.message.id, prompt, model) },
            onDismiss = { if (!state.submitting) forkTarget = null },
        )
    }

    if (showMergeDialog && mergeBranchA != null && mergeBranchB != null) {
        val nodeA = nodesById[mergeBranchA]
        val nodeB = nodesById[mergeBranchB]
        val hasArtifacts = viewModel.branchHasArtifacts(mergeBranchA!!) ||
            viewModel.branchHasArtifacts(mergeBranchB!!)
        MergeBranchesDialog(
            snippetA = nodeA?.snippet.orEmpty(),
            snippetB = nodeB?.snippet.orEmpty(),
            hasArtifacts = hasArtifacts,
            submitting = state.submitting,
            error = actionError,
            onConfirm = { mode, instruction ->
                val a = mergeBranchA!!
                val b = mergeBranchB!!
                viewModel.merge(a, b, mode, instruction)
            },
            onDismiss = { if (!state.submitting) showMergeDialog = false },
        )
    }
    if (showNodeList) {
        AlertDialog(
            onDismissRequest = { showNodeList = false },
            title = { Text(stringResource(R.string.workflow_mindmap_nodes)) },
            text = {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                    items(layout.nodes, key = { it.message.id }, contentType = { "node" }) { node ->
                        val role = stringResource(when (node.message.role) {
                            Role.USER -> R.string.mindmap_role_user
                            Role.ASSISTANT -> R.string.mindmap_role_assistant
                            else -> R.string.mindmap_role_other
                        })
                        val snippet = node.snippet.ifBlank { stringResource(R.string.mindmap_node_empty) }
                        val badge = if (node.onActivePath) " · " + stringResource(R.string.mindmap_active_badge) else ""
                        Column(Modifier.fillMaxWidth().clickable {
                            selectNode(node.message.id)
                            showNodeList = false
                        }.padding(vertical = 10.dp)) {
                            Text(role + badge, style = MaterialTheme.typography.labelSmall)
                            Text(snippet, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showNodeList = false }) { Text(stringResource(R.string.close)) } },
        )
    }

}

@Composable
private fun MindMapCanvas(
    layout: MindMapLayoutResult,
    nodesById: Map<Long, MindMapNode>,
    panOffset: Offset,
    zoomScale: Float,
    unitX: Float,
    unitY: Float,
    nodeW: Float,
    nodeH: Float,
    selectedNodeId: Long?,
    mergeBranchA: Long?,
    mergeBranchB: Long?,
    arcane: Boolean,
    onTransform: (centroid: Offset, pan: Offset, zoom: Float) -> Unit,
    onTapNode: (Long) -> Unit,
    onTapEmpty: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalLumoPalette.current
    val scheme = MaterialTheme.colorScheme
    val textMeasurer = rememberTextMeasurer()

    val roleUserText = stringResource(R.string.mindmap_role_user)
    val roleAssistantText = stringResource(R.string.mindmap_role_assistant)
    val roleOtherText = stringResource(R.string.mindmap_role_other)
    val emptyNodeText = stringResource(R.string.mindmap_node_empty)

    val labelStyle = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        color = scheme.onSurface,
    )
    val badgeStyle = TextStyle(
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        color = if (arcane) palette.gold else palette.sealInk,
    )
    val roleStyle = TextStyle(
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        color = scheme.onSurfaceVariant,
    )

    val currentLayout by rememberUpdatedState(layout)
    val currentPanOffset by rememberUpdatedState(panOffset)
    val currentZoomScale by rememberUpdatedState(zoomScale)
    val currentUnitX by rememberUpdatedState(unitX)
    val currentUnitY by rememberUpdatedState(unitY)
    val currentNodeW by rememberUpdatedState(nodeW)
    val currentNodeH by rememberUpdatedState(nodeH)
    val currentOnTapNode by rememberUpdatedState(onTapNode)
    val currentOnTapEmpty by rememberUpdatedState(onTapEmpty)
    val currentOnTransform by rememberUpdatedState(onTransform)

    Canvas(
        modifier = modifier
            .pointerInput(Unit) {
                detectTapGestures { tap ->
                    val pOff = currentPanOffset
                    val z = currentZoomScale
                    val ux = currentUnitX
                    val uy = currentUnitY
                    val nw = currentNodeW
                    val nh = currentNodeH
                    val hit = currentLayout.nodes.lastOrNull { node ->
                        val cx = pOff.x + node.x * ux * z
                        val cy = pOff.y + node.y * uy * z
                        val hw = nw * 0.5f * z
                        val hh = nh * 0.5f * z
                        tap.x in (cx - hw)..(cx + hw) && tap.y in (cy - hh)..(cy + hh)
                    }
                    if (hit != null) currentOnTapNode(hit.message.id) else currentOnTapEmpty()
                }
            }
            .pointerInput(Unit) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    currentOnTransform(centroid, pan, zoom)
                }
            },
    ) {
        // 弧光皮肤背景：淡色星环装饰
        if (arcane) {
            val center = Offset(size.width * 0.5f, size.height * 0.45f)
            val baseR = min(size.width, size.height) * 0.24f
            for (i in 1..4) {
                drawCircle(
                    color = palette.gold.copy(alpha = 0.08f),
                    radius = baseR * i,
                    center = center,
                    style = Stroke(width = 1.dp.toPx()),
                )
            }
        }

        // 连线（水墨枝干 / 魔导星轨）
        layout.edges.forEach { edge ->
            val from = nodesById[edge.fromId] ?: return@forEach
            val to = nodesById[edge.toId] ?: return@forEach
            val sx = panOffset.x + from.x * unitX * zoomScale
            val sy = panOffset.y + (from.y * unitY + nodeH * 0.5f) * zoomScale
            val tx = panOffset.x + to.x * unitX * zoomScale
            val ty = panOffset.y + (to.y * unitY - nodeH * 0.5f) * zoomScale
            val midY = (sy + ty) * 0.5f
            val path = Path().apply {
                moveTo(sx, sy)
                cubicTo(sx, midY, tx, midY, tx, ty)
            }
            if (edge.onActivePath) {
                val activeColor = if (arcane) palette.gold else palette.cinnabar
                drawPath(
                    path = path,
                    color = activeColor.copy(alpha = 0.24f),
                    style = Stroke(width = (6f * zoomScale).coerceIn(3f, 9f), cap = StrokeCap.Round),
                )
                drawPath(
                    path = path,
                    color = activeColor,
                    style = Stroke(width = (2.4f * zoomScale).coerceIn(1.5f, 3.8f), cap = StrokeCap.Round),
                )
            } else {
                val idleColor = if (arcane) scheme.primary.copy(alpha = 0.45f) else scheme.outline.copy(alpha = 0.85f)
                drawPath(
                    path = path,
                    color = idleColor,
                    style = Stroke(width = (1.6f * zoomScale).coerceIn(1f, 2.6f), cap = StrokeCap.Round),
                )
            }
        }

        // 双枝合流共振虚线弧
        if (mergeBranchA != null && mergeBranchB != null) {
            val a = nodesById[mergeBranchA]
            val b = nodesById[mergeBranchB]
            if (a != null && b != null) {
                val ax = panOffset.x + a.x * unitX * zoomScale
                val ay = panOffset.y + a.y * unitY * zoomScale
                val bx = panOffset.x + b.x * unitX * zoomScale
                val by = panOffset.y + b.y * unitY * zoomScale
                val mx = (ax + bx) * 0.5f
                val my = min(ay, by) - 64f * zoomScale
                val arc = Path().apply {
                    moveTo(ax, ay)
                    quadraticTo(mx, my, bx, by)
                }
                val glowColor = if (arcane) palette.spark else palette.cinnabar
                drawPath(
                    path = arc,
                    color = glowColor,
                    style = Stroke(
                        width = (2.8f * zoomScale).coerceIn(1.8f, 4f),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f), 0f),
                        cap = StrokeCap.Round,
                    ),
                )
                drawCircle(
                    color = glowColor,
                    radius = (11f * zoomScale).coerceIn(7f, 14f),
                    center = Offset((ax + bx) * 0.5f, (ay + by) * 0.25f + my * 0.5f),
                )
            }
        }

        // 节点卡片
        val w = nodeW * zoomScale
        val h = nodeH * zoomScale
        val corner = CornerRadius(12.dp.toPx() * zoomScale, 12.dp.toPx() * zoomScale)
        layout.nodes.forEach { node ->
            val cx = panOffset.x + node.x * unitX * zoomScale
            val cy = panOffset.y + node.y * unitY * zoomScale
            if (cx + w < -80f || cx - w > size.width + 80f || cy + h < -80f || cy - h > size.height + 80f) {
                return@forEach
            }
            val topLeft = Offset(cx - w * 0.5f, cy - h * 0.5f)
            val isSelected = node.message.id == selectedNodeId
            val isMergeA = node.message.id == mergeBranchA
            val isMergeB = node.message.id == mergeBranchB
            val accent = if (arcane) palette.gold else palette.cinnabar

            val fill = when {
                isMergeA || isMergeB -> accent.copy(alpha = 0.22f)
                arcane -> Color(0xFF1A223B).copy(alpha = 0.90f)
                else -> palette.paperGlass.copy(alpha = 0.94f)
            }
            val border = when {
                isSelected || isMergeA || isMergeB -> accent
                node.onActivePath -> accent.copy(alpha = 0.85f)
                arcane -> palette.gold.copy(alpha = 0.35f)
                else -> scheme.outline
            }
            drawRoundRect(
                color = fill,
                topLeft = topLeft,
                size = Size(w, h),
                cornerRadius = corner,
            )
            drawRoundRect(
                color = border,
                topLeft = topLeft,
                size = Size(w, h),
                cornerRadius = corner,
                style = Stroke(width = if (isSelected || node.isActiveLeaf || isMergeA || isMergeB) 2.2.dp.toPx() else 1.dp.toPx()),
            )

            // 缩放到太小时跳过内部文字，保持帧率流畅
            if (zoomScale >= 0.48f) {
                val roleColor = if (node.message.role == Role.USER) palette.cinnabar else scheme.primary
                val roleBadgeR = 8.dp.toPx() * zoomScale
                val badgeCenter = Offset(topLeft.x + 14.dp.toPx() * zoomScale, topLeft.y + 15.dp.toPx() * zoomScale)
                drawCircle(color = roleColor, radius = roleBadgeR, center = badgeCenter)

                val roleLabel = when {
                    isMergeA -> "A"
                    isMergeB -> "B"
                    node.message.role == Role.USER -> roleUserText
                    node.message.role == Role.ASSISTANT -> roleAssistantText
                    else -> roleOtherText
                }
                val measuredRole = textMeasurer.measure(
                    text = roleLabel,
                    style = roleStyle.copy(
                        fontSize = (10f * zoomScale).coerceIn(7f, 13f).sp,
                        color = if (arcane) palette.gold else scheme.onSurfaceVariant,
                    ),
                    maxLines = 1,
                )
                drawText(
                    textLayoutResult = measuredRole,
                    topLeft = Offset(
                        topLeft.x + 26.dp.toPx() * zoomScale,
                        topLeft.y + 8.dp.toPx() * zoomScale,
                    ),
                )

                val textMaxW = (w - 16.dp.toPx() * zoomScale).toInt().coerceAtLeast(16)
                val snippetText = node.snippet.ifBlank { emptyNodeText }
                val measured = textMeasurer.measure(
                    text = snippetText,
                    style = labelStyle.copy(
                        fontSize = (11f * zoomScale).coerceIn(7.5f, 14f).sp,
                        lineHeight = (14f * zoomScale).coerceIn(9.5f, 18f).sp,
                        color = if (arcane) Color(0xFFEFE9D8) else scheme.onSurface,
                    ),
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 2,
                    constraints = Constraints(maxWidth = textMaxW),
                )
                drawText(
                    textLayoutResult = measured,
                    topLeft = Offset(
                        topLeft.x + 8.dp.toPx() * zoomScale,
                        topLeft.y + 26.dp.toPx() * zoomScale,
                    ),
                )

                // 造物金色徽章
                if (node.artifactCount > 0) {
                    val ac = Offset(topLeft.x + w - 12.dp.toPx() * zoomScale, topLeft.y + 13.dp.toPx() * zoomScale)
                    drawCircle(
                        color = palette.gold,
                        radius = 8.dp.toPx() * zoomScale,
                        center = ac,
                    )
                    val mark = textMeasurer.measure(
                        text = if (arcane) "✦" else "器",
                        style = badgeStyle.copy(
                            fontSize = (8.5f * zoomScale).coerceIn(6.5f, 11f).sp,
                            color = if (arcane) Color(0xFF141A2E) else palette.sealInk,
                        ),
                    )
                    drawText(
                        textLayoutResult = mark,
                        topLeft = Offset(ac.x - mark.size.width * 0.5f, ac.y - mark.size.height * 0.5f),
                    )
                }
            }
        }
    }
}

@Composable
private fun NodeInspectorCard(
    node: MindMapNode,
    canSetMerge: Boolean,
    actionsEnabled: Boolean,
    previewEnabled: Boolean,
    onSwitch: () -> Unit,
    onFork: () -> Unit,
    onRunArtifact: (() -> Unit)?,
    onPickMerge: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalLumoPalette.current
    val roleLabel = when (node.message.role) {
        Role.USER -> stringResource(R.string.mindmap_role_user)
        Role.ASSISTANT -> stringResource(R.string.mindmap_role_assistant)
        else -> stringResource(R.string.mindmap_role_other)
    }
    val timeLabel = remember(node.message.createdAt) {
        SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(node.message.createdAt))
    }
    val tokens = node.message.promptTokens + node.message.completionTokens

    Column(
        modifier = modifier
            .glass(shape = RoundedCornerShape(22.dp), tone = GlassTone.Paper, level = 0.96f)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = roleLabel,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = if (node.message.role == Role.USER) palette.cinnabar else MaterialTheme.colorScheme.primary,
            )
            Text(
                text = timeLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (node.onActivePath) {
                Text(
                    text = stringResource(R.string.mindmap_active_badge),
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.cinnabar,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(palette.cinnabar.copy(alpha = 0.12f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            if (tokens > 0) {
                Text(
                    text = stringResource(R.string.mindmap_tokens, tokens),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Text(
            text = node.message.content.trim().ifBlank { stringResource(R.string.mindmap_node_empty) },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GlassChip(
                text = stringResource(R.string.mindmap_action_switch),
                selected = false,
                onClick = onSwitch,
                enabled = actionsEnabled,
            )
            GlassChip(
                text = stringResource(R.string.mindmap_action_fork),
                selected = true,
                leadingIcon = LumoIcons.MindMap,
                onClick = onFork,
                enabled = actionsEnabled,
            )
            if (onRunArtifact != null) {
                GlassChip(
                    text = stringResource(R.string.mindmap_action_run_artifact),
                    selected = false,
                    leadingIcon = LumoIcons.Play,
                    onClick = onRunArtifact,
                    enabled = previewEnabled,
                )
            }
            if (canSetMerge) {
                GlassChip(
                    text = stringResource(R.string.mindmap_action_set_merge),
                    selected = false,
                    leadingIcon = LumoIcons.Merge,
                    onClick = onPickMerge,
                    enabled = actionsEnabled,
                )
            }
        }
    }
}

@Composable
private fun ForkNodeDialog(
    catalog: List<com.yuguang.lumo.domain.model.ModelChoice>,
    currentModel: String,
    submitting: Boolean,
    error: String?,
    onConfirm: (prompt: String, modelOverride: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var prompt by remember { mutableStateOf("") }
    var pickedModel by remember(currentModel) { mutableStateOf(currentModel) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mindmap_fork_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
                Text(
                    stringResource(R.string.mindmap_fork_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(stringResource(R.string.mindmap_fork_prompt_hint)) },
                    minLines = 3,
                    maxLines = 6,
                )
                if (catalog.size > 1) {
                    Text(
                        stringResource(R.string.mindmap_fork_model_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        catalog.take(10).forEach { option ->
                            FilterChip(
                                selected = pickedModel == option.id,
                                onClick = { pickedModel = option.id },
                                label = { Text(option.label, maxLines = 1) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(prompt, pickedModel.takeIf { it != currentModel }) },
                enabled = prompt.isNotBlank() && !submitting,
            ) {
                Text(stringResource(if (submitting) R.string.workflow_starting else R.string.mindmap_fork_send))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !submitting) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun MergeBranchesDialog(
    snippetA: String,
    snippetB: String,
    hasArtifacts: Boolean,
    submitting: Boolean,
    error: String?,
    onConfirm: (MergeMode, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var mode by remember { mutableStateOf(MergeMode.SYNTHESIZE) }
    var instruction by remember { mutableStateOf("") }
    val palette = LocalLumoPalette.current

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mindmap_merge_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
                Text(
                    text = "${stringResource(R.string.mindmap_merge_branch_a)}: ${snippetA.ifBlank { "—" }}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${stringResource(R.string.mindmap_merge_branch_b)}: ${snippetB.ifBlank { "—" }}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (hasArtifacts) {
                    Text(
                        text = stringResource(R.string.mindmap_merge_artifact_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.cinnabar,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(palette.cinnabar.copy(alpha = 0.12f))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = mode == MergeMode.SYNTHESIZE,
                        onClick = { mode = MergeMode.SYNTHESIZE },
                        label = { Text(stringResource(R.string.mindmap_merge_mode_synthesize), maxLines = 1) },
                    )
                    FilterChip(
                        selected = mode == MergeMode.COMPARE,
                        onClick = { mode = MergeMode.COMPARE },
                        label = { Text(stringResource(R.string.mindmap_merge_mode_compare), maxLines = 1) },
                    )
                }
                OutlinedTextField(
                    value = instruction,
                    onValueChange = { instruction = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(stringResource(R.string.mindmap_merge_instruction_hint)) },
                    minLines = 2,
                    maxLines = 4,
                )
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(mode, instruction) }, enabled = !submitting) {
                Text(stringResource(if (submitting) R.string.workflow_starting else R.string.mindmap_merge_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !submitting) { Text(stringResource(R.string.cancel)) }
        },
    )
}
