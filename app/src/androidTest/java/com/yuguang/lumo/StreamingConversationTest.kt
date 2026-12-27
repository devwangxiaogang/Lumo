package com.yuguang.lumo

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yuguang.lumo.data.AutoTitler
import com.yuguang.lumo.data.ChatRepositoryImpl
import com.yuguang.lumo.data.ChatSearch
import com.yuguang.lumo.data.MemoryStore
import com.yuguang.lumo.data.SettingsRepositoryImpl
import com.yuguang.lumo.data.ToolRegistry
import com.yuguang.lumo.data.local.AppDatabase
import com.yuguang.lumo.data.local.AttachmentEntity
import com.yuguang.lumo.data.local.ChatMediaStore
import com.yuguang.lumo.data.local.ConversationEntity
import com.yuguang.lumo.data.local.MessageDao
import com.yuguang.lumo.data.local.StartedTurn
import com.yuguang.lumo.data.local.MessageEntity
import com.yuguang.lumo.data.mcp.McpClient
import com.yuguang.lumo.data.mcp.McpRepositoryImpl
import com.yuguang.lumo.data.mcp.ToolApprovalBus
import com.yuguang.lumo.data.prefs.InMemorySharedPreferences
import com.yuguang.lumo.data.rag.KnowledgeRepositoryImpl
import com.yuguang.lumo.data.remote.GeminiImageClient
import com.yuguang.lumo.data.remote.SeedreamClient
import com.yuguang.lumo.domain.LlmProvider
import com.yuguang.lumo.domain.ModelCatalogRepository
import com.yuguang.lumo.domain.model.ChatMessage
import com.yuguang.lumo.domain.model.ChatRequest
import com.yuguang.lumo.domain.model.MessageStatus
import com.yuguang.lumo.domain.model.ModelChoice
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.Role
import com.yuguang.lumo.domain.model.StreamEvent
import com.yuguang.lumo.ui.chat.ChatPathProjection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A real persisted conversation and the same continuously collected branch projection as the UI.
 * The fake provider cannot finish (or emit another token) until the test has seen each prefix.
 */
