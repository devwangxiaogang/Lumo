package com.yuguang.lumo.ui.meeting

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.yuguang.lumo.R
import com.yuguang.lumo.domain.meeting.MeetingOutline
import com.yuguang.lumo.domain.meeting.NoteExcerpt
import com.yuguang.lumo.domain.meeting.NoteKind
import com.yuguang.lumo.domain.mindmap.MindMapGraph
import com.yuguang.lumo.domain.model.ChatMessage
import com.yuguang.lumo.domain.model.MessageStatus
import com.yuguang.lumo.domain.model.Role

private const val MAX_BRANCH_LEAVES = 8

/** A bounded read-only projection over MindMapGraph. No conversation records are created. */
@Composable
internal fun MeetingBranchMap(
    notes: MeetingOutline,
    labels: Map<NoteKind, String>,
    scroll: ScrollState,
    open: Int,
    onOpen: (Int) -> Unit,
    onSource: (NoteExcerpt) -> Unit,
    modifier: Modifier = Modifier,
) {
    val root = stringResource(R.string.minutes_notes)
    val (tree, leaves) = remember(notes, open, labels, root) {
        val references = mutableMapOf<Long, NoteExcerpt>()
        val rows = mutableListOf<ChatMessage>()
        fun row(id: Long, parent: Long, text: String) {
            rows.add(ChatMessage(id, 0L, Role.USER, text, "", MessageStatus.DONE, "", id, parentId = parent))
        }
        row(1L, 0L, root)
        notes.sections.forEach { (kind, group) ->
            val id = kind.ordinal + 2L
            row(id, 1L, labels.getValue(kind))
            if (kind.ordinal == open) {
                group.take(MAX_BRANCH_LEAVES).forEachIndexed { i, point ->
                    val leaf = 10L + i
                    references[leaf] = point
                    row(leaf, id, point.text.take(120))
                }
            }
        }
        MindMapGraph.build(rows, 1L) to references
    }
    val branch = NoteKind.entries.getOrNull(open)
    val visible = branch?.let { notes.sections[it] }.orEmpty()
    val color = MaterialTheme.colorScheme.primary
    val pitch = (84 * LocalDensity.current.fontScale.coerceAtLeast(1f)).dp
    Column(modifier.verticalScroll(scroll).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(root + " · " + notes.sources.size, style = MaterialTheme.typography.titleMedium, color = color)
        // Transpose the graph so the column of numbered quotes uses all remaining phone width.
        BoxWithConstraints(Modifier.fillMaxWidth().height(pitch * (tree.bounds.maxX + 1f))) {
            val labelWidth = (maxWidth * .32f).coerceAtMost(140.dp)
            val start = 15.dp
            val right = start + labelWidth + 20.dp
            val byId = remember(tree) { tree.nodes.associateBy { it.message.id } }
            Canvas(Modifier.matchParentSize()) {
                val edge = color.copy(alpha = .5f)
                val stroke = 1.5.dp.toPx()
                fun point(x: Float, y: Float) = Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - x else x, y)
                val row = pitch.toPx()
                for (link in tree.edges) {
                    val a = byId.getValue(link.fromId)
                    val b = byId.getValue(link.toId)
                    val x0 = if (a.depth == 0) 0f else (start + labelWidth).toPx()
                    val x1 = if (a.depth == 0) start.toPx() else right.toPx()
                    val xm = (x0 + x1) / 2f
                    val y0 = if (a.depth == 0) 0f else row * (a.x + .5f)
                    val y1 = row * (b.x + .5f)
                    drawLine(edge, point(x0, y0), point(xm, y0), stroke)
                    drawLine(edge, point(xm, y0), point(xm, y1), stroke)
                    drawLine(edge, point(xm, y1), point(x1, y1), stroke)
                }
            }
            tree.nodes.forEach { node ->
                if (node.depth == 0) return@forEach
                val excerpt = leaves[node.message.id]
                val kind = if (node.depth == 1) NoteKind.entries[node.message.id.toInt() - 2] else null
                val offset = if (kind != null) start else right
                val width = if (kind != null) labelWidth else (maxWidth - right).coerceAtLeast(1.dp)
                Surface(
                    onClick = {
                        if (kind != null) onOpen(kind.ordinal)
                        if (excerpt != null) onSource(excerpt)
                    },
                    color = when {
                        kind == null -> MaterialTheme.colorScheme.surfaceContainerLow
                        kind.ordinal == open -> MaterialTheme.colorScheme.primaryContainer
                        else -> MaterialTheme.colorScheme.secondaryContainer
                    },
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.offset(x = offset, y = pitch * node.x + 3.dp)
                        .width(width).height(pitch - 6.dp).testTag("meetingNode" + node.message.id),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        if (kind != null) {
                            Text(labels.getValue(kind), fontWeight = FontWeight.SemiBold,
                                style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val count = notes.sections.getValue(kind).size
                            Text((if (kind.ordinal == open) "− " else "+ ") + count,
                                style = MaterialTheme.typography.labelMedium)
                        } else if (excerpt != null) {
                            Text("#" + excerpt.line, color = color, style = MaterialTheme.typography.labelMedium)
                            Text(excerpt.text, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (kind != null && kind.ordinal != open) {
                    Surface(
                        onClick = { onOpen(kind.ordinal) }, color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.offset(x = right, y = pitch * node.x + 3.dp)
                            .width((maxWidth - right).coerceAtLeast(1.dp)).height(pitch - 6.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.Center) {
                            Text(notes.sections.getValue(kind).first().text, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
        if (visible.size > MAX_BRANCH_LEAVES) {
            Text(stringResource(R.string.minutes_map_limit, MAX_BRANCH_LEAVES),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
    }
}
