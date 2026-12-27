package com.yuguang.lumo.ui.voice

/** One foreground exchange. A commit acknowledges the upload; only text or audio is an answer. */
internal class VoiceReply(val microphone: Boolean, interrupted: Boolean) {
    enum class Outcome { COMPLETE, NO_SPEECH, NO_ANSWER }

    private var currentInput = !interrupted
    private var cancellationSeen = false
    private var submitted = !microphone
    private var acknowledged = false
    private var recognized = false
    private var endedBeforeAck = false
    private var finalTranscript = ""
    private var hasText = false
    private var hasAudio = false
    private var audioEnded = false
    private var ended = false
    val open get() = !ended
    val answered get() = hasText || hasAudio
    val waiting get() = submitted && !answered && open
    val expectingOutput get() = open && !audioEnded

    fun submit() { submitted = true }

    fun committed() {
        // Before local release this can be an acknowledgement of the previous query.
        if (submitted && microphone) {
            currentInput = true
            acknowledged = true
        }
    }

    // A provider can decide that speech ended just before acknowledging our
    // manual commit. Give later speech a chance before resolving an empty turn.
    val pendingEmptyEnd get() = endedBeforeAck && acknowledged && waiting && !recognized

    fun recognitionStarted() {
        if (microphone && cancellationSeen) currentInput = true
        if (currentInput) endedBeforeAck = false
    }

    // A cancelled response can still emit a queued audio delta before
    // response.done. The cancellation receipt alone cannot open the gate.
    fun cancellationReceived() {
        if (!currentInput) cancellationSeen = true
    }

    val acceptsEvents get() = open && currentInput

    // Old ASR finals may arrive after the next press, before the provider
    // acknowledges our cancellation. A transcript alone is not a boundary.
    fun previousResponseEnded() {
        currentInput = true
    }

    fun transcript(text: String, final: Boolean): Boolean {
        if (!acceptsEvents || !microphone || text.isBlank()) return false
        recognized = true
        if (final) finalTranscript = text.trim()
        return true
    }

    /** A cancelled press must never put a provisional turn in saved conversations. */
    fun takeTranscript(): String? {
        if (!submitted || finalTranscript.isEmpty()) return null
        return finalTranscript.also { finalTranscript = "" }
    }

    fun acceptAudio(): Boolean {
        if (!expectingOutput || !currentInput) return false
        hasAudio = true
        return true
    }

    fun endAudio(): Boolean {
        if (!expectingOutput || !hasAudio) return false
        audioEnded = true
        return true
    }

    fun acceptText(): Boolean {
        if (ended || !currentInput) return false
        hasText = true
        return true
    }

    fun finish(): Outcome? {
        if (ended) return null
        if (!currentInput) {
            previousResponseEnded()
            return null
        }
        if (!submitted && !answered) return null
        if (microphone && !acknowledged && !recognized && !answered) {
            endedBeforeAck = true
            return null
        }
        ended = true
        return when {
            answered -> Outcome.COMPLETE
            microphone && !recognized -> Outcome.NO_SPEECH
            else -> Outcome.NO_ANSWER
        }
    }
}

/** One per socket. Match acknowledgements to actual commits, including
 * a late acknowledgement for an interrupted turn. Never queue audio here. */
internal class VoiceCommits {
    private val pending = ArrayDeque<VoiceReply>()

    fun submitted(turn: VoiceReply, sentCommit: Boolean) {
        turn.submit()
        if (sentCommit) pending.addLast(turn)
    }

    fun acknowledge(current: VoiceReply?): Boolean {
        val owner = pending.removeFirstOrNull() ?: return false
        if (owner !== current || !owner.open) return false
        owner.committed()
        return true
    }

    fun clear() = pending.clear()
}

/** If the user stops manually, the old wire boundary can arrive in between questions. */
internal class VoiceReplyBoundary {
    private var awaitingEnd = false
    private var cancellationSeen = false

    fun interrupt() {
        awaitingEnd = true
        cancellationSeen = false
    }

    fun cancellationReceived() {
        if (awaitingEnd) cancellationSeen = true
    }

    fun start(microphone: Boolean): VoiceReply {
        val turn = VoiceReply(microphone, interrupted = awaitingEnd)
        if (cancellationSeen) turn.cancellationReceived()
        clear()
        return turn
    }

    fun clear() {
        awaitingEnd = false
        cancellationSeen = false
    }
}
