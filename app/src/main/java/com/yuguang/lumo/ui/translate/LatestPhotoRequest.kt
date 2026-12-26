package com.yuguang.lumo.ui.translate

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Main-thread owner: cancellation saves work; the generation check protects UI and history
 * even when the old provider completes after cancellation or the same URI is reselected. */
internal class LatestPhotoRequest {
    private val generation = TranslationGeneration()
    private var job: Job? = null

    fun invalidate() {
        generation.invalidate()
        job?.cancel()
        job = null
    }

    fun <T> start(scope: CoroutineScope, load: suspend () -> T, commit: suspend (T) -> Unit) {
        invalidate()
        val token = generation.now()
        job = scope.launch {
            val result = load()
            if (generation.isCurrent(token)) commit(result)
        }
    }
}
