package com.yuguang.lumo.data.remote

import com.yuguang.lumo.R
import kotlinx.coroutines.flow.MutableStateFlow

/** Device-local, one attempt per route. No credentials, transcripts or raw error strings. */
internal enum class SpeechStage(val label: Int) {
    CONNECTING(R.string.speech_stage_connecting),
    OPEN(R.string.speech_stage_open),
    READY(R.string.speech_stage_ready),
    NETWORK(R.string.speech_stage_network),
    UPSTREAM(R.string.speech_stage_upstream),
    CLOSED(R.string.speech_stage_closed),
    TIMEOUT(R.string.speech_stage_timeout),
    STOPPED(R.string.speech_stage_stopped),
}

internal data class SpeechStep(val revision: Long, val stage: SpeechStage, val code: Int? = null, val reached: SpeechStage = stage)

internal class SpeechConnectionTrace {
    val last = MutableStateFlow<SpeechStep?>(null)
    private var attempt = 0L

    @Synchronized fun begin(revision: Long): Attempt {
        last.value = SpeechStep(revision, SpeechStage.CONNECTING)
        return Attempt(++attempt, revision)
    }

    inner class Attempt(private val id: Long, private val revision: Long) {
        private var ended = false
        private var reached = SpeechStage.CONNECTING
        fun mark(stage: SpeechStage, code: Int? = null) = synchronized(this@SpeechConnectionTrace) {
            // AST failure frames can be decoded from the queue after the socket closes.
            if (id != attempt || (ended && stage != SpeechStage.UPSTREAM)) return@synchronized
            when (stage) {
                SpeechStage.CONNECTING, SpeechStage.OPEN, SpeechStage.READY -> reached = stage
                else -> ended = true
            }
            last.value = SpeechStep(revision, stage, code?.takeIf { it in 1..99_999_999 }, reached)
        }
    }
}
