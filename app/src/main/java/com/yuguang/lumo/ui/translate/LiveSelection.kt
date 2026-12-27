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
    private const val GAPS = "|skip="
    fun option(voice: String, stableLength: Int, gaps: List<IntRange> = emptyList()): String {
        val extra = if (gaps.isEmpty()) "" else GAPS + gaps.joinToString(",") { "${it.first}-${it.last}" }
        return voice + SEP + stableLength + extra
    }
    fun voice(option: String): String = option.substringBefore(SEP)
    fun legacy(option: String): Boolean = SEP !in option

    fun confirmed(source: String, option: String): String {
        if (legacy(option)) return source
        val limit = option.substringAfter(SEP).substringBefore(GAPS).toIntOrNull() ?: return ""
        if (limit !in 0..source.length || (limit > 0 && limit < source.length && source[limit] != '\n')) return ""
        if (GAPS !in option) return source.take(limit)
        // Unfinished recognition before a reconnect remains readable, never a meeting decision.
        var cursor = 0
        val stable = StringBuilder()
        for (span in option.substringAfter(GAPS).split(',')) {
            val first = span.substringBefore('-').toIntOrNull() ?: return ""
            val last = span.substringAfter('-', "").toIntOrNull() ?: return ""
            if (first < cursor || last < first || last >= limit - 1 ||
                (first > 0 && source[first - 1] != '\n') || source[last + 1] != '\n') return ""
            stable.append(source, cursor, first)
            cursor = last + 2
        }
        return stable.append(source, cursor, limit).toString().trimEnd()
    }
}