@RunWith(AndroidJUnit4::class)
class StreamingConversationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val chats = db.conversationDao()
    private val messages = db.messageDao()
    // Simulate the exact race after prepare() returned but before the write transaction.
    private var beforeBegin: suspend () -> Unit = {}
    private val intercepted = object : MessageDao by messages {
        override suspend fun beginTurn(
            conversation: ConversationEntity,
            user: MessageEntity?,
            attachments: List<AttachmentEntity>,
            pending: MessageEntity,
            title: String,
        ): StartedTurn {
            beforeBegin()
            return messages.beginTurn(conversation, user, attachments, pending, title)
        }
    }
    private val lifetime = SupervisorJob()
    private val scope = CoroutineScope(lifetime + Dispatchers.Default)
    private val provider = GatedProvider()
    private val settings = SettingsRepositoryImpl(InMemorySharedPreferences())
    private val http = OkHttpClient.Builder().addInterceptor { error("No network in this fixture") }.build()
    private val knowledge = KnowledgeRepositoryImpl(context, db.knowledgeDao())
    private val providers = mapOf<ProviderId, LlmProvider>(provider.id to provider)
    private val repository = ChatRepositoryImpl(
        context, chats, intercepted, db.attachmentDao(), ChatMediaStore(context),
        SeedreamClient(context, http, Json), GeminiImageClient(context, http, Json),
        OfflineModels, providers, settings,
        MemoryStore(context, db.memoryDao(), settings, providers, Json),
        AutoTitler(context, chats, messages, settings, providers),
        ToolRegistry(context, http, ChatSearch(context, db.searchDao()), knowledge, Json),
        McpRepositoryImpl(db.mcpDao(), McpClient(http, Json), Json), ToolApprovalBus(),
        knowledge, Json, scope,
    )

    private var chat = 0L
    private var oldUser = 0L
    private var oldReply = 0L
    private lateinit var visible: StateFlow<List<ChatMessage>>

    @After fun close() = runBlocking {
        lifetime.cancelAndJoin()
        db.close()
    }

    private suspend fun prepare(failed: Boolean = false) {
        settings.setAutoTitleEnabled(false)
        settings.setMemoryEnabled(false)
        settings.save(settings.get(provider.id).copy(apiKey = "mock-key"))
        chat = repository.createConversation(provider.id, "test-model")
        oldUser = messages.insert(
            MessageEntity(conversationId = chat, content = "Q1", role = Role.USER.name,
                status = MessageStatus.DONE.name, createdAt = 1L),
        )
        oldReply = messages.insert(
            MessageEntity(conversationId = chat, content = "A1", role = Role.ASSISTANT.name,
                status = if (failed) MessageStatus.FAILED.name else MessageStatus.DONE.name,
                createdAt = 2L, parentId = oldUser),
        )
        chats.setLeaf(chat, oldReply)
        val projection = ChatPathProjection()
        visible = combine(repository.observeConversation(chat), repository.observeMessages(chat)) { header, rows ->
            if (header == null) projection.project(emptyList(), 0L).messages
            else projection.projectChecked(rows, header.leafMessageId) { cursor ->
                repository.missingLeafFallback(chat, cursor)
            }.messages
        }.stateIn(scope, SharingStarted.Eagerly, emptyList())
        visible.first { it.map { row -> row.id } == listOf(oldUser, oldReply) }
    }

    private suspend fun placeholder(vararg path: String): Long {
        provider.started.await()
        val id = requireNotNull(chats.leaf(chat))
        assertNotEquals(oldReply, id)
        val pending = requireNotNull(messages.byId(id))
        assertEquals(MessageStatus.STREAMING.name, pending.status)
        val shown = visible.first { it.lastOrNull()?.id == id }
        assertEquals(path.toList() + "", shown.map { it.content })
        return id
    }

    private suspend fun prefix(id: Long, part: String, expected: List<String>): List<ChatMessage> {
        provider.events.send(StreamEvent.Delta(part))
        val shown = visible.first { rows ->
            rows.lastOrNull()?.let { it.id == id && it.content == expected.last() } == true
        }
        assertEquals(expected, shown.map { it.content })
        assertEquals(MessageStatus.STREAMING, shown.last().status)
        assertEquals(MessageStatus.STREAMING.name, messages.byId(id)?.status)
        assertTrue(repository.isGenerating(chat).first())
        return shown
    }

    private suspend fun finish(id: Long, expected: List<String>) {
        provider.events.send(StreamEvent.Completed(2, 3))
        repository.isGenerating(chat).first { !it }
        val done = visible.first { rows -> rows.lastOrNull()?.let { it.id == id && it.status == MessageStatus.DONE } == true }
        assertEquals(expected, done.map { it.content })
        assertEquals(id, chats.leaf(chat))
    }

    @Test fun followUpShowsReasoningAndTwoPrefixesBeforeCompletion() = runBlocking<Unit> {
        withTimeout(15_000L) {
            prepare()
            assertNull(repository.send(chat, "Q2"))
            val id = placeholder("Q1", "A1", "Q2")
            provider.events.send(StreamEvent.Reasoning("thinking"))
            visible.first { it.lastOrNull()?.let { row -> row.id == id && row.reasoning == "thinking" } == true }
            val first = prefix(id, "part", listOf("Q1", "A1", "Q2", "part"))
            delay(85) // Cross the production 60 ms coalescing window, not a network or UI timeout.
            val all = listOf("Q1", "A1", "Q2", "part two")
            prefix(id, " two", all)
            assertEquals("part", first.last().content)
            finish(id, all)
        }
    }

    @Test fun retryStreamsFromTheOriginalQuestionAndKeepsOldBranch() = runBlocking<Unit> {
        withTimeout(15_000L) {
            prepare(failed = true)
            assertNull(repository.retry(chat))
            val id = placeholder("Q1")
            assertEquals(oldUser, messages.byId(id)?.parentId)
            val path = listOf("Q1", "retried")
            prefix(id, "retried", path)
            finish(id, path)
            assertEquals(MessageStatus.FAILED.name, messages.byId(oldReply)?.status)
        }
    }

    @Test fun editedQuestionStreamsOnlyOnNewBranch() = runBlocking<Unit> {
        withTimeout(15_000L) {
            prepare()
            assertNull(repository.editAndSend(chat, oldUser, "edited"))
            val id = placeholder("edited")
            val path = listOf("edited", "new answer")
            val rows = prefix(id, "new answer", path)
            assertNotEquals(oldUser, rows.first().id)
            assertEquals(rows.first().id, rows.last().parentId)
            finish(id, path)
            assertEquals("A1", messages.byId(oldReply)?.content)
        }
    }

    @Test fun cancellingEmptyRetryRestoresFailedLeafAndDeletesPlaceholder() = runBlocking<Unit> {
        withTimeout(15_000L) {
            prepare(failed = true)
            assertNull(repository.retry(chat))
            val id = placeholder("Q1")
            repository.stop(chat)
            repository.isGenerating(chat).first { !it }
            assertNull(messages.byId(id))
            assertEquals(oldReply, chats.leaf(chat))
            val path = visible.first { it.lastOrNull()?.id == oldReply }
            assertEquals(listOf(oldUser, oldReply), path.map { it.id })
            assertEquals(MessageStatus.FAILED, path.last().status)
        }
    }

    @Test fun cancellingFollowUpWithNoOutputReturnsToItsUserMessage() = runBlocking<Unit> {
        withTimeout(15_000L) {
            prepare()
            assertNull(repository.send(chat, "Q2"))
            val id = placeholder("Q1", "A1", "Q2")
            val user = requireNotNull(messages.byId(id)).parentId
            repository.stop(chat)
            repository.isGenerating(chat).first { !it }
            assertNull(messages.byId(id))
            assertEquals(user, chats.leaf(chat))
            assertEquals(Role.USER.name, messages.byId(user)?.role)
            assertEquals("Q2", messages.byId(user)?.content)
        }
    }

    @Test fun cancellingHalfWrittenAnswerKeepsVisiblePrefixAndValidLeaf() = runBlocking<Unit> {
        withTimeout(15_000L) {
            prepare()
            assertNull(repository.send(chat, "Q2"))
            val id = placeholder("Q1", "A1", "Q2")
            val path = listOf("Q1", "A1", "Q2", "partial")
            prefix(id, "partial", path)
            repository.stop(chat)
            repository.isGenerating(chat).first { !it }
            assertEquals(id, chats.leaf(chat))
            assertEquals(MessageStatus.DONE.name, messages.byId(id)?.status)
            assertEquals("partial", messages.byId(id)?.content)
            val shown = visible.first { it.lastOrNull()?.let { row -> row.id == id && row.status == MessageStatus.DONE } == true }
            assertEquals(path, shown.map { it.content })
        }
    }

    @Test fun movingToTrashBeforeCommitRejectsSendAndPreservesThePriorBranch() = runBlocking<Unit> {
        withTimeout(15_000L) {
            prepare()
            beforeBegin = { chats.trash(listOf(chat), 2_000L) }
            assertEquals(context.getString(R.string.stream_conversation_unavailable), repository.send(chat, "late"))
            repository.isGenerating(chat).first { !it }
            assertFalse(provider.started.isCompleted)
            assertEquals(listOf(oldUser, oldReply), messages.list(chat).map { it.id })
            assertTrue(visible.first { it.isEmpty() }.isEmpty())
            chats.restore(listOf(chat))
            assertEquals(oldReply, chats.leaf(chat))
        }
    }

    @Test fun deletedConversationCannotAcceptANewQuestion() = runBlocking<Unit> {
        withTimeout(15_000L) {
            prepare()
            beforeBegin = { chats.delete(chat) }
            assertEquals(context.getString(R.string.stream_conversation_unavailable), repository.send(chat, "late"))
            repository.isGenerating(chat).first { !it }
            assertFalse(provider.started.isCompleted)
            assertTrue(messages.list(chat).isEmpty())
        }
    }

    @Test fun failedPlaceholderInsertRollsBackQuestionAndReturnsAnError() = runBlocking<Unit> {
        withTimeout(15_000L) {
            prepare()
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER reject_placeholder BEFORE INSERT ON messages " +
                    "WHEN NEW.status='STREAMING' BEGIN SELECT RAISE(ABORT, 'simulated error'); END",
            )
            assertEquals(context.getString(R.string.stream_save_failed), repository.send(chat, "late"))
            repository.isGenerating(chat).first { !it }
            assertFalse(provider.started.isCompleted)
            assertEquals(listOf(oldUser, oldReply), messages.list(chat).map { it.id })
            assertEquals(oldReply, chats.leaf(chat))
        }
    }

    @Test fun invalidPersistedCursorRecoversAndSubsequentSendUsesTheVisibleParent() = runBlocking<Unit> {
        withTimeout(15_000L) {
            prepare()
            val sibling = messages.insert(
                MessageEntity(conversationId = chat, role = Role.ASSISTANT.name, content = "recovered",
                    status = MessageStatus.DONE.name, createdAt = 3L, parentId = oldUser),
            )
            chats.setLeaf(chat, 999_999L)
            val recovered = visible.first { it.lastOrNull()?.id == sibling }
            assertEquals(listOf(oldUser, sibling), recovered.map { it.id })
            assertNull(repository.send(chat, "Q2"))
            val id = placeholder("Q1", "recovered", "Q2")
            provider.events.send(StreamEvent.Delta("A2"))
            finish(id, listOf("Q1", "recovered", "Q2", "A2"))
        }
    }

    private class GatedProvider : LlmProvider {
        override val id = ProviderId.DEEPSEEK
        val started = CompletableDeferred<Unit>()
        val events = Channel<StreamEvent>(capacity = 4)

        override fun stream(apiKey: String, baseUrl: String, request: ChatRequest): Flow<StreamEvent> = flow {
            check(started.complete(Unit)) { "Unexpected additional request" }
            for (event in events) {
                emit(event)
                if (event is StreamEvent.Completed || event is StreamEvent.Failed) break
            }
        }
    }

    private object OfflineModels : ModelCatalogRepository {
        override fun observe(provider: ProviderId) = flowOf(emptyList<ModelChoice>())
        override fun supportsVision(provider: ProviderId, modelId: String) = false
        override fun preferredImageGenModel() = ""
        override suspend fun refresh(provider: ProviderId): String? = null
        override suspend fun refreshIfStale(provider: ProviderId, force: Boolean): String? = null
        override suspend fun refreshAll(): String? = null
    }
}
