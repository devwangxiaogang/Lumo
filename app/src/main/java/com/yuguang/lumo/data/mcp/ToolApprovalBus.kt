package com.yuguang.lumo.data.mcp

import com.yuguang.lumo.domain.mcp.ToolApprovalDecision
import com.yuguang.lumo.domain.mcp.ToolApprovalRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * MCP 工具交互式审批门：默认安全（60 秒超时或取消自动拒绝）。
 *
 * 同一会话内用户选择「本会话信任」后，该工具在该会话后续轮次自动放行。
 */
@Singleton
class ToolApprovalBus @Inject constructor() {
    private val mutex = Mutex()
    private val pendingState = MutableStateFlow<ToolApprovalRequest?>(null)
    val pending: StateFlow<ToolApprovalRequest?> = pendingState.asStateFlow()

    private val trusted = ConcurrentHashMap<Long, MutableSet<String>>()
    @Volatile
    private var activeDeferred: Pair<String, CompletableDeferred<ToolApprovalDecision>>? = null

    suspend fun requestApproval(
        conversationId: Long,
        toolName: String,
        serverName: String,
        approvalKey: String,
        argumentsJson: String,
        destination: String,
    ): ToolApprovalDecision {
        val allowedSet = trusted[conversationId]
        if (allowedSet != null && allowedSet.contains(approvalKey)) {
            return ToolApprovalDecision.ALLOW_ONCE
        }
        return mutex.withLock {
            val recheck = trusted[conversationId]
            if (recheck != null && recheck.contains(approvalKey)) {
                return@withLock ToolApprovalDecision.ALLOW_ONCE
            }
            val requestId = UUID.randomUUID().toString()
            val deferred = CompletableDeferred<ToolApprovalDecision>()
            activeDeferred = requestId to deferred
            pendingState.value = ToolApprovalRequest(
                id = requestId,
                conversationId = conversationId,
                toolName = toolName,
                serverName = serverName,
                argumentsJson = argumentsJson,
                destination = destination,
            )
            try {
                val decision = withTimeoutOrNull(TIMEOUT_MS) { deferred.await() }
                    ?: ToolApprovalDecision.DENY
                if (decision == ToolApprovalDecision.TRUST_CONVERSATION) {
                    trusted.computeIfAbsent(conversationId) { ConcurrentHashMap.newKeySet() }.add(approvalKey)
                }
                decision
            } finally {
                if (activeDeferred?.first == requestId) activeDeferred = null
                if (pendingState.value?.id == requestId) pendingState.value = null
            }
        }
    }

    fun resolve(requestId: String, decision: ToolApprovalDecision) {
        val pair = activeDeferred ?: return
        if (pair.first == requestId) {
            pair.second.complete(decision)
        }
    }

    private companion object {
        const val TIMEOUT_MS = 60_000L
    }
}
