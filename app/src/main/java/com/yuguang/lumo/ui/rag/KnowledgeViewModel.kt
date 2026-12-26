package com.yuguang.lumo.ui.rag

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yuguang.lumo.R
import com.yuguang.lumo.domain.KnowledgeRepository
import com.yuguang.lumo.domain.SettingsRepository
import com.yuguang.lumo.domain.rag.KnowledgeDoc
import com.yuguang.lumo.domain.rag.KnowledgeHit
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class KnowledgeViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: KnowledgeRepository,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {
    val docs: StateFlow<List<KnowledgeDoc>> = repository.observeDocs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val ragEnabledFlow = MutableStateFlow(false)
    val ragEnabled: StateFlow<Boolean> = ragEnabledFlow

    private val importingFlow = MutableStateFlow(false)
    val importing: StateFlow<Boolean> = importingFlow

    private val editingDocsFlow = MutableStateFlow(false)
    val editingDocs: StateFlow<Boolean> = editingDocsFlow

    private val searchingFlow = MutableStateFlow(false)
    val searching: StateFlow<Boolean> = searchingFlow
    private var searchJob: Job? = null
    private var searchGeneration = 0L

    private val testQueryFlow = MutableStateFlow("")
    val testQuery: StateFlow<String> = testQueryFlow

    private val testHitsFlow = MutableStateFlow<List<KnowledgeHit>?>(null)
    val testHits: StateFlow<List<KnowledgeHit>?> = testHitsFlow

    private val messagesFlow = MutableSharedFlow<String>(extraBufferCapacity = 2)
    val messages = messagesFlow.asSharedFlow()

    init {
        viewModelScope.launch { ragEnabledFlow.value = settingsRepository.ragEnabled() }
    }

    fun setRagEnabled(enabled: Boolean) {
        ragEnabledFlow.value = enabled
        viewModelScope.launch { settingsRepository.setRagEnabled(enabled) }
    }

    fun importDocument(uri: Uri) {
        if (importingFlow.value || editingDocsFlow.value) return
        invalidateSearch()
        importingFlow.value = true
        viewModelScope.launch {
            try {
                repository.importDocument(uri)
                    .onSuccess { doc ->
                        messagesFlow.tryEmit(context.getString(R.string.rag_import_ok, doc.title, doc.chunkCount))
                    }
                    .onFailure { err ->
                        messagesFlow.tryEmit(context.getString(R.string.rag_import_fail, err.message.orEmpty()))
                    }
            } finally {
                importingFlow.value = false
            }
        }
    }

    fun setDocEnabled(id: Long, enabled: Boolean) = editDocs {
        repository.setDocEnabled(id, enabled)
    }

    fun deleteDoc(id: Long) = editDocs {
        repository.deleteDoc(id)
        messagesFlow.tryEmit(context.getString(R.string.rag_deleted))
    }

    private fun editDocs(action: suspend () -> Unit) {
        if (importingFlow.value || editingDocsFlow.value) return
        invalidateSearch()
        editingDocsFlow.value = true
        viewModelScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                messagesFlow.tryEmit(context.getString(R.string.rag_edit_failed))
            } finally {
                editingDocsFlow.value = false
            }
        }
    }

    fun updateTestQuery(value: String) {
        if (testQueryFlow.value == value) return
        invalidateSearch()
        testQueryFlow.value = value
    }

    private fun invalidateSearch() {
        searchGeneration++
        searchJob?.cancel()
        searchJob = null
        testHitsFlow.value = null
        searchingFlow.value = false
    }

    fun cancelTestSearch() = invalidateSearch()

    fun runTestSearch() {
        val q = testQueryFlow.value.trim()
        if (q.isEmpty() || importingFlow.value || editingDocsFlow.value || docs.value.none { it.enabled }) return
        invalidateSearch()
        searchingFlow.value = true
        val generation = searchGeneration
        searchJob = viewModelScope.launch {
            try {
                val hits = repository.search(q, limit = 5)
                ensureActive()
                if (generation == searchGeneration) testHitsFlow.value = hits
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (generation == searchGeneration) {
                    messagesFlow.tryEmit(context.getString(R.string.rag_search_failed))
                }
            } finally {
                if (generation == searchGeneration) searchingFlow.value = false
            }
        }
    }
}
