package com.yuguang.lumo

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yuguang.lumo.data.local.AppDatabase
import com.yuguang.lumo.data.local.TranslationEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TranslationBulkDeleteTest {
    private fun historyRow(id: Long, kind: String = "TEXT") = TranslationEntity(
        id, kind, "en", "zh", "input $id", "译文 $id", "seed", 100,
    )

    @Test
    fun aLargeSnapshotDeletesOnlyTheChosenKindAndLeavesNewRowsAlone() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = database.translationDao()
            val ids = (1L..1_003L).toList()
            database.withTransaction {
                ids.forEach { id -> dao.insert(historyRow(id)) }
                dao.insert(historyRow(1_004, "LIVE"))
                dao.insert(historyRow(1_005, "PHOTO"))
                dao.insert(historyRow(1_006))
            }
            val count = dao.deleteSelected("TEXT", ids + listOf(1_004L, 1_005L, 1L))
            assertEquals(ids.size, count)
            assertEquals(0, dao.deleteSelected("TEXT", emptyList()))
            assertEquals(listOf(1_006L, 1_005L, 1_004L), dao.observeAll().first().map { it.id })
        } finally {
            database.close()
        }
    }

    @Test
    fun failingALaterChunkRollsBackTheEntireSelection() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = database.translationDao()
            val ids = (1L..501L).toList()
            database.withTransaction { ids.forEach { id -> dao.insert(historyRow(id)) } }
            database.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER reject_last BEFORE DELETE ON translations WHEN OLD.id = 501 " +
                    "BEGIN SELECT RAISE(ABORT, 'simulated cancellation'); END",
            )
            assertTrue(runCatching { dao.deleteSelected("TEXT", ids) }.isFailure)
            assertEquals(ids.size, dao.observeAll().first().size)
        } finally {
            database.close()
        }
    }
}
