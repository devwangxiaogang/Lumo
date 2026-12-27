package com.yuguang.lumo.ui.chat

import com.yuguang.lumo.domain.model.ChatMessage
import com.yuguang.lumo.domain.model.Conversation
import com.yuguang.lumo.domain.model.MessageStatus
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.Role

internal const val MAX_PASSAGE = 8_000
internal const val MAX_QUESTION = 1_200

internal data class Passage(val start: Int, val end: Int) {
    fun extract(text: String): String = text.substring(start, end)
}

/**
 * Offsets refer to the original UTF-16 string, never to rendered or summarized text.
 * Keep fenced code together across blank lines. Very long sections are exposed as
 * separate selectable chunks, never silently cut down before a model request.
 */
internal fun readingPassages(text: String): List<Passage> {
    if (text.isBlank()) return emptyList()
    val result = ArrayList<Passage>()
    fun section(from: Int, until: Int) {
        var start = from
        var end = until
        while (start < end && text[start].isWhitespace()) start++
        while (end > start && text[end - 1].isWhitespace()) end--
        while (end - start > MAX_PASSAGE) {
            val limit = start + MAX_PASSAGE
            var split = limit
            while (split > start + MAX_PASSAGE / 2 && text[split - 1] !in "\n。！？.!? ") split--
            if (split <= start + MAX_PASSAGE / 2) split = limit
            if (text[split - 1].isHighSurrogate() && text[split].isLowSurrogate()) split--
            if (text[split - 1] == '\r' && text[split] == '\n') split--
            result += Passage(start, split)
            start = split
        }
        if (start < end) result += Passage(start, end)
    }

    var start = 0
    var cursor = 0
    var fence: Char? = null
    var fenceSize = 0
    while (cursor < text.length) {
        val lineEnd = text.indexOf('\n', cursor).let { if (it < 0) text.length else it }
        val line = text.substring(cursor, lineEnd).trim()
        val marker = line.firstOrNull()
        val run = if (marker == '`' || marker == '~') line.takeWhile { it == marker }.length else 0
        val next = (lineEnd + 1).coerceAtMost(text.length)
        when {
            fence != null -> {
                if (marker == fence && run >= fenceSize && line.drop(run).isBlank()) {
                    section(start, lineEnd)
                    fence = null
                    start = next
                }
            }
            run >= 3 -> {
                section(start, cursor)
                fence = marker
                fenceSize = run
                start = cursor
            }
            line.isEmpty() -> {
                section(start, cursor)
                start = next
            }
            line.startsWith('#') && line.dropWhile { it == '#' }.startsWith(' ') -> {
                section(start, cursor)
                start = cursor
            }
        }
        cursor = next
    }
    section(start, text.length)
    return result
}

internal fun List<Passage>.atOffset(offset: Int): Int =
    indexOfFirst { offset < it.end }.takeIf { it >= 0 } ?: lastIndex.coerceAtLeast(0)

/** Markdown markers and hidden link targets change visual character counts. Anchor
 * the picker by the touched line, then let the user verify the exact passage. */
internal fun pressedSourceOffset(source: String, visible: String, pressed: Int): Int {
    val offset = pressed.coerceIn(0, visible.length)
    if (visible == source) return offset
    var raw = 0
    var rendered = 0
    for (i in 0 until offset) {
        if (visible[i] != '\n') continue
        val next = source.indexOf('\n', raw)
        if (next < 0) break
        raw = next + 1
        rendered = i + 1
    }
    val lineEnd = source.indexOf('\n', raw).takeIf { it >= 0 } ?: source.length
    return (raw + offset - rendered).coerceAtMost(lineEnd)
}

/** An explicit selection only. Ignore tool traces, reasoning, attachments and previous messages. */
internal data class ReadingSource(
    val conversationId: Long,
    val messageId: Long,
    val content: String,
    val provider: ProviderId,
    val model: String,
    val revision: Long,
    val session: Long,
) {
    fun matches(
        conversation: Conversation?,
        messages: List<ChatMessage>,
        gatewayRevision: Long,
        memberRevision: Long,
    ): Boolean {
        if (conversation?.id != conversationId || conversation.provider != provider ||
            conversation.model != model || gatewayRevision != revision || memberRevision != session
        ) return false
        val original = messages.firstOrNull { it.id == messageId } ?: return false
        return original.conversationId == conversationId && original.canReadPassage() && original.content == content
    }
}

internal fun ChatMessage.canReadPassage(): Boolean =
    (role == Role.ASSISTANT || role == Role.USER) && status == MessageStatus.DONE && content.isNotBlank()

internal data class ReadingNote(
    val source: ReadingSource,
    val section: Int,
    val question: String,
    val answer: String,
)

internal data class BranchDraft(
    val source: ReadingSource,
    val text: String = source.content,
    val submitting: Boolean = false,
    val failure: String? = null,
)

internal data class ReadingSession(
    val source: ReadingSource,
    val passages: List<Passage>,
    val selected: Int,
    val question: String = "",
    val answer: String = "",
    val running: Boolean = false,
    val error: String? = null,
    val attempt: Long = 0L,
) {
    val passage: String get() = passages[selected].extract(source.content)

    // StateFlow can conflate an immediate failure with the previous identical
    // error. An attempt number re-enables deliberate retries on the next frame.
    fun startIfCurrent(visible: ReadingSession): ReadingSession? {
        if (this != visible || running || answer.isNotBlank() || question.isBlank() ||
            question.length > MAX_QUESTION
        ) return null
        return copy(running = true, error = null, answer = "", attempt = attempt + 1)
    }
}
