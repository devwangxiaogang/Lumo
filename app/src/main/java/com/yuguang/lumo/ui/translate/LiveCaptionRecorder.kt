package com.yuguang.lumo.ui.translate

import com.yuguang.lumo.data.remote.AstEvent

internal data class LiveArchive(
    val source: String,
    val target: String,
    val confirmedEnd: Int,
    val gaps: List<IntRange>,
)

/**
 * Tracks source and translation captions independently for dual-window simultaneous interpretation.
 * Never pairs source lines 1:1 with target lines, and records interrupted draft spans so saved
 * history stays readable without turning unconfirmed fragments into meeting decisions.
 */
internal class LiveCaptionRecorder {
    private data class SourceEntry(val text: String, val confirmed: Boolean)

    private val sourceEntries = mutableListOf<SourceEntry>()
    private val targetEntries = mutableListOf<String>()
    private var sourceDraft = ""
    private var targetDraft = ""
    private var sourceBoundary = 0
    private var targetBoundary = 0

    fun accept(event: AstEvent) {
        when (event) {
            is AstEvent.SourcePartial -> event.text.trim().takeIf { it.isNotEmpty() }?.let { sourceDraft = it }
            is AstEvent.SourceFinal -> {
                sourceDraft = ""
                commitSource(event.text.trim())
            }
            is AstEvent.TargetPartial -> event.text.trim().takeIf { it.isNotEmpty() }?.let { targetDraft = it }
            is AstEvent.TargetFinal -> {
                targetDraft = ""
                commitTarget(event.text.trim())
            }
            else -> Unit
        }
    }

    private fun commitSource(line: String) {
        if (line.isEmpty()) return
        if (sourceEntries.size > sourceBoundary) {
            val prev = sourceEntries.last()
            if (prev.confirmed && isSameOrPunctuation(prev.text, line)) {
                sourceEntries[sourceEntries.lastIndex] = prev.copy(text = line)
                return
            }
        }
        sourceEntries.add(SourceEntry(line, confirmed = true))
    }

    private fun commitTarget(line: String) {
        if (line.isEmpty()) return
        if (targetEntries.size > targetBoundary) {
            val prev = targetEntries.last()
            if (isSameOrPunctuation(prev, line)) {
                targetEntries[targetEntries.lastIndex] = line
                return
            }
        }
        targetEntries.add(line)
    }

    private fun isSameOrPunctuation(existing: String, incoming: String): Boolean =
        incoming == existing ||
            (incoming.length > existing.length && incoming.startsWith(existing) &&
                incoming.substring(existing.length).all { it in "。.!！?？" })

    /** Preserve any unfinished partial at a reconnect/end boundary without marking it confirmed. */
    fun seal() {
        if (sourceDraft.isNotEmpty()) {
            sourceEntries.add(SourceEntry(sourceDraft, confirmed = false))
            sourceDraft = ""
        }
        if (targetDraft.isNotEmpty()) {
            targetEntries.add(targetDraft)
            targetDraft = ""
        }
        sourceBoundary = sourceEntries.size
        targetBoundary = targetEntries.size
    }

    fun archive(): LiveArchive {
        val source = StringBuilder()
        val gaps = mutableListOf<IntRange>()
        var confirmedEnd = 0
        for (entry in sourceEntries) {
            if (source.isNotEmpty()) source.append('\n')
            val start = source.length
            source.append(entry.text)
            if (entry.confirmed) confirmedEnd = source.length
            else gaps.add(start until source.length)
        }
        val target = targetEntries.joinToString("\n")
        return LiveArchive(source.toString(), target, confirmedEnd, gaps.filter { it.first < confirmedEnd })
    }
}
