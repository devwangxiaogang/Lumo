package com.yuguang.lumo.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.yuguang.lumo.R
import com.yuguang.lumo.ui.theme.LumoIcons

/** Keep the standard host's queue, timeout, accessibility extensions and undo result. */
@Composable
fun TopNoticeHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val top = WindowInsets.safeDrawing.getTop(density) + with(density) { 8.dp.roundToPx() }
    val position = remember(top) { NoticePosition(top) }
    val haptics = LocalHapticFeedback.current
    SnackbarHost(hostState = state, modifier = modifier) { notice ->
        if (state.currentSnackbarData !== notice) return@SnackbarHost
        val action = notice.visuals.actionLabel
        LaunchedEffect(notice) {
            if (action != null) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        Popup(
            popupPositionProvider = position,
            onDismissRequest = notice::dismiss,
            properties = PopupProperties(focusable = false, dismissOnClickOutside = false),
        ) {
            Surface(
                modifier = Modifier.padding(horizontal = 12.dp).widthIn(max = 560.dp)
                    .semantics {
                        liveRegion = LiveRegionMode.Polite
                        dismiss { notice.dismiss(); true }
                    },
                shape = RoundedCornerShape(23.dp),
                color = MaterialTheme.colorScheme.inverseSurface,
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                shadowElevation = 5.dp,
            ) {
                Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(notice.visuals.message, modifier = Modifier.weight(1f, fill = false).padding(vertical = 12.dp),
                        style = MaterialTheme.typography.bodyMedium)
                    if (action != null) {
                        TextButton(onClick = notice::performAction,
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.inversePrimary)) {
                            Text(action)
                        }
                    }
                    IconButton(onClick = notice::dismiss) {
                        Icon(LumoIcons.Close, stringResource(R.string.sp_toast_dismiss), Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

private class NoticePosition(val top: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize,
    ): IntOffset = IntOffset(
        x = ((windowSize.width - popupContentSize.width) / 2).coerceAtLeast(0),
        y = top.coerceAtMost((windowSize.height - popupContentSize.height).coerceAtLeast(0)),
    )
}
