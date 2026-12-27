package com.yuguang.lumo.ui.list

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yuguang.lumo.data.ChatSearch
import com.yuguang.lumo.data.ConversationOrganizer
import com.yuguang.lumo.domain.ConversationShelf
import com.yuguang.lumo.domain.LibraryAction
import com.yuguang.lumo.domain.LibraryChange
import kotlinx.coroutines.delay
import com.yuguang.lumo.data.local.SearchHitRow
import com.yuguang.lumo.data.local.SearchDao
import com.yuguang.lumo.data.local.LibraryHit
import com.yuguang.lumo.domain.LibrarySearch
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import com.yuguang.lumo.domain.ChatRepository
import com.yuguang.lumo.domain.ModelCatalogRepository
import com.yuguang.lumo.domain.SettingsRepository
import com.yuguang.lumo.domain.model.Conversation
import com.yuguang.lumo.domain.model.ModelChoice
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.SelectedModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ConversationListViewModel @Inject constructor(
    private val repository: ChatRepository,
    private val settingsRepository: SettingsRepository,
    private val modelCatalog: ModelCatalogRepository,
    private val search: ChatSearch,
    private val searchDao: SearchDao,
    private val organizer: ConversationOrganizer,
    private val uiPreferences: com.yuguang.lumo.ui.prefs.UiPreferences,
) : ViewModel() {
    /** 新建对话对话框里「开始」使用的模型。 */
    var starting by mutableStateOf(SelectedModel(ProviderId.DOUBAO, ProviderId.DOUBAO.defaultModel))
        private set

    /** 消息正文检索结果；空查询时为空列表。 */
    var hits by mutableStateOf<List<SearchHitRow>>(emptyList())
        private set

    var searching by mutableStateOf(false)
        private set
    var searchFailed by mutableStateOf(false)
        private set
    var libraryHits by mutableStateOf<List<LibraryHit>>(emptyList())
        private set

    fun translation(id: Long) = searchDao.observeTranslation(id)

    private var searchJob: Job? = null
    private var searchGeneration = 0L

    fun searchMessages(query: String) {
        val generation = ++searchGeneration
        searchJob?.cancel()
        hits = emptyList()
        libraryHits = emptyList()
        searchFailed = false
        searching = query.isNotBlank()
        if (!searching) return
        searchJob = viewModelScope.launch {
            try {
                delay(180)
                val key = query.trim().take(240)
                val body = search.search(key).catch {
                    if (generation == searchGeneration) searchFailed = true
                    emit(emptyList())
                }
                val sources = searchDao.searchLibrary(LibrarySearch.likePattern(key)).catch {
                    if (generation == searchGeneration) searchFailed = true
                    emit(emptyList())
                }
                combine(body, sources) { messages, entries -> messages to entries }.collect { (messages, entries) ->
                    if (generation == searchGeneration) {
                        hits = messages
                        libraryHits = entries
                        searching = false
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (generation == searchGeneration) searchFailed = true
            } finally {
                if (generation == searchGeneration) searching = false
            }
        }
    }

    init {
        refreshStarting()
    }

    private var catalogStarted = false
    fun loadCatalogAfterFirstFrame() {
        if (catalogStarted) return
        catalogStarted = true
        viewModelScope.launch { modelCatalog.refreshAll() }
    }

    /** 从对话页返回时也刷新一次：上次成功发送的模型可能已经变了。 */
    fun refreshStarting() {
        viewModelScope.launch { starting = settingsRepository.startingModel() }
    }

    val denseList = uiPreferences.denseList
    fun setDenseList(value: Boolean) = uiPreferences.setDenseList(value)

    val library: StateFlow<List<Conversation>> = repository.observeLibrary()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val catalogs: StateFlow<Map<ProviderId, List<ModelChoice>>> = modelCatalog.observeAllProviders().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    suspend fun create(provider: ProviderId, model: String): Long =
        repository.openBlank(provider, model)

    /** Selection stays in memory across rotation, never serialized as thousands of Bundle entries. */
    internal var manager by mutableStateOf<LibraryEntry?>(null)

    var organizing by mutableStateOf(false)
        private set
    var change by mutableStateOf<LibraryChange?>(null)
        private set
    var organizeFailed by mutableStateOf(false)
        private set

    fun clearNotice() {
        change = null
        organizeFailed = false
    }

    suspend fun matchingBodies(query: String, shelf: ConversationShelf): Set<Long> =
        organizer.bodyMatches(query, shelf)

    fun organize(action: LibraryAction, rows: List<Conversation>) {
        if (organizing || rows.isEmpty()) return
        clearNotice()
        organizing = true
        viewModelScope.launch {
            try {
                change = organizer.apply(action, rows, repository::protectedConversationIds)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                organizeFailed = true
            } finally {
                organizing = false
            }
        }
    }

    fun setPinned(id: Long, pinned: Boolean) {
        viewModelScope.launch { repository.setPinned(id, pinned) }
    }

    fun rename(id: Long, title: String) {
        viewModelScope.launch { repository.renameConversation(id, title) }
    }
}
