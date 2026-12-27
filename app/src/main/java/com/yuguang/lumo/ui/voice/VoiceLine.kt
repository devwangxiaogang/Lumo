package com.yuguang.lumo.ui.voice

import com.yuguang.lumo.domain.model.Role

/** Stable chronological positions, including repeated questions and multi-line replies. */
internal data class VoiceLine(val mine: Boolean, val text: String, val draft: Boolean = false)

internal fun voiceLines(
    turns: List<Pair<Role, String>>,
    partialUser: String,
    partialAnswer: String,
): List<VoiceLine> {
    // The ViewModel replaces (rather than mutates) the immutable list of committed messages.
    // A stream delta only changes the tail. Never copy the entire conversation to show it.
    val user = partialUser.takeIf { it.isNotBlank() }?.let { VoiceLine(true, it, draft = true) }
    val answer = partialAnswer.takeIf { it.isNotBlank() }?.let { VoiceLine(false, it, draft = true) }
    return VoiceLineWindow(turns, user, answer)
}

private class VoiceLineWindow(
    private val turns: List<Pair<Role, String>>,
    private val user: VoiceLine?,
    private val answer: VoiceLine?,
) : AbstractList<VoiceLine>() {
    override val size: Int = turns.size + (if (user != null) 1 else 0) + (if (answer != null) 1 else 0)

    override fun get(index: Int): VoiceLine {
        if (index !in 0 until size) throw IndexOutOfBoundsException("Index $index, size $size")
        if (index < turns.size) {
            val (role, text) = turns[index]
            return VoiceLine(role == Role.USER, text)
        }
        return if (index == turns.size && user != null) user else checkNotNull(answer)
    }
}
