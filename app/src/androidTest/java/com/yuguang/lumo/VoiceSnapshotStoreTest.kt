package com.yuguang.lumo

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yuguang.lumo.data.local.AppDatabase
import com.yuguang.lumo.domain.model.Role
import com.yuguang.lumo.ui.voice.VoiceSnapshotChanged
import com.yuguang.lumo.ui.voice.VoiceSnapshotLink
import com.yuguang.lumo.ui.voice.persistVoiceSnapshot
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VoiceSnapshotStoreTest {
    @Test fun repeatedSavesExtendTheSameCallWithoutChangingArchiveOrPin() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            AppDatabase::class.java,
        ).build()
        try {
            val initial = listOf(Role.USER to "one", Role.ASSISTANT to "first")
            val more = initial + listOf(Role.USER to "two", Role.ASSISTANT to "second")
            val id = db.persistVoiceSnapshot("test", "FREE", "old", "persona", initial)
            val first = db.messageDao().list(id)
            val chat = requireNotNull(db.conversationDao().get(id))
            db.conversationDao().update(chat.copy(archived = true, pinned = true, title = "kept"))
            val updated = db.persistVoiceSnapshot("different", "FREE", "new", "persona", more, VoiceSnapshotLink(id, 2))
            assertEquals(id, updated)
            val current = requireNotNull(db.conversationDao().get(id))
            assertTrue(current.archived)
            assertTrue(current.pinned)
            assertEquals("kept", current.title)
            assertEquals("old", current.model)
            val messages = db.messageDao().list(id)
            assertEquals(first, messages.take(2))
            assertEquals(more.map { it.second }, messages.map { it.content })
            assertEquals(listOf(0L) + messages.dropLast(1).map { it.id }, messages.map { it.parentId })
            assertEquals(messages.last().id, current.leafMessageId)
            assertEquals(id, db.persistVoiceSnapshot("n", "FREE", "m", "persona", more, VoiceSnapshotLink(id, 4)))
            assertEquals(1, db.conversationDao().all().size)
            assertEquals(messages, db.messageDao().list(id))

            db.conversationDao().trash(listOf(id), 100L)
            val changed = runCatching {
                db.persistVoiceSnapshot("n", "FREE", "m", "persona", more + (Role.USER to "extra"), VoiceSnapshotLink(id, 4))
            }.exceptionOrNull()
            assertTrue(changed is VoiceSnapshotChanged)
            assertTrue(db.conversationDao().all().isEmpty())
            assertEquals(messages, db.messageDao().list(id))
        } finally { db.close() }
    }

    @Test fun failedAppendRollsBackAndNeverOverwritesAnEditedMessage() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            AppDatabase::class.java,
        ).build()
        try {
            val first = listOf(Role.USER to "one")
            val id = db.persistVoiceSnapshot("test", "FREE", "m", "persona", first)
            val saved = VoiceSnapshotLink(id, first.size)
            val original = db.messageDao().list(id).single()
            val extended = first + listOf(Role.ASSISTANT to "answer", Role.USER to "two")
            db.openHelper.writableDatabase.execSQL(
                """CREATE TRIGGER reject_voice_tail BEFORE INSERT ON messages
                    WHEN NEW.content = 'two' BEGIN SELECT RAISE(ABORT, 'test rejection'); END""",
            )
            assertTrue(runCatching { db.persistVoiceSnapshot("t", "FREE", "m", "persona", extended, saved) }.isFailure)
            assertEquals(listOf(original), db.messageDao().list(id))
            assertEquals(original.id, requireNotNull(db.conversationDao().get(id)).leafMessageId)
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_voice_tail")
            db.messageDao().updateBody(original.id, "edited", "", original.status, "")
            val issue = runCatching { db.persistVoiceSnapshot("t", "FREE", "m", "persona", extended, saved) }.exceptionOrNull()
            assertTrue(issue is VoiceSnapshotChanged)
            assertEquals("edited", db.messageDao().list(id).single().content)
            assertEquals(1, db.conversationDao().all().size)
        } finally { db.close() }
    }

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
