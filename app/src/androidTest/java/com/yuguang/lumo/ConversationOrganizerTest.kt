package com.yuguang.lumo

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yuguang.lumo.data.ChatSearch
import com.yuguang.lumo.data.ConversationOrganizer
import com.yuguang.lumo.data.local.AppDatabase
import com.yuguang.lumo.data.local.AttachmentEntity
import com.yuguang.lumo.data.local.ChatMediaStore
import com.yuguang.lumo.data.local.ConversationEntity
import com.yuguang.lumo.data.local.MessageEntity
import com.yuguang.lumo.domain.ConversationShelf
import com.yuguang.lumo.domain.LibraryAction
import com.yuguang.lumo.domain.model.Conversation
import com.yuguang.lumo.domain.model.ProviderId
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConversationOrganizerTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
        .allowMainThreadQueries().build()
    private val media = ChatMediaStore(context)
    private val manager = ConversationOrganizer(db, media)
    private val chats = db.conversationDao()
    private val search = ChatSearch(context, db.searchDao())

    @After fun tearDown() { db.close() }

    private suspend fun row(
        pin: Boolean = false,
        archive: Boolean = false,
        text: String? = null,
        status: String = "DONE",
        path: String? = null,
    ): Conversation {
        val id = chats.insert(ConversationEntity(
            title = "synthetic", provider = "DEEPSEEK", model = "test", systemPrompt = "",
            updatedAt = 123L, pinned = pin, archived = archive,
        ))
        if (text != null) {
            val message = db.messageDao().insert(
                MessageEntity(conversationId = id, role = "USER", content = text, status = status, createdAt = id),
            )
            if (path != null) {
                db.attachmentDao().insert(
                    AttachmentEntity(messageId = message, conversationId = id, localPath = path, mime = "image/png", source = "USER"),
                )
            }
        }
        return Conversation(id, "synthetic", ProviderId.DEEPSEEK, "test", "", 123L, pinned = pin,
            archived = archive, preview = text, hasAttachments = path != null)
    }

    @Test fun overOneThousandRowsAreBatchedAndReversible() = runBlocking {
        val all = db.withTransaction { List(1212) { index -> row(pin = index % 400 == 0, archive = index % 6 == 0) } }
        val picked = all.filterNot { it.pinned }
        val result = manager.apply(LibraryAction.TRASH, picked + picked.first()) { emptySet() }
        assertEquals(picked.size, result.affected)
        assertEquals(4, chats.all().size)
        assertEquals(1212, chats.observeSummaries(true).first().size)
        assertEquals(4, chats.observeSummaries(false).first().size)
        val restored = manager.apply(LibraryAction.RESTORE, result.undoRows) { emptySet() }
        assertEquals(picked.size, restored.affected)
        assertEquals(all.associate { it.id to it.archived }, chats.all().associate { it.id to it.archived })
    }

    @Test fun libraryReadsOnlyAPreviewButSearchStillMatchesTheFullMessage() = runBlocking {
        val match = row(pin = true, text = "甲".repeat(12_000) + "唯一定稿")
        val empty = row()
        val values = chats.observeLibraryRows().first()
        assertEquals(match.id, values.first().id)
        assertEquals(192, values.first().preview!!.length)
        assertNull(values.last().preview)
        assertEquals(listOf(match.id), manager.bodyMatches("唯一定稿", ConversationShelf.INBOX).toList())
        assertFalse(chats.isBlankPlaceholder(match.id, "DEEPSEEK", "test", ""))
        assertFalse(chats.isBlankPlaceholder(empty.id, "DEEPSEEK", "test", ""))
        chats.rename(empty.id, "")
        assertTrue(chats.isBlankPlaceholder(empty.id, "DEEPSEEK", "test", ""))
        assertFalse(chats.isBlankPlaceholder(empty.id, "DEEPSEEK", "new model", ""))
        chats.setPinned(empty.id, true)
        assertFalse(chats.isBlankPlaceholder(empty.id, "DEEPSEEK", "test", ""))
    }

    @Test fun rollbackOnLaterChunkFailureIsAtomic() = runBlocking {
        val all = db.withTransaction { List(850) { row() } }
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_batch BEFORE UPDATE OF archived ON conversations WHEN old.id=830 " +
                "BEGIN SELECT RAISE(ABORT,'intentional failure'); END",
        )
        var failed = false
        try {
            manager.apply(LibraryAction.ARCHIVE, all) { emptySet() }
        } catch (_: Exception) {
            failed = true
        }
        assertTrue(failed)
        assertFalse(chats.all().any { it.archived })
    }

    @Test fun skipsNewPinsActiveStreamsAndDrafts() = runBlocking {
        val renamed = row()
        val newPin = row()
        val busy = row()
        val active = row(text = "partial", status = "STREAMING")
        val changed = row()
        val spare = row()
        chats.rename(renamed.id, "new title")
        chats.setPinned(newPin.id, true)
        chats.touch(changed.id, "new question", "test", 456L)
        val result = manager.apply(LibraryAction.TRASH, listOf(newPin, busy, active, changed, renamed, spare)) { setOf(busy.id) }
        assertEquals(1, result.affected)
        assertEquals(5, result.skipped)
        assertNull(chats.get(spare.id))
        assertEquals(5, chats.all().size)
    }

    @Test fun trashIsNotSearchableOrExportedAndStalePurgeCannotDeleteRestoredChat() = runBlocking {
        val item = row(text = "中文%_! needleinbody")
        assertEquals(setOf(item.id), manager.bodyMatches("中文%_!", ConversationShelf.INBOX))
        assertTrue(manager.bodyMatches("中_%", ConversationShelf.INBOX).isEmpty())
        assertEquals(item.id, search.search("needleinbody").first().single().conversationId)
        val archived = manager.apply(LibraryAction.ARCHIVE, listOf(item)) { emptySet() }
        assertTrue(search.search("中文").first().isEmpty())
        assertEquals(item.id, manager.bodyMatches("needle", ConversationShelf.ARCHIVE).single())
        val moved = manager.apply(LibraryAction.TRASH, archived.undoRows) { emptySet() }
        assertTrue(search.search("needleinbody").first().isEmpty())
        assertTrue(chats.all().isEmpty())
        assertEquals(item.id, manager.bodyMatches("中文%_!", ConversationShelf.TRASH).single())
        manager.apply(LibraryAction.RESTORE, moved.undoRows) { emptySet() }
        val purge = manager.apply(LibraryAction.PURGE, moved.undoRows) { emptySet() }
        assertEquals(0, purge.affected)
        assertTrue(chats.get(item.id)!!.archived)
        assertEquals(1, db.messageDao().list(item.id).size)
    }

    @Test fun permanentDeletionKeepsSharedAttachmentsUntilLastReference() = runBlocking {
        val filename = media.saveImported(byteArrayOf(7, 1, 2), "image/png")
        val file = File(filename)
        try {
            val a = row(text = "A", path = filename)
            val b = row(text = "B", path = filename)
            suspend fun trashAndPurge(item: Conversation) {
                val moved = manager.apply(LibraryAction.TRASH, listOf(item)) { emptySet() }
                assertTrue(file.exists())
                val deleted = manager.apply(LibraryAction.PURGE, moved.undoRows) { emptySet() }
                assertEquals(1, deleted.affected)
                assertEquals(0, deleted.cleanupFailures)
                assertTrue(db.messageDao().list(item.id).isEmpty())
                assertTrue(db.attachmentDao().forConversation(item.id).isEmpty())
            }
            trashAndPurge(a)
            assertTrue(file.exists())
            assertEquals(1, db.attachmentDao().forConversation(b.id).size)
            trashAndPurge(b)
            assertFalse(file.exists())
        } finally { file.delete() }
    }

    @Test fun actionDoesNotPurgeFilesOutsidePrivateMediaFolder() = runBlocking {
        val unrelated = File.createTempFile("untouched", ".temp", context.cacheDir)
        try {
            val item = row(text = "A", path = unrelated.absolutePath)
            val moved = manager.apply(LibraryAction.TRASH, listOf(item)) { emptySet() }
            val result = manager.apply(LibraryAction.PURGE, moved.undoRows) { emptySet() }
            assertEquals(1, result.cleanupFailures)
            assertTrue(unrelated.isFile)
        } finally { unrelated.delete() }
    }
}
