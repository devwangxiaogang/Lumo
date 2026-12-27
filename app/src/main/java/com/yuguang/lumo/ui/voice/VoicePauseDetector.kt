package com.yuguang.lumo.ui.voice

/** A foreground, explicitly enabled microphone turn. The signal is the post-filter RMS / 6000.
 * It only decides when to release a normal press. It never opens a recorder or sends audio itself. */
internal class VoicePauseDetector(private val startedMs: Long) {
    enum class Decision { LISTEN, SUBMIT, CANCEL }

    private var firstLoud = -1L
    private var lastLoud = -1L
    private var count = 0
    private var voice = false
    private var floor = 0.015f
    private var done: Decision? = null

    fun sample(now: Long, level: Float, transcript: Boolean = false, answered: Boolean = false): Decision {
        done?.let { return it }
        val elapsed = (now - startedMs).coerceAtLeast(0)
        val signal = level.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
        val loud = signal >= maxOf(0.045f, floor * 2.3f)
        if (!voice && !loud) floor = (floor * .9f + signal * .1f).coerceIn(.008f, .055f)
        if (loud || transcript) {
            if (lastLoud == -1L || now - lastLoud > 320L) { count = 0; firstLoud = now }
            lastLoud = now
            count++
            if (transcript || (count >= 3 && now - firstLoud >= 145)) voice = true
        }
        val decision = when {
            answered -> Decision.SUBMIT
            !voice && elapsed >= 8_000L -> Decision.CANCEL
            voice && lastLoud >= 0L && now - lastLoud >= 1_050L -> Decision.SUBMIT
            // Uninterrupted noise must not create an endless series of automatic paid turns.
            elapsed >= 24_000L -> Decision.CANCEL
            else -> Decision.LISTEN
        }
        if (decision != Decision.LISTEN) done = decision
        return decision
    }
}
