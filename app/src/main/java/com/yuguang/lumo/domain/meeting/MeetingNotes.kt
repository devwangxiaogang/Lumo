package com.yuguang.lumo.domain.meeting

/** Each local suggestion carries the exact source sentence and a link to its original line. */
internal data class NoteExcerpt(val line: Int, val text: String, val kind: NoteKind)

internal enum class NoteKind { DECISION, TASK, REVIEW, HIGHLIGHT }

internal data class MeetingOutline(
    val sources: List<String>,
    val items: List<NoteExcerpt>,
) {
    val sections = NoteKind.entries.associateWith { kind -> items.filter { it.kind == kind } }
        .filterValues { it.isNotEmpty() }

    fun copyText(labels: Map<NoteKind, String>, checked: Set<NoteExcerpt>): String =
        sections.entries.joinToString("\n\n") { (kind, items) ->
            labels.getValue(kind) + "\n" + items.joinToString("\n") { item ->
                val mark = when {
                    kind != NoteKind.TASK -> "• "
                    item in checked -> "[x] "
                    else -> "[ ] "
                }
                "$mark[#" + item.line + "] " + item.text
            }
        }
}

/**
 * Extractive, not generative. Uncertain or negative language has precedence over action
 * words. The original line is always available, including content not promoted to the outline.
 */
internal object MeetingNotes {
    private val split = Regex("""(?<=[。！？；!?;])\s*|(?<=\.)\s+""")
    private val uncertain = Regex(
        """[?？]|(?:待确认|待定|未定|尚未|暂未|请问|不必|不要|请勿|先别|无需|不需要|不用|不再|不确定|不确认|不批准|取消|否决|考虑|暂缓|能否|是否|建议|可能|假如|如果|也许|(?:未|不|没(?:有)?)(?:决定|确认|同意|批准|通过|接受|确定|负责|发|交付))|\b(?:no|not|never|unless|if|maybe|might|could|should|would|tbc|tentative|pending|cancelled|canceled|proposed?|suggest(?:ed)?)\b|n['’]t\b""",
        RegexOption.IGNORE_CASE,
    )
    // An assignee or deadline can occur between the request and the verb, e.g. 请小李发明细。
    // Keep the match inside one clause and apply REVIEW first (请问 / 请不要 / 还未确认).
    private val task = Regex(
        """待办|后续需要|行动项|请[^，,。；;！？!?\n]{0,16}?(?:发|提交|提供|给|安排|整理|准备|完成|更新|回复|复核|跟进|处理|交付|确认|联系|检查|核对|补充|预订|通知|转交|修改|把)|负责|记得|务必|跟进|需要(?:在|于|把|发|提|安|整|准|完|更|复|回|跟)|(?:今天|明天|本周|下周|前)(?:发|提|交|整|完|更|复|回)|\b(?:todo|to-do|action items?|please|will (?:send|submit|check|deliver|follow|prepare|review|update|share)|must|need(?:s)? to|assigned to|responsible for)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val decision = Regex(
        """决定|已(?:经)?(?:确认|通过|敲定|同意|确定|批准)|最终|定于|定在|一致同意|结论|决议|\b(?:decision|approved|agreed|confirmed|decided|resolved|finalized)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val filler = Regex("""^(?:嗯+|好的?|谢谢|收到|你好|ok(?:ay)?|thanks?|yes|hello|hi)[。.！!,，\s]*$""", RegexOption.IGNORE_CASE)
    private val important = Regex("""\d|时间|金额|费用|日期|交付|截止|预算|风险|due|budget|risk""", RegexOption.IGNORE_CASE)

    fun classify(phrase: String): NoteKind = when {
        uncertain.containsMatchIn(phrase) -> NoteKind.REVIEW
        task.containsMatchIn(phrase) -> NoteKind.TASK
        decision.containsMatchIn(phrase) -> NoteKind.DECISION
        else -> NoteKind.HIGHLIGHT
    }

    fun extract(transcript: String): MeetingOutline {
        val sources = transcript.lineSequence().map(String::trim).filter(String::isNotBlank).toList()
        val seen = hashSetOf<String>()
        val excerpts = mutableListOf<NoteExcerpt>()
        val highlights = mutableListOf<NoteExcerpt>()
        sources.forEachIndexed { i, line ->
            for (part in split.splitToSequence(line)) {
                val phrase = part.trim()
                if (phrase.isEmpty() || filler.matches(phrase) || !seen.add(phrase)) continue
                val kind = classify(phrase)
                val item = NoteExcerpt(i + 1, phrase, kind)
                if (kind == NoteKind.HIGHLIGHT) highlights.add(item) else excerpts.add(item)
            }
        }
        // Preserve every identified action or question. Only ordinary excerpts are condensed.
        val picks = (highlights.filter { important.containsMatchIn(it.text) }.take(5) + highlights.take(5))
            .distinct().take(5).sortedBy { it.line }
        if (excerpts.isEmpty() && picks.isEmpty() && sources.isNotEmpty()) {
            excerpts += NoteExcerpt(1, sources.first(), NoteKind.HIGHLIGHT)
        }
        return MeetingOutline(sources, excerpts + picks)
    }
}
