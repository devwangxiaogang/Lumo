package com.yuguang.lumo.ui.chat

import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yuguang.lumo.R
import com.yuguang.lumo.data.ArtifactStageBus
import com.yuguang.lumo.data.ChatExporter
import com.yuguang.lumo.data.FocusedTextGenerator
import com.yuguang.lumo.data.LiveArtifactDraft
import com.yuguang.lumo.data.SpeechReader
import com.yuguang.lumo.data.SpeechSplitter
import com.yuguang.lumo.data.StreamingSpeaker
import com.yuguang.lumo.data.local.ChatMediaStore
import com.yuguang.lumo.data.mcp.ToolApprovalBus
import com.yuguang.lumo.data.remote.DoubaoAsrClient
import com.yuguang.lumo.domain.ArtifactRepository
import com.yuguang.lumo.domain.ChatCommand
import com.yuguang.lumo.domain.ChatRepository
import com.yuguang.lumo.domain.ModelCatalogRepository
import com.yuguang.lumo.domain.SettingsRepository
import com.yuguang.lumo.domain.artifact.ExtractedArtifact
import com.yuguang.lumo.domain.mcp.ToolApprovalDecision
import com.yuguang.lumo.domain.mcp.ToolApprovalRequest
import com.yuguang.lumo.domain.model.ChatMessage
import com.yuguang.lumo.domain.model.Conversation
import com.yuguang.lumo.domain.model.ImageGenerationRoute
import com.yuguang.lumo.domain.model.MessageStatus
import com.yuguang.lumo.domain.model.ModelChoice
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.Role
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

data class ChatUiState(
    val conversation: Conversation? = null,
    /** 已按当前激活分支（leaf）过滤的消息，界面只显示这一段。 */
    val messages: List<ChatMessage> = emptyList(),
    val input: String = "",
    val pendingImages: List<Uri> = emptyList(),
    val drawMode: Boolean = false,
    val generating: Boolean = false,
    val speakingId: Long? = null,
    val catalog: List<ModelChoice> = emptyList(),
    /** 边生成边朗读开关（来自语音偏好）。 */
    val autoRead: Boolean = false,
    /** 分支切换器：消息 id → 它在同角色兄弟里的位置与全部候选。 */
    val branches: Map<Long, BranchEntry> = emptyMap(),
)

/** [ids] 是同一父节点下升序的兄弟 id，[index] 是当前消息在其中的下标。 */
data class BranchEntry(val ids: List<Long>, val index: Int) {
    val count: Int get() = ids.size

    fun previous(): Long? = ids.getOrNull(index - 1)

    fun next(): Long? = ids.getOrNull(index + 1)
}

data class SpeakPrompt(val message: String, val messageId: Long, val content: String)

/** 斜杠指令需要界面配合完成的一次跳转或动作。 */
sealed interface ChatNav {
    data class Translate(val text: String) : ChatNav

    data class OpenConversation(val id: Long) : ChatNav

    data object Voice : ChatNav

    data object PickModel : ChatNav

    data object Help : ChatNav

    data object Workshop : ChatNav

    data object ArtifactLive : ChatNav

    data class MindMap(val conversationId: Long) : ChatNav

    data object Council : ChatNav
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ChatViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: ChatRepository,
    private val settingsRepository: SettingsRepository,
    private val modelCatalog: ModelCatalogRepository,
    private val speechRecognizer: DoubaoAsrClient,
    private val speechReader: SpeechReader,
    private val exporter: ChatExporter,
    private val artifactRepository: ArtifactRepository,
    private val artifactStageBus: ArtifactStageBus,
    private val toolApprovalBus: ToolApprovalBus,
    private val focusedTextGenerator: FocusedTextGenerator,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private val conversationId: Long = savedStateHandle.get<Long>("id")
        ?: savedStateHandle.get<String>("id")?.toLongOrNull()
        ?: error(context.getString(R.string.missing_conversation_id))

