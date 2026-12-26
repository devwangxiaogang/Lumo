package com.yuguang.lumo

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yuguang.lumo.data.ArtifactRepositoryImpl
import com.yuguang.lumo.data.CouncilRepositoryImpl
import com.yuguang.lumo.data.SettingsRepositoryImpl
import com.yuguang.lumo.data.local.AppDatabase
import com.yuguang.lumo.data.local.CouncilSessionEntity
import com.yuguang.lumo.data.local.CouncilEntryEntity
import com.yuguang.lumo.data.local.DatabaseOpener
import com.yuguang.lumo.data.prefs.InMemorySharedPreferences
import com.yuguang.lumo.domain.LlmProvider
import com.yuguang.lumo.domain.artifact.ArtifactKind
import com.yuguang.lumo.domain.model.ChatRequest
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.StreamEvent
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class CouncilAndWorkshopRegressionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val settings = SettingsRepositoryImpl(InMemorySharedPreferences())

    @After fun close() {
        runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
        db.close()
    }

    private fun session(provider: ProviderId) = CouncilSessionEntity(topic = "synthetic", seatsJson = "[]",
        judgeProvider = provider.name, judgeModel = provider.defaultModel, currentRound = 1, createdAt = 1, updatedAt = 1)

    @Test fun savingTwoHtmlBlocksPreservesBothAndRetainsCustomTitle() = runBlocking {
        val repo = ArtifactRepositoryImpl(db.artifactDao())
        val one = repo.save("A", ArtifactKind.HTML, "<p>A</p>", 42, 10)
        repo.rename(one, "Renamed")
        repo.setPinned(one, true)
        val ids = List(2) { async(Dispatchers.Default) { repo.save("B", ArtifactKind.HTML, "<p>B</p>", 42, 10) } }.awaitAll()
        assertEquals(ids.first(), ids.last())
        assertNotEquals(one, ids.first())
        assertEquals(one, repo.save("A", ArtifactKind.HTML, "<p>A</p>", 42, 10))
        assertEquals(2, db.artifactDao().all().size)
        assertEquals("Renamed", repo.get(one)?.title)
        assertEquals("<p>A</p>", repo.get(one)?.code)
        assertEquals(true, repo.get(one)?.pinned)
    }

    @Test fun boardHonorsSelectedJudgeAndNeverPublishesFailedPartialHtml() = runBlocking {
        val calls = AtomicInteger()
        val provider = object : LlmProvider {
            override val id = ProviderId.FREE
            override fun stream(apiKey: String, baseUrl: String, request: ChatRequest): Flow<StreamEvent> = flow {
                calls.incrementAndGet()
                emit(StreamEvent.Delta("<html>synthetic</html>"))
                emit(StreamEvent.Failed("synthetic interruption"))
            }
        }
        val repo = CouncilRepositoryImpl(context, db.councilDao(), settings, mapOf(provider.id to provider), scope)
        val missingKey = db.councilDao().insertSession(session(ProviderId.GEMINI))
        assertTrue(repo.generateDecisionArtifact(missingKey).isFailure)
        assertEquals(0, calls.get())
        val explicitFree = db.councilDao().insertSession(session(ProviderId.FREE))
        assertTrue(repo.generateDecisionArtifact(explicitFree).isFailure)
        assertEquals(1, calls.get())
    }

    @Test fun simultaneousVerdictsUseExactlyOneStream() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val provider = object : LlmProvider {
            override val id = ProviderId.FREE
            override fun stream(apiKey: String, baseUrl: String, request: ChatRequest): Flow<StreamEvent> = flow {
                calls.incrementAndGet()
                started.complete(Unit)
                awaitCancellation()
            }
        }
        val repo = CouncilRepositoryImpl(context, db.councilDao(), settings, mapOf(provider.id to provider), scope)
        val id = db.councilDao().insertSession(session(ProviderId.FREE))
        val results = List(8) { async(Dispatchers.Default) { repo.runVerdict(id) } }.awaitAll()
        withTimeout(5_000) { started.await() }
        assertEquals(1, results.count { it == null })
        assertEquals(1, calls.get())
        assertEquals(setOf(id), repo.observeRunningSessions().first())
        repo.delete(id)
        assertTrue(repo.observeRunningSessions().first().isEmpty())
        assertTrue(db.councilDao().getEntries(id).isEmpty())
    }

    @Test fun reopeningPreservesPartialSpeechButReleasesInterruptedStatus() = runBlocking {
        val name = "council-reopen-${UUID.randomUUID()}"
        fun open() = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addCallback(DatabaseOpener.recoverInterruptedCouncil(context)).build()
        try {
            val first = open()
            val id = try {
                val dao = first.councilDao()
                val sessionId = dao.insertSession(session(ProviderId.FREE))
                val row = CouncilEntryEntity(sessionId = sessionId, round = 1, seatId = "a", speakerName = "A",
                    roleTitle = "", provider = "FREE", model = "fixture", kind = "OPENING", content = "partial",
                    reasoning = "", status = "STREAMING", error = "", createdAt = 1)
                dao.insertEntry(row)
                dao.insertEntry(row.copy(status = "DONE", content = "complete"))
                sessionId
            } finally {
                first.close()
            }
            val next = open()
            try {
                val entries = next.councilDao().getEntries(id)
                assertEquals(listOf("FAILED", "DONE"), entries.map { it.status })
                assertEquals(listOf("partial", "complete"), entries.map { it.content })
                assertTrue(entries.first().error.isNotBlank())
            } finally {
                next.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
