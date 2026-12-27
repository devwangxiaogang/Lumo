package com.yuguang.lumo.data

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.yuguang.lumo.R
import com.yuguang.lumo.data.local.AttachmentDao
import com.yuguang.lumo.data.local.AttachmentEntity
import com.yuguang.lumo.data.local.ChatMediaStore
import com.yuguang.lumo.data.local.ConversationDao
import com.yuguang.lumo.data.local.ConversationEntity
import com.yuguang.lumo.data.local.ConversationSummaryRow
import com.yuguang.lumo.data.local.LibraryRow
import com.yuguang.lumo.data.local.MessageDao
import com.yuguang.lumo.data.local.MessageEntity
import com.yuguang.lumo.data.mcp.ToolApprovalBus
import com.yuguang.lumo.data.remote.DoubaoProvider
import com.yuguang.lumo.data.remote.GeminiImageClient
import com.yuguang.lumo.data.remote.SeedreamClient
import com.yuguang.lumo.di.AppScope
import com.yuguang.lumo.domain.ChatDraft
import com.yuguang.lumo.domain.ChatRepository
import com.yuguang.lumo.domain.KnowledgeRepository
import com.yuguang.lumo.domain.LlmProvider
import com.yuguang.lumo.domain.McpRepository
import com.yuguang.lumo.domain.ModelCatalogRepository
import com.yuguang.lumo.domain.SettingsRepository
import com.yuguang.lumo.domain.artifact.ArtifactExtractor
import com.yuguang.lumo.domain.emptyToolSchema
import com.yuguang.lumo.domain.mcp.McpProtocol
import com.yuguang.lumo.domain.mcp.ToolApprovalDecision
import com.yuguang.lumo.domain.mindmap.BranchMerge
import com.yuguang.lumo.domain.mindmap.MergeMode
import com.yuguang.lumo.domain.model.AttachmentSource
import com.yuguang.lumo.domain.model.BranchPath
import com.yuguang.lumo.domain.model.ChatMessage
import com.yuguang.lumo.domain.model.ChatRequest
import com.yuguang.lumo.domain.model.Conversation
import com.yuguang.lumo.domain.model.ImageGenerationRoute
import com.yuguang.lumo.domain.model.MessageAttachment
import com.yuguang.lumo.domain.model.MessageStatus
import com.yuguang.lumo.domain.model.ProviderConfig
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.Role
import com.yuguang.lumo.domain.model.StreamEvent
import com.yuguang.lumo.domain.model.ToolCallRequest
import com.yuguang.lumo.domain.model.WireMessage
import com.yuguang.lumo.domain.model.freeFallbackChain
import com.yuguang.lumo.domain.model.historyStartIndex
import com.yuguang.lumo.domain.model.overlayStreaming
import com.yuguang.lumo.domain.model.ChatStreamBuffer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ChatRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val conversationDao: ConversationDao,
    private val messageDao: MessageDao,
    private val attachmentDao: AttachmentDao,
    private val mediaStore: ChatMediaStore,
    private val seedreamClient: SeedreamClient,
    private val geminiImageClient: GeminiImageClient,
    private val modelCatalog: ModelCatalogRepository,
    private val providers: Map<ProviderId, @JvmSuppressWildcards LlmProvider>,
    private val settingsRepository: SettingsRepository,
    private val memoryStore: MemoryStore,
    private val autoTitler: AutoTitler,
    private val toolRegistry: ToolRegistry,
    private val mcpRepository: McpRepository,
    private val toolApprovalBus: ToolApprovalBus,
    private val knowledgeRepository: KnowledgeRepository,
    private val json: Json,
    @AppScope private val appScope: CoroutineScope,
) : ChatRepository {
    private val jobs = ConcurrentHashMap<Long, Job>()
    private val activeIds = MutableStateFlow<Set<Long>>(emptySet())

    /** 正在生成中的正文只留在内存里，避免每个 token 都写一次数据库。 */
    private val streaming = MutableStateFlow<Map<Long, StreamingText>>(emptyMap())

    /** 分享进来但还没发送的草稿；进程重启即丢弃。 */
    private val drafts = ConcurrentHashMap<Long, ChatDraft>()

    override fun observeConversations(): Flow<List<Conversation>> =
        conversationDao.observeSummaries()
            .map { rows -> rows.map { it.toDomain() } }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    override fun observeLibrary(): Flow<List<Conversation>> =
        conversationDao.observeLibraryRows()
            .map { rows -> rows.map { it.toLibraryConversation() } }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    override fun protectedConversationIds(): Set<Long> = jobs.keys.toSet() + drafts.keys.toSet()

    override fun observeConversation(id: Long): Flow<Conversation?> =
        conversationDao.observe(id).map { row -> row?.toDomain() }

    override fun observeMessages(conversationId: Long): Flow<List<ChatMessage>> {
        // A stream update only swaps the active row. Rebuild attachments when the database changes.
        val snapshots = combine(
            messageDao.observe(conversationId),
            attachmentDao.observeForConversation(conversationId),
        ) { messages, attachments ->
            val byMessage = attachments.groupBy { it.messageId }
            messages.map { row ->
                row.toDomain(byMessage[row.id].orEmpty().map { it.toDomain() })
            }
        }.flowOn(Dispatchers.Default)
        return flow {
            // Clearing the in-memory producer can beat Room's final result. Keep the last
            // published prefix for this collector only, until the pending row settles.
            var last: StreamingText? = null
            combine(snapshots, streaming.map { it[conversationId] }.distinctUntilChanged()) { snapshot, live ->
                val current = live ?: last
                if (current == null) return@combine snapshot
                val pending = snapshot.lastOrNull { it.id == current.messageId }
                if (pending?.status != MessageStatus.STREAMING) {
                    last = null
                    return@combine snapshot
                }
                last = current
                snapshot.overlayStreaming(
                    current.messageId,
                    if (pending.content.length > current.content.length) pending.content else current.content,
                    if (pending.reasoning.length > current.reasoning.length) pending.reasoning else current.reasoning,
                )
            }.collect { emit(it) }
        }
    }

    override fun isGenerating(conversationId: Long): Flow<Boolean> =
        activeIds.map { conversationId in it }.distinctUntilChanged()

    private val blankMutex = Mutex()
    private var lastBlank: Long? = null

    override suspend fun openBlank(provider: ProviderId, model: String): Long = blankMutex.withLock {
        val chosen = model.trim().ifBlank { settingsRepository.get(provider).model.ifBlank { provider.defaultModel } }
        val previous = lastBlank
        if (previous != null && previous !in protectedConversationIds() &&
            conversationDao.isBlankPlaceholder(previous, provider.name, chosen, context.getString(R.string.assistant_prompt))
        ) return@withLock previous
        createConversation(provider, chosen).also { lastBlank = it }
    }

    override suspend fun createConversation(provider: ProviderId, model: String): Long {
        val config = settingsRepository.get(provider)
        val chosen = model.trim().ifBlank { config.model.ifBlank { provider.defaultModel } }
        return conversationDao.insert(
            ConversationEntity(
                // 空标题表示「还没自动命名」，界面再显示当前语言的「新对话」。
                title = "",
                provider = provider.name,
                model = chosen,
                systemPrompt = context.getString(R.string.assistant_prompt),
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    override suspend fun updateModel(conversationId: Long, model: String): String? {
        val chosen = model.trim()
        if (chosen.isEmpty()) return context.getString(R.string.choose_model_error)
        if (jobs[conversationId]?.isCompleted == false) return context.getString(R.string.generating)
        val conversation = conversationDao.get(conversationId) ?: return context.getString(R.string.conversation_missing)
        conversationDao.update(
            conversation.copy(model = chosen, updatedAt = System.currentTimeMillis()),
        )
        return null
    }

    override suspend fun updateSystemPrompt(conversationId: Long, prompt: String): String? {
        if (jobs[conversationId]?.isCompleted == false) return context.getString(R.string.generating)
        val conversation = conversationDao.get(conversationId) ?: return context.getString(R.string.conversation_missing)
        conversationDao.update(
            conversation.copy(
                systemPrompt = prompt.trim().ifBlank { context.getString(R.string.assistant_prompt) },
                updatedAt = System.currentTimeMillis(),
            ),
        )
        return null
    }

    override suspend fun setPinned(id: Long, pinned: Boolean) {
        conversationDao.setPinned(id, pinned)
    }

    override suspend fun setThinking(id: Long, thinking: Boolean) {
        conversationDao.setThinking(id, thinking)
    }

    /**
     * 分享文本落成草稿。
     *
     * 草稿不进 messages 表：它还没被发送，塞进历史会让模型以为用户已经说过这句话。
     * 因此草稿存在会话的 title 之外的一个内存表里，由 ChatViewModel 首次读取。
     */
    override suspend fun setDraft(conversationId: Long, text: String) {
        drafts[conversationId] = ChatDraft(text = text, uris = drafts[conversationId]?.uris.orEmpty())
    }

    override suspend fun setDraftImages(conversationId: Long, uris: List<Uri>) {
        val imported = uris.mapNotNull { mediaStore.importUserImage(it) }
        drafts[conversationId] = ChatDraft(
            text = drafts[conversationId]?.text.orEmpty(),
            uris = imported.map { Uri.fromFile(java.io.File(it.path)) },
        )
    }

    override fun takeDraft(conversationId: Long): ChatDraft? = drafts.remove(conversationId)

    override suspend fun renameConversation(id: Long, title: String) {
        val clean = title.trim()
        if (clean.isNotEmpty()) conversationDao.rename(id, clean)
    }

    override suspend fun deleteConversation(id: Long) {
        if (id !in protectedConversationIds()) conversationDao.trash(listOf(id), System.currentTimeMillis())
    }

    override suspend fun send(
        conversationId: Long,
        text: String,
        imageUris: List<Uri>,
        drawMode: Boolean,
        expectedImageRoute: ImageGenerationRoute?,
    ): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty() && imageUris.isEmpty()) return context.getString(R.string.enter_message)
        if (jobs[conversationId]?.isCompleted == false) return context.getString(R.string.generating)
        if (imageUris.size > ChatMediaStore.MAX_ATTACHMENTS) {
            return context.getString(R.string.too_many_images, ChatMediaStore.MAX_ATTACHMENTS)
        }
        val prepared = prepare(conversationId) ?: return context.getString(R.string.conversation_missing)
        val (conversation, provider, config) = prepared
        // 仅显式画图模式触发生图，避免「画一张…」等口语误劫持普通聊天。
        val shouldDraw = drawMode
        val imageTarget = if (shouldDraw) {
            resolveImageTarget(provider) ?: return context.getString(R.string.need_doubao_for_draw)
        } else null
        if (shouldDraw) {
            // UI 看到的目的地若已变化，保留草稿，禁止静默发给另一个服务商。
            if (expectedImageRoute != null && expectedImageRoute != imageTarget?.route) {
                return context.getString(R.string.draw_route_changed)
            }
        } else {
            val rejected = rejectIfBusyOrMissingKey(conversationId, provider, config)
            if (rejected != null) return rejected
            if (imageUris.isNotEmpty() &&
                !modelCatalog.supportsVision(provider, conversation.model.ifBlank { config.model })
            ) {
                return context.getString(R.string.model_no_vision)
            }
        }
        val imported = imageUris.mapNotNull { mediaStore.importUserImage(it) }
        if (imageUris.isNotEmpty() && imported.isEmpty()) {
            return context.getString(R.string.image_import_failed)
        }
        if (!start(conversation.id) {
                if (shouldDraw) {
                    generateImage(
                        conversation = conversation,
                        prompt = trimmed.ifBlank { context.getString(R.string.draw_default_prompt) },
                        imported = imported,
                        insertUser = true,
                        parentId = conversation.leafMessageId,
                        target = requireNotNull(imageTarget),
                    )
                } else {
                    generate(conversation, provider, config, trimmed, imported, conversation.leafMessageId)
                }
            }
        ) {
            mediaStore.deletePaths(imported.map { it.path })
            return context.getString(R.string.generating)
        }
        return null
    }

    override suspend fun retry(conversationId: Long): String? {
        if (jobs[conversationId]?.isCompleted == false) return context.getString(R.string.generating)
        val prepared = prepare(conversationId) ?: return context.getString(R.string.conversation_missing)
        val (conversation, provider, config) = prepared
        // 只重试激活路径上的失败助手消息：别的分支可能也有失败记录，不能误删。
        val path = activePath(conversation)
        val last = path.lastOrNull() ?: return context.getString(R.string.nothing_to_retry)
        if (last.role != Role.ASSISTANT.name || last.status != MessageStatus.FAILED.name) {
            return context.getString(R.string.nothing_to_retry)
        }
        // 失败助手消息的父节点就是这一轮的用户消息。
        val user = last.parentId.takeIf { it > 0L }?.let { messageDao.byId(it) }
        val prompt = user?.content.orEmpty()
        val drawRetry = last.error.startsWith(DRAW_ERROR_PREFIX)
        val retryTarget = if (drawRetry) {
            resolveImageTarget(provider) ?: return context.getString(R.string.need_doubao_for_draw)
        } else null
        if (!drawRetry) {
            val rejected = rejectIfBusyOrMissingKey(conversationId, provider, config)
            if (rejected != null) return rejected
        }
        // 1.3 起不删除失败回复：在同一父节点下新增兄弟助手消息，旧回复可用切换器找回。
        if (!start(conversation.id) {
                if (drawRetry) {
                    val refs = user?.let {
                        attachmentDao.forMessage(it.id)
                            .filter { it.source == AttachmentSource.USER.name }
                            .map { attachment -> ChatMediaStore.ImportedImage(attachment.localPath, attachment.mime) }
                    }.orEmpty()
                    generateImage(
                        conversation = conversation,
                        prompt = prompt.ifBlank { context.getString(R.string.draw_default_prompt) },
                        imported = refs,
                        insertUser = false,
                        parentId = last.parentId,
                        target = requireNotNull(retryTarget),
                    )
                } else {
                    // 当前 leaf 还是那条失败的助手消息，直接在这种位置补一条兄弟回复。
                    generate(
                        conversation = conversation,
                        provider = provider,
                        config = config,
                        newUserText = null,
                        imported = emptyList(),
                        parentId = last.parentId,
                    )
                }
            }
        ) {
            return context.getString(R.string.generating)
        }
        return null
    }

    override suspend fun editAndSend(conversationId: Long, messageId: Long, newText: String): String? {
        val trimmed = newText.trim()
        if (trimmed.isEmpty()) return context.getString(R.string.enter_message)
        if (jobs[conversationId]?.isCompleted == false) return context.getString(R.string.generating)
        val prepared = prepare(conversationId) ?: return context.getString(R.string.conversation_missing)
        val (conversation, provider, config) = prepared
        val target = messageDao.byId(messageId) ?: return context.getString(R.string.nothing_to_retry)
        if (target.conversationId != conversationId) return context.getString(R.string.nothing_to_retry)
        val rejected = rejectIfBusyOrMissingKey(conversationId, provider, config)
        if (rejected != null) return rejected
        if (!start(conversation.id) {
                // 新用户消息挂在被编辑消息的父节点下，成为同级的兄弟分支。
                generate(
                    conversation = conversation,
                    provider = provider,
                    config = config,
                    newUserText = trimmed,
                    imported = emptyList(),
                    parentId = target.parentId,
                )
            }
        ) {
            return context.getString(R.string.generating)
        }
        return null
    }

    override suspend fun switchBranch(conversationId: Long, messageId: Long): String? {
        if (jobs[conversationId]?.isCompleted == false) return context.getString(R.string.generating)
        val conversation = conversationDao.get(conversationId)
            ?: return context.getString(R.string.conversation_missing)
        val target = messageDao.byId(messageId) ?: return context.getString(R.string.nothing_to_retry)
        if (target.conversationId != conversationId) return context.getString(R.string.nothing_to_retry)
        val all = messageDao.list(conversationId)
        val leaf = BranchPath.deepestLeafOrdered(
            items = all,
            targetId = messageId,
            order = compareBy({ it.createdAt }, { it.id }),
            idOf = { it.id },
            parentOf = { it.parentId },
        )
        if (leaf <= 0L) return context.getString(R.string.nothing_to_retry)
        conversationDao.setLeaf(conversation.id, leaf)
        return null
    }

    override suspend fun forkFromNode(
        conversationId: Long,
        nodeId: Long,
        text: String,
        modelOverride: String?,
    ): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return context.getString(R.string.enter_message)
        if (jobs[conversationId]?.isCompleted == false) return context.getString(R.string.generating)
        val prepared = prepare(conversationId) ?: return context.getString(R.string.conversation_missing)
        val (conversation, provider, config) = prepared
        val target = messageDao.byId(nodeId) ?: return context.getString(R.string.nothing_to_retry)
        if (target.conversationId != conversationId) return context.getString(R.string.nothing_to_retry)
        val rejected = rejectIfBusyOrMissingKey(conversationId, provider, config)
        if (rejected != null) return rejected
        // USER 节点同级裂变（避免 USER→USER）；ASSISTANT 节点直接向下追问。
        val parentId = if (target.role == Role.USER.name) target.parentId else target.id
        val override = modelOverride?.trim()?.takeIf { it.isNotBlank() && it != conversation.model }
        val effectiveConversation = if (override != null) {
            conversationDao.touch(
                id = conversation.id,
                title = conversation.title,
                model = override,
                updatedAt = System.currentTimeMillis(),
            )
            conversation.copy(model = override)
        } else {
            conversation
        }
        if (!start(effectiveConversation.id) {
                generate(
                    conversation = effectiveConversation,
                    provider = provider,
                    config = config,
                    newUserText = trimmed,
                    imported = emptyList(),
                    parentId = parentId,
                )
            }
        ) {
            return context.getString(R.string.generating)
        }
        return null
    }

    override suspend fun mergeBranches(
        conversationId: Long,
        branchALeafId: Long,
        branchBLeafId: Long,
        mode: MergeMode,
        userInstruction: String,
    ): String? {
        if (jobs[conversationId]?.isCompleted == false) return context.getString(R.string.generating)
        val prepared = prepare(conversationId) ?: return context.getString(R.string.conversation_missing)
        val (conversation, provider, config) = prepared
        val rejected = rejectIfBusyOrMissingKey(conversationId, provider, config)
        if (rejected != null) return rejected
        val all = messageDao.list(conversationId).map { it.toDomain() }
        if (!BranchMerge.canMerge(all, branchALeafId, branchBLeafId)) {
            return context.getString(R.string.mindmap_merge_same_branch)
        }
        val mergeParentId = BranchMerge.resolveMergeParentId(all, branchALeafId, branchBLeafId)
        val branchA = BranchMerge.extractDivergentSegment(all, branchALeafId, mergeParentId)
        val branchB = BranchMerge.extractDivergentSegment(all, branchBLeafId, mergeParentId)
        val hasArtifacts = (branchA + branchB).any { ArtifactExtractor.hasArtifact(it.content) }
        val isEnglish = context.resources.configuration.locales[0].language.equals("en", ignoreCase = true)
        val prompt = BranchMerge.buildMergePrompt(
            mode = mode,
            branchA = branchA,
            branchB = branchB,
            userInstruction = userInstruction,
            hasArtifacts = hasArtifacts,
            isEnglish = isEnglish,
        )
        if (!start(conversation.id) {
                generate(
                    conversation = conversation,
                    provider = provider,
                    config = config,
                    newUserText = prompt,
                    imported = emptyList(),
                    parentId = mergeParentId,
                )
            }
        ) {
            return context.getString(R.string.generating)
        }
        return null
    }

    /** 当前激活路径（含 FAILED，生成历史时再按状态过滤）。 */
    private suspend fun activePath(conversation: ConversationEntity): List<MessageEntity> {
        val all = messageDao.list(conversation.id)
        val leaf = conversation.leafMessageId
        return BranchPath.resolveOrdered(
            items = all,
            leafId = leaf,
            order = compareBy({ it.createdAt }, { it.id }),
            idOf = { it.id },
            parentOf = { it.parentId },
        )
    }

    override fun stop(conversationId: Long) {
        jobs[conversationId]?.cancel()
    }

    private suspend fun prepare(conversationId: Long): Triple<ConversationEntity, ProviderId, ProviderConfig>? {
        val conversation = conversationDao.get(conversationId) ?: return null
        val provider = runCatching { ProviderId.valueOf(conversation.provider) }.getOrNull() ?: return null
        return Triple(conversation, provider, settingsRepository.get(provider))
    }

    private fun rejectIfBusyOrMissingKey(
        conversationId: Long,
        provider: ProviderId,
        config: ProviderConfig,
    ): String? {
        if (jobs[conversationId]?.isCompleted == false) return context.getString(R.string.generating)
        // 免密钥车道（免费池 / 自定义端点）不校验 Key，也不再拦截发送。
        if (config.apiKey.isBlank() && provider.requiresKey) {
            return context.getString(R.string.need_provider_key, context.getString(provider.nameRes))
        }
        return null
    }

    private fun start(conversationId: Long, block: suspend () -> Unit): Boolean {
        // 先建一个惰性任务，等占位成功后再真正启动，避免两次快速发送都插入了用户消息。
        val job = appScope.launch(start = CoroutineStart.LAZY) { block() }
        var claimed = false
        jobs.compute(conversationId) { _, existing ->
            if (existing != null && !existing.isCompleted) {
                claimed = false
                existing
            } else {
                claimed = true
                job
            }
        }
        if (!claimed) {
            job.cancel()
            return false
        }
        activeIds.update { it + conversationId }
        job.invokeOnCompletion {
            jobs.compute(conversationId) { _, current ->
                if (current !== job) current else {
                    activeIds.update { ids -> ids - conversationId }
                    null
                }
            }
        }
        job.start()
        return true
    }

    private suspend fun generate(
        conversation: ConversationEntity,
        provider: ProviderId,
        config: ProviderConfig,
        newUserText: String?,
        imported: List<ChatMediaStore.ImportedImage>,
        parentId: Long,
    ) {
        var assistantId = 0L
        var userId = 0L
        val output = ChatStreamBuffer(SystemClock.elapsedRealtime())
        var terminal = false
        try {
            val now = System.currentTimeMillis()
            val userText = newUserText.orEmpty()
            if (newUserText != null || imported.isNotEmpty()) {
                userId = messageDao.insertAndActivate(
                    MessageEntity(
                        conversationId = conversation.id,
                        role = Role.USER.name,
                        content = userText,
                        status = MessageStatus.DONE.name,
                        createdAt = now,
                        parentId = parentId,
                    ),
                )
                if (imported.isNotEmpty()) {
                    attachmentDao.insertAll(
                        imported.mapIndexed { index, image ->
                            AttachmentEntity(
                                messageId = userId,
                                conversationId = conversation.id,
                                localPath = image.path,
                                mime = image.mime,
                                source = AttachmentSource.USER.name,
                                sortOrder = index,
                            )
                        },
                    )
                }
            }
            val model = conversation.model.ifBlank {
                config.model.ifBlank { provider.defaultModel }
            }
            // 用列级更新而不是整行覆盖：整行写回会把刚推进的 leafMessageId 冲回旧值。
            conversationDao.touch(
                id = conversation.id,
                title = if ((newUserText != null || imported.isNotEmpty()) &&
                    isUntitled(conversation.title)
                ) {
                    userText.take(24).ifBlank { context.getString(R.string.image_message_title) }
                } else {
                    conversation.title
                },
                model = model,
                updatedAt = now,
            )
            assistantId = insertStreamingRow(
                MessageEntity(
                    conversationId = conversation.id,
                    role = Role.ASSISTANT.name,
                    content = "",
                    status = MessageStatus.STREAMING.name,
                    createdAt = System.currentTimeMillis(),
                    // 新用户消息刚插入时用它作父节点；重试时为原用户消息。
                    parentId = if (userId != 0L) userId else parentId,
                ),
            )
            // 本轮的用户消息（新插入的，或重试时已有的那条）就是历史回溯的起点。
            val historyLeaf = if (userId != 0L) userId else parentId
            val messages = buildWireHistory(conversation, historyLeaf)
            val doubaoKeyReady = settingsRepository.get(ProviderId.DOUBAO).apiKey.isNotBlank()
            val geminiKeyReady = settingsRepository.get(ProviderId.GEMINI).apiKey.isNotBlank()
            val enableTool = (provider == ProviderId.DOUBAO && doubaoKeyReady) ||
                (provider == ProviderId.GEMINI && geminiKeyReady)
            val llm = providers[provider]
                ?: error(context.getString(R.string.provider_missing, context.getString(provider.nameRes)))
            // 本地工具在收费车道声明；MCP 外部工具在非免费车道声明（需用户逐次或会话级审批）。
            val localSchemas = if (provider.requiresKey) {
                toolRegistry.specs().map { spec ->
                    com.yuguang.lumo.data.remote.toolSchemaOf(spec.name, spec.description, spec.parameters)
                }
            } else {
                emptyList()
            }
            val mcpSchemas = if (provider != ProviderId.FREE) {
                runCatching { mcpRepository.enabledTools() }.getOrDefault(emptyList()).map { tool ->
                    val schema = runCatching {
                        json.parseToJsonElement(tool.inputSchemaJson).jsonObject
                    }.getOrElse { emptyToolSchema() }
                    com.yuguang.lumo.data.remote.toolSchemaOf(
                        name = McpProtocol.namespacedToolName(tool.serverId, tool.name),
                        description = "[MCP:${tool.serverName}] ${tool.description}",
                        parameters = schema,
                    )
                }
            } else {
                emptyList()
            }
            val toolSchemas = localSchemas + mcpSchemas
            val offeredNames = toolSchemas.mapNotNull { it["function"]?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull }.toSet()
            var pendingTools: List<ToolCallRequest> = emptyList()
            var pendingThoughtSignature = ""
            // 一轮对话最多允许三轮工具调用，防止模型自己绕圈。
            val working = messages.toMutableList()
            val trace = StringBuilder()
            var round = 0
            while (true) {
                output.startRound()
                var completed = false
                var failed: String? = null
                var usagePrompt = 0
                var usageCompletion = 0
                llm.stream(
                    apiKey = config.apiKey,
                    baseUrl = config.baseUrl,
                    request = ChatRequest(
                        model = model,
                        messages = working.toList(),
                        enableImageTool = enableTool,
                        thinking = conversation.thinking,
                        fallbackModels = if (provider == ProviderId.FREE) {
                            freeFallbackChain.filter { it != model }
                        } else {
                            emptyList()
                        },
                        maxOutputTokens = if (provider == ProviderId.FREE) FREE_MAX_OUTPUT else 0,
                        toolSchemas = toolSchemas,
                    ),
                ).collect { event ->
                    when (event) {
                        is StreamEvent.Delta, is StreamEvent.Reasoning -> {
                            val text = if (event is StreamEvent.Delta) event.text else (event as StreamEvent.Reasoning).text
                            val update = output.append(text, event is StreamEvent.Reasoning, SystemClock.elapsedRealtime())
                            if (update.show) {
                                val value = StreamingText(assistantId, output.answerText(), output.reasoningText())
                                streaming.update { it + (conversation.id to value) }
                            }
                            if (update.store) {
                                messageDao.updateBody(
                                    assistantId, output.answerText(), output.reasoningText(), MessageStatus.STREAMING.name, "",
                                )
                            }
                        }
                        is StreamEvent.ToolCalls -> {
                            pendingTools = event.calls
                            pendingThoughtSignature = event.thoughtSignature
                        }
                        is StreamEvent.Completed -> {
                            usagePrompt += event.promptTokens ?: 0
                            usageCompletion += event.completionTokens ?: 0
                            completed = true
                        }
                        is StreamEvent.Failed -> failed = event.message
                    }
                }
                if (!completed && failed == null) failed = context.getString(R.string.request_failed)
                if (failed != null) {
                    messageDao.updateBody(
                        assistantId,
                        output.answerText(),
                        output.reasoningText(),
                        MessageStatus.FAILED.name,
                        failed,
                    )
                    terminal = true
                    break
                }

                // 生图工具走豆包 Seedream 或 Gemini Nano Banana 的独立分支。
                val imageCall = pendingTools.firstOrNull { call ->
                    call.name.equals(DoubaoProvider.GENERATE_IMAGE_TOOL, ignoreCase = true)
                }
                if (enableTool && imageCall != null) {
                    val body = output.answerText().ifBlank {
                        if (output.reasoningText().isNotBlank()) context.getString(R.string.thinking_only_reply) else ""
                    }
                    handleImageTools(assistantId, conversation, pendingTools, body)
                    messageDao.updateUsage(assistantId, usagePrompt, usageCompletion)
                    settingsRepository.rememberRecent(provider, model)
                    scheduleMemoryExtraction(conversation, provider, model)
                    scheduleAutoTitle(conversation, provider, model)
                    terminal = true
                    break
                }

                val executable = pendingTools.filter {
                    it.name in offeredNames && (toolRegistry.spec(it.name) != null || McpProtocol.isMcpToolName(it.name))
                }
                if (executable.isEmpty() || round >= MAX_TOOL_ROUNDS) {
                    val body = output.answerText().ifBlank {
                        if (output.reasoningText().isNotBlank()) context.getString(R.string.thinking_only_reply) else ""
                    }
                    messageDao.updateBody(assistantId, body, output.reasoningText(), MessageStatus.DONE.name, "")
                    messageDao.updateToolTrace(assistantId, trace.toString())
                    messageDao.updateUsage(assistantId, usagePrompt, usageCompletion)
                    settingsRepository.rememberRecent(provider, model)
                    scheduleMemoryExtraction(conversation, provider, model)
                    scheduleAutoTitle(conversation, provider, model)
                    terminal = true
                    break
                }

                // 把这一轮的助手回复与工具结果追加进历史，再请求下一轮。
                working += WireMessage(
                    role = Role.ASSISTANT,
                    text = output.roundText(),
                    toolCalls = executable,
                    thoughtSignature = pendingThoughtSignature,
                )
                executable.forEach { call ->
                    val result = if (McpProtocol.isMcpToolName(call.name)) {
                        mcpRepository.callTool(call.name, call.argumentsJson) { tool, approvalKey, destination ->
                            toolApprovalBus.requestApproval(
                                conversationId = conversation.id,
                                toolName = tool.name,
                                serverName = tool.serverName,
                                approvalKey = approvalKey,
                                argumentsJson = call.argumentsJson,
                                destination = destination,
                            ) != ToolApprovalDecision.DENY
                        }
                    } else {
                        toolRegistry.execute(call.name, call.argumentsJson)
                    }
                    working += WireMessage(
                        Role.TOOL,
                        result,
                        toolCallId = call.id,
                        toolName = call.name,
                    )
                    trace.append(call.name).append(" -> ")
                        .append(result.replace('\n', ' ').take(200)).append('\n')
                }
                messageDao.updateBody(
                    assistantId,
                    output.answerText(),
                    output.reasoningText(),
                    MessageStatus.STREAMING.name,
                    "",
                )
                pendingTools = emptyList()
                pendingThoughtSignature = ""
                round++
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                finishCancelled(
                    conversation.id, assistantId, userId.takeIf { it > 0L } ?: conversation.leafMessageId,
                    output.answerText(), output.reasoningText(), terminal,
                )
            }
            throw cancelled
        } catch (error: Exception) {
            if (assistantId != 0L && !terminal) {
                messageDao.updateBody(
                    assistantId,
                    output.answerText(),
                    output.reasoningText(),
                    MessageStatus.FAILED.name,
                    error.message ?: context.getString(R.string.request_failed),
                )
            }
        } finally {
            streaming.update { it - conversation.id }
        }
    }

    // If cancellation races Room's commit, still return the id so cancellation can
    // discard exactly the placeholder it owns.
    private suspend fun insertStreamingRow(row: MessageEntity): Long =
        withContext(NonCancellable) { messageDao.insertAndActivate(row) }

    /**
     * 异步提炼长期记忆。
     *
     * 只在记忆开启且本轮有用户消息时触发；用当前会话模型，失败静默。
     */
    /**
     * 异步生成 AI 标题（1.3）。
     *
     * 首轮结束后触发一次；开关关闭或标题已存在时直接跳过，失败静默。
     * 分支/重试路径不要额外调用——[AutoTitler.shouldTitle] 自带幂等判断。
     */
    private fun scheduleAutoTitle(
        conversation: ConversationEntity,
        provider: ProviderId,
        model: String,
    ) {
        appScope.launch {
            runCatching { autoTitler.maybeTitle(conversation.id, provider, model) }
        }
    }

    private fun scheduleMemoryExtraction(
        conversation: ConversationEntity,
        provider: ProviderId,
        model: String,
    ) {
        appScope.launch {
            runCatching {
                if (!settingsRepository.memoryEnabled()) return@runCatching
                val recent = messageDao.recentDone(conversation.id, MEMORY_SOURCE_TURNS).asReversed()
                if (recent.none { it.role == Role.USER.name }) return@runCatching
                val transcript = recent.map { WireMessage(Role.valueOf(it.role), it.content) }
                memoryStore.extract(conversation.id, provider, model, transcript)
            }
        }
    }

    private suspend fun handleImageTools(
        assistantId: Long,
        conversation: ConversationEntity,
        calls: List<ToolCallRequest>,
        priorContent: String,
    ) {
        val drawCall = calls.firstOrNull {
            it.name.equals(DoubaoProvider.GENERATE_IMAGE_TOOL, ignoreCase = true)
        }
        if (drawCall == null) {
            messageDao.updateBody(assistantId, priorContent, "", MessageStatus.DONE.name, "")
            return
        }
        val prompt = parseToolPrompt(drawCall.argumentsJson)
            ?: priorContent.takeIf { it.isNotBlank() }
            ?: context.getString(R.string.draw_default_prompt)
        messageDao.updateBody(
            assistantId,
            context.getString(R.string.drawing_in_progress),
            "",
            MessageStatus.STREAMING.name,
            "",
        )
        try {
            val usedGemini = attachGeneratedImage(assistantId, conversation, prompt, emptyList())
            val doneRes = if (usedGemini) R.string.draw_done_gemini else R.string.draw_done_seedream
            val caption = priorContent.ifBlank { context.getString(doneRes) }
            messageDao.updateBody(assistantId, caption, "", MessageStatus.DONE.name, "")
        } catch (error: Exception) {
            messageDao.updateBody(
                assistantId,
                priorContent,
                "",
                MessageStatus.FAILED.name,
                DRAW_ERROR_PREFIX + (error.message ?: context.getString(R.string.image_gen_failed)),
            )
        }
    }

    private suspend fun generateImage(
        conversation: ConversationEntity,
        prompt: String,
        imported: List<ChatMediaStore.ImportedImage>,
        insertUser: Boolean,
        parentId: Long,
        target: ImageTarget,
    ) {
        var assistantId = 0L
        var userId = 0L
        var terminal = false
        try {
            val now = System.currentTimeMillis()
            if (insertUser) {
                userId = messageDao.insertAndActivate(
                    MessageEntity(
                        conversationId = conversation.id,
                        role = Role.USER.name,
                        content = prompt,
                        status = MessageStatus.DONE.name,
                        createdAt = now,
                        parentId = parentId,
                    ),
                )
                if (imported.isNotEmpty()) {
                    attachmentDao.insertAll(
                        imported.mapIndexed { index, image ->
                            AttachmentEntity(
                                messageId = userId,
                                conversationId = conversation.id,
                                localPath = image.path,
                                mime = image.mime,
                                source = AttachmentSource.USER.name,
                                sortOrder = index,
                            )
                        },
                    )
                }
                conversationDao.touch(
                    id = conversation.id,
                    title = if (isUntitled(conversation.title)) {
                        prompt.take(24).ifBlank { context.getString(R.string.draw_message_title) }
                    } else {
                        conversation.title
                    },
                    model = conversation.model,
                    updatedAt = now,
                )
            }
            assistantId = insertStreamingRow(
                MessageEntity(
                    conversationId = conversation.id,
                    role = Role.ASSISTANT.name,
                    content = context.getString(R.string.drawing_in_progress),
                    status = MessageStatus.STREAMING.name,
                    createdAt = System.currentTimeMillis(),
                    parentId = if (userId != 0L) userId else parentId,
                ),
            )
            val usedGemini = attachGeneratedImage(assistantId, conversation, prompt, imported, target)
            val doneRes = if (usedGemini) R.string.draw_done_gemini else R.string.draw_done_seedream
            messageDao.updateBody(
                assistantId,
                context.getString(doneRes),
                "",
                MessageStatus.DONE.name,
                "",
            )
            terminal = true
        } catch (cancelled: CancellationException) {
            if (assistantId != 0L && !terminal) {
                withContext(NonCancellable) {
                    messageDao.discardPending(
                        conversation.id, assistantId, userId.takeIf { it > 0L } ?: conversation.leafMessageId,
                    )
                }
            }
            throw cancelled
        } catch (error: Exception) {
            if (assistantId != 0L && !terminal) {
                messageDao.updateBody(
                    assistantId,
                    context.getString(R.string.drawing_in_progress),
                    "",
                    MessageStatus.FAILED.name,
                    DRAW_ERROR_PREFIX + (error.message ?: context.getString(R.string.image_gen_failed)),
                )
            }
        }
    }

    private data class ImageTarget(val route: ImageGenerationRoute, val config: ProviderConfig)

    private suspend fun resolveImageTarget(provider: ProviderId): ImageTarget? {
        val doubao = settingsRepository.get(ProviderId.DOUBAO)
        val gemini = settingsRepository.get(ProviderId.GEMINI)
        val route = ImageGenerationRoute.select(provider, gemini.apiKey.isNotBlank(), doubao.apiKey.isNotBlank())
            ?: return null
        return ImageTarget(route, if (route == ImageGenerationRoute.GEMINI) gemini else doubao)
    }

    /** 返回 true 表示由 Gemini Nano Banana 生成，false 表示由豆包 Seedream 生成。 */
    private suspend fun attachGeneratedImage(
        assistantId: Long,
        conversation: ConversationEntity,
        prompt: String,
        imported: List<ChatMediaStore.ImportedImage>,
        target: ImageTarget? = null,
    ): Boolean {
        val selected = target ?: resolveImageTarget(ProviderId.valueOf(conversation.provider))
            ?: error(context.getString(R.string.need_doubao_for_draw))
        val useGemini = selected.route == ImageGenerationRoute.GEMINI
        val refs = imported.mapNotNull { mediaStore.toDataUrl(it.path, it.mime) }
        val result = if (useGemini) {
            val geminiImageModel = ImageGenerationRoute.geminiModel(
                ProviderId.valueOf(conversation.provider), conversation.model,
            )
            geminiImageClient.generate(
                apiKey = selected.config.apiKey,
                baseUrl = selected.config.baseUrl,
                model = geminiImageModel,
                prompt = prompt,
                referenceDataUrls = refs,
            )
        } else {
            seedreamClient.generate(
                apiKey = selected.config.apiKey,
                baseUrl = selected.config.baseUrl,
                model = modelCatalog.preferredImageGenModel(),
                prompt = prompt,
                referenceDataUrls = refs,
            )
        }
        val bytes = result.bytes ?: error(context.getString(R.string.image_gen_empty))
        val path = mediaStore.saveGenerated(bytes, result.mime)
        attachmentDao.insert(
            AttachmentEntity(
                messageId = assistantId,
                conversationId = conversation.id,
                localPath = path,
                mime = result.mime,
                source = AttachmentSource.GENERATED.name,
                remoteUrl = result.url.orEmpty(),
                sortOrder = 0,
            ),
        )
        return useGemini
    }

    /**
     * 组装发给模型的历史。
     *
     * 1.3 起先取激活路径（leaf 沿 parentId 回溯），再沿用条数/字符预算裁剪；
     * 别的分支的消息绝不发给模型，否则改一句话后模型会同时看到两版答案。
     *
     * @param leafId 从哪条消息回溯；编辑旧消息时是新的用户消息，重试时是原用户消息，
     *   这样历史只含该分支的祖先链，不会把后面分支的内容也带上。
     */
    private suspend fun buildWireHistory(
        conversation: ConversationEntity,
        leafId: Long = 0L,
    ): List<WireMessage> {
        val path = if (leafId > 0L) {
            BranchPath.resolveOrdered(
                items = messageDao.list(conversation.id),
                leafId = leafId,
                order = compareBy({ it.createdAt }, { it.id }),
                idOf = { it.id },
                parentOf = { it.parentId },
            )
        } else {
            activePath(conversation)
        }
        // 保留 FAILED 链路（切换器要能看到），但只把 DONE 发给模型。
        val recent = path
            .filter { it.status == MessageStatus.DONE.name }
            .takeLast(HISTORY_FETCH_LIMIT)
        val window = if (recent.isEmpty()) {
            emptyList()
        } else {
            val start = historyStartIndex(
                textLengths = recent.map { it.content.length },
                maxMessages = HISTORY_MAX_MESSAGES,
                maxChars = HISTORY_MAX_CHARS,
            )
            recent.subList(start, recent.size)
        }
        val userIds = window.filter { it.role == Role.USER.name }.map { it.id }
        val images = if (userIds.isEmpty()) {
            emptyMap()
        } else {
            attachmentDao.forUserMessages(userIds).groupBy { it.messageId }
        }
        var imagesLeft = IMAGE_HISTORY_LIMIT
        var imageCharsLeft = IMAGE_HISTORY_CHARS
        // 长期记忆：作为额外 system 消息插在人设之后，预算独立，不挤占对话历史。
        val memoryBlock = memoryStore.promptBlock()
        val lastUserText = window.lastOrNull {
            it.role == Role.USER.name && it.content.isNotBlank()
        }?.content.orEmpty()
        val ragBlock = if (settingsRepository.ragEnabled() && lastUserText.isNotBlank()) {
            runCatching { knowledgeRepository.retrievePromptBlock(lastUserText) }.getOrDefault("")
        } else {
            ""
        }
        return buildList {
            if (conversation.systemPrompt.isNotBlank()) {
                add(WireMessage(Role.SYSTEM, conversation.systemPrompt))
            }
            if (memoryBlock.isNotBlank()) {
                add(WireMessage(Role.SYSTEM, memoryBlock))
            }
            if (ragBlock.isNotBlank()) {
                add(WireMessage(Role.SYSTEM, ragBlock))
            }
            window.forEach { row ->
                val role = Role.valueOf(row.role)
                val picked = mutableListOf<AttachmentEntity>()
                if (role == Role.USER) {
                    for (attachment in images[row.id].orEmpty()) {
                        if (picked.size >= imagesLeft) break
                        val encoded = mediaStore.encodedLength(attachment.localPath)
                        if (encoded <= 0 || encoded > imageCharsLeft) continue
                        imageCharsLeft -= encoded
                        picked += attachment
                    }
                }
                imagesLeft -= picked.size
                val dataUrls = picked.mapNotNull { mediaStore.toDataUrl(it.localPath, it.mime) }
                add(WireMessage(role, row.content, dataUrls))
            }
        }
    }

    private fun parseToolPrompt(argumentsJson: String): String? {
        if (argumentsJson.isBlank()) return null
        return runCatching {
            json.parseToJsonElement(argumentsJson).jsonObject["prompt"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private suspend fun finishCancelled(
        conversationId: Long,
        assistantId: Long,
        fallbackLeaf: Long,
        content: String,
        reasoning: String,
        terminal: Boolean,
    ) {
        if (assistantId == 0L || terminal) return
        if (content.isBlank() && reasoning.isBlank()) {
            messageDao.discardPending(conversationId, assistantId, fallbackLeaf)
        } else {
            messageDao.updateBody(assistantId, content, reasoning, MessageStatus.DONE.name, "")
        }
    }

    private data class StreamingText(
        val messageId: Long,
        val content: String,
        val reasoning: String,
    )

    /**
     * 空标题表示还没自动命名。旧版本把本地化的「新对话」写进了库，
     * 读出来时统一归一成空串，避免换系统语言后标题还是旧语言。
     */
    private fun isUntitled(title: String): Boolean =
        title.isBlank() || title == LEGACY_NEW_CHAT_ZH || title == LEGACY_NEW_CHAT_EN

    private fun ConversationEntity.toDomain(): Conversation = Conversation(
        id = id,
        title = if (isUntitled(title)) "" else title,
        provider = ProviderId.valueOf(provider),
        model = model,
        systemPrompt = systemPrompt,
        updatedAt = updatedAt,
        thinking = thinking,
        leafMessageId = leafMessageId,
        pinned = pinned,
        archived = archived,
        trashedAt = trashedAt,
    )

    /** Minimal list projection. Detail/edit paths always re-read the full entity. */
    private fun LibraryRow.toLibraryConversation(): Conversation = Conversation(
        id = id,
        title = if (isUntitled(title)) "" else title,
        provider = ProviderId.valueOf(provider),
        model = model,
        systemPrompt = "",
        updatedAt = updatedAt,
        pinned = pinned,
        archived = archived,
        trashedAt = trashedAt,
        hasAttachments = hasAttachments,
        preview = preview?.trim()?.replace('\n', ' ')?.take(120),
    )

    private fun ConversationSummaryRow.toDomain(): Conversation = Conversation(
        id = id,
        title = if (isUntitled(title)) "" else title,
        provider = ProviderId.valueOf(provider),
        model = model,
        systemPrompt = systemPrompt,
        updatedAt = updatedAt,
        pinned = pinned,
        thinking = thinking,
        preview = preview?.trim()?.replace('\n', ' ')?.take(120),
        totalTokens = totalTokens,
        archived = archived,
        trashedAt = trashedAt,
        hasAttachments = hasAttachments,
    )

    private fun MessageEntity.toDomain(attachments: List<MessageAttachment> = emptyList()): ChatMessage =
        ChatMessage(
            id = id,
            conversationId = conversationId,
            role = Role.valueOf(role),
            content = content,
            reasoning = reasoning,
            status = MessageStatus.valueOf(status),
            error = error.removePrefix(DRAW_ERROR_PREFIX),
            createdAt = createdAt,
            attachments = attachments,
            promptTokens = promptTokens,
            completionTokens = completionTokens,
            toolTrace = toolTrace,
            parentId = parentId,
        )

    private fun AttachmentEntity.toDomain(): MessageAttachment = MessageAttachment(
        id = id,
        messageId = messageId,
        localPath = localPath,
        mime = mime,
        source = runCatching { AttachmentSource.valueOf(source) }.getOrDefault(AttachmentSource.USER),
        remoteUrl = remoteUrl,
        sortOrder = sortOrder,
    )

    companion object {
        const val DRAW_ERROR_PREFIX = "__draw__:"
        /** 免费车道的单轮输出上限：思考与正文共享，压太低会只出思考。 */
        private const val FREE_MAX_OUTPUT = 4_096
        /** 先按条数粗取，再交给 [historyStartIndex] 按字符预算裁剪。 */
        private const val HISTORY_FETCH_LIMIT = 40
        private const val HISTORY_MAX_MESSAGES = 24
        private const val HISTORY_MAX_CHARS = 12_000
        private const val IMAGE_HISTORY_LIMIT = 4
        /** 提炼记忆时回看的消息条数。 */
        private const val MEMORY_SOURCE_TURNS = 8
        /** 一轮对话最多允许的工具调用轮次。 */
        private const val MAX_TOOL_ROUNDS = 3
        /** 历史附图 base64 后的总字符预算（约 4.5 MB 原始数据）。 */
        private const val IMAGE_HISTORY_CHARS = 6_000_000L
        private const val LEGACY_NEW_CHAT_ZH = "新对话"
        private const val LEGACY_NEW_CHAT_EN = "New chat"
    }
}
