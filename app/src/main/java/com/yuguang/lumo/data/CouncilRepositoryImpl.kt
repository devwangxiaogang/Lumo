package com.yuguang.lumo.data

import android.content.Context
import android.content.res.Configuration
import com.yuguang.lumo.R
import com.yuguang.lumo.data.local.CouncilDao
import com.yuguang.lumo.data.local.CouncilEntryEntity
import com.yuguang.lumo.data.local.CouncilSessionEntity
import com.yuguang.lumo.di.AppScope
import com.yuguang.lumo.domain.CouncilRepository
import com.yuguang.lumo.domain.LlmProvider
import com.yuguang.lumo.domain.SettingsRepository
import com.yuguang.lumo.domain.artifact.ArtifactExtractor
import com.yuguang.lumo.domain.council.CouncilEngine
import com.yuguang.lumo.domain.council.CouncilEntry
import com.yuguang.lumo.domain.council.CouncilEntryKind
import com.yuguang.lumo.domain.council.CouncilSeat
import com.yuguang.lumo.domain.council.CouncilSeatCodec
import com.yuguang.lumo.domain.council.CouncilSession
import com.yuguang.lumo.domain.model.ChatRequest
import com.yuguang.lumo.domain.model.MessageStatus
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.StreamEvent
import com.yuguang.lumo.domain.model.WireMessage
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 诸神圆桌仓库：并发运行多席模型立论与交叉反驳，支持用户拍案插话、裁判终审与一键生成交互决策画卷。
 */
