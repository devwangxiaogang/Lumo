package com.yuguang.lumo.domain.model

/**
 * Accumulate incremental answers without copying the entire text for each token. The first
 * visible answer bypasses the reasoning throttle. Published snapshots remain immutable.
 */
internal class ChatStreamBuffer(
    private val startedAt: Long,
    private val publishEvery: Long = 60L,
    private val persistEvery: Long = 1_000L,
) {
    private val answer = StringBuilder()
    private val thinking = StringBuilder()
    private var lastText = ""
    private var lastThinking = ""
    private var published = false
    private var visible = false
    private var lastPublish = startedAt
    private var lastPersist = startedAt
    private var roundStart = 0

    fun startRound() { roundStart = answer.length }
    fun roundText(): String = answer.substring(roundStart)
    fun answerText(): String {
        if (answer.length != lastText.length) lastText = answer.toString()
        return lastText
    }
    fun reasoningText(): String {
        if (thinking.length != lastThinking.length) lastThinking = thinking.toString()
        return lastThinking
    }

    fun append(text: String, isReasoning: Boolean, now: Long): Update {
        if (text.isEmpty()) return Update.NONE
        if (isReasoning) thinking.append(text) else answer.append(text)
        val firstAnswer = !isReasoning && !visible && text.isNotBlank()
        if (firstAnswer) visible = true
        val publish = !published || firstAnswer || now - lastPublish >= publishEvery
        val persist = now - lastPersist >= persistEvery
        if (publish) {
            lastPublish = now
            published = true
        }
        if (persist) lastPersist = now
        return when {
            persist && publish -> Update.BOTH
            publish -> Update.SHOW
            persist -> Update.STORE
            else -> Update.NONE
        }
    }

    enum class Update(val show: Boolean, val store: Boolean) {
        NONE(false, false), SHOW(true, false), STORE(false, true), BOTH(true, true)
    }
}
