package com.yuguang.lumo.ui.voice

import com.yuguang.lumo.domain.model.Role
import com.yuguang.lumo.domain.model.WireMessage

/**
 * Keep the latest complete context, without clipped sentences or abandoned drafts.
 * The newly transcribed question is independent of the context budget.
 */
internal fun voiceRecoveryMessages(
    persona: String,
    english: Boolean,
    history: List<Pair<Role, String>>,
    interrupted: Set<Int>,
    question: String,
): List<WireMessage> {
    val instruction = if (english) {
        " Answer the last question directly in one short spoken sentence when possible. Keep conditions, " +
            "numbers and negations. Do not repeat the question or use Markdown."
    } else {
        " 用简短的口语直接回答最后一问，能一句说清就只说一句。保留条件、数字和否定，不重复问题，不用 Markdown。"
    }
    val recent = ArrayDeque<WireMessage>()
    var budget = 1_600
    for (index in history.indices.reversed()) {
        if (recent.size >= 4) break
        if (index in interrupted) continue
        val (role, text) = history[index]
        if (role != Role.USER && role != Role.ASSISTANT || text.isBlank()) continue
        if (text.length > budget) break
        recent.addFirst(WireMessage(role, text))
        budget -= text.length
    }
    // A long or interrupted exchange may otherwise leave an orphaned answer in front.
    while (recent.firstOrNull()?.role == Role.ASSISTANT) recent.removeFirst()
    return buildList(recent.size + 2) {
        add(WireMessage(Role.SYSTEM, persona + instruction))
        addAll(recent)
        add(WireMessage(Role.USER, question.trim()))
    }
}
