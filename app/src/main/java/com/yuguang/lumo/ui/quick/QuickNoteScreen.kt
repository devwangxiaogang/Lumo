package com.yuguang.lumo.ui.quick

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.yuguang.lumo.R
import com.yuguang.lumo.data.MemoryStore
import com.yuguang.lumo.data.SpeechRouter
import com.yuguang.lumo.data.local.AppDatabase
import com.yuguang.lumo.data.local.KnowledgeDocEntity
import com.yuguang.lumo.data.remote.DoubaoAsrClient
import com.yuguang.lumo.data.remote.MemberClient
import com.yuguang.lumo.data.remote.free.FreeAsrClient
import com.yuguang.lumo.domain.SettingsRepository
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.domain.rag.DocumentChunker
import com.yuguang.lumo.ui.chat.SpeechInput
import com.yuguang.lumo.ui.chat.VoicePhase
import com.yuguang.lumo.ui.theme.LumoIcons
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject

internal fun noteCategory(text: String): Int = when {
    text.trimEnd().lastOrNull() in listOf('?', '？') -> R.string.note_tag_question
    Regex("""待办|记得|提醒|明天|下周|今天|需要|TODO|remind|tomorrow|next week""", RegexOption.IGNORE_CASE)
        .containsMatchIn(text) -> R.string.note_tag_plan
    else -> R.string.note_tag_idea
}

