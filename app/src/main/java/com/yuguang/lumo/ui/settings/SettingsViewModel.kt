package com.yuguang.lumo.ui.settings

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yuguang.lumo.R
import com.yuguang.lumo.data.ChatBackupManager
import com.yuguang.lumo.data.FailureCooldown
import com.yuguang.lumo.data.FreeLaneSelfTest
import com.yuguang.lumo.data.FreeModelHealth
import com.yuguang.lumo.data.ModelFailure
import com.yuguang.lumo.data.MemoryStore
import com.yuguang.lumo.data.SelfTestItem
import com.yuguang.lumo.data.local.MemoryEntity
import com.yuguang.lumo.data.prefs.RecoveryNotice
import com.yuguang.lumo.data.prefs.SecretStorageState
import com.yuguang.lumo.domain.McpRepository
import com.yuguang.lumo.domain.ModelCatalogRepository
import com.yuguang.lumo.domain.SettingsRepository
import com.yuguang.lumo.domain.model.GatewayConfig
import com.yuguang.lumo.domain.model.FreeTtsBackend
import com.yuguang.lumo.domain.model.ModelChoice
import com.yuguang.lumo.domain.model.ProviderConfig
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.model.SpeechPreferences
import com.yuguang.lumo.domain.model.SpeechTier
import com.yuguang.lumo.domain.model.TtsEngine
import com.yuguang.lumo.domain.model.VoiceChoice
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val modelCatalog: ModelCatalogRepository,
    private val backupManager: ChatBackupManager,
    private val memoryStore: MemoryStore,
    private val selfTest: FreeLaneSelfTest,
    private val freeHealth: FreeModelHealth,
    private val secretStorage: SecretStorageState,
    private val recoveryNotice: RecoveryNotice,
    mcpRepository: McpRepository,
    private val speechGatewayClient: com.yuguang.lumo.data.remote.GatewaySpeechClient,
) : ViewModel() {
    var configs by mutableStateOf<Map<ProviderId, ProviderConfig>?>(null)
        private set

    /** 本机加密存储是否可用；不可用时密钥只留在内存，页面必须说清楚。 */
    val secretsEncrypted: Boolean get() = secretStorage.encrypted

    /** 会话库迁移失败被留档重建时的旧文件路径；null 表示本次启动没出过事。 */
    val recoveredDatabasePath: StateFlow<String?> = recoveryNotice.databaseBackupPath

    var speech by mutableStateOf(SpeechPreferences())
        private set

    val gateway = settingsRepository.observeGateway()
    // Home reads only committed, shared repository state; provider editors keep separate drafts.
    val savedConfigs = settingsRepository.observeDirectAll()
    val memoryOn = settingsRepository.observeMemoryEnabled()
    val autoTitleEnabled = settingsRepository.observeAutoTitleEnabled()
    val ragEnabled = settingsRepository.observeRagEnabled()
    val mcpEnabledCount: StateFlow<Int?> = mcpRepository.observeServers()
        .map<List<com.yuguang.lumo.domain.mcp.McpServer>, Int?> { servers -> servers.count { it.enabled } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    var gatewaySaving by mutableStateOf(false)
        private set
    var gatewayError by mutableStateOf<String?>(null)
        private set

    var gatewayCheckMessage by mutableStateOf<String?>(null)
        private set
    var gatewayChecking by mutableStateOf(false)
        private set
    private var gatewayCheckJob: Job? = null
    private var gatewayCheckGeneration = 0L

    internal val lastAst = speechGatewayClient.astTrace.last
    internal val lastRealtime = speechGatewayClient.realtimeTrace.last
    val speechGatewayStatus = speechGatewayClient.capabilities
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    fun currentSpeechStatus(config: GatewayConfig) = speechGatewayClient.currentStatus(config)
    private var speechCheckJob: Job? = null
    private var speechCheckConfig: GatewayConfig? = null
    private var speechCheckGeneration = 0L
    var speechGatewayChecking by mutableStateOf(false)
        private set
    var speechGatewayError by mutableStateOf<String?>(null)
        private set
    fun checkManagedSpeech() {
        val config = gateway.value
        if (!config.enabled || !config.ready || speechGatewayChecking && speechCheckConfig == config) return
        speechCheckJob?.cancel()
        val generation = ++speechCheckGeneration
        speechCheckConfig = config
        speechGatewayChecking = true
        speechGatewayError = null
        speechCheckJob = viewModelScope.launch {
            try {
                speechGatewayClient.status(config)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (gateway.value == config && speechCheckGeneration == generation)
                    speechGatewayError = context.getString(R.string.gateway_speech_check_failed)
            } finally {
                if (speechCheckGeneration == generation) speechGatewayChecking = false
            }
        }
    }
    fun setManagedSpeech(enabled: Boolean) {
        val config = gateway.value
        if (!config.enabled || !config.ready || gatewaySaving) return
        if (enabled && speechGatewayClient.currentStatus(config)?.any != true) return
        saveGateway(config.copy(speechEnabled = enabled))
    }

    fun saveGateway(config: GatewayConfig) {
        if (gatewaySaving) return
        gatewayCheckGeneration++
        gatewayCheckJob?.cancel()
        gatewayChecking = false
        gatewayCheckMessage = null
        speechCheckGeneration++
        speechCheckJob?.cancel()
        speechGatewayChecking = false
        speechGatewayError = null
        gatewaySaving = true
        gatewayError = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { settingsRepository.saveGateway(config) }
                configs = savedConfigs.value
                gatewayError = context.getString(R.string.gateway_saved)
                if (config.enabled) checkGateway()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                gatewayError = context.getString(R.string.gateway_save_failed)
            } finally {
                gatewaySaving = false
            }
        }
    }

    /** Authentication/catalog verification is separate from locally saved mode. Never send a chat. */
    fun checkGateway() {
        val config = gateway.value
        if (!config.enabled || !config.ready || gatewayChecking) return
        val generation = ++gatewayCheckGeneration
        gatewayCheckJob?.cancel()
        gatewayChecking = true
        gatewayCheckMessage = null
        gatewayCheckJob = viewModelScope.launch {
            var succeeded = 0
            var failed = 0
            try {
                for (provider in ProviderId.entries) {
                    if (gateway.value != config || generation != gatewayCheckGeneration) return@launch
                    if (modelCatalog.refresh(provider) == null) succeeded++ else failed++
                }
                if (gateway.value == config && generation == gatewayCheckGeneration) gatewayCheckMessage = context.getString(
                    R.string.gateway_check_result, succeeded, failed,
                )
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (gateway.value == config && generation == gatewayCheckGeneration) gatewayCheckMessage = context.getString(R.string.gateway_check_failed)
            } finally {
                if (generation == gatewayCheckGeneration) gatewayChecking = false
            }
        }
    }

    fun clearDirectCredentials() {
        if (gatewaySaving) return
        gatewaySaving = true
        gatewayError = null
        viewModelScope.launch {
            try {
                settingsRepository.clearDirectCredentials()
                configs = savedConfigs.value
                gatewayError = context.getString(R.string.gateway_clear_done)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                gatewayError = context.getString(R.string.gateway_save_failed)
            } finally {
                gatewaySaving = false
            }
        }
    }

    var refreshing by mutableStateOf(false)
        private set

    private val messagesFlow = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val messages = messagesFlow.asSharedFlow()

    val catalogs: StateFlow<Map<ProviderId, List<ModelChoice>>> = modelCatalog.observeAllProviders().stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    init {
        viewModelScope.launch {
            configs = savedConfigs.value
            settingsRepository.observeSpeech().collect { speech = it }
        }
    }

    fun setEngine(engine: TtsEngine) {
        val config = gateway.value
        if (config.enabled && engine == TtsEngine.DOUBAO &&
            (!config.speechReady || speechGatewayClient.currentStatus(config)?.tts != true)) return
        viewModelScope.launch {
            settingsRepository.editSpeech { it.copy(engine = engine) }
        }
    }

    fun setLiveVoice(voice: VoiceChoice) {
        viewModelScope.launch {
            settingsRepository.editSpeech { it.copy(liveVoice = voice) }
        }
    }

    fun setSpeaker(speaker: VoiceChoice) {
        viewModelScope.launch {
            settingsRepository.editSpeech { it.copy(speaker = speaker) }
        }
    }

    /** 切换档位：收费（豆包） / 全链路免费。 */
    fun setTier(tier: SpeechTier) {
        viewModelScope.launch {
            settingsRepository.editSpeech { it.copy(tier = tier) }
        }
    }

    fun setFreeTtsBackend(backend: FreeTtsBackend) {
        viewModelScope.launch {
            settingsRepository.editSpeech { it.copy(freeTtsBackend = backend) }
        }
    }

    /** 边生成边朗读开关。 */
    fun setAutoRead(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.editSpeech { it.copy(autoRead = enabled) }
        }
    }

    fun setMemoryEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setMemoryEnabled(enabled)
        }
    }

    /** AI 自动标题开关。默认开；关闭后列表沿用首条消息截断标题。 */
    fun setAutoTitle(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setAutoTitleEnabled(enabled)
        }
    }

    var memories by mutableStateOf<List<MemoryEntity>>(emptyList())
        private set

    init {
        viewModelScope.launch {
            memoryStore.observe().collect { memories = it }
        }
    }

    fun addMemory(content: String) {
        viewModelScope.launch {
            val added = memoryStore.add(content)
            messagesFlow.emit(
                context.getString(if (added) R.string.saved_provider else R.string.memory_deleted),
            )
        }
    }

    fun deleteMemory(id: Long) {
        viewModelScope.launch {
            memoryStore.delete(id)
            messagesFlow.emit(context.getString(R.string.memory_deleted))
        }
    }

    /** 清空全部长期记忆：一次事务 + 一条提示，避免逐条删除刷屏。 */
    fun clearAllMemories() {
        viewModelScope.launch {
            val removed = memoryStore.clearAll()
            messagesFlow.emit(context.getString(R.string.settings_memory_cleared, removed))
        }
    }

    fun toggleMemory(id: Long, enabled: Boolean) {
        viewModelScope.launch { memoryStore.setEnabled(id, enabled) }
    }

    fun update(config: ProviderConfig) {
        val current = configs ?: return
        configs = current + (config.provider to config)
    }

    fun save(provider: ProviderId) {
        val config = configs?.get(provider) ?: return
        viewModelScope.launch {
            settingsRepository.save(config)
            // Display the normalized persisted value, without discarding a newer in-flight draft.
            if (configs?.get(provider) == config) {
                configs = configs.orEmpty() + (provider to settingsRepository.getDirect(provider))
            }
            if (gateway.value.enabled && config.model.isNotBlank()) {
                settingsRepository.rememberRecent(provider, config.model)
            }
            messagesFlow.emit(context.getString(R.string.saved_provider, context.getString(provider.nameRes)))
            if (!gateway.value.enabled && provider == ProviderId.OPENAI) {
                modelCatalog.refresh(provider)?.let { error ->
                    messagesFlow.emit(context.getString(R.string.connection_failed, error))
                }
            }
        }
    }

    fun refreshModels() {
        viewModelScope.launch {
            refreshing = true
            val error = modelCatalog.refreshAll()
            refreshing = false
            messagesFlow.emit(
                if (error == null) context.getString(R.string.models_refreshed)
                else error,
            )
        }
    }

    // --- 免费链路自检 ---

    var selfTesting by mutableStateOf(false)
        private set

    var selfTestResults by mutableStateOf<List<SelfTestItem>>(emptyList())
        private set

    /** 免费池当前的失败冷却记录；界面据此显示「哪些模型暂时不参与」。 */
    var modelFailures by mutableStateOf<List<ModelFailure>>(emptyList())
        private set

    init {
        viewModelScope.launch {
            freeHealth.failures.collect { modelFailures = FailureCooldown.active(it, freeHealth.now()) }
        }
    }

    /** 清空冷却记录，让所有模型立刻重新参与降级链。 */
    fun resetModelHealth() {
        viewModelScope.launch {
            freeHealth.reset()
            messagesFlow.emit(context.getString(R.string.free_health_reset_done))
        }
    }

    fun runSelfTest() {
        if (selfTesting) return
        if (gateway.value.enabled) {
            messagesFlow.tryEmit(context.getString(R.string.gateway_request_blocked))
            return
        }
        viewModelScope.launch {
            selfTesting = true
            selfTestResults = emptyList()
            val results = runCatching { selfTest.run() }.getOrElse { emptyList() }
            selfTestResults = results
            selfTesting = false
            messagesFlow.emit(
                context.getString(
                    if (results.all { it.ok }) R.string.free_self_passed else R.string.free_self_partial,
                ),
            )
        }
    }

    /** 自定义端点：用一次模型列表探测验证 Base URL 是否可达。 */
    fun testConnection(provider: ProviderId) {
        if (refreshing || configs?.get(provider) == null) return
        refreshing = true
        viewModelScope.launch {
            try {
                messagesFlow.emit(context.getString(R.string.free_self_test_running))
                val start = System.currentTimeMillis()
                val inGateway = gateway.value.enabled
                if (!inGateway && provider == ProviderId.OPENAI &&
                    configs?.get(provider)?.apiKey != settingsRepository.getDirect(provider).apiKey) {
                    messagesFlow.emit(context.getString(R.string.openai_save_first))
                    return@launch
                }
                val error = modelCatalog.refresh(provider)
                val elapsed = System.currentTimeMillis() - start
                messagesFlow.emit(
                    if (error == null) context.getString(
                        if (inGateway) R.string.gateway_connection_ok else R.string.connection_ok, elapsed,
                    ) else context.getString(R.string.connection_failed, error),
                )
            } finally { refreshing = false }
        }
    }

    fun exportBackup(uri: Uri) {
        viewModelScope.launch {
            messagesFlow.emit(
                runCatching { backupManager.exportTo(uri) }.fold(
                    onSuccess = { context.getString(R.string.backup_export_done, it) },
                    onFailure = { context.getString(R.string.backup_failed, it.message.orEmpty()) },
                ),
            )
        }
    }

    fun importBackup(uri: Uri) {
        viewModelScope.launch {
            messagesFlow.emit(
                runCatching { backupManager.importFrom(uri) }.fold(
                    onSuccess = { context.getString(R.string.backup_import_done, it) },
                    onFailure = { context.getString(R.string.backup_failed, it.message.orEmpty()) },
                ),
            )
        }
    }
}
