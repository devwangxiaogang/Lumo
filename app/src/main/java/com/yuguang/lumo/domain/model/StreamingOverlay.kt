package com.yuguang.lumo.domain.model

/**
 * 把内存里的流式文本叠加到数据库快照上。
 *
 * 生成中的正文只放在内存里，界面直接读它；数据库按秒级落盘做兜底。
 * 只有仍在生成（STREAMING）的那条消息会被覆盖，一旦落库为 DONE/FAILED，
 * 就以数据库内容为准，避免旧快照盖住最终结果。
 */
fun List<ChatMessage>.overlayStreaming(
    messageId: Long,
    content: String,
    reasoning: String,
): List<ChatMessage> {
    val index = streamingIndex(messageId)
    if (index < 0) return this
    return applyStreaming(index, content, reasoning)
}

private fun List<ChatMessage>.streamingIndex(messageId: Long): Int {
    if (lastOrNull()?.id == messageId) return lastIndex
    for (index in lastIndex - 1 downTo 0) if (this[index].id == messageId) return index
    return -1
}

private fun List<ChatMessage>.applyStreaming(index: Int, content: String, reasoning: String): List<ChatMessage> {
    val previous = this[index]
    if (previous.status != MessageStatus.STREAMING) return this
    if (previous.content == content && previous.reasoning == reasoning) return this
    return StreamingMessages(this, index, previous.copy(content = content, reasoning = reasoning))
}

internal data class StreamingText(val messageId: Long, val content: String, val reasoning: String)

/** Keeps the last visible prefix only for the same pending row in this collector. */
internal class StreamingOverlay {
    private var last: StreamingText? = null

    fun merge(snapshot: List<ChatMessage>, live: StreamingText?): List<ChatMessage> {
        val current = live ?: last ?: return snapshot
        val index = snapshot.streamingIndex(current.messageId)
        if (index < 0 || snapshot[index].status != MessageStatus.STREAMING) {
            // An explicit terminal row, disappearance or replacement always wins.
            last = null
            return snapshot
        }
        val pending = snapshot[index]
        val prior = last?.takeIf { it.messageId == current.messageId }
        val content = preferPrefix(pending.content, current.content, prior?.content)
        val reasoning = preferPrefix(pending.reasoning, current.reasoning, prior?.reasoning)
        last = if (content === current.content && reasoning === current.reasoning) current
            else StreamingText(current.messageId, content, reasoning)
        return snapshot.applyStreaming(index, content, reasoning)
    }

    // Only extend matching prefixes. A rewritten answer is not an earlier piece of the old one.
    private fun preferPrefix(saved: String, live: String, prior: String?): String {
        val best = if (saved.length > live.length && saved.startsWith(live)) saved else live
        return if (prior != null && prior.length > best.length && prior.startsWith(best)) prior else best
    }
}

/** Share immutable Room rows. The active answer is normally last, so no history-sized copy. */
private class StreamingMessages(
    private val snapshot: List<ChatMessage>,
    private val active: Int,
    private val message: ChatMessage,
) : AbstractList<ChatMessage>(), RandomAccess {
    override val size: Int get() = snapshot.size
    override fun get(index: Int): ChatMessage = if (index == active) message else snapshot[index]
}
