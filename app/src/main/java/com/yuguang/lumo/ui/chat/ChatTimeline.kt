package com.yuguang.lumo.ui.chat

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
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
import androidx.compose.ui.unit.dp
import com.yuguang.lumo.R
import com.yuguang.lumo.domain.model.ChatMessage
import com.yuguang.lumo.ui.theme.LumoIcons
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

internal enum class ReadingMode { FOLLOWING, READING, LOCATED }

internal fun tailChanged(visibleId: Long, visibleLength: Int, tail: ChatMessage?): Boolean =
    tail != null && (tail.id != visibleId || tail.content.length + tail.reasoning.length > visibleLength)

private data class TailLayout(val count: Int, val visibleEnd: Int, val overhang: Int)

/**
 * A normal (top-anchored) list keeps the same lines visible even when a single answer
 * is taller than the entire viewport and still growing. A reverse list would anchor
 * that item by its moving bottom edge. Only the follow state owns automatic scrolling.
 */
@Composable
internal fun ChatTimeline(
    messages: List<ChatMessage>,
    searchFocus: Long,
    sent: Flow<Unit>,
    onSearchLocated: () -> Unit,
    onMissing: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (ChatMessage, Boolean) -> Unit,
) {
    val currentMessages by rememberUpdatedState(messages)
    val searchIndex = if (searchFocus > 0L) messages.indexOfFirst { it.id == searchFocus } else -1
    val list = rememberLazyListState(
        initialFirstVisibleItemIndex = if (searchIndex >= 0) searchIndex else messages.lastIndex.coerceAtLeast(0),
    )
    var mode by rememberSaveable { mutableStateOf(ReadingMode.FOLLOWING) }
    var seenId by rememberSaveable { mutableLongStateOf(0L) }
    var seenLength by rememberSaveable { mutableIntStateOf(0) }
    var returnId by rememberSaveable { mutableLongStateOf(0L) }
    var returnOffset by rememberSaveable { mutableIntStateOf(0) }
    var restoring by remember { mutableStateOf(false) }
    var movingToTail by remember { mutableStateOf(false) }
    var highlighted by remember { mutableLongStateOf(0L) }

    fun pause(next: ReadingMode) {
        val tail = currentMessages.lastOrNull()
        seenId = tail?.id ?: 0L
        seenLength = (tail?.content?.length ?: 0) + (tail?.reasoning?.length ?: 0)
        mode = next
        movingToTail = false
    }

    val scroll = remember(list) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) {
                    // Do not consume the gesture. Suspend following before the next
                    // chunk is drawn, even when the newest row alone fills the screen.
                    if (mode == ReadingMode.FOLLOWING && available.y > 0f && list.canScrollBackward) {
                        pause(ReadingMode.READING)
                        returnId = 0L
                    } else if (mode == ReadingMode.LOCATED) {
                        mode = ReadingMode.READING
                    }
                    movingToTail = available.y < 0f && mode == ReadingMode.READING
                }
                return Offset.Zero
            }
        }
    }

    LaunchedEffect(sent) {
        sent.collect {
            returnId = 0L
            restoring = false
            movingToTail = false
            mode = ReadingMode.FOLLOWING
        }
    }
    LaunchedEffect(searchFocus, searchIndex, list) {
        if (searchFocus > 0L && searchIndex >= 0) {
            pause(ReadingMode.LOCATED)
            returnId = 0L
            restoring = false
            // A drag can cancel a scroll mutation. Isolate it from this collector,
            // so the one-time focus is consumed and future sends can still follow.
            launch { list.scrollToItem(searchIndex) }.join()
            highlighted = searchFocus
            onSearchLocated()
        }
    }
    LaunchedEffect(highlighted) {
        if (highlighted > 0L) {
            delay(3_000)
            highlighted = 0L
        }
    }
    LaunchedEffect(restoring, list) {
        if (!restoring) return@LaunchedEffect
        val index = currentMessages.indexOfFirst { it.id == returnId }
        pause(ReadingMode.READING)
        if (index >= 0) launch { list.scrollToItem(index, returnOffset) }.join() else onMissing()
        returnId = 0L
        restoring = false
    }
    LaunchedEffect(list, searchFocus) {
        if (searchFocus > 0L) return@LaunchedEffect
        // Read layout information in a coroutine so scrolling never recomposes the
        // chat screen every pixel. Appends that fit on the current line cost nothing.
        snapshotFlow {
            when {
                mode != ReadingMode.FOLLOWING || list.isScrollInProgress -> null
                else -> list.layoutAtTail()
            }
        }.collect { layout ->
            if (layout == null || mode != ReadingMode.FOLLOWING || list.isScrollInProgress) return@collect
            launch {
                if (mode != ReadingMode.FOLLOWING || list.isScrollInProgress) return@launch
                val last = layout.count - 1
                if (layout.visibleEnd < last) list.scrollToItem(last)
                val remaining = list.layoutAtTail()
                if (remaining != null && remaining.visibleEnd == last && remaining.overhang > 0) {
                    list.scrollBy(remaining.overhang.toFloat())
                }
            }.join()
        }
    }
    LaunchedEffect(list) {
        snapshotFlow {
            movingToTail && mode == ReadingMode.READING && !list.canScrollForward && !list.isScrollInProgress
        }.collect { reached ->
            if (reached) {
                movingToTail = false
                mode = ReadingMode.FOLLOWING
            }
        }
    }

    Box(modifier = modifier) {
        val resumeLabel = stringResource(R.string.chat_resume_following)
        val pauseLabel = stringResource(R.string.chat_pause_following)
        LazyColumn(
            modifier = Modifier.fillMaxSize().nestedScroll(scroll).testTag("chat_timeline")
                .semantics {
                    val following = mode == ReadingMode.FOLLOWING
                    customActions = listOf(
                        CustomAccessibilityAction(if (following) pauseLabel else resumeLabel) {
                            if (following) {
                                pause(ReadingMode.READING)
                            } else {
                                returnId = 0L
                                mode = ReadingMode.FOLLOWING
                            }
                            true
                        },
                    )
                },
            state = list,
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = 12.dp,
                bottom = if (returnId > 0L && mode == ReadingMode.FOLLOWING) 66.dp else 12.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.Top),
        ) {
            items(messages, key = { it.id }, contentType = { it.role }) { message ->
                content(message, message.id == highlighted)
            }
        }
        val canJump by remember(list) { derivedStateOf { list.canScrollForward } }
        val goBack = mode == ReadingMode.FOLLOWING && returnId > 0L
        if (goBack || (mode != ReadingMode.FOLLOWING && canJump && !restoring)) {
            val changed = tailChanged(seenId, seenLength, messages.lastOrNull())
            FilledTonalButton(
                onClick = {
                    if (goBack) {
                        mode = ReadingMode.READING
                        restoring = true
                    } else {
                        returnId = list.layoutInfo.visibleItemsInfo.firstOrNull {
                            it.index == list.firstVisibleItemIndex
                        }?.key as? Long ?: 0L
                        returnOffset = list.firstVisibleItemScrollOffset
                        mode = ReadingMode.FOLLOWING
                    }
                },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)
                    .testTag(if (goBack) "chat_back_to_reading" else "chat_latest"),
            ) {
                Icon(if (goBack) LumoIcons.Back else LumoIcons.ChevronDown, contentDescription = null)
                Text(
                    stringResource(
                        when {
                            goBack -> R.string.chat_back_to_reading
                            changed -> R.string.chat_unseen_content
                            else -> R.string.scroll_to_bottom
                        },
                    ),
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
    }
}

private fun LazyListState.layoutAtTail(): TailLayout? {
    if (!canScrollForward) return null
    val layout = layoutInfo
    val item = layout.visibleItemsInfo.lastOrNull() ?: return null
    if (layout.totalItemsCount <= 0 || layout.viewportEndOffset <= layout.viewportStartOffset) return null
    return TailLayout(
        layout.totalItemsCount, item.index,
        (item.offset + item.size + layout.afterContentPadding - layout.viewportEndOffset).coerceAtLeast(0),
    )
}
