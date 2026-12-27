package com.yuguang.lumo

import com.yuguang.lumo.data.local.TranslationEntity
import com.yuguang.lumo.domain.model.SpeechTier
import com.yuguang.lumo.ui.translate.TranslationCadence
import com.yuguang.lumo.ui.translate.TranslationInputChange
import com.yuguang.lumo.ui.translate.TranslationKey
import com.yuguang.lumo.ui.translate.TranslationPreviewCache
import com.yuguang.lumo.ui.translate.TranslationQueue
import com.yuguang.lumo.ui.translate.TranslationReplySource
import com.yuguang.lumo.ui.translate.TranslationWordEdit
import com.yuguang.lumo.ui.translate.selectedHistoryIds
import com.yuguang.lumo.ui.translate.translationHistoryMatches
import com.yuguang.lumo.ui.translate.translationDurations
import com.yuguang.lumo.ui.translate.translationMatches
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationWorkbenchTest {
    private val key = TranslationKey("Can I pay by card?", "en", "zh", "seed", SpeechTier.PAID, 5)

    @Test fun aReplySnapshotBelongsToExactlyOneLoginAndGateway() {
        val source = TranslationReplySource("Only the original", "en", 4L, 7L)
        assertTrue(source.matches(4L, 7L))
        assertFalse(source.matches(5L, 7L))
        assertFalse(source.matches(4L, 8L))
        assertFalse(source.toString().contains("Only the original"))
    }

    @Test fun composingNeverTriggersACommittedChangeUntilTheImeFinishes() {
        fun change(from: String, fromIme: Boolean, to: String, ime: Boolean) =
            TranslationInputChange.classify(from, fromIme, to, ime)
        assertEquals(TranslationInputChange.Composing, change("", false, "ni", true))
        assertEquals(TranslationInputChange.Composing, change("ni", true, "你好", true))
        assertEquals(TranslationInputChange.Committed, change("你好", true, "你好", false))
        assertEquals(TranslationInputChange.Selection, change("你好", false, "你好", false))
        assertEquals(TranslationInputChange.Selection, change("你好 ", false, " 你好", false))
        assertEquals(TranslationInputChange.Cleared, change("你好", false, "  ", false))
        assertEquals(TranslationInputChange.Composing, change("hello", false, "hello", true))
        assertEquals(TranslationInputChange.Cleared, change("ni", true, "", false))
    }

    @Test fun previewCadenceTreatsSupplementaryCharactersAsOneAndProtectsBursts() {
        val policy = TranslationCadence()
        assertEquals(250L, policy.delayMs("🙂".repeat(40), 0))
        assertEquals(600L, policy.delayMs("🙂".repeat(41), 800))
        assertEquals(600L, policy.delayMs("Hello\nWorld", 1_600))
        repeat(6) { assertEquals(250L, policy.delayMs("短句", 2_000L + it * 50)) }
        assertEquals(600L, policy.delayMs("继续改", 2_300))
        assertEquals(250L, policy.delayMs("停笔了", 3_000))
        policy.dispatched(3_260)
        assertEquals(600L, policy.delayMs("刚发过请求", 3_500))
        assertEquals(250L, policy.delayMs("下一句", 5_500))
    }

    @Test fun timingSeparatesTypingDelayFromTheActualExplicitOrCachedRequest() {
        val preview = translationDurations(100, 105, 355, 1_100)
        assertEquals(1_000L, preview.inputToReadyMs)
        assertEquals(250L, preview.waitMs)
        assertEquals(745L, preview.requestMs)
        assertEquals(995L, preview.readyMs)
        val explicit = translationDurations(100, 5_000, 5_010, 5_410)
        assertEquals(5_310L, explicit.inputToReadyMs)
        assertEquals(410L, explicit.readyMs)
        val cached = translationDurations(0, 200, null, 203)
        assertEquals(0L, cached.requestMs)
        assertEquals(3L, cached.inputToReadyMs)
    }

    @Test fun explicitSubmitPromotesAnExistingPreviewWithoutAnotherGeneration() {
        val queue = TranslationQueue()
        val preview = queue.acquire(key, save = false)
        assertFalse(preview.saveRequested)
        assertSame(preview, queue.acquire(key, save = true))
        assertSame(preview, queue.acquire(key, save = true))
        assertSame(preview, queue.acquire(key, save = false))
        assertTrue(preview.saveRequested)
        assertTrue(queue.finish(preview))
        assertFalse(queue.finish(preview))
        assertNull(queue.active)
    }

    @Test fun supersededOrCancelledResponseCannotBecomeCurrentAgain() {
        val queue = TranslationQueue()
        val first = queue.acquire(key, save = false)
        val second = queue.acquire(key.copy(text = "Hello"), save = true)
        val third = queue.acquire(key, save = false)
        assertNotSame(first, third)
        assertFalse(queue.finish(second))
        assertFalse(queue.finish(first))
        assertTrue(queue.finish(third))
        val cancelled = queue.acquire(key, save = true)
        queue.invalidate()
        assertFalse(queue.finish(cancelled))
        assertNull(queue.active)
    }

    @Test fun inFlightRequestsRequireAnExactRouteLanguageAndModel() {
        for (different in listOf(
            key.copy(model = "other"),
            key.copy(revision = 6),
            key.copy(sessionRevision = 1),
            key.copy(source = "fr"),
            key.copy(target = "ja"),
            key.copy(tier = SpeechTier.FREE),
        )) {
            val queue = TranslationQueue()
            val original = queue.acquire(key, save = false)
            val next = queue.acquire(different, save = true)
            assertNotSame(original, next)
            assertFalse(queue.finish(original))
            assertTrue(queue.finish(next))
        }
    }

    @Test fun previewExpiresAtTheExistingBoundaryAndUsesLeastRecentlyUsedEviction() {
        val cache = TranslationPreviewCache()
        val keys = (0..16).map { key.copy(text = "line $it") }
        keys.take(16).forEach { cache.put(it, "preview", 0) }
        assertEquals("preview", cache.get(keys[0], 5))
        assertNull(cache.get(keys[0].copy(sessionRevision = 9), 5))
        cache.put(keys.last(), "last", 12)
        assertNull(cache.get(keys[1], 13))
        assertEquals("preview", cache.get(keys[0], 90_000))
        assertNull(cache.get(keys[0], 90_001))
        cache.clear()
        assertNull(cache.get(keys.last(), 15))
    }

    @Test fun replaceTheSelectedOccurrenceOnlyAndRejectAnOutdatedDialog() {
        val text = "寄存两件行李。寄存费用为 0。"
        val matches = translationMatches(text, "寄存")
        assertEquals(2, matches.size)
        val edit = TranslationWordEdit(text, matches.last(), "寄存", "保管")
        assertEquals("寄存两件行李。保管费用为 0。", edit.applyTo(text))
        assertNull(edit.applyTo("$text 更正"))
        assertNull(edit.copy(start = -1).applyTo(text))
        assertNull(edit.copy(start = text.length).applyTo(text))
        assertNull(edit.copy(replacement = " ").applyTo(text))
        assertTrue(translationMatches(text, "").isEmpty())
        assertEquals(listOf(0, 3), translationMatches("a.*a.*", "a.*"))
    }

    @Test fun filterAndConfirmationCannotExpandADeletionSnapshot() {
        fun row(id: Long, text: String, translated: String) = TranslationEntity(
            id, "TEXT", "en", "zh", text, translated, "seed", 100L,
        )
        val before = listOf(row(1, "bag", "行李"), row(2, "time", "时间"), row(3, "Bags", "行李"))
        val visible = translationHistoryMatches(before, "  bAg ")
        assertEquals(listOf(1L, 3L), visible.map { it.id })
        assertEquals(visible, translationHistoryMatches(before, "行李"))
        val chosen = selectedHistoryIds(visible, setOf(1L, 2L, 3L))
        assertEquals(setOf(1L, 3L), chosen)
        val after = listOf(before[0], row(4, "bag", "行李"))
        assertEquals(setOf(1L), selectedHistoryIds(after, chosen))
        assertTrue(selectedHistoryIds(emptyList(), chosen).isEmpty())
        assertSame(before, translationHistoryMatches(before, "    "))
    }
}