@Singleton
class CouncilRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val councilDao: CouncilDao,
    private val settingsRepository: SettingsRepository,
    private val providers: Map<ProviderId, @JvmSuppressWildcards LlmProvider>,
    @AppScope private val appScope: CoroutineScope,
) : CouncilRepository {

    // Serialize short DAO setup only; different sessions still stream concurrently.
    private val roundSetup = Mutex()
    private val jobs = ConcurrentHashMap<Long, Job>()
    private val runningSessions = MutableStateFlow<Set<Long>>(emptySet())
    override fun observeRunningSessions(): Flow<Set<Long>> = runningSessions

    private val revision = MutableStateFlow(0L)

    override fun observeSessions(limit: Int): Flow<List<CouncilSession>> =
        combine(councilDao.observeSessions(limit), revision) { rows, _ -> rows }
            .map { rows -> rows.map { it.toDomain(emptyList()) } }

    override fun observeSession(sessionId: Long): Flow<CouncilSession?> =
        combine(
            councilDao.observeSession(sessionId),
            councilDao.observeEntries(sessionId),
        ) { session, entries ->
            session?.toDomain(entries.map { it.toDomain() })
        }

    override suspend fun startSession(
        topic: String,
        seats: List<CouncilSeat>,
        judgeProvider: ProviderId,
        judgeModel: String,
    ): Long = roundSetup.withLock {
        val cleanTopic = topic.trim()
        require(cleanTopic.isNotEmpty()) { context.getString(R.string.council_topic_empty) }
        require(seats.size >= 2) { context.getString(R.string.council_need_two_seats) }
        val now = System.currentTimeMillis()
        val effectiveJudgeModel = judgeModel.trim().ifBlank { judgeProvider.defaultModel }
        val sessionId = councilDao.insertSession(
            CouncilSessionEntity(
                topic = cleanTopic,
                seatsJson = CouncilSeatCodec.encode(seats),
                judgeProvider = judgeProvider.name,
                judgeModel = effectiveJudgeModel,
                currentRound = 1,
                createdAt = now,
                updatedAt = now,
            ),
        )
        revision.update { it + 1 }
        val isEnglish = isEnglishLocale(context.resources.configuration)
        launchRoundJob(sessionId) {
            supervisorScope {
                seats.forEach { seat ->
                    launch {
                        val messages = CouncilEngine.buildOpeningMessages(cleanTopic, seat, seats, isEnglish)
                        streamSeatEntry(
                            sessionId = sessionId,
                            round = 1,
                            seatId = seat.id,
                            speakerName = seat.name,
                            roleTitle = seat.roleTitle,
                            provider = seat.provider,
                            model = seat.model,
                            kind = CouncilEntryKind.OPENING,
                            messages = messages,
                        )
                    }
                }
            }
            withContext(NonCancellable) {
                councilDao.touchSession(sessionId, System.currentTimeMillis())
                revision.update { it + 1 }
            }
        }
        sessionId
    }

    override suspend fun nextRebuttalRound(sessionId: Long, interjection: String): String? = roundSetup.withLock {
        if (jobs[sessionId]?.isCompleted == false) return@withLock context.getString(R.string.council_running)
        val sessionEntity = councilDao.getSession(sessionId) ?: return@withLock context.getString(R.string.council_missing)
        val seats = CouncilSeatCodec.decode(sessionEntity.seatsJson)
        if (seats.size < 2) return@withLock context.getString(R.string.council_need_two_seats)
        val nextRound = sessionEntity.currentRound + 1
        val now = System.currentTimeMillis()
        val cleanNote = interjection.trim()
        if (cleanNote.isNotEmpty()) {
            councilDao.insertEntry(
                CouncilEntryEntity(
                    sessionId = sessionId,
                    round = nextRound,
                    seatId = "user",
                    speakerName = context.getString(R.string.council_user_speaker),
                    roleTitle = context.getString(R.string.council_interjection_badge),
                    provider = ProviderId.FREE.name,
                    model = "",
                    kind = CouncilEntryKind.INTERJECTION.name,
                    content = cleanNote,
                    reasoning = "",
                    status = MessageStatus.DONE.name,
                    error = "",
                    createdAt = now,
                ),
            )
        }
        councilDao.updateRound(sessionId, nextRound, now)
        val prior = councilDao.getEntries(sessionId).map { it.toDomain() }
        val isEnglish = isEnglishLocale(context.resources.configuration)
        launchRoundJob(sessionId) {
            supervisorScope {
                seats.forEach { seat ->
                    launch {
                        val messages = CouncilEngine.buildRebuttalMessages(
                            topic = sessionEntity.topic,
                            seat = seat,
                            round = nextRound,
                            priorEntries = prior,
                            interjection = cleanNote.takeIf { it.isNotEmpty() },
                            isEnglish = isEnglish,
                        )
                        streamSeatEntry(
                            sessionId = sessionId,
                            round = nextRound,
                            seatId = seat.id,
                            speakerName = seat.name,
                            roleTitle = seat.roleTitle,
                            provider = seat.provider,
                            model = seat.model,
                            kind = CouncilEntryKind.REBUTTAL,
                            messages = messages,
                        )
                    }
                }
            }
            withContext(NonCancellable) {
                councilDao.touchSession(sessionId, System.currentTimeMillis())
                revision.update { it + 1 }
            }
        }
        null
    }

    override suspend fun runVerdict(sessionId: Long): String? = roundSetup.withLock {
        if (jobs[sessionId]?.isCompleted == false) return@withLock context.getString(R.string.council_running)
        val sessionEntity = councilDao.getSession(sessionId) ?: return@withLock context.getString(R.string.council_missing)
        val seats = CouncilSeatCodec.decode(sessionEntity.seatsJson)
        val entries = councilDao.getEntries(sessionId).map { it.toDomain() }
        val judgeProvider = ProviderId.entries.firstOrNull { it.name == sessionEntity.judgeProvider }
            ?: return@withLock context.getString(R.string.council_missing)
        val judgeModel = sessionEntity.judgeModel.ifBlank { judgeProvider.defaultModel }
        val isEnglish = isEnglishLocale(context.resources.configuration)
        val messages = CouncilEngine.buildVerdictMessages(sessionEntity.topic, seats, entries, isEnglish)
        launchRoundJob(sessionId) {
            streamSeatEntry(
                sessionId = sessionId,
                round = sessionEntity.currentRound + 1,
                seatId = "judge",
                speakerName = context.getString(R.string.council_judge_name),
                roleTitle = context.getString(R.string.council_judge_role),
                provider = judgeProvider,
                model = judgeModel,
                kind = CouncilEntryKind.VERDICT,
                messages = messages,
            )
            withContext(NonCancellable) {
                councilDao.touchSession(sessionId, System.currentTimeMillis())
                revision.update { it + 1 }
            }
        }
        null
    }

    override suspend fun generateDecisionArtifact(sessionId: Long): Result<String> = runCatching {
        val sessionEntity = councilDao.getSession(sessionId) ?: error(context.getString(R.string.council_missing))
        val entries = councilDao.getEntries(sessionId).map { it.toDomain() }
        val isEnglish = isEnglishLocale(context.resources.configuration)
        val messages = CouncilEngine.buildDecisionArtifactMessages(sessionEntity.topic, entries, isEnglish)

        // Never forward an entire debate to a different service because a key was removed.
        val provider = ProviderId.valueOf(sessionEntity.judgeProvider)
        val model = sessionEntity.judgeModel.ifBlank { provider.defaultModel }
        val config = settingsRepository.get(provider)
        check(!provider.requiresKey || config.apiKey.isNotBlank()) {
            context.getString(R.string.need_provider_key, context.getString(provider.nameRes))
        }
        val llm = providers[provider]
            ?: error(context.getString(R.string.provider_missing, context.getString(provider.nameRes)))
        val out = StringBuilder()
        var failure: String? = null
        llm.stream(
            apiKey = config.apiKey,
            baseUrl = config.baseUrl,
            request = ChatRequest(
                model = model,
                messages = messages,
                thinking = false,
                maxOutputTokens = if (provider == ProviderId.FREE) FREE_ARTIFACT_MAX_OUTPUT else 0,
            ),
        ).collect { event ->
            when (event) {
                is StreamEvent.Delta -> out.append(event.text)
                is StreamEvent.Failed -> failure = event.message
                else -> Unit
            }
        }
        val raw = out.toString().trim()
        failure?.let { error(it) }
        if (raw.isEmpty()) error(context.getString(R.string.council_artifact_failed))
        val extracted = ArtifactExtractor.firstArtifact(raw, sessionEntity.topic.take(24))?.code
        val html = extracted ?: raw.takeIf {
            it.contains("<!doctype", ignoreCase = true) || it.contains("<html", ignoreCase = true)
        } ?: error(context.getString(R.string.council_artifact_failed))
        html
    }

    override fun stop(sessionId: Long) {
        jobs[sessionId]?.cancel()
    }

    override suspend fun delete(sessionId: Long) {
        roundSetup.withLock {
            jobs[sessionId]?.cancelAndJoin()
            councilDao.deleteSession(sessionId)
        }
        revision.update { it + 1 }
    }

    private fun launchRoundJob(sessionId: Long, block: suspend () -> Unit) {
        val job = appScope.launch(start = CoroutineStart.LAZY) { block() }
        synchronized(jobs) {
            jobs[sessionId] = job
            runningSessions.update { it + sessionId }
        }
        job.invokeOnCompletion {
            synchronized(jobs) {
                if (jobs.remove(sessionId, job)) runningSessions.update { it - sessionId }
            }
        }
        job.start()
    }

    private suspend fun streamSeatEntry(
        sessionId: Long,
        round: Int,
        seatId: String,
        speakerName: String,
        roleTitle: String,
        provider: ProviderId,
        model: String,
        kind: CouncilEntryKind,
        messages: List<WireMessage>,
    ) {
        val entryId = councilDao.insertEntry(
            CouncilEntryEntity(
                sessionId = sessionId,
                round = round,
                seatId = seatId,
                speakerName = speakerName,
                roleTitle = roleTitle,
                provider = provider.name,
                model = model,
                kind = kind.name,
                content = "",
                reasoning = "",
                status = MessageStatus.STREAMING.name,
                error = "",
                createdAt = System.currentTimeMillis(),
            ),
        )
        val content = StringBuilder()
        val reasoning = StringBuilder()
        var lastFlush = 0L
        var status = MessageStatus.DONE
        var error = ""
        var cancelled = false

        suspend fun flush(force: Boolean, nextStatus: MessageStatus, nextError: String) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (!force && now - lastFlush < FLUSH_INTERVAL_MS) return
            lastFlush = now
            councilDao.updateEntry(
                id = entryId,
                content = content.toString(),
                reasoning = reasoning.toString(),
                status = nextStatus.name,
                error = nextError,
            )
        }

        try {
            val config = settingsRepository.get(provider)
            if (provider.requiresKey && config.apiKey.isBlank()) {
                status = MessageStatus.FAILED
                error = context.getString(R.string.need_provider_key, context.getString(provider.nameRes))
            } else {
                val llm = providers[provider]
                    ?: error(context.getString(R.string.provider_missing, context.getString(provider.nameRes)))
                val effectiveModel = model.ifBlank { config.model.ifBlank { provider.defaultModel } }
                llm.stream(
                    apiKey = config.apiKey,
                    baseUrl = config.baseUrl,
                    request = ChatRequest(
                        model = effectiveModel,
                        messages = messages,
                        maxOutputTokens = if (provider == ProviderId.FREE) FREE_TURN_MAX_OUTPUT else 0,
                    ),
                ).collect { event ->
                    when (event) {
                        is StreamEvent.Delta -> {
                            content.append(event.text)
                            flush(force = false, MessageStatus.STREAMING, "")
                        }
                        is StreamEvent.Reasoning -> {
                            reasoning.append(event.text)
                            flush(force = false, MessageStatus.STREAMING, "")
                        }
                        is StreamEvent.Failed -> {
                            status = MessageStatus.FAILED
                            error = event.message
                        }
                        else -> Unit
                    }
                }
            }
        } catch (_: CancellationException) {
            cancelled = true
        } catch (t: Throwable) {
            status = MessageStatus.FAILED
            error = t.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.request_failed)
        }

        withContext(NonCancellable) {
            val finalStatus = when {
                cancelled -> if (content.isEmpty()) MessageStatus.FAILED else MessageStatus.DONE
                else -> status
            }
            val finalError = when {
                cancelled && finalStatus == MessageStatus.FAILED -> context.getString(R.string.council_stopped)
                cancelled -> ""
                else -> error
            }
            flush(force = true, finalStatus, finalError)
        }
    }

    private fun isEnglishLocale(config: Configuration): Boolean =
        config.locales[0].language.equals("en", ignoreCase = true)

    private fun CouncilSessionEntity.toDomain(entries: List<CouncilEntry>): CouncilSession = CouncilSession(
        id = id,
        topic = topic,
        seats = CouncilSeatCodec.decode(seatsJson),
        judgeProvider = runCatching { ProviderId.valueOf(judgeProvider) }.getOrDefault(ProviderId.FREE),
        judgeModel = judgeModel,
        currentRound = currentRound,
        createdAt = createdAt,
        updatedAt = updatedAt,
        entries = entries,
    )

    private fun CouncilEntryEntity.toDomain(): CouncilEntry = CouncilEntry(
        id = id,
        sessionId = sessionId,
        round = round,
        seatId = seatId,
        speakerName = speakerName,
        roleTitle = roleTitle,
        provider = runCatching { ProviderId.valueOf(provider) }.getOrDefault(ProviderId.FREE),
        model = model,
        kind = CouncilEntryKind.fromWire(kind),
        content = content,
        reasoning = reasoning,
        status = runCatching { MessageStatus.valueOf(status) }.getOrDefault(MessageStatus.DONE),
        error = error,
        createdAt = createdAt,
    )

    private companion object {
        const val FLUSH_INTERVAL_MS = 200L
        const val FREE_TURN_MAX_OUTPUT = 1_536
        const val FREE_ARTIFACT_MAX_OUTPUT = 4_096
    }
}
