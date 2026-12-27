package com.yuguang.lumo.ui.translate

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yuguang.lumo.R
import com.yuguang.lumo.ui.components.GlassTone
import com.yuguang.lumo.ui.components.glass
import com.yuguang.lumo.ui.theme.LumoIcons
import kotlinx.coroutines.launch

/**
 * The interpreter finalizes source and translation independently. Never imply a one-to-one
 * correspondence between their lines. Each panel has its own stable scroll anchor.
 */
@Composable
internal fun LiveCaptions(
    source: String,
    sourcePartial: String,
    target: String,
    targetPartial: String,
    ended: Boolean,
    modifier: Modifier = Modifier,
) {
    val sourceState = rememberLazyListState()
    val targetState = rememberLazyListState()
    var focusTarget by rememberSaveable { mutableStateOf(false) }
    var followSource by rememberSaveable { mutableStateOf(true) }
    var followTarget by rememberSaveable { mutableStateOf(true) }
    val sourceBuffer = remember { FinalCaptions() }
    val targetBuffer = remember { FinalCaptions() }
    val sourceRows = remember(source) { sourceBuffer.lines(source) }
    val targetRows = remember(target) { targetBuffer.lines(target) }
    BoxWithConstraints(modifier) {
        val sideBySide = maxWidth >= 510.dp && maxHeight < 465.dp
        val original: @Composable (Modifier) -> Unit = { slot ->
            CaptionWindow(
                translated = false, lines = sourceRows, draft = sourcePartial, ended = ended,
                list = sourceState, following = followSource, onFollow = { followSource = it },
                enlarged = false, onEnlarge = null, modifier = slot,
            )
        }
        val translation: @Composable (Modifier) -> Unit = { slot ->
            CaptionWindow(
                translated = true, lines = targetRows, draft = targetPartial, ended = ended,
                list = targetState, following = followTarget, onFollow = { followTarget = it },
                enlarged = focusTarget, onEnlarge = { focusTarget = !focusTarget }, modifier = slot,
            )
        }
        if (sideBySide) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!focusTarget) original(Modifier.weight(.43f).fillMaxHeight())
                translation(Modifier.weight(.57f).fillMaxHeight())
            }
        } else {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                if (!focusTarget) original(Modifier.weight(.41f).fillMaxWidth())
                translation(Modifier.weight(.59f).fillMaxWidth())
            }
        }
    }
}

private data class TailPosition(val count: Int, val lastVisible: Int, val overhang: Int)

private fun LazyListState.tail(): TailPosition? {
    if (!canScrollForward) return null
    val layout = layoutInfo
    val visible = layout.visibleItemsInfo.lastOrNull() ?: return null
    if (layout.totalItemsCount == 0 || layout.viewportEndOffset <= layout.viewportStartOffset) return null
    return TailPosition(
        layout.totalItemsCount, visible.index,
        (visible.offset + visible.size + layout.afterContentPadding - layout.viewportEndOffset).coerceAtLeast(0),
    )
}

