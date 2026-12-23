package com.yuguang.lumo.ui.mcp

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yuguang.lumo.R
import com.yuguang.lumo.domain.McpRepository
import com.yuguang.lumo.domain.mcp.McpServer
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class McpViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: McpRepository,
) : ViewModel() {
    val servers: StateFlow<List<McpServer>> = repository.observeServers()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val syncingFlow = MutableStateFlow<Set<Long>>(emptySet())
    val syncingIds: StateFlow<Set<Long>> = syncingFlow

    private val messagesFlow = MutableSharedFlow<String>(extraBufferCapacity = 2)
    val messages = messagesFlow.asSharedFlow()

    fun saveServer(id: Long?, name: String, endpoint: String, authHeader: String) {
        if (endpoint.isBlank()) return
        viewModelScope.launch {
            if (id == null) {
                repository.addServer(name, endpoint, authHeader)
            } else {
                repository.updateServer(id, name, endpoint, authHeader)
            }
        }
    }

    fun setEnabled(id: Long, enabled: Boolean) {
        viewModelScope.launch { repository.setEnabled(id, enabled) }
    }

    fun delete(id: Long) {
        viewModelScope.launch { repository.deleteServer(id) }
    }

    fun refreshTools(serverId: Long) {
        syncingFlow.update { it + serverId }
        viewModelScope.launch {
            try {
                repository.refreshTools(serverId)
                    .onSuccess { list ->
                        messagesFlow.tryEmit(context.getString(R.string.mcp_sync_ok, list.size))
                    }
                    .onFailure { err ->
                        messagesFlow.tryEmit(context.getString(R.string.mcp_sync_fail, err.message.orEmpty()))
                    }
            } finally {
                syncingFlow.update { it - serverId }
            }
        }
    }
}
