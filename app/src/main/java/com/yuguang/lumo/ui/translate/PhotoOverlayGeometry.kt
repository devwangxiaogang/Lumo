package com.yuguang.lumo.ui.translate

internal data class PhotoFit(val left: Float, val top: Float, val width: Float, val height: Float) {
    /** Anchor in image pixels, not the surrounding letterbox. Overlay positions remain model estimates. */
    fun x(normalized: Float): Float = left + normalized.coerceIn(0f, 1f) * width
    fun y(normalized: Float): Float = top + normalized.coerceIn(0f, 1f) * height
}

internal fun fitPhoto(containerW: Float, containerH: Float, aspect: Float): PhotoFit {
    val width = minOf(containerW, containerH * aspect)
    val height = minOf(containerH, containerW / aspect)
    return PhotoFit((containerW - width) / 2, (containerH - height) / 2, width, height)
}
