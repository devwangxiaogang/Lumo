package com.yuguang.lumo

import com.yuguang.lumo.domain.meeting.MeetingNotes
import com.yuguang.lumo.domain.meeting.NoteKind
import com.yuguang.lumo.ui.translate.LiveSelection
import com.yuguang.lumo.ui.translate.LiveTranscript
import com.yuguang.lumo.ui.translate.commitLine
import org.junit.Assert.*
import org.junit.Test

class MeetingNotesTest {
    @Test fun finalDedupOnlyMergesConsecutiveExactCopiesOrPunctuationUpdates() {
        val prior = "原句\n一起吃饭"
        assertEquals(prior, commitLine(prior, "一起吃饭"))
        assertEquals(prior, commitLine(prior, "  "))
        assertEquals("原句\n一起吃饭。", commitLine(prior, "一起吃饭。"))
        assertEquals("原句\n一起吃饭\n原句", commitLine(prior, "原句"))
    }

    @Test fun similarFinalsCannotEraseNegationAmountsOrQuestions() {
        assertEquals("不要接受报价\n接受报价", commitLine("不要接受报价", "接受报价"))
        assertEquals("报价 240\n报价 2400", commitLine("报价 240", "报价 2400"))
        assertEquals("Send it?\nSend it.", commitLine("Send it?", "Send it."))
        assertEquals("Please stop.\nPlease stop now.", commitLine("Please stop.", "Please stop now."))
    }

    @Test fun selectedSourceContainsOnlyCommittedLinesInOriginalOrder() {
        val picker = LiveSelection.latest("old\nsecond\n\nthird\nlast\n", "en")!!
        assertEquals(listOf("second", "third", "last"), picker.lines)
        assertEquals("", picker.source(0))
        assertEquals("second\nlast", picker.source(5))
        assertEquals("third", picker.source(2))
        assertEquals("en", picker.language)
        assertNull(LiveSelection.latest("\n \t", "zh"))
    }

    @Test fun unconfirmedEndingIsReadableButExcludedFromNotes() {
        val stable = "星期一 16:00 见。\nPlease send a timeline."
        val source = stable + "\n已同意付款"
        val option = LiveTranscript.option("FEMALE", stable.length)
        assertEquals("FEMALE", LiveTranscript.voice(option))
        assertFalse(LiveTranscript.legacy(option))
        val confirmed = LiveTranscript.confirmed(source, option)
        assertEquals(stable, confirmed)
        assertFalse(MeetingNotes.extract(confirmed).sections.containsKey(NoteKind.DECISION))
        assertEquals("", LiveTranscript.confirmed(source, LiveTranscript.option("FEMALE", 0)))
    }

    @Test fun malformedBoundariesCannotSilentlyPromotePartialText() {
        for (value in listOf("-3", "2", "400", "abc", "1.0", "")) {
            assertEquals("", LiveTranscript.confirmed("question", "FEMALE|final=$value"))
        }
        assertTrue(LiveTranscript.legacy("CLONE"))
        assertEquals("question", LiveTranscript.confirmed("question", "CLONE"))
    }

    @Test fun decisionsTasksAndQuestionsRetainExactOrigins() {
        val input = "已确认周五演示。请小李发明细。\n\n报价是否已经确认？\nBudget: 2,040.50 USD."
        val notes = MeetingNotes.extract(input)
        assertEquals(3, notes.sources.size)
        assertEquals("已确认周五演示。", notes.sections.getValue(NoteKind.DECISION).single().text)
        assertEquals("请小李发明细。", notes.sections.getValue(NoteKind.TASK).single().text)
        assertEquals(2, notes.sections.getValue(NoteKind.REVIEW).single().line)
        assertEquals("Budget: 2,040.50 USD.", notes.sections.getValue(NoteKind.HIGHLIGHT).single().text)
        notes.items.forEach { assertTrue(notes.sources[it.line - 1].contains(it.text)) }
    }

    @Test fun namedAssigneeCanPrecedeTheVerbButQuestionsAndNegationsRemainOpen() {
        val notes = MeetingNotes.extract("请小李明天上午九点前发明细。\n请 Alex 更新议程。\n请问小李发明细了吗？\n请小李不要发明细。\n还未确认交付。")
        assertEquals(listOf(1, 2), notes.sections.getValue(NoteKind.TASK).map { it.line })
        assertEquals(listOf(3, 4, 5), notes.sections.getValue(NoteKind.REVIEW).map { it.line })
        assertFalse(notes.sections.containsKey(NoteKind.DECISION))
    }

    @Test fun negationAndUncertaintyOverrideActionAndDecisionLanguage() {
        for (phrase in listOf(
            "还没有决定。", "是否已经同意？", "暂时不要发合同。", "如果最终通过，就发通知。",
            "We have not approved the plan.", "The proposed decision is pending.",
            "Please do not pay.", "Could we agree to these terms?", "Don't send it.",
        )) {
            assertEquals(phrase, NoteKind.REVIEW, MeetingNotes.classify(phrase))
        }
    }

    @Test fun checkmarksOnlyAffectExplicitExportAndNeverSource() {
        val text = "We agreed to meet on Friday.\nPlease send the quote.\nPlease send the quote."
        val notes = MeetingNotes.extract(text)
        val labels = NoteKind.entries.associateWith { it.name }
        val item = notes.sections.getValue(NoteKind.TASK).single()
        assertTrue(notes.copyText(labels, emptySet()).contains("[ ] [#2] Please send the quote."))
        assertTrue(notes.copyText(labels, setOf(item)).contains("[x] [#2] Please send the quote."))
        assertEquals(text, notes.sources.joinToString("\n"))
    }

    @Test fun longMeetingsKeepExplicitInstructionsAndLastOriginal() {
        val lines = List(1000) { "普通资料 $it。" } + listOf("最后请发清单。", "请发明细。")
        val notes = MeetingNotes.extract(lines.joinToString("\n"))
        assertEquals(lines.last(), notes.sources.last())
        assertEquals(1002, notes.sections.getValue(NoteKind.TASK).last().line)
        assertEquals(5, notes.sections.getValue(NoteKind.HIGHLIGHT).size)
    }

    @Test fun blankAndCasualInputsDoNotInventDecisions() {
        assertTrue(MeetingNotes.extract(" \n").items.isEmpty())
        assertEquals(setOf(NoteKind.HIGHLIGHT), MeetingNotes.extract("谢谢。\nOK!").sections.keys)
        assertEquals(NoteKind.TASK, MeetingNotes.classify("We will send the documents."))
    }
}