@HiltViewModel
class QuickNoteViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: AppDatabase,
    private val memory: MemoryStore,
    private val settings: SettingsRepository,
    private val member: MemberClient,
    private val doubao: DoubaoAsrClient,
    private val free: FreeAsrClient,
) : ViewModel() {
    var text by mutableStateOf("")
    var addMemory by mutableStateOf(false)
    var phase by mutableStateOf(VoicePhase.Idle)
        private set
    var error by mutableStateOf<String?>(null)
    var saving by mutableStateOf(false)
        private set
    var saved by mutableIntStateOf(0)
        private set

    private var job: Job? = null
    private var limit: Job? = null
    private val gateway = settings.observeGateway()
    private val route = gateway.value
    private val owner = member.sessionRevision.value
    private fun sameOwner() = gateway.value == route && member.sessionRevision.value == owner

    private val speech = SpeechInput(
        context = context, onText = { if (sameOwner()) text = it },
        onPhase = { phase = it }, onError = { error = it }, recognize = ::recognize,
        routeVersion = { gateway.value.revision },
    )

    init {
        viewModelScope.launch {
            member.sessionRevision.collect {
                if (!sameOwner()) revoke()
            }
        }
        viewModelScope.launch { gateway.collect { if (!sameOwner()) revoke() } }
    }

    fun resetDraft() {
        cancelAudio()
        text = ""
        addMemory = false
        error = null
    }

    private fun revoke() {
        resetDraft()
        error = context.getString(R.string.assist_changed)
    }

    fun tapMic() {
        if (!sameOwner() || saving || phase == VoicePhase.Recognizing) return
        if (phase == VoicePhase.Listening) {
            limit?.cancel()
            phase = VoicePhase.Recognizing
            speech.stop()
            return
        }
        error = null
        speech.start(text)
        if (phase == VoicePhase.Listening) {
            limit = viewModelScope.launch {
                delay(45_000)
                if (phase == VoicePhase.Listening) {
                    cancelAudio()
                    error = context.getString(R.string.note_limit)
                }
            }
        }
    }

    fun cancelAudio() {
        limit?.cancel()
        job?.cancel()
        speech.destroy()
        phase = VoicePhase.Idle
    }

    private fun recognize(wav: ByteArray, success: (String) -> Unit, failure: (String) -> Unit) {
        if (!sameOwner()) return revoke()
        job = viewModelScope.launch {
            try {
                if (route.enabled && !route.speechReady) {
                    failure(context.getString(R.string.gateway_speech_unavailable))
                    return@launch
                }
                val prefs = settings.speech()
                val cfg = settings.get(ProviderId.DOUBAO)
                if (!sameOwner()) return@launch
                val spoken = when {
                    SpeechRouter.asr(prefs) == SpeechRouter.AsrRoute.FREE -> free.transcribe(wav, "zh")
                    cfg.speechApiKey.isBlank() && (cfg.speechAppId.isBlank() || cfg.speechAccessToken.isBlank()) -> {
                        failure(context.getString(R.string.asr_key_missing))
                        return@launch
                    }
                    else -> doubao.transcribe(apiKey = cfg.speechApiKey.trim(), appId = cfg.speechAppId.trim(),
                        accessToken = cfg.speechAccessToken.trim(), wav = wav, expectedGateway = route)
                }
                if (sameOwner()) {
                    if (spoken.isBlank()) failure(context.getString(R.string.asr_empty)) else success(spoken)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (sameOwner()) failure(context.getString(R.string.asr_failed))
            }
        }
    }

    fun save() {
        val clean = text.trim()
        if (saving || saved != 0 || !sameOwner() || clean.isEmpty() || clean.length > 2_000 || phase != VoicePhase.Idle) return
        val includeMemory = addMemory && clean.length <= 60
        saving = true
        error = null
        viewModelScope.launch {
            try {
                val title = context.getString(noteCategory(clean)) + " · " + clean.lineSequence().first().take(40)
                val chunks = DocumentChunker.chunk(clean)
                check(chunks.isNotEmpty())
                val recorded = database.withTransaction {
                    check(sameOwner())
                    database.knowledgeDao().insertDocument(
                        KnowledgeDocEntity(title = title, mime = "text/plain", charCount = clean.length,
                            chunkCount = chunks.size, enabled = true, createdAt = System.currentTimeMillis()), chunks,
                    )
                    val result = includeMemory && memory.add(clean)
                    check(sameOwner())
                    result
                }
                saved = when {
                    recorded -> R.string.note_saved_both
                    includeMemory -> R.string.note_duplicate
                    else -> R.string.note_saved
                }
                text = ""
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = context.getString(R.string.note_error)
            } finally {
                saving = false
            }
        }
    }

    override fun onCleared() { cancelAudio() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickNoteScreen(back: () -> Unit, vm: QuickNoteViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val missingMic = stringResource(R.string.need_mic_live)
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) vm.error = missingMic
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { vm.cancelAudio() }
    val busy = vm.phase != VoicePhase.Idle
    var discard by remember { mutableStateOf(false) }
    fun exit() {
        if (!vm.saving) {
            vm.cancelAudio()
            if (vm.text.isBlank()) back() else discard = true
        }
    }
    androidx.activity.compose.BackHandler { exit() }
    LaunchedEffect(vm.saved) {
        if (vm.saved != 0) {
            Toast.makeText(context, vm.saved, Toast.LENGTH_SHORT).show()
            back()
        }
    }
    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.note_title)) }, navigationIcon = {
            IconButton(onClick = ::exit) { Icon(LumoIcons.Back, stringResource(R.string.assist_back)) }
        }) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(stringResource(noteCategory(vm.text)), color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = vm.text, onValueChange = { vm.text = it; if (it.trim().length > 60) vm.addMemory = false },
                label = { Text(stringResource(R.string.note_input)) },
                placeholder = { Text(stringResource(R.string.note_placeholder)) },
                enabled = !busy && !vm.saving, modifier = Modifier.fillMaxWidth(), minLines = 4, maxLines = 9,
            )
            Text(stringResource(R.string.note_voice_hint), style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = {
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED) vm.tapMic()
                    else permission.launch(Manifest.permission.RECORD_AUDIO)
                }, enabled = !vm.saving && vm.phase != VoicePhase.Recognizing, modifier = Modifier.weight(1f)) {
                    Icon(if (busy) LumoIcons.Stop else LumoIcons.Mic, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(when (vm.phase) {
                        VoicePhase.Idle -> R.string.note_transcribe
                        VoicePhase.Listening -> R.string.note_end
                        VoicePhase.Recognizing -> R.string.recognizing
                    }))
                }
                if (busy) TextButton(onClick = vm::cancelAudio) { Text(stringResource(R.string.note_cancel)) }
            }
            HorizontalDivider()
            Text(stringResource(R.string.note_detail), style = MaterialTheme.typography.bodyMedium)
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Checkbox(checked = vm.addMemory && vm.text.trim().length <= 60, enabled = !busy && !vm.saving && vm.text.trim().length <= 60,
                    onCheckedChange = { vm.addMemory = it })
                Text(stringResource(R.string.note_both))
            }
            if (vm.text.trim().length > 60) Text(stringResource(R.string.note_memory_limit), style = MaterialTheme.typography.bodySmall)
            if (vm.text.trim().length > 2_000) Text(stringResource(R.string.note_full), color = MaterialTheme.colorScheme.error)
            vm.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(onClick = vm::save, modifier = Modifier.fillMaxWidth(),
                enabled = !busy && !vm.saving && vm.text.isNotBlank() && vm.text.trim().length <= 2_000) {
                Text(stringResource(R.string.note_save))
            }
        }
    }
    if (discard) AlertDialog(
        onDismissRequest = { discard = false }, title = { Text(stringResource(R.string.note_drop)) },
        confirmButton = { TextButton(onClick = back) { Text(stringResource(R.string.note_exit)) } },
        dismissButton = { TextButton(onClick = { discard = false }) { Text(stringResource(R.string.note_keep)) } },
    )
}
