package com.yuguang.lumo

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yuguang.lumo.data.local.AppDatabase
import com.yuguang.lumo.ui.quick.QuickTurn
import com.yuguang.lumo.ui.quick.persistQuickTurn
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QuickTurnStoreTest {
    private lateinit var db: AppDatabase
    private val turn = QuickTurn("question", "complete answer", "CUSTOM", "model-at-send")

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            AppDatabase::class.java,
        ).allowMainThreadQueries().build()
    }
    @After fun close() = db.close()

    @Test fun persistsOnlyTheOriginalRouteAndCompleteActivePath() = runBlocking {
        val id = db.persistQuickTurn(turn)
        val chat = requireNotNull(db.conversationDao().get(id))
        val messages = db.messageDao().list(id)
        assertEquals(turn.model, chat.model)
        assertEquals(turn.provider, chat.provider)
        assertEquals(listOf(turn.question, turn.answer), messages.map { it.content })
        assertEquals(listOf("DONE", "DONE"), messages.map { it.status })
        assertEquals(listOf(0L, messages.first().id), messages.map { it.parentId })
        assertEquals(messages.last().id, chat.leafMessageId)
    }

    @Test fun failedSecondMessageRollsBackConversationAndFirstMessage() = runBlocking {
        db.openHelper.writableDatabase.execSQL(
            """CREATE TRIGGER reject_quick_reply BEFORE INSERT ON messages
                WHEN NEW.role = 'ASSISTANT' BEGIN SELECT RAISE(ABORT, 'test rejection'); END""",
        )
        val result = runCatching { db.persistQuickTurn(turn) }
        assertTrue(result.isFailure)
        assertTrue(db.conversationDao().all().isEmpty())
        db.openHelper.writableDatabase.query("SELECT count(*) FROM messages").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
        }
    }
}
