package com.yuguang.lumo.ui.voice

import com.yuguang.lumo.domain.model.Role

/** Stable chronological positions, including repeated questions and multi-line replies. */
internal data class VoiceLine(val mine: Boolean, val text: String, val draft: Boolean = false)

internal fun voiceLines(
    turns: List<Pair<Role, String>>,
    partialUser: String,
    partialAnswer: String,
): List<VoiceLine> = buildList {
    turns.forEach { (role, text) -> add(VoiceLine(role == Role.USER, text)) }
    if (partialUser.isNotBlank()) add(VoiceLine(mine = true, text = partialUser, draft = true))
    if (partialAnswer.isNotBlank()) add(VoiceLine(mine = false, text = partialAnswer, draft = true))
}
