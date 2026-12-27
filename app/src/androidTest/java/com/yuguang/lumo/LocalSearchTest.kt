package com.yuguang.lumo

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yuguang.lumo.data.local.*
import com.yuguang.lumo.domain.LibrarySearch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalSearchTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val search = db.searchDao()
    private fun record(id: Long, phrase: String, target: String, kind: String = "TEXT") =
        TranslationEntity(id, kind, "en", "zh", phrase, target, "DEFAULT", id)

    @After fun close() { db.close() }

    @Test fun queryMatchesAllSourcesButNotHiddenDataOrFullScripts() = runBlocking {
        val needle = "Meet_10%!"
        db.translationDao().insert(record(1, "meet_10%!", "约时间"))
        db.translationDao().insert(record(2, "meetX100!", "different"))
        db.artifactDao().insert(ArtifactEntity(title = needle, code = "never return this", kind = "html", createdAt = 1, updatedAt = 1))
        db.memoryDao().insert(MemoryEntity(content = needle, createdAt = 1))
        db.memoryDao().insert(MemoryEntity(content = needle, createdAt = 2, enabled = false))
        val doc = KnowledgeDocEntity(title = "agenda", mime = "text/plain", charCount = 8, chunkCount = 1, enabled = true, createdAt = 3)
        db.knowledgeDao().insertDocument(doc, listOf(needle))
        db.knowledgeDao().insertDocument(doc.copy(enabled = false), listOf(needle))
        val hits = search.searchLibrary(LibrarySearch.likePattern(needle)).first()
        assertEquals(listOf("translation", "artifact", "memory", "knowledge"), hits.map { it.area })
        assertTrue(hits.none { it.detail.contains("never return") })
        assertEquals("agenda", hits.last().title)
    }

    @Test fun limitsSnippetsAndTappingOpensTheWholeRecord() = runBlocking {
        repeat(14) { n -> db.translationDao().insert(record(n + 1L, "注意" + "甲".repeat(500), "乙".repeat(300))) }
        val rows = search.searchLibrary(LibrarySearch.likePattern("注意")).first()
        assertEquals(listOf(14L, 13L, 12L, 11L), rows.map { it.id })
        assertTrue(rows.all { it.title.length <= 135 && it.detail.length <= 190 })
        assertEquals(502, search.observeTranslation(14).first()!!.sourceText.length)
        db.translationDao().delete(14)
        assertNull(search.observeTranslation(14).first())
    }

    @Test fun reviewUsesDistinctShortPhrasesOnly() = runBlocking {
        db.translationDao().insert(record(1, "Where?", "哪里？"))
        db.translationDao().insert(record(2, "Where?", "哪里？"))
        db.translationDao().insert(record(3, "Large", "甲".repeat(361)))
        db.translationDao().insert(record(4, "Conference", "同传内容", "LIVE"))
        db.translationDao().insert(record(5, "When?", "何时？"))
        assertEquals(listOf(5L, 1L), search.reviewIds())
        db.translationDao().delete(1)
        assertEquals(listOf(5L, 2L), search.reviewIds())
    }
}
