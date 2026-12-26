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
        if (importingFlow.value) return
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

    fun setDocEnabled(id: Long, enabled: Boolean) {
        viewModelScope.launch { repository.setDocEnabled(id, enabled) }
    }

    fun deleteDoc(id: Long) {
        viewModelScope.launch { repository.deleteDoc(id) }
    }

    fun updateTestQuery(value: String) {
        testQueryFlow.value = value
    }

    fun runTestSearch() {
        val q = testQueryFlow.value.trim()
        if (q.isEmpty()) {
            testHitsFlow.value = null
            return
        }
        viewModelScope.launch {
            testHitsFlow.value = repository.search(q, limit = 5)
        }
    }
}
