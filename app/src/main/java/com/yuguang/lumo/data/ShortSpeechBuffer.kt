package com.yuguang.lumo.data

import java.io.ByteArrayOutputStream

/** Hold very short utterances until synthesis succeeds. Longer audio streams as usual. */
internal class ShortSpeechBuffer(text: String, private val output: (ByteArray) -> Unit) {
    private var pending = if (text.codePointCount(0, text.length) <= MAX_CODE_POINTS) ByteArrayOutputStream() else null

    fun write(bytes: ByteArray) {
        val buffer = pending
        if (buffer != null && bytes.size <= MAX_BYTES - buffer.size()) {
            buffer.write(bytes)
        } else {
            flush()
            output(bytes)
        }
    }

    fun takeComplete(): ByteArray? {
        val buffer = pending ?: return null
        pending = null
        return if (buffer.size() > 0) buffer.toByteArray() else null
    }

    fun flush() {
        takeComplete()?.let(output)
    }

    internal companion object {
        const val MAX_CODE_POINTS = 20
        const val MAX_BYTES = 24_000 * 2 * 4 // 4 seconds of mono PCM16
    }
}
