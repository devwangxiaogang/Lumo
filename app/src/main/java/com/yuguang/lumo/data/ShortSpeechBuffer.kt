package com.yuguang.lumo.data

import java.io.ByteArrayOutputStream

/** Hold short utterances until synthesis succeeds. Longer audio streams as usual. */
internal class ShortSpeechBuffer(text: String, private val output: (ByteArray) -> Unit) {
    private var pending = if (text.codePointCount(0, text.length) <= 60) ByteArrayOutputStream() else null

    fun write(bytes: ByteArray) {
        val buffer = pending
        if (buffer != null && bytes.size <= MAX_BYTES - buffer.size()) {
            buffer.write(bytes)
        } else {
            flush()
            output(bytes)
        }
    }

    fun flush() {
        val buffer = pending ?: return
        pending = null
        if (buffer.size() > 0) output(buffer.toByteArray())
    }

    private companion object {
        const val MAX_BYTES = 24_000 * 2 * 12 // 12 seconds of mono PCM16
    }
}
