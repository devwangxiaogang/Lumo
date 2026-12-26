package com.yuguang.lumo

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yuguang.lumo.data.local.AppDatabase
import com.yuguang.lumo.domain.model.Role
import com.yuguang.lumo.ui.voice.persistVoiceSnapshot
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VoiceSnapshotStoreTest {
    @Test fun failedSecondTurnRollsBackAndCanBeRetriedAsOneConversation() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            AppDatabase::class.java,
        ).build()
        try {
            val turns = listOf(Role.USER to "synthetic question", Role.ASSISTANT to "synthetic answer")
            db.openHelper.writableDatabase.execSQL(
                """CREATE TRIGGER reject_voice_reply BEFORE INSERT ON messages
                    WHEN NEW.role = 'ASSISTANT' BEGIN SELECT RAISE(ABORT, 'test rejection'); END""",
            )
            assertTrue(runCatching { db.persistVoiceSnapshot("title", "FREE", "model", "persona", turns) }.isFailure)
            assertTrue(db.conversationDao().all().isEmpty())
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_voice_reply")
            val id = db.persistVoiceSnapshot("title", "FREE", "model", "persona", turns)
            val chat = requireNotNull(db.conversationDao().get(id))
            val messages = db.messageDao().list(id)
            assertEquals(turns.map { it.second }, messages.map { it.content })
            assertEquals(listOf(0L, messages.first().id), messages.map { it.parentId })
            assertEquals(messages.last().id, chat.leafMessageId)
            assertEquals(1, db.conversationDao().all().size)
        } finally { db.close() }
    }
}
