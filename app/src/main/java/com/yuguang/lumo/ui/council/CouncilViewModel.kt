package com.yuguang.lumo.ui.council

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yuguang.lumo.R
import com.yuguang.lumo.data.ArtifactStageBus
import com.yuguang.lumo.data.LiveArtifactDraft
import com.yuguang.lumo.data.SpeechReader
import com.yuguang.lumo.domain.CouncilRepository
import com.yuguang.lumo.domain.ModelCatalogRepository
import com.yuguang.lumo.domain.SettingsRepository
import com.yuguang.lumo.domain.artifact.ArtifactKind
import com.yuguang.lumo.domain.council.CouncilEngine
import com.yuguang.lumo.domain.council.CouncilEntry
import com.yuguang.lumo.domain.council.CouncilEntryKind
import com.yuguang.lumo.domain.council.CouncilSeat
import com.yuguang.lumo.domain.council.CouncilSession
import com.yuguang.lumo.domain.council.defaultCouncilSeats
import com.yuguang.lumo.domain.model.MessageStatus
import com.yuguang.lumo.domain.model.ModelChoice
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.VoiceChoice
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

data class CouncilUiState(
    val topic: String = "",
    val seats: List<CouncilSeat> = emptyList(),
    val judgeProvider: ProviderId = ProviderId.FREE,
    val judgeModel: String = ProviderId.FREE.defaultModel,
    val activeSession: CouncilSession? = null,
    val sessions: List<CouncilSession> = emptyList(),
    val catalogs: Map<ProviderId, List<ModelChoice>> = emptyMap(),
    val interjection: String = "",
    val podcastActiveEntryId: Long? = null,
    val podcastPlaying: Boolean = false,
    val generatingBoard: Boolean = false,
    val startingSession: Boolean = false,
    val selectedSessionId: Long = 0L,
    val loadingSession: Boolean = false,
    val runningSession: Boolean = false,
    val submittingRound: Boolean = false,
) {
    val isStreaming: Boolean
        get() = runningSession || activeSession?.entries?.any { it.status == MessageStatus.STREAMING } == true
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class CouncilViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: CouncilRepository,
    private val settingsRepository: SettingsRepository,
    private val modelCatalog: ModelCatalogRepository,
    private val speechReader: SpeechReader,
    private val artifactStageBus: ArtifactStageBus,
) : ViewModel() {

    private val topicFlow = MutableStateFlow("")
    private val seatsFlow = MutableStateFlow<List<CouncilSeat>>(emptyList())
    private val judgeFlow = MutableStateFlow(ProviderId.FREE to ProviderId.FREE.defaultModel)
    private val activeIdFlow = MutableStateFlow(0L)
    private val interjectionFlow = MutableStateFlow("")
    private val podcastStateFlow = MutableStateFlow<Pair<Long?, Boolean>>(null to false)
    private val generatingBoardFlow = MutableStateFlow(false)
    private val startingSession = MutableStateFlow(false)
    private val submittingRound = MutableStateFlow<Long?>(null)
    private val selectionOwner = CouncilActionOwner()
    private val boardOwner = CouncilActionOwner()
    private val podcastOwner = CouncilActionOwner()
    private var boardJob: Job? = null

    private val messagesFlow = MutableSharedFlow<String>(extraBufferCapacity = 2)
    val messages = messagesFlow.asSharedFlow()

    data class BoardNavigation(val sessionId: Long, val token: Long, val draft: LiveArtifactDraft)

    private val openArtifactFlow = MutableSharedFlow<BoardNavigation>(extraBufferCapacity = 1)
    val openArtifact = openArtifactFlow.asSharedFlow()

    private var podcastJob: Job? = null
    private var podcastQueue: List<CouncilEntry> = emptyList()
    private var podcastIndex: Int = 0

    private data class SessionSlice(val id: Long, val session: CouncilSession?, val loading: Boolean)

    private val activeSessionFlow = activeIdFlow.flatMapLatest { id ->
        if (id == 0L) flowOf(SessionSlice(id, null, false))
        else repository.observeSession(id)
            .map { SessionSlice(id, it, false) }
            .onStart { emit(SessionSlice(id, null, true)) }
    }

    private val activityFlow = combine(activeIdFlow, startingSession, submittingRound, repository.observeRunningSessions()) {
        id, starting, submitting, running ->
        ActivitySlice(id, starting, submitting != null, id in running)
    }
    private data class ActivitySlice(val id: Long, val starting: Boolean, val submitting: Boolean, val running: Boolean)

    private val presentationFlow = combine(podcastStateFlow, generatingBoardFlow, activityFlow) { pod, board, activity ->
        Triple(pod, board, activity)
    }

    private val catalogsFlow = combine(
        modelCatalog.observe(ProviderId.DEEPSEEK),
        modelCatalog.observe(ProviderId.DOUBAO),
        modelCatalog.observe(ProviderId.GEMINI),
        modelCatalog.observe(ProviderId.FREE),
        modelCatalog.observe(ProviderId.CUSTOM),
    ) { deepseek, doubao, gemini, free, custom ->
        mapOf(
            ProviderId.DEEPSEEK to deepseek,
            ProviderId.DOUBAO to doubao,
            ProviderId.GEMINI to gemini,
            ProviderId.FREE to free,
            ProviderId.CUSTOM to custom,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val draftFlow = combine(topicFlow, seatsFlow, judgeFlow, interjectionFlow) { topic, seats, judge, note ->
        DraftSlice(topic, seats, judge.first, judge.second, note)
    }

    val uiState: StateFlow<CouncilUiState> = combine(
        draftFlow,
        activeSessionFlow,
        repository.observeSessions(),
        catalogsFlow,
        presentationFlow,
    ) { draft, active, sessions, catalogs, flags ->
        CouncilUiState(
            topic = draft.topic,
            seats = draft.seats,
            judgeProvider = draft.judgeProvider,
            judgeModel = draft.judgeModel,
            activeSession = active.session?.takeIf { active.id == flags.third.id },
            sessions = sessions,
            catalogs = catalogs,
            interjection = draft.interjection,
            podcastActiveEntryId = flags.first.first,
            podcastPlaying = flags.first.second,
            generatingBoard = flags.second,
            startingSession = flags.third.starting,
            selectedSessionId = flags.third.id,
            loadingSession = active.loading || active.id != flags.third.id,
            runningSession = flags.third.running,
            submittingRound = flags.third.submitting,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CouncilUiState())

    private data class DraftSlice(
        val topic: String,
        val seats: List<CouncilSeat>,
        val judgeProvider: ProviderId,
        val judgeModel: String,
        val interjection: String,
    )

    init {
        viewModelScope.launch {
            val starting = settingsRepository.startingModel()
            val isEnglish = context.resources.configuration.locales[0].language.equals("en", ignoreCase = true)
            seatsFlow.value = defaultCouncilSeats(starting.provider, starting.model, isEnglish)
            judgeFlow.value = starting.provider to starting.model
            modelCatalog.refreshAll()
        }
    }

    fun updateTopic(value: String) {
        topicFlow.value = value
    }

    fun updateInterjection(value: String) {
        interjectionFlow.value = value
    }

    private fun selectSession(id: Long) {
        if (activeIdFlow.value == id && !startingSession.value) return
        selectionOwner.replace()
        stopPodcast()
        cancelDecisionBoard()
        activeIdFlow.value = id
        interjectionFlow.value = ""
    }

    fun newSession() = selectSession(0L)

    fun openSession(id: Long) = selectSession(id)

    fun deleteSession(id: Long) {
        if (activeIdFlow.value == id) {
            selectSession(0L)
        }
        viewModelScope.launch {
            try {
                repository.delete(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                messagesFlow.tryEmit(context.getString(R.string.request_failed))
            }
        }
    }

    fun addSeat() {
        if (seatsFlow.value.size >= 4) return
        val base = judgeFlow.value
        val id = "seat_${UUID.randomUUID().toString().take(6)}"
        val isEnglish = context.resources.configuration.locales[0].language.equals("en", ignoreCase = true)
        seatsFlow.update { current ->
            current + CouncilSeat(
                id = id,
                name = if (isEnglish) "Analyst ${current.size + 1}" else "辩手 ${current.size + 1}",
                roleTitle = if (isEnglish) "Independent View" else "独立视角",
                personaPrompt = if (isEnglish) {
                    "Bring a crisp, evidence-backed independent perspective."
                } else {
                    "提供冷静、犀利且有证据支撑的独立视角。"
                },
                provider = base.first,
                model = base.second,
                voice = if (current.size % 2 == 0) VoiceChoice.MALE else VoiceChoice.FEMALE,
                pitch = if (current.size % 2 == 0) 0.92f else 1.06f,
                rate = 1.0f,
            )
        }
    }

    fun removeSeat(id: String) {
        if (seatsFlow.value.size <= 2) {
            messagesFlow.tryEmit(context.getString(R.string.council_need_two_seats))
            return
        }
        seatsFlow.update { it.filterNot { seat -> seat.id == id } }
    }

    fun updateSeatName(id: String, name: String) {
        seatsFlow.update { list -> list.map { if (it.id == id) it.copy(name = name) else it } }
    }

    fun updateSeatRole(id: String, role: String) {
        seatsFlow.update { list -> list.map { if (it.id == id) it.copy(roleTitle = role) else it } }
    }

    fun updateSeatModel(id: String, provider: ProviderId, model: String) {
        seatsFlow.update { list -> list.map { if (it.id == id) it.copy(provider = provider, model = model) else it } }
    }

    fun toggleSeatVoice(id: String) {
        seatsFlow.update { list ->
            list.map { seat ->
                if (seat.id == id) {
                    val next = if (seat.voice == VoiceChoice.MALE) VoiceChoice.FEMALE else VoiceChoice.MALE
                    seat.copy(voice = next)
                } else {
                    seat
                }
            }
        }
    }

    fun selectJudge(provider: ProviderId, model: String) {
        judgeFlow.value = provider to model
    }

    fun startDebate() {
        if (startingSession.value || activeIdFlow.value != 0L) return
        val topic = topicFlow.value.trim()
        if (topic.isEmpty()) {
            messagesFlow.tryEmit(context.getString(R.string.council_topic_empty))
            return
        }
        val seats = seatsFlow.value
        if (seats.size < 2) {
            messagesFlow.tryEmit(context.getString(R.string.council_need_two_seats))
            return
        }
        stopPodcast()
        val (judgeProvider, judgeModel) = judgeFlow.value
        val token = selectionOwner.replace()
        startingSession.value = true
        viewModelScope.launch {
            try {
                val id = repository.startSession(topic, seats, judgeProvider, judgeModel)
                if (selectionOwner.owns(token)) activeIdFlow.value = id
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                messagesFlow.tryEmit(error.message ?: context.getString(R.string.request_failed))
            } finally {
                startingSession.value = false
            }
        }
    }

    fun nextRound() {
        val note = interjectionFlow.value
        submitRound { id ->
            val err = repository.nextRebuttalRound(id, note)
            if (err == null && activeIdFlow.value == id && interjectionFlow.value == note) {
                interjectionFlow.value = ""
            }
            err
        }
    }

    fun runVerdict() = submitRound(repository::runVerdict)

    private fun submitRound(action: suspend (Long) -> String?) {
        val id = activeIdFlow.value
        if (id == 0L || submittingRound.value != null || generatingBoardFlow.value || uiState.value.isStreaming) return
        submittingRound.value = id
        viewModelScope.launch {
            try {
                val err = action(id)
                if (err != null && activeIdFlow.value == id) messagesFlow.tryEmit(err)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (activeIdFlow.value == id) messagesFlow.tryEmit(context.getString(R.string.request_failed))
            } finally {
                submittingRound.value = null
            }
        }
    }

    fun stopDebate() {
        val id = activeIdFlow.value
        if (id > 0L) repository.stop(id)
    }

    /** 开启圆桌播客：按顺序以不同声线朗读整场辩论。 */
    fun startPodcast(fromEntryId: Long? = null) {
        val session = uiState.value.activeSession?.takeIf { it.id == activeIdFlow.value } ?: return
        val playable = session.entries.filter {
            it.status == MessageStatus.DONE && it.content.isNotBlank()
        }
        if (playable.isEmpty()) return
        val previous = podcastJob
        podcastQueue = playable
        podcastIndex = fromEntryId?.let { target -> playable.indexOfFirst { it.id == target } }
            ?.takeIf { it >= 0 } ?: 0
        playCurrentPodcastQueue(session, previous)
    }

    fun nextPodcastSpeaker() {
        val session = uiState.value.activeSession?.takeIf { it.id == activeIdFlow.value } ?: return
        if (!podcastStateFlow.value.second || podcastQueue.isEmpty()) return
        if (podcastIndex + 1 >= podcastQueue.size) {
            stopPodcast()
            return
        }
        podcastIndex++
        playCurrentPodcastQueue(session, podcastJob)
    }

    fun stopPodcast() {
        podcastOwner.replace()
        if (podcastJob?.isActive == true) {
            podcastJob?.cancel()
            speechReader.stop()
        }
        podcastQueue = emptyList()
        podcastStateFlow.value = null to false
    }

    private fun playCurrentPodcastQueue(session: CouncilSession, previous: Job?) {
        val token = podcastOwner.replace()
        if (previous?.isActive == true) {
            previous.cancel()
            speechReader.stop()
        }
        val queue = podcastQueue
        var index = podcastIndex
        podcastStateFlow.value = queue.getOrNull(index)?.id to true
        val isEnglish = context.resources.configuration.locales[0].language.equals("en", ignoreCase = true)
        val seatMap = session.seats.associateBy { it.id }
        podcastJob = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCouncilPredecessor(previous)
                while (index < queue.size && podcastOwner.owns(token)) {
                    val entry = queue[index]
                    podcastIndex = index
                    val speechText = CouncilEngine.podcastSpeechText(entry, isEnglish)
                    if (speechText.isBlank()) {
                        index++
                        continue
                    }
                    val seat = seatMap[entry.seatId]
                    val voice = when (entry.kind) {
                        CouncilEntryKind.VERDICT -> VoiceChoice.MALE
                        CouncilEntryKind.INTERJECTION -> VoiceChoice.FEMALE
                        else -> seat?.voice ?: VoiceChoice.FEMALE
                    }
                    val pitch = when (entry.kind) {
                        CouncilEntryKind.VERDICT -> 0.85f
                        CouncilEntryKind.INTERJECTION -> 1.02f
                        else -> seat?.pitch ?: 1.0f
                    }
                    val rate = when (entry.kind) {
                        CouncilEntryKind.VERDICT -> 0.94f
                        else -> seat?.rate ?: 1.0f
                    }
                    podcastStateFlow.value = entry.id to true
                    speechReader.speakTurn(
                        key = "council:${entry.id}",
                        text = speechText,
                        voiceOverride = voice,
                        pitch = pitch,
                        rate = rate,
                        lang = if (isEnglish) "en" else "zh",
                    )
                    currentCoroutineContext().ensureActive()
                    index++
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (podcastOwner.owns(token)) messagesFlow.tryEmit(context.getString(R.string.request_failed))
            } finally {
                if (podcastOwner.owns(token)) podcastStateFlow.value = null to false
            }
        }
    }

    /** 一键把整场辩论结晶为可交互 HTML 决策画卷，直接打开活体画卷沙盒。 */
    fun generateDecisionBoard() {
        val session = uiState.value.activeSession?.takeIf { it.id == activeIdFlow.value } ?: return
        if (generatingBoardFlow.value || submittingRound.value != null || uiState.value.isStreaming ||
            session.entries.none { it.status == MessageStatus.DONE && it.content.isNotBlank() }) return
        val token = boardOwner.replace()
        generatingBoardFlow.value = true
        boardJob = viewModelScope.launch {
            try {
                val html = repository.generateDecisionArtifact(session.id).getOrThrow()
                currentCoroutineContext().ensureActive()
                if (!boardOwner.owns(token) || activeIdFlow.value != session.id) return@launch
                openArtifactFlow.emit(BoardNavigation(
                    session.id, token,
                    LiveArtifactDraft(title = session.topic.take(24), kind = ArtifactKind.HTML, code = html),
                ))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Exception) {
                if (boardOwner.owns(token) && activeIdFlow.value == session.id) {
                    messagesFlow.tryEmit(err.message ?: context.getString(R.string.council_artifact_failed))
                }
            } finally {
                if (boardOwner.owns(token)) generatingBoardFlow.value = false
            }
        }
    }

    fun openGeneratedBoard(event: BoardNavigation): Boolean {
        if (!boardOwner.owns(event.token) || activeIdFlow.value != event.sessionId) return false
        artifactStageBus.openLive(event.draft)
        boardOwner.replace()
        generatingBoardFlow.value = false
        return true
    }

    fun cancelDecisionBoard() {
        boardOwner.replace()
        boardJob?.cancel()
        boardJob = null
        generatingBoardFlow.value = false
    }

    fun leaveScreen() {
        cancelDecisionBoard()
        stopPodcast()
    }

    override fun onCleared() {
        leaveScreen()
    }
}
