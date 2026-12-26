package com.yuguang.lumo.ui.quick

import com.yuguang.lumo.domain.model.StreamEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull

internal data class QuickTurn(val question: String, val answer: String, val provider: String, val model: String)

/** Main-thread confined. A streaming preview is never a completed, claimable turn. */
internal class QuickReplyHandoff {
    private var ready: QuickTurn? = null
    private var generation = 0L

    fun reset() { generation++; ready = null }

    val canClaim: Boolean get() = ready != null

    suspend fun receive(
        events: Flow<StreamEvent>, question: String, provider: String, model: String,
        preview: (String) -> Unit,
    ): String? {
        reset()
        val token = generation
        val reply = StringBuilder()
        val terminal = events.firstOrNull { event ->
            if (generation == token && event is StreamEvent.Delta) {
                reply.append(event.text)
                preview(reply.toString())
            }
            event is StreamEvent.Completed || event is StreamEvent.Failed
        }
        if (generation == token && terminal is StreamEvent.Completed && reply.isNotBlank() && question.isNotBlank()) {
            ready = QuickTurn(question, reply.toString(), provider, model)
        }
        return (terminal as? StreamEvent.Failed)?.message
    }

    fun retry(turn: QuickTurn) { ready = turn }

    fun claim(): QuickTurn? = ready.also { ready = null }
}
