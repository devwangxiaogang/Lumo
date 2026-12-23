package com.yuguang.lumo.ui.mindmap

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yuguang.lumo.R
import com.yuguang.lumo.data.MemoryStore
import com.yuguang.lumo.domain.ChatRepository
import com.yuguang.lumo.domain.mindmap.MemoryConstellation
import com.yuguang.lumo.domain.mindmap.MemoryStarMap
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class MemoryMapViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val memoryStore: MemoryStore,
    private val chatRepository: ChatRepository,
) : ViewModel() {

    val starMap: StateFlow<MemoryStarMap> = combine(
        memoryStore.observe(),
        chatRepository.observeConversations(),
    ) { memories, conversations ->
        val titles = conversations.associate { it.id to it.title }
        MemoryConstellation.build(
            memories = memories,
            conversationTitles = titles,
            unlinkedTitle = context.getString(R.string.memory_map_unlinked),
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        MemoryConstellation.build(emptyList(), emptyMap(), ""),
    )

    fun setMemoryEnabled(id: Long, enabled: Boolean) {
        viewModelScope.launch { memoryStore.setEnabled(id, enabled) }
    }

    fun deleteMemory(id: Long) {
        viewModelScope.launch { memoryStore.delete(id) }
    }
}
