package com.yuguang.lumo.ui.mcp

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yuguang.lumo.R
import com.yuguang.lumo.domain.McpRepository
import com.yuguang.lumo.domain.mcp.McpEndpoint
import com.yuguang.lumo.domain.mcp.McpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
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
    private val syncJobs = mutableMapOf<Long, Job>()

    private val messagesFlow = MutableSharedFlow<String>(extraBufferCapacity = 2)
    val messages = messagesFlow.asSharedFlow()

    fun saveServer(id: Long?, name: String, endpoint: String, authHeader: String) {
        if (McpEndpoint.parse(endpoint) == null) return
        viewModelScope.launch {
            try {
                if (id == null) {
                    repository.addServer(name, endpoint, authHeader)
                    messagesFlow.tryEmit(context.getString(R.string.mcp_added_next))
                } else {
                    repository.updateServer(id, name, endpoint, authHeader)
                    messagesFlow.tryEmit(context.getString(R.string.mcp_saved))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                messagesFlow.tryEmit(context.getString(R.string.mcp_save_failed))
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
        if (syncJobs.containsKey(serverId)) return
        syncingFlow.update { it + serverId }
        val syncJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                repository.refreshTools(serverId)
                    .onSuccess { list ->
                        messagesFlow.tryEmit(if (list.isEmpty()) context.getString(R.string.mcp_no_tools)
                            else context.getString(R.string.mcp_sync_ok, list.size))
                    }
                    .onFailure { err ->
                        messagesFlow.tryEmit(context.getString(R.string.mcp_sync_fail, err.message.orEmpty()))
                    }
            } finally {
                syncJobs.remove(serverId)
                syncingFlow.update { it - serverId }
            }
        }
        syncJobs[serverId] = syncJob
        syncJob.start()
    }

    fun cancelRefresh(serverId: Long) {
        syncJobs[serverId]?.let {
            it.cancel()
            messagesFlow.tryEmit(context.getString(R.string.mcp_sync_cancelled))
        }
    }
}
