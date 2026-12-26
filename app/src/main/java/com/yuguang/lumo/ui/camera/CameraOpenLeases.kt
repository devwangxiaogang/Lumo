package com.yuguang.lumo.ui.camera

/** Main-looper ownership. A reopened lens has a fresh token, even on the same surface. */
internal class CameraOpenLeases<S : Any> {
    class Lease<S>(val surface: S, val front: Boolean)
    private var current: Lease<S>? = null

    fun matches(surface: S, front: Boolean): Boolean =
        current?.let { it.surface === surface && it.front == front } ?: false

    fun start(surface: S, front: Boolean): Lease<S> =
        Lease(surface, front).also { current = it }

    fun owns(lease: Lease<S>): Boolean = current === lease
    fun clear() { current = null }
}
