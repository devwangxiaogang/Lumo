package com.yuguang.lumo.ui.translate

/** Temporary selection. Only committed SourceFinal lines may enter, in chronological order. */
internal class LiveSelection(val lines: List<String>, val language: String) {
    fun source(mask: Int): String = lines.filterIndexed { i, _ -> mask and (1 shl i) != 0 }
        .joinToString("\n")

    companion object {
        fun latest(committed: String, language: String): LiveSelection? {
            // Scan backwards, avoiding a split of the entire meeting on every partial.
            val recent = mutableListOf<String>()
            var end = committed.length
            while (end > 0 && recent.size < 3) {
                val start = committed.lastIndexOf('\n', startIndex = end - 1)
                val line = committed.substring(start + 1, end).trim()
                if (line.isNotBlank()) recent.add(line)
                end = start
            }
            return recent.takeIf { it.isNotEmpty() }?.let { LiveSelection(it.reversed(), language) }
        }
    }
}

/**
 * History keeps the original text, including an unfinished tail. Record its boundary in the
 * existing LIVE-only option string so it can still be read without becoming a meeting decision.
 * Legacy rows have no such boundary, so the UI labels their source as unverified.
 */
internal object LiveTranscript {
    private const val SEP = "|final="
    fun option(voice: String, stableLength: Int) = voice + SEP + stableLength
    fun voice(option: String): String = option.substringBefore(SEP)
    fun legacy(option: String): Boolean = SEP !in option

    fun confirmed(source: String, option: String): String {
        if (legacy(option)) return source
        val limit = option.substringAfter(SEP).toIntOrNull() ?: return ""
        if (limit !in 0..source.length || (limit > 0 && limit < source.length && source[limit] != '\n')) return ""
        return source.take(limit)
    }
}
