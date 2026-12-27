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
    val index = indexOfLast { it.id == messageId }
    if (index < 0) return this
    val previous = this[index]
    if (previous.status != MessageStatus.STREAMING) return this
    if (previous.content == content && previous.reasoning == reasoning) return this
    return StreamingMessages(this, index, previous.copy(content = content, reasoning = reasoning))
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
