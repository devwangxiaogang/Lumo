package com.yuguang.lumo

import com.yuguang.lumo.ui.list.matchesAction
import com.yuguang.lumo.ui.quick.noteCategory
import com.yuguang.lumo.ui.review.Answer
import com.yuguang.lumo.ui.review.Recall
import com.yuguang.lumo.ui.review.ReviewQueue
import org.junit.Assert.*
import org.junit.Test

class StudyScheduleTest {
    @Test fun spacedIntervalsAndLapse() {
        val a = Recall().rate(Answer.GOOD, 1_000)
        assertEquals(1, a.days)
        val b = a.rate(Answer.GOOD, a.due)
        assertEquals(6, b.days)
        val c = b.rate(Answer.EASY, b.due)
        assertTrue(c.days > b.days)
        val lapse = c.rate(Answer.AGAIN, c.due)
        assertEquals(0, lapse.streak)
        assertEquals(600_000L, lapse.due - c.due)
        assertTrue(lapse.ease < c.ease)
    }

    @Test fun queuePrefersDueItemsAndIgnoresDeletedHistory() {
        val ids = listOf(8L, 7L, 5L)
        val plans = mapOf(1L to Recall(1), 7L to Recall(2_000), 5L to Recall(3_000))
        assertEquals(8L, ReviewQueue.choose(ids, plans, 100L).next)
        assertEquals(7L, ReviewQueue.choose(ids, plans, 2_000L).next)
        assertEquals(3, ReviewQueue.choose(ids, plans, 3_000L).due)
        assertEquals(ReviewQueue(null, 0, 2_000), ReviewQueue.choose(ids.drop(1), plans, 100L))
    }

    @Test fun scheduleHasBoundsAndRejectsCorruption() {
        var item = Recall()
        repeat(20) { item = item.rate(Answer.EASY, item.due) }
        assertEquals(365, item.days)
        assertEquals(item, Recall.decode(item.encode()))
        assertEquals(Recall(), Recall.decode("x"))
        assertEquals(Recall(), Recall.decode("1/4/9999/10"))
    }

    @Test fun quickSearchKeepsNavigationLocalAndClassifiesNotes() {
        assertTrue(matchesAction("翻译", "同传 翻译 translation", "  翻  译 "))
        assertTrue(matchesAction("语音", "Voice", "VOICE"))
        assertFalse(matchesAction("复习", "卡片", "天气"))
        assertEquals(R.string.note_tag_question, noteCategory("明天几点开会？"))
        assertEquals(R.string.note_tag_plan, noteCategory("明天发报价"))
        assertEquals(R.string.note_tag_idea, noteCategory("海边的蓝色旅店"))
    }
}
