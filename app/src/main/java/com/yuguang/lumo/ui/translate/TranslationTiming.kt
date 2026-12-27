package com.yuguang.lumo.ui.translate

import android.os.SystemClock
import android.util.Log
import com.yuguang.lumo.BuildConfig
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Local durations only. No text, identifiers from the device/account, language pair or credentials. */
internal data class TranslationDurations(
    val inputToReadyMs: Long,
    val waitMs: Long,
    val requestMs: Long,
    val readyMs: Long,
)

internal fun translationDurations(
    confirmed: Long,
    triggered: Long,
    dispatched: Long?,
    received: Long,
): TranslationDurations {
    val start = if (confirmed > 0L) confirmed else triggered
    val queuedUntil = dispatched ?: received
    return TranslationDurations(
        inputToReadyMs = (received - start).coerceAtLeast(0L),
        waitMs = (queuedUntil - triggered).coerceAtLeast(0L),
        requestMs = (received - queuedUntil).coerceAtLeast(0L),
        readyMs = (received - triggered).coerceAtLeast(0L),
    )
}

private val debugSequence = AtomicLong()

/**
 * Fired only for a current, complete result. A cache hit has no service request.
 * Drawing is measured once even if the result is re-composed, scrolled or revisited later.
 */
internal fun translationDrawProbe(
    confirmed: Long,
    triggered: Long,
    dispatched: Long?,
    received: Long,
    explicit: Boolean,
    promoted: Boolean = false,
): (() -> Unit)? {
    if (!BuildConfig.DEBUG) return null
    val id = debugSequence.incrementAndGet()
    val source = if (dispatched == null) "memory" else "service"
    val trigger = when {
        promoted -> "preview_saved"
        explicit -> "explicit"
        else -> "preview"
    }
    val timing = translationDurations(confirmed, triggered, dispatched, received)
    Log.d(
        "LumoPerf",
        "translation=ready seq=$id path=$source trigger=$trigger " +
            "inputToReadyMs=${timing.inputToReadyMs} waitMs=${timing.waitMs} " +
            "requestMs=${timing.requestMs} readyMs=${timing.readyMs}",
    )
    val drawn = AtomicBoolean()
    return {
        if (drawn.compareAndSet(false, true)) {
            val drawMs = (SystemClock.elapsedRealtime() - received).coerceAtLeast(0L)
            Log.d(
                "LumoPerf",
                "translation=drawn seq=$id drawMs=$drawMs " +
                    "triggerToDrawMs=${timing.readyMs + drawMs} inputToDrawMs=${timing.inputToReadyMs + drawMs}",
            )
        }
    }
}
