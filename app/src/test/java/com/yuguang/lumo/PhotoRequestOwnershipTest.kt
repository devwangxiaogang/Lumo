package com.yuguang.lumo

import com.yuguang.lumo.ui.translate.LatestPhotoRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

class PhotoRequestOwnershipTest {
    // This fake deliberately returns after cancellation (unlike cancellable suspension).
    @Test
    fun lateMenuResponseCannotReplaceSignOrWriteMenuHistory() {
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        val requests = LatestPhotoRequest()
        val history = mutableListOf<String>()
        lateinit var menuReply: Continuation<String>
        requests.start(scope, load = { suspendCoroutine<String> { menuReply = it } }) { history.add(it) }
        requests.invalidate() // changed URI, before camera auto-translation
        assertFalse(menuReply.context[Job]!!.isActive)
        requests.start(scope, load = { "sign" }) { history.add(it) }
        menuReply.resume("menu")
        assertEquals(listOf("sign"), history)
    }

    @Test
    fun galleryReplacementWithoutRequestDoesNotPublishOldError() {
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        val requests = LatestPhotoRequest()
        lateinit var old: Continuation<Result<String>>
        val displayed = mutableListOf<Result<String>>()
        requests.start(scope, load = { suspendCoroutine<Result<String>> { old = it } }) { displayed.add(it) }
        requests.invalidate() // gallery replacement does not implicitly send
        old.resume(Result.failure(IllegalStateException("old photo failed")))
        assertEquals(0, displayed.size)
    }
}
