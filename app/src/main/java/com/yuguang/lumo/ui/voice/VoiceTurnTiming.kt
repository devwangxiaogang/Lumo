package com.yuguang.lumo.ui.voice

/** Debug-only per-press timings, entirely local. Never uses the words, recording or account ID. */
internal class VoiceTurnTiming(private val number: Int, private val start: Long) {
    enum class Stage {
        MIC_READY, RELEASED, COMMITTED, RECOGNIZED, TEXT_IN, AUDIO_IN, PLAYER_DRAINED,
        RECOVERY_REQUESTED, RECOVERY_TEXT, RECOVERY_FIRST_TOKEN, RECOVERY_SUBMITTED, RECOVERY_FAILED,
        EMPTY_INPUT, EMPTY_REPLY, INTERRUPTED, CANCELLED, TIMED_OUT, PLAYBACK_FAILED,
    }

    private val seen = BooleanArray(Stage.entries.size)
    private var released: Long? = null

    fun mark(stage: Stage, now: Long): String? {
        if (seen[stage.ordinal]) return null
        seen[stage.ordinal] = true
        if (stage == Stage.RELEASED) released = now
        val afterRelease = released?.let { " afterReleaseMs=${now - it}" }.orEmpty()
        return "turn=$number stage=$stage fromPressMs=${now - start}$afterRelease"
    }
}
