package com.yuguang.lumo

import android.content.Context
import android.net.Uri
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yuguang.lumo.data.SettingsRepositoryImpl
import com.yuguang.lumo.domain.KnowledgeRepository
import com.yuguang.lumo.domain.rag.KnowledgeChunk
import com.yuguang.lumo.domain.rag.KnowledgeDoc
import com.yuguang.lumo.domain.rag.KnowledgeHit
import com.yuguang.lumo.ui.rag.KnowledgeViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** A slow old query must never render beneath a newer query or after document changes. */
@RunWith(AndroidJUnit4::class)
class NexusInteractionTest {
    private class FixtureKnowledge : KnowledgeRepository {
        val docs = MutableStateFlow(listOf(KnowledgeDoc(1L, "Synthetic", "text/plain", 10, 1, true, 0L)))
        val slowStarted = CompletableDeferred<Unit>()
        val releaseSlow = CompletableDeferred<Unit>()
        val slowFinished = CompletableDeferred<Unit>()
        override fun observeDocs() = docs
        override suspend fun importDocument(uri: Uri): Result<KnowledgeDoc> = error("Unused")
        override suspend fun setDocEnabled(id: Long, enabled: Boolean) {
            docs.value = docs.value.map { if (it.id == id) it.copy(enabled = enabled) else it }
        }
        override suspend fun deleteDoc(id: Long) {
            docs.value = docs.value.filterNot { it.id == id }
        }
        override suspend fun retrievePromptBlock(query: String, limit: Int, maxChars: Int) = ""
        override suspend fun search(query: String, limit: Int): List<KnowledgeHit> {
            if (query == "slow") {
                slowStarted.complete(Unit)
                withContext(NonCancellable) {
                    releaseSlow.await()
                    slowFinished.complete(Unit)
                }
            }
            return listOf(KnowledgeHit(KnowledgeChunk(docId = 1L, docTitle = "Synthetic", content = query), 1f))
        }
    }

    @Test fun newQueryAndDocumentChangesInvalidateOldRecallResults() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefName = "nexus-recall-${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(prefName, Context.MODE_PRIVATE)
        val repo = FixtureKnowledge()
        val vm = withContext(Dispatchers.Main) {
            KnowledgeViewModel(context, repo, SettingsRepositoryImpl(prefs))
        }
        val collector = launch { vm.docs.collect { } }
        try {
            withTimeout(5_000) { vm.docs.first { it.isNotEmpty() } }
            withContext(Dispatchers.Main) {
                vm.updateTestQuery("slow")
                vm.runTestSearch()
            }
            withTimeout(5_000) { repo.slowStarted.await() }
            withContext(Dispatchers.Main) {
                vm.updateTestQuery("new")
                assertNull(vm.testHits.value)
                vm.runTestSearch()
            }
            withTimeout(5_000) {
                vm.testHits.first { it?.singleOrNull()?.chunk?.content == "new" }
            }
            repo.releaseSlow.complete(Unit)
            withTimeout(5_000) { repo.slowFinished.await() }
            withContext(Dispatchers.Main) {
                assertEquals("new", vm.testHits.value?.singleOrNull()?.chunk?.content)
                assertFalse(vm.searching.value)
                vm.setDocEnabled(1L, false)
                assertNull(vm.testHits.value)
            }
            withTimeout(5_000) { vm.docs.first { it.none { doc -> doc.enabled } } }
        } finally {
            repo.releaseSlow.complete(Unit)
            collector.cancel()
            withContext(Dispatchers.Main) { vm.viewModelScope.cancel() }
            context.deleteSharedPreferences(prefName)
        }
        Unit
    }
}
