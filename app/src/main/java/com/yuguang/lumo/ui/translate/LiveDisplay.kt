package com.yuguang.lumo.ui.translate

/** Never infer a voice mode from an absent, stale or unrelated Android permission request. */
internal data class MicRequest(val tab: TranslateTab, val revision: Long) {
    fun matches(state: TranslateUiState, currentRevision: Long): Boolean =
        revision == currentRevision && tab == state.tab && tab != TranslateTab.Photo &&
            state.livePhase != LivePhase.Connecting && state.livePhase != LivePhase.Listening &&
            state.facePhase != LivePhase.Connecting && state.facePhase != LivePhase.Listening
}

/** One status takes precedence. A socket opening or a microphone warming up is not listening. */
internal enum class LiveDisplay {
    IDLE, CONNECTING, PREPARING, READY, LISTENING, PLAYING, RENEWING, RECOVERING, ENDED,
}

internal fun liveDisplay(
    phase: LivePhase,
    monitor: LiveMonitor,
    hearing: Boolean,
): LiveDisplay = when {
    phase == LivePhase.Idle -> LiveDisplay.IDLE
    phase == LivePhase.Ended -> LiveDisplay.ENDED
    monitor.renewing -> LiveDisplay.RENEWING
    monitor.reconnecting -> LiveDisplay.RECOVERING
    phase == LivePhase.Connecting -> LiveDisplay.CONNECTING
    !monitor.micReady -> LiveDisplay.PREPARING
    monitor.playing && !monitor.captionsOnly -> LiveDisplay.PLAYING
    monitor.waitingForSpeech || !hearing -> LiveDisplay.READY
    else -> LiveDisplay.LISTENING
}

internal fun inputBars(phase: LivePhase, monitor: LiveMonitor): Int {
    if (!monitor.micReady || phase == LivePhase.Idle || phase == LivePhase.Ended) return 0
    return (monitor.inputLevel.coerceIn(0, 100) + 9) / 10
}

/**
 * A finalized caption is immutable, except that trailing punctuation may still arrive. Keep
 * earlier strings by reference when just the last line changes. A replaced session rebuilds.
 */
internal class FinalCaptions {
    private var snapshot = ""
    private var rows = emptyList<String>()

    fun lines(text: String): List<String> {
        if (text == snapshot) return rows
        val append = snapshot.isNotEmpty() && text.startsWith(snapshot) &&
            text.getOrNull(snapshot.length) == '\n'
        val start = snapshot.lastIndexOf('\n') + 1
        val amendLast = !append && start > 0 && snapshot.substring(start).isNotBlank() && rows.isNotEmpty() && text.regionMatches(0, snapshot, 0, start)
        val from = when {
            append -> snapshot.length + 1
            amendLast -> start
            else -> 0
        }
        val result = ArrayList<String>(rows.size + 1)
        if (append) result.addAll(rows)
        else if (amendLast) result.addAll(rows.subList(0, rows.lastIndex))
        text.substring(from).lineSequence().filter { it.isNotBlank() }.forEach(result::add)
        snapshot = text
        rows = result
        return result
    }
}
