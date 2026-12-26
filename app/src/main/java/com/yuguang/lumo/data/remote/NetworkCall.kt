package com.yuguang.lumo.data.remote

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.Response

/** Cancel a blocking OkHttp exchange while a superseded request is still reading.
 * Waiting for the parent job's completion here would wait for the socket itself.
 * Callers already run on Dispatchers.IO. The response is owned by this block. */
internal suspend inline fun <T> Call.useCancellable(block: (Response) -> T): T {
    val context = currentCoroutineContext()
    context.ensureActive()
    val owner = context.job
    val call = this
    val watcher = CoroutineScope(context).launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            if (!owner.isActive) call.cancel()
        }
    }
    try {
        return execute().use(block)
    } catch (error: java.io.IOException) {
        context.ensureActive()
        throw error
    } finally {
        watcher.cancel()
    }
}
