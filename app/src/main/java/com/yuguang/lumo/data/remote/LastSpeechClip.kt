package com.yuguang.lumo.data.remote

/** Bounded in-memory LRU cache for recent short utterances, process-only. The caller checks authorization before every read. */
internal class LastSpeechClip {
    private data class Key(val voice: String, val text: String)
    private class Clip(val audio: ByteArray, val at: Long)

    private var cachedRevision: Long = Long.MIN_VALUE
    private var totalBytes: Int = 0
    private val entries = LinkedHashMap<Key, Clip>(MAX_ENTRIES + 1, 0.75f, true)

    private fun clearLocked() {
        entries.clear()
        totalBytes = 0
    }

    private fun pruneExpiredLocked(now: Long) {
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val clip = iterator.next().value
            if (now - clip.at !in 0..TTL_NANOS) {
                totalBytes -= clip.audio.size
                iterator.remove()
            }
        }
    }

    @Synchronized fun store(revision: Long, voice: String, text: String, audio: ByteArray, now: Long) {
        if (audio.isEmpty() || audio.size > MAX_BYTES || audio.size % 2 != 0) return
        if (cachedRevision != revision) {
            clearLocked()
            cachedRevision = revision
        }
        pruneExpiredLocked(now)
        val key = Key(voice, text)
        entries.remove(key)?.let { totalBytes -= it.audio.size }
        val copy = audio.copyOf()
        entries[key] = Clip(copy, now)
        totalBytes += copy.size
        val iterator = entries.entries.iterator()
        while ((entries.size > MAX_ENTRIES || totalBytes > MAX_TOTAL_BYTES) && iterator.hasNext()) {
            val oldest = iterator.next().value
            totalBytes -= oldest.audio.size
            iterator.remove()
        }
    }

    @Synchronized fun read(revision: Long, voice: String, text: String, now: Long): ByteArray? {
        if (entries.isEmpty()) return null
        if (cachedRevision != revision) {
            clearLocked()
            return null
        }
        val key = Key(voice, text)
        val clip = entries[key] ?: return null
        if (now - clip.at !in 0..TTL_NANOS) {
            entries.remove(key)
            totalBytes -= clip.audio.size
            return null
        }
        return clip.audio.copyOf()
    }

    companion object {
        const val MAX_BYTES = 24_000 * 2 * 12
        const val MAX_ENTRIES = 8
        const val MAX_TOTAL_BYTES = 2 * 1024 * 1024
        const val TTL_NANOS = 90_000_000_000L
    }
}