@Composable
private fun CaptionWindow(
    translated: Boolean,
    lines: List<String>,
    draft: String,
    ended: Boolean,
    list: LazyListState,
    following: Boolean,
    onFollow: (Boolean) -> Unit,
    enlarged: Boolean,
    onEnlarge: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val title = stringResource(if (translated) R.string.target_label else R.string.source_label)
    val jump = stringResource(R.string.ux_live_latest)
    val tag = if (translated) "liveTarget" else "liveSource"
    val colors = MaterialTheme.colorScheme
    val tint = if (translated) colors.primary else colors.onSurfaceVariant
    val hasDraft = draft.isNotBlank()
    val fontSize = when { enlarged -> 27.sp; translated -> 21.sp; else -> 16.sp }
    val lineHeight = when { enlarged -> 39.sp; translated -> 31.sp; else -> 25.sp }

    Column(
        modifier.glass(
            shape = RoundedCornerShape(20.dp),
            tone = if (translated) GlassTone.Celadon else GlassTone.Paper,
            level = if (translated) 1f else .93f,
        ).padding(horizontal = 14.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 32.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title, style = MaterialTheme.typography.labelLarge, color = tint,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            if (!following) {
                TextButton(
                    onClick = { onFollow(true) },
                    contentPadding = PaddingValues(horizontal = 7.dp, vertical = 1.dp),
                    modifier = Modifier.testTag(tag + "Latest"),
                ) {
                    Text(jump, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else if (hasDraft) {
                Text(
                    stringResource(R.string.ux_live_interim),
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(end = 4.dp),
                )
            }
            if (onEnlarge != null) {
                IconButton(onClick = onEnlarge, modifier = Modifier.size(38.dp).testTag("liveEnlarge")) {
                    Icon(if (enlarged) LumoIcons.Collapse else LumoIcons.Expand,
                        contentDescription = stringResource(if (enlarged) R.string.ux_live_zoom_out else R.string.ux_live_zoom_in),
                        tint = tint, modifier = Modifier.size(18.dp))
                }
            }
        }
        FollowingList(
            list = list, following = following, onFollow = onFollow,
            tag = tag, modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            if (lines.isEmpty() && !hasDraft) {
                item(key = "empty") {
                    Text(
                        stringResource(when {
                            ended && translated -> R.string.ux_live_no_target
                            ended -> R.string.ux_live_no_source
                            translated -> R.string.ux_live_target_pending
                            else -> R.string.ux_live_source_pending
                        }),
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                    )
                }
            }
            items(lines.size, key = { it }, contentType = { "final" }) { i ->
                Text(
                    lines[i], color = colors.onSurface, fontWeight = if (translated) FontWeight.Medium else FontWeight.Normal,
                    fontSize = fontSize, lineHeight = lineHeight, modifier = Modifier.testTag(tag + "Line" + i),
                )
            }
            if (hasDraft) {
                item(key = "partial", contentType = "partial") {
                    Row(
                        Modifier.fillMaxWidth().testTag(tag + "Partial"),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Spacer(Modifier.padding(top = 6.dp).width(3.dp).height(16.dp)
                            .background(tint, RoundedCornerShape(2.dp)))
                        Text(draft, fontSize = fontSize, lineHeight = lineHeight, color = colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun FollowingList(
    list: LazyListState,
    following: Boolean,
    onFollow: (Boolean) -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
    content: LazyListScope.() -> Unit,
) {
    val updateFollow by rememberUpdatedState(onFollow)
    val follow by rememberUpdatedState(following)
    val drag = remember(list) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 0f && list.canScrollBackward && follow) {
                    updateFollow(false)
                }
                return Offset.Zero
            }
        }
    }
    // Independent of meter, transport and partial events. Only a change to the tail geometry
    // (another line, wrapping, keyboard/window size) requires scrolling. No competing animations.
    LaunchedEffect(list, following) {
        if (!following) return@LaunchedEffect
        snapshotFlow { if (list.isScrollInProgress) null else list.tail() }.collect { pos ->
            if (pos == null || !follow || list.isScrollInProgress) return@collect
            launch {
                if (!follow || list.isScrollInProgress) return@launch
                val last = pos.count - 1
                if (pos.lastVisible < last) list.scrollToItem(last)
                val latest = list.tail()
                if (follow && latest != null && latest.lastVisible == last && latest.overhang > 0) {
                    list.scrollBy(latest.overhang.toFloat())
                }
            }.join()
        }
    }

    val jump = stringResource(R.string.ux_live_latest)
    val pause = stringResource(R.string.ux_live_pause)
    LazyColumn(
        state = list,
        modifier = modifier.nestedScroll(drag).testTag(tag).semantics {
            customActions = listOf(CustomAccessibilityAction(if (following) pause else jump) {
                onFollow(!following)
                true
            })
        },
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(bottom = 12.dp),
        content = content,
    )
}