    val pendingApproval: StateFlow<ToolApprovalRequest?> = toolApprovalBus.pending
        .map { req -> req?.takeIf { it.conversationId == conversationId } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun resolveApproval(requestId: String, decision: ToolApprovalDecision) {
        toolApprovalBus.resolve(requestId, decision)
    }

    private val input = MutableStateFlow("")
    private val pendingImages = MutableStateFlow<List<Uri>>(emptyList())
    private val drawMode = MutableStateFlow(false)
    private val errorsFlow = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val errors = errorsFlow.asSharedFlow()

    private val promptsFlow = MutableSharedFlow<SpeakPrompt>(extraBufferCapacity = 1)
    val speakPrompts = promptsFlow.asSharedFlow()

    private val navFlow = MutableSharedFlow<ChatNav>(extraBufferCapacity = 4)
    val nav = navFlow.asSharedFlow()

    // Only an acknowledged action from this screen should re-enable tail following.
    private val sentFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val sent = sentFlow.asSharedFlow()

    private val question = MutableStateFlow<ReadingSession?>(null)
    internal val reading: StateFlow<ReadingSession?> = question
    private val retained = MutableStateFlow<Map<Long, List<ReadingNote>>>(emptyMap())
    internal val readingNotes: StateFlow<Map<Long, List<ReadingNote>>> = retained
    private var questionJob: Job? = null
    internal val memberRevision = focusedTextGenerator.sessionRevision
    private val openingSession = memberRevision.value
    private val replySource = MutableStateFlow<ReadingSource?>(null)
    internal val replying: StateFlow<ReadingSource?> = replySource
    private val editDraft = MutableStateFlow<BranchDraft?>(null)
    internal val editing: StateFlow<BranchDraft?> = editDraft

    private val focusFlow = MutableStateFlow(savedStateHandle.get<Long>("focus") ?: 0L)
    val searchFocus: StateFlow<Long> = focusFlow
    private val focusNotice = MutableStateFlow<String?>(null)
    val searchFocusNotice: StateFlow<String?> = focusNotice

    fun finishSearchFocus() {
        focusFlow.value = 0L
        savedStateHandle["focus"] = 0L
    }

    fun clearSearchFocusNotice() { focusNotice.value = null }

    private val conversationFlow = repository.observeConversation(conversationId)
    val drawRoute: StateFlow<ImageGenerationRoute?> = combine(
        conversationFlow,
        settingsRepository.observe(ProviderId.GEMINI),
        settingsRepository.observe(ProviderId.DOUBAO),
    ) { conversation, gemini, doubao ->
        conversation?.let { ImageGenerationRoute.select(it.provider, gemini.apiKey.isNotBlank(), doubao.apiKey.isNotBlank()) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val catalogFlow = conversationFlow.flatMapLatest { conversation ->
        if (conversation == null) flowOf(emptyList())
        else modelCatalog.observe(conversation.provider)
    }
    private val autoReadFlow = MutableStateFlow(false)
    private var autoReadEnabled = false
    /** 免费档朗读走公开网页端点，按句请求更容易撞限速，句长下限放大一些。 */
    private var freeLane = false
    private var streamSpeaker: StreamingSpeaker? = null
    private var streamMessageId = 0L
    /**
     * 已经喂给朗读器的完整文本，而不是长度。
     *
     * 流式期间界面读的是内存覆盖副本，落库后会换成数据库版本：正文可能被替换
     * （只有思考时的兜底文案）、被截断（取消/失败）或变短（flush 节流）。
     * 只比较长度会在这些时刻把字符串从中间切开——读一半、重读或跳读。
     * 用「已喂内容」做前缀校验，就能区分「只是变长了」和「内容被换掉了」。
     */
    private var fedContent = ""
    private var streamClosed = false

    // Project the active branch once for both the UI and streaming reader. Keystrokes,
    // speech progress and picker updates must not rebuild the entire conversation.
    private val timeline = flow {
        val projection = ChatPathProjection()
        combine(conversationFlow, repository.observeMessages(conversationId)) { conversation, all ->
            val path = if (conversation == null) projection.project(emptyList(), 0L)
            else projection.projectChecked(all, conversation.leafMessageId) { cursor ->
                repository.missingLeafFallback(conversationId, cursor)
            }
            conversation to path
        }.collect { emit(it) }
    }.flowOn(Dispatchers.Default).shareIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000, replayExpirationMillis = 0),
        replay = 1,
    )

    private val core = combine(
        timeline,
        repository.isGenerating(conversationId),
        input,
        pendingImages,
    ) { (conversation, path), generating, text, images ->
        CoreSlice(conversation, path, generating, text, images)
    }

    val state: StateFlow<ChatUiState> = combine(
        core,
        drawMode,
        speechReader.speaking,
        catalogFlow,
        autoReadFlow,
    ) { slice, drawing, speaking, catalog, autoRead ->
        val speakingId = speaking?.removePrefix("chat:")?.toLongOrNull()
        ChatUiState(
            conversation = slice.conversation,
            messages = slice.path.messages,
            input = slice.input,
            pendingImages = slice.images,
            drawMode = drawing,
            generating = slice.generating,
            speakingId = speakingId,
            catalog = catalog,
            autoRead = autoRead,
            branches = slice.path.branches,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ChatUiState())

    /** 搜索消息是一次有明确目标的导航，不默认把用户带到当前分支的末尾。 */
    private suspend fun prepareSearchFocus(targetId: Long) {
        if (targetId <= 0L) return
        try {
            val conversation = conversationFlow.first()
            val messages = repository.observeMessages(conversationId).first()
            if (focusFlow.value != targetId) return
            when (planSearchFocus(messages, conversation?.leafMessageId ?: 0L, targetId)) {
                SearchFocusPlan.VISIBLE -> Unit
                SearchFocusPlan.MISSING -> {
                    focusNotice.value = context.getString(R.string.home_search_message_missing)
                    finishSearchFocus()
                }
                SearchFocusPlan.SWITCH_BRANCH -> {
                    val error = repository.switchBranch(conversationId, targetId)
                    if (error != null) {
                        focusNotice.value = error
                        finishSearchFocus()
                    } else {
                        // Room 流是异步更新的；等到激活路径确实含目标后，由 LazyColumn 完成定位。
                        val visible = withTimeoutOrNull(5_000L) {
                            combine(conversationFlow, repository.observeMessages(conversationId)) { next, all ->
                                planSearchFocus(all, next?.leafMessageId ?: 0L, targetId) == SearchFocusPlan.VISIBLE
                            }.first { it }
                        }
                        if (visible == true) {
                            focusNotice.value = context.getString(R.string.home_search_branch_opened)
                        } else {
                            focusNotice.value = context.getString(R.string.home_search_message_missing)
                            finishSearchFocus()
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            focusNotice.value = context.getString(R.string.home_search_message_missing)
            finishSearchFocus()
        }
    }

    private data class CoreSlice(
        val conversation: Conversation?,
        val path: ChatPath,
        val generating: Boolean,
        val input: String,
        val images: List<Uri>,
    )

    init {
        if (focusFlow.value > 0L) {
            viewModelScope.launch { prepareSearchFocus(focusFlow.value) }
        }
        viewModelScope.launch {
            settingsRepository.observeSpeech().collect { preferences ->
                autoReadEnabled = preferences.autoRead
                freeLane = preferences.tier == com.yuguang.lumo.domain.model.SpeechTier.FREE
                autoReadFlow.value = preferences.autoRead
                if (!preferences.autoRead) cancelStreamingRead()
            }
        }
        // 边生成边朗读：从已经合并了流式覆盖的消息流里取激活分支尾部增量。
        // 必须按 leaf 过滤，否则切到旧分支时会把另一条分支的回复读出来。
        viewModelScope.launch {
            autoReadFlow.flatMapLatest { enabled ->
                if (enabled) timeline else emptyFlow()
            }.collect { (_, path) -> feedStreamingRead(path.messages.lastOrNull()) }
        }
        viewModelScope.launch {
            // A screen with neither an active question nor a note should release its
            // message stream when it leaves the foreground and auto-read is off.
            combine(question, retained, replySource, editDraft) { session, notes, reply, edit ->
                session != null || notes.isNotEmpty() || reply != null || edit != null
            }.distinctUntilChanged().flatMapLatest { needed ->
                if (!needed) emptyFlow() else combine(
                    timeline,
                    settingsRepository.observeGateway(),
                    memberRevision,
                ) { (conversation, path), gateway, account ->
                    Triple(conversation, path.messages, gateway.revision to account)
                }
            }.collect { (conversation, messages, route) ->
                fun matches(selected: ReadingSource) =
                    selected.matches(conversation, messages, route.first, route.second)
                val session = question.value
                if (session != null && !matches(session.source)) {
                    closeReading()
                    errorsFlow.tryEmit(context.getString(R.string.chat_question_unavailable))
                }
                if (replySource.value?.let(::matches) == false) dismissReply()
                if (editDraft.value?.source?.let(::matches) == false) editDraft.value = null
                if (retained.value.isNotEmpty()) {
                    retained.update { notes ->
                        notes.filterValues { matches(it.first().source) }
                    }
                }
            }
        }
        viewModelScope.launch {
            var previous = openingSession
            memberRevision.collect { session ->
                if (previous != session) {
                    previous = session
                    closeReading()
                    retained.value = emptyMap()
                    editDraft.value = null
                    dismissReply()
                    input.value = ""
                    pendingImages.value = emptyList()
                    drawMode.value = false
                    cancelStreamingRead()
                }
            }
        }
        viewModelScope.launch {
            var lastProvider: ProviderId? = null
            conversationFlow.collect { conversation ->
                val provider = conversation?.provider ?: return@collect
                if (provider == lastProvider) return@collect
                lastProvider = provider
                modelCatalog.refreshIfStale(provider)
            }
        }
        // 分享进来的内容：预填到输入框与附图区，不自动发送。
        viewModelScope.launch {
            val draft = repository.takeDraft(conversationId) ?: return@launch
            if (memberRevision.value != openingSession) return@launch
            if (draft.text.isNotBlank()) input.compareAndSet("", draft.text)
            if (draft.uris.isNotEmpty()) pendingImages.compareAndSet(emptyList(), draft.uris)
        }
    }

    fun updateInput(value: String) {
        input.value = value
    }

    private fun sourceFor(message: ChatMessage): ReadingSource? {
        val conversation = state.value.conversation ?: return null
        if (!message.canReadPassage()) return null
        val source = ReadingSource(
            conversation.id, message.id, message.content, conversation.provider, conversation.model,
            settingsRepository.observeGateway().value.revision, memberRevision.value,
        )
        return source.takeIf { it.isCurrent() }
    }

    internal fun openReply(message: ChatMessage) {
        val selected = sourceFor(message) ?: return
        replySource.compareAndSet(null, selected)
    }

    internal fun dismissReply() { replySource.value = null }

    internal fun insertReply(source: ReadingSource, draft: String) {
        if (draft.isBlank() || replySource.value !== source) return
        dismissReply()
        if (!source.isCurrent()) {
            errorsFlow.tryEmit(context.getString(R.string.chat_reply_unavailable))
        } else if (state.value.generating || pendingImages.value.isNotEmpty() ||
            drawMode.value || !input.compareAndSet("", draft)
        ) {
            errorsFlow.tryEmit(context.getString(R.string.chat_preserved_input))
        }
    }

    private fun ReadingSource.isCurrent(): Boolean {
        val current = state.value
        return matches(
            current.conversation, current.messages, settingsRepository.observeGateway().value.revision,
            memberRevision.value,
        )
    }

    internal fun openReading(message: ChatMessage, offset: Int, note: ReadingNote? = null) {
        if (question.value != null) return
        val source = sourceFor(message) ?: return
        if (note != null && note.source != source) return
        val sections = readingPassages(source.content)
        if (sections.isEmpty()) return
        question.value = ReadingSession(
            source = source,
            passages = sections,
            selected = note?.section ?: sections.atOffset(offset),
            question = note?.question.orEmpty(),
            answer = note?.answer.orEmpty(),
        )
    }

    internal fun selectPassage(index: Int) {
        val current = question.value ?: return
        if (current.running || index !in current.passages.indices || index == current.selected) return
        question.value = current.copy(selected = index, answer = "", error = null)
    }

    internal fun updateQuestion(value: String) {
        val current = question.value ?: return
        if (current.running || current.question == value) return
        question.value = current.copy(question = value, answer = "", error = null)
    }

    internal fun askPassage(visible: ReadingSession) {
        val current = question.value ?: return
        // One physical button frame owns at most one request. Even a synchronously
        // failed first request must not be retried by a second tap on its stale UI.
        val active = current.startIfCurrent(visible) ?: return
        if (!current.source.isCurrent()) return closeReading()
        question.value = active
        questionJob = viewModelScope.launch {
            try {
                val answer = focusedTextGenerator.ask(
                    active.passage, active.question.trim(), active.source.provider, active.source.model,
                )
                if (question.value === active && active.source.isCurrent()) {
                    question.value = active.copy(
                        running = false,
                        answer = answer,
                        error = if (answer.isBlank()) context.getString(R.string.chat_ask_empty) else null,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (question.value === active && active.source.isCurrent()) {
                    val safe = (failure as? IllegalStateException)?.message?.takeIf { it.isNotBlank() }
                    question.value = active.copy(
                        running = false,
                        error = safe ?: context.getString(R.string.chat_ask_failed),
                    )
                }
            } finally {
                if (question.value === active) question.value = active.copy(running = false)
            }
        }
    }

    internal fun cancelQuestion() {
        val current = question.value ?: return
        question.value = current.copy(running = false)
        questionJob?.cancel()
        questionJob = null
    }

    internal fun keepAnswer() {
        val current = question.value ?: return
        if (current.running || current.answer.isBlank() || !current.source.isCurrent()) return
        val note = ReadingNote(current.source, current.selected, current.question, current.answer)
        retained.update { notes ->
            val id = current.source.messageId
            val next = notes[id].orEmpty().filterNot {
                it.section == note.section && it.question == note.question
            } + note
            notes + (id to next)
        }
        closeReading()
    }

    internal fun removeReadingNote(note: ReadingNote) {
        retained.update { notes ->
            val id = note.source.messageId
            val left = notes[id].orEmpty() - note
            if (left.isEmpty()) notes - id else notes + (id to left)
        }
    }

    internal fun closeReading() {
        question.value = null
        questionJob?.cancel()
        questionJob = null
    }

    /** 开关边生成边朗读；写入语音偏好，所有会话共用。 */
    fun setAutoRead(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.editSpeech { it.copy(autoRead = enabled) }
            errorsFlow.tryEmit(
                context.getString(if (enabled) R.string.auto_read_on else R.string.auto_read_off),
            )
        }
    }

    /**
     * 把尾部助手消息的增量喂给朗读器。
     *
     * 消息流已经合并了仓储的内存流式覆盖（见 ChatRepositoryImpl.observeMessages），
     * 所以这里按「已喂内容」取前缀差即可，不需要改动发送链路。
     */
    private fun feedStreamingRead(tail: ChatMessage?) {
        if (!autoReadEnabled || tail == null || tail.role != Role.ASSISTANT) {
            cancelStreamingRead()
            return
        }
        if (tail.status == MessageStatus.FAILED) {
            cancelStreamingRead()
            return
        }
        if (tail.id != streamMessageId) {
            cancelStreamingRead()
            // 历史里已经完成的消息不朗读，只朗读本次正在生成的这一条。
            if (tail.status != MessageStatus.STREAMING) return
            streamMessageId = tail.id
        }
        // 收尾过一次就不要重播：同一条消息还会因为后续落库而再次进入这个回调。
        if (streamClosed) return

        val content = tail.content
        // 内容不再以已喂部分开头，说明这一轮被替换或回滚过（兜底文案、取消、重试）。
        // 已经念出去的收不回来，但绝不能接着从中间往下念——直接收尾并停止。
        val delta = StreamFeed.delta(fedContent, content)
        if (delta == null) {
            finishStreamingRead()
            streamClosed = true
            return
        }
        val speaker = streamSpeaker ?: speechReader.beginStreaming(
            scope = viewModelScope,
            key = "stream:" + tail.id,
            minChunk = if (freeLane) FREE_MIN_CHUNK else SpeechSplitter.MIN_CHUNK,
        ).also { streamSpeaker = it }
        if (delta.isNotEmpty()) {
            speaker.push(delta)
            fedContent = content
        }
        if (tail.status == MessageStatus.DONE) {
            finishStreamingRead()
            streamClosed = true
        }
    }

    /** 把剩下的句子交出去并清掉句柄；不清 [fedContent]，收尾判断还要用它。 */
    private fun finishStreamingRead() {
        streamSpeaker?.finish()
        streamSpeaker = null
        fedContent = ""
    }

    private fun cancelStreamingRead() {
        streamSpeaker?.cancel()
        streamSpeaker = null
        fedContent = ""
        streamMessageId = 0L
        streamClosed = false
    }

    fun toggleDrawMode() {
        drawMode.update { !it }
    }

    fun toggleThinking() {
        val current = state.value.conversation ?: return
        viewModelScope.launch { repository.setThinking(conversationId, !current.thinking) }
    }

    /** 导出当前会话；成功/失败都通过 errors 通道反馈。 */
    fun export(uri: Uri, format: ChatExporter.Format) {
        viewModelScope.launch {
            runCatching { exporter.export(conversationId, uri, format) }.fold(
                onSuccess = { count -> errorsFlow.emit(context.getString(R.string.export_done, count)) },
                onFailure = { error ->
                    errorsFlow.emit(
                        context.getString(R.string.export_failed) + "：" + error.message.orEmpty(),
                    )
                },
            )
        }
    }

    fun addImages(uris: List<Uri>) {
        pendingImages.update { current ->
            (current + uris).distinct().take(ChatMediaStore.MAX_ATTACHMENTS)
        }
    }

    fun removeImage(uri: Uri) {
        pendingImages.update { it - uri }
    }

    fun clearImages() {
        pendingImages.value = emptyList()
    }

    /** 输入框的提交入口：先看是不是斜杠指令，再走普通发送。 */
    fun submit() {
        val submitted = input.value
        val command = ChatCommand.parse(submitted)
        if (command == null) {
            send()
            return
        }
        viewModelScope.launch { runCommand(command, submitted) }
    }

    private suspend fun runCommand(command: ChatCommand, submitted: String) {
        when (command) {
            is ChatCommand.Draw -> {
                if (command.prompt.isBlank()) {
                    errorsFlow.emit(context.getString(R.string.cmd_need_argument, "/draw"))
                    return
                }
                val route = drawRoute.value
                if (route == null) {
                    errorsFlow.emit(context.getString(R.string.need_doubao_for_draw))
                    return
                }
                cancelStreamingRead()
                val reason = repository.send(conversationId, command.prompt, emptyList(), drawMode = true, expectedImageRoute = route)
                if (reason == null) {
                    input.compareAndSet(submitted, "")
                    sentFlow.tryEmit(Unit)
                    drawMode.value = false
                } else {
                    errorsFlow.emit(reason)
                }
            }

            is ChatCommand.App -> {
                if (command.prompt.isBlank()) {
                    input.value = ""
                    navFlow.emit(ChatNav.Workshop)
                    return
                }
                cancelStreamingRead()
                val prompt = context.getString(R.string.artifact_build_prompt, command.prompt)
                val reason = repository.send(conversationId, prompt)
                if (reason == null) {
                    input.compareAndSet(submitted, "")
                    sentFlow.tryEmit(Unit)
                } else {
                    errorsFlow.emit(reason)
                }
            }

            ChatCommand.Tree -> {
                input.value = ""
                navFlow.emit(ChatNav.MindMap(conversationId))
            }

            ChatCommand.Council -> {
                input.value = ""
                navFlow.emit(ChatNav.Council)
            }

            is ChatCommand.Translate -> {
                if (command.text.isBlank()) {
                    errorsFlow.emit(context.getString(R.string.cmd_need_argument, "/translate"))
                    return
                }
                input.value = ""
                navFlow.emit(ChatNav.Translate(command.text))
            }

            is ChatCommand.Summary -> {
                // 直接发，不经过输入框：让用户看着自己的话被替换成一长串提示词很别扭。
                val extra = command.text.takeIf { it.isNotBlank() }?.let { "\n" + it }.orEmpty()
                val prompt = context.getString(R.string.summary_prompt) + extra
                cancelStreamingRead()
                val reason = repository.send(conversationId, prompt)
                if (reason == null) {
                    input.compareAndSet(submitted, "")
                    sentFlow.tryEmit(Unit)
                } else {
                    errorsFlow.emit(reason)
                }
            }

            is ChatCommand.Model -> {
                val query = command.query
                if (query.isBlank()) {
                    input.value = ""
                    navFlow.emit(ChatNav.PickModel)
                    return
                }
                val catalog = state.value.catalog
                // 精确命中优先；其次是唯一的前缀/包含命中。
                // 多个模型同时匹配时不能悄悄挑第一个——「flash」在免费池里能对上好几个。
                val exact = catalog.filter { it.id.equals(query, ignoreCase = true) }
                val loose = catalog.filter {
                    it.id.contains(query, ignoreCase = true) ||
                        it.label.contains(query, ignoreCase = true)
                }
                val candidates = if (exact.isNotEmpty()) exact else loose
                when {
                    candidates.isEmpty() -> {
                        errorsFlow.emit(context.getString(R.string.cmd_model_missing, query))
                    }
                    candidates.size == 1 -> {
                        input.value = ""
                        selectModel(candidates.single().id)
                    }
                    else -> {
                        // 有歧义就把选择权交回用户，顺带列出候选。
                        input.value = ""
                        errorsFlow.emit(
                            context.getString(
                                R.string.cmd_model_ambiguous,
                                candidates.joinToString("、") { it.label },
                            ),
                        )
                        navFlow.emit(ChatNav.PickModel)
                    }
                }
            }

            ChatCommand.Voice -> {
                input.value = ""
                navFlow.emit(ChatNav.Voice)
            }

            ChatCommand.NewChat -> {
                input.value = ""
                val starting = settingsRepository.startingModel()
                val current = state.value.conversation
                val id = repository.createConversation(
                    provider = current?.provider ?: starting.provider,
                    model = current?.model?.takeIf { it.isNotBlank() } ?: starting.model,
                )
                navFlow.emit(ChatNav.OpenConversation(id))
            }

            ChatCommand.Help -> {
                input.value = ""
                navFlow.emit(ChatNav.Help)
            }

            ChatCommand.Unknown -> {
                // 不认识的「指令」按普通消息发出去：粘贴一段 /usr/bin/env 之类的路径时，
                // 吞掉原文比多问模型一次糟糕得多。真正的指令命中前面几个分支。
                send()
            }
        }
    }

    fun send() {
        cancelStreamingRead()
        val text = input.value
        val images = pendingImages.value
        val drawing = drawMode.value
        val route = drawRoute.value
        viewModelScope.launch {
            if (drawing && route == null) {
                errorsFlow.emit(context.getString(R.string.need_doubao_for_draw))
                return@launch
            }
            val reason = repository.send(conversationId, text, images, drawing, expectedImageRoute = if (drawing) route else null)
            if (reason == null) {
                // Attachment loading can be slow. Preserve anything the user typed meanwhile.
                input.compareAndSet(text, "")
                pendingImages.compareAndSet(images, emptyList())
                sentFlow.tryEmit(Unit)
                if (drawing) drawMode.value = false
            } else {
                errorsFlow.emit(reason)
            }
        }
    }

    fun applySuggestion(text: String, draw: Boolean = false) {
        // An exit animation can leave a chip tappable for another frame.
        if (pendingImages.value.isNotEmpty() || !input.compareAndSet("", text)) return
        drawMode.value = draw
    }

    fun retry() {
        viewModelScope.launch {
            val reason = repository.retry(conversationId)
            if (reason != null) errorsFlow.emit(reason) else sentFlow.tryEmit(Unit)
        }
    }

    /**
     * 编辑用户消息并从那里长出新分支。
     *
     * 原分支和输入框里尚未提交的草稿都保留，避免编辑旧消息时丢掉下一问。
     */
    internal fun beginEditing(message: ChatMessage) {
        if (message.role != Role.USER || state.value.generating) return
        val selected = sourceFor(message) ?: return
        editDraft.compareAndSet(null, BranchDraft(selected))
    }

    internal fun updateEdit(text: String) {
        val draft = editDraft.value ?: return
        if (!draft.submitting) editDraft.value = draft.copy(text = text, failure = null)
    }

    internal fun dismissEdit() {
        if (editDraft.value?.submitting != true) editDraft.value = null
    }

    internal fun submitEdit() {
        val current = editDraft.value ?: return
        if (current.submitting || current.text.isBlank() || !current.source.isCurrent()) return
        val active = current.copy(submitting = true, failure = null)
        editDraft.value = active
        cancelStreamingRead()
        viewModelScope.launch {
            val reason = try {
                repository.editAndSend(conversationId, active.source.messageId, active.text)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                context.getString(R.string.chat_edit_failed)
            }
            if (memberRevision.value != active.source.session) return@launch
            if (reason == null) {
                if (editDraft.value === active) editDraft.value = null
                sentFlow.tryEmit(Unit)
            } else if (editDraft.value === active && active.source.isCurrent()) {
                editDraft.value = current.copy(failure = reason)
            } else if (settingsRepository.observeGateway().value.revision == active.source.revision) {
                // If a missing source closed the editor, do not lose the error or replace a newer draft.
                if (active.text != active.source.content && pendingImages.value.isEmpty() && !drawMode.value) {
                    input.compareAndSet("", active.text)
                }
                errorsFlow.emit(reason)
            }
        }
    }

    /** 切到兄弟分支：仓储会把 leaf 移到该消息子树的最深叶子。 */
    fun switchBranch(messageId: Long) {
        viewModelScope.launch {
            val reason = repository.switchBranch(conversationId, messageId)
            if (reason != null) errorsFlow.emit(reason)
        }
    }

    fun stop() {
        cancelStreamingRead()
        repository.stop(conversationId)
    }

    fun selectModel(model: String) {
        viewModelScope.launch {
            val reason = repository.updateModel(conversationId, model)
            if (reason != null) errorsFlow.emit(reason)
        }
    }

    fun updatePersona(prompt: String) {
        viewModelScope.launch {
            val reason = repository.updateSystemPrompt(conversationId, prompt)
            if (reason != null) errorsFlow.emit(reason)
        }
    }

    fun speakLocal(messageId: Long, content: String) {
        cancelStreamingRead()
        speechReader.toggle(
            scope = viewModelScope,
            key = "chat:$messageId",
            text = content,
            forceLocal = true,
        ) { failure ->
            errorsFlow.tryEmit(failure.message)
        }
    }

    fun toggleSpeak(message: ChatMessage, forceLocal: Boolean = false) {
        cancelStreamingRead()
        speechReader.toggle(
            scope = viewModelScope,
            key = "chat:${message.id}",
            text = message.content,
            forceLocal = forceLocal,
        ) { failure ->
            if (failure.canUseLocal) {
                promptsFlow.tryEmit(SpeakPrompt(failure.message, message.id, message.content))
            } else {
                errorsFlow.tryEmit(failure.message)
            }
        }
    }

    fun openArtifact(artifact: ExtractedArtifact, messageId: Long) {
        artifactStageBus.openLive(
            LiveArtifactDraft(
                title = artifact.title,
                kind = artifact.kind,
                code = artifact.code,
                conversationId = conversationId,
                messageId = messageId,
            ),
        )
        navFlow.tryEmit(ChatNav.ArtifactLive)
    }

    fun saveArtifact(artifact: ExtractedArtifact, messageId: Long) {
        viewModelScope.launch {
            artifactRepository.save(
                title = artifact.title,
                kind = artifact.kind,
                code = artifact.code,
                conversationId = conversationId,
                messageId = messageId,
            )
            errorsFlow.tryEmit(context.getString(R.string.artifact_saved_toast))
        }
    }

    override fun onCleared() {
        cancelStreamingRead()
        if (speechReader.speaking.value?.startsWith("chat:") == true) speechReader.stop()
    }

    fun speechRouteRevision(): Long = settingsRepository.observeGateway().value.revision

    fun recognize(wav: ByteArray, onSuccess: (String) -> Unit, onFailure: (String) -> Unit) {
        val gateway = settingsRepository.observeGateway().value
        viewModelScope.launch {
            try {
                if (settingsRepository.observeGateway().value != gateway) return@launch
                if (gateway.enabled && !gateway.speechReady) {
                    onFailure(context.getString(R.string.gateway_speech_unavailable))
                    return@launch
                }
                val config = settingsRepository.get(ProviderId.DOUBAO)
                if (settingsRepository.observeGateway().value != gateway) return@launch
                val apiKey = config.speechApiKey.trim()
                val appId = config.speechAppId.trim()
                val accessToken = config.speechAccessToken.trim()
                if (apiKey.isEmpty() && (appId.isEmpty() || accessToken.isEmpty())) {
                    onFailure(context.getString(R.string.asr_key_missing))
                } else {
                    val spoken = speechRecognizer.transcribe(
                        apiKey = apiKey, wav = wav, appId = appId, accessToken = accessToken,
                        expectedGateway = gateway,
                    )
                    if (settingsRepository.observeGateway().value == gateway) onSuccess(spoken)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (settingsRepository.observeGateway().value == gateway)
                    onFailure(error.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.asr_failed))
            }
        }
    }

    private companion object {
        /** 免费档的单句下限：公开端点按句请求，句子太短会把限速额度用光。 */
        const val FREE_MIN_CHUNK = 90
    }
}
