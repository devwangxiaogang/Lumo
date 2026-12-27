package com.yuguang.lumo

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yuguang.lumo.data.local.AppDatabase
import com.yuguang.lumo.data.local.ConversationEntity
import com.yuguang.lumo.data.local.DatabaseOpener
import com.yuguang.lumo.data.local.MessageEntity
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StartupRecoveryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun reopeningRecoversOnlyOlderInterruptedRepliesBeforeAnyFreshSend() = runBlocking<Unit> {
        val name = "startup-fixture-${UUID.randomUUID()}.db"
        val recovery = DatabaseOpener.recoverInterruptedReplies(context)
        try {
            val old = Room.databaseBuilder(context, AppDatabase::class.java, name).build()
            val chat: Long
            val interrupted: Long
            val completed: Long
            try {
                chat = old.conversationDao().insert(
                    ConversationEntity(
                        title = "test", provider = "DEEPSEEK", model = "local", systemPrompt = "", updatedAt = 30L,
                    ),
                )
                val message = MessageEntity(
                    conversationId = chat, role = "ASSISTANT", content = "saved prefix",
                    reasoning = "partial reasoning", status = "STREAMING", createdAt = 1L,
                )
                interrupted = old.messageDao().insert(message)
                completed = old.messageDao().insert(message.copy(status = "DONE", createdAt = 2L))
                old.conversationDao().setLeaf(chat, interrupted)
            } finally {
                old.close()
            }

            val fresh = Room.databaseBuilder(context, AppDatabase::class.java, name)
                .addCallback(recovery)
                .build()
            try {
                val dao = fresh.messageDao()
                val restored = requireNotNull(dao.byId(interrupted))
                assertEquals("FAILED", restored.status)
                assertEquals(context.getString(R.string.generation_interrupted), restored.error)
                assertEquals("saved prefix", restored.content)
                assertEquals("partial reasoning", restored.reasoning)
                assertEquals(interrupted, fresh.conversationDao().leaf(chat))
                assertEquals("DONE", dao.byId(completed)?.status)

                val active = dao.insert(restored.copy(id = 0L, status = "STREAMING", error = "", createdAt = 3L))
                recovery.onOpen(fresh.openHelper.writableDatabase)
                assertEquals("STREAMING", dao.byId(active)?.status)
                assertEquals("", dao.byId(active)?.error)
            } finally {
                fresh.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
