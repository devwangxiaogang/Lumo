package com.yuguang.lumo.ui.assist

import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yuguang.lumo.ui.components.SyncDialogBars
import com.yuguang.lumo.R
import com.yuguang.lumo.data.FocusedModel
import com.yuguang.lumo.data.FocusedTextGenerator
import com.yuguang.lumo.data.ReplyInput
import com.yuguang.lumo.data.ReplyRules
import com.yuguang.lumo.data.ReviewedReply
import com.yuguang.lumo.domain.model.ProviderId
import com.yuguang.lumo.ui.theme.LumoIcons
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@HiltViewModel
class ReplyServices @Inject constructor(val text: FocusedTextGenerator) : ViewModel() {
    private var active: ReplySession? = null

    internal fun enter(seed: ReplySeed, zh: Boolean): ReplySession {
        active?.takeIf { it.seed == seed }?.let { return it }
        active?.stop()
        return ReplySession(seed, zh).also { active = it }
    }

    internal fun end(session: ReplySession) {
        if (session === active) { active = null; session.stop() }
    }

    override fun onCleared() {
        active?.stop()
        active = null
    }
}

internal data class ReplySeed(
    val source: String,
    val language: String?,
    val provider: ProviderId?,
    val model: String?,
    val identity: Long,
    val gateway: Long,
    val initialIntent: String = "",
)

/** Lives only with the navigation entry. No message text or draft enters a saved-state Bundle. */
internal class ReplySession(val seed: ReplySeed, zh: Boolean) {
    val original = mutableStateOf(seed.source.trim())
    val intent = mutableStateOf(seed.initialIntent.take(600))
    val language = mutableStateOf(seed.language?.takeIf { it.isNotBlank() } ?: ReplyRules.language(seed.source, zh))
    val tone = mutableIntStateOf(0)
    val draft = mutableStateOf<ReviewedReply?>(null)
    val route = mutableStateOf<FocusedModel?>(null)
    val failure = mutableStateOf<String?>(null)
    val editingSource = mutableStateOf(original.value.length > 8_000)
    val editingDraft = mutableStateOf(false)
    val expanded = mutableStateOf(true)
    val pending = mutableStateOf<Job?>(null)
    val requestId = mutableLongStateOf(0L)
    fun stop() {
        requestId.longValue++
        pending.value?.cancel()
        pending.value = null
    }
}

/** A transient editor. The host supplies a frozen selection, never the conversation history. */
@Composable
fun ReplyAssistantDialog(
    source: String,
    onDismiss: () -> Unit,
    targetLanguage: String? = null,
    provider: ProviderId? = null,
    model: String? = null,
    onInsertDraft: ((String) -> Unit)? = null,
    initialIntent: String = "",
) {
    val services = hiltViewModel<ReplyServices>()
    key(source, provider, model, targetLanguage, initialIntent) {
        ReplyEditor(source, onDismiss, targetLanguage, provider, model, onInsertDraft, services, initialIntent)
    }
}

@Suppress("DEPRECATION")
@Composable
internal fun ReplyEditor(
    source: String,
    onDismiss: () -> Unit,
    languageHint: String?,
    provider: ProviderId?,
    model: String?,
    onInsertDraft: ((String) -> Unit)?,
    owner: ReplyServices,
    initialIntent: String = "",
) {
    val service = owner.text
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val clipboard = LocalClipboardManager.current
    val zh = LocalConfiguration.current.locales[0].language != "en"
    val scope = owner.viewModelScope
    val application = context.applicationContext
    val activeSession by service.sessionRevision.collectAsState()
    val activeGateway by service.gateway.collectAsState()
    val openingSession = remember { service.sessionRevision.value }
    val openingRevision = remember { service.gateway.value.revision }
    if (activeSession != openingSession || activeGateway.revision != openingRevision) {
        LaunchedEffect(Unit) {
            Toast.makeText(context, R.string.assist_changed, Toast.LENGTH_SHORT).show()
            onDismiss()
        }
        return
    }
    val scroll = rememberScrollState()
    val tones = listOf(R.string.assist_natural, R.string.assist_brief, R.string.assist_formal)
    val session = remember(owner) {
        owner.enter(ReplySeed(source, languageHint, provider, model, openingSession, openingRevision, initialIntent), zh)
    }
    val activity = remember(context) {
        generateSequence(context) { current ->
            (current as? android.content.ContextWrapper)?.baseContext?.takeUnless { it === current }
        }.filterIsInstance<android.app.Activity>().firstOrNull()
    }
    DisposableEffect(session, activity) {
        onDispose {
            if (activity?.isChangingConfigurations != true) owner.end(session)
        }
    }
    var original by session.original
    var intent by session.intent
    var language by session.language
    var toneIndex by session.tone
    var draft by session.draft
    var route by session.route
    var failure by session.failure
    var editingSource by session.editingSource
    var editingDraft by session.editingDraft
    var expanded by session.expanded
    var confirmExit by remember { mutableStateOf(false) }
    var confirmReplace by remember { mutableStateOf(false) }
    var pending by session.pending
    var requestId by session.requestId
    val busy = pending != null
    val arguments = ReplyInput(original.trim(), intent.trim(), language.trim(), stringResource(tones[toneIndex]), if (zh) "中文" else "English")
    val result = draft
    val stale = result != null && result.input != arguments
    val usable = !busy && !editingDraft && result?.mayUse(arguments) == true
    val sourceNumbers = remember(original) { ReplyRules.numbers(original) }
    val readyToEdit = !busy && !editingDraft

    LaunchedEffect(result?.generated) {
        if (result != null && !expanded) scroll.scrollTo(0)
    }
    LaunchedEffect(session) {
        if (route != null) return@LaunchedEffect
        try {
            route = service.destination(provider, model)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failure = resources.getString(R.string.assist_route)
        }
    }
    fun stop() {
        requestId++
        pending?.cancel()
        pending = null
    }
    fun exit() {
        if (pending != null || result != null || intent.isNotBlank() || original != source.trim()) confirmExit = true
        else onDismiss()
    }
    fun generate() {
        val target = route ?: return
        if (pending != null || !arguments.valid) return
        val id = ++requestId
        failure = null
        editingSource = false
        editingDraft = false
        pending = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                val text = service.draft(target, arguments)
                if (id == requestId) {
                    draft = ReviewedReply(arguments, text)
                    expanded = false
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: IllegalStateException) {
                if (id == requestId) failure = error.message ?: application.getString(R.string.assist_failed)
            } catch (_: Exception) {
                if (id == requestId) failure = application.getString(R.string.assist_failed)
            } finally {
                if (id == requestId) pending = null
            }
        }
        pending?.start()
    }

    Dialog(
        onDismissRequest = ::exit,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        SyncDialogBars()
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                Column(
                    Modifier.fillMaxSize().safeDrawingPadding().imePadding().widthIn(max = 680.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(
                        Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = ::exit) { Icon(LumoIcons.Back, stringResource(R.string.assist_back)) }
                        Text(stringResource(R.string.assist_title), style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        if (result != null && !busy) {
                            TextButton(onClick = { expanded = !expanded; editingDraft = false }) {
                                Text(stringResource(if (expanded) R.string.assist_hide else R.string.assist_correct))
                            }
                        }
                    }
                    Column(
                        modifier = Modifier.weight(1f).widthIn(max = 680.dp).fillMaxWidth().verticalScroll(scroll)
                            .padding(horizontal = 18.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val originalLabel = stringResource(R.string.assist_source)
                        if (editingSource || expanded && result != null) {
                            OutlinedTextField(
                                value = original, onValueChange = { original = it },
                                enabled = readyToEdit, label = { Text(originalLabel) }, modifier = Modifier.fillMaxWidth(),
                                isError = original.length > 8_000 || original.isBlank(), maxLines = 6,
                            )
                            if (original.length > 8_000) {
                                Text(stringResource(R.string.assist_over_limit), color = MaterialTheme.colorScheme.error)
                            }
                        } else {
                            Surface(
                                onClick = { editingSource = true; expanded = true },
                                enabled = readyToEdit, color = MaterialTheme.colorScheme.surfaceContainerLow,
                                shape = RoundedCornerShape(18.dp),
                            ) {
                                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(originalLabel, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                                        Text(stringResource(R.string.assist_correct), color = MaterialTheme.colorScheme.primary,
                                            style = MaterialTheme.typography.labelLarge)
                                    }
                                    Text(original, maxLines = if (result == null) 5 else 3, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                        if (sourceNumbers.isNotEmpty()) {
                            NumberLine(R.string.assist_source_numbers, sourceNumbers)
                        }
                        if (stale && result != null) {
                            val oldNumbers = remember(result.input.source) { ReplyRules.numbers(result.input.source) }
                            if (oldNumbers != sourceNumbers) NumberLine(R.string.assist_prior_numbers, oldNumbers)
                            Text(stringResource(R.string.assist_expired), color = MaterialTheme.colorScheme.error)
                            TextButton(onClick = {
                                original = result.input.source
                                intent = result.input.intent
                                language = result.input.language
                                toneIndex = tones.indexOfFirst { resources.getString(it) == result.input.tone }.coerceAtLeast(0)
                                editingSource = false
                                expanded = false
                            }, enabled = !busy) { Text(stringResource(R.string.assist_revert)) }
                        }
                        if (expanded) {
                            Text(stringResource(R.string.assist_goal), style = MaterialTheme.typography.titleMedium)
                            val intents = listOf(
                                R.string.assist_time to R.string.assist_time_text,
                                R.string.assist_details to R.string.assist_details_text,
                                R.string.assist_received to R.string.assist_received_text,
                                R.string.assist_decline to R.string.assist_decline_text,
                            )
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                intents.forEach { (label, value) ->
                                    val prompt = stringResource(value)
                                    FilterChip(selected = intent == prompt, enabled = readyToEdit,
                                        onClick = { intent = prompt }, label = { Text(stringResource(label)) })
                                }
                            }
                            OutlinedTextField(
                                value = intent, onValueChange = { if (it.length <= 600) intent = it },
                                label = { Text(stringResource(R.string.assist_write)) },
                                enabled = readyToEdit, modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 5,
                            )
                            OutlinedTextField(
                                value = language, onValueChange = { if (it.length <= 48) language = it },
                                label = { Text(stringResource(R.string.assist_language)) },
                                enabled = readyToEdit, modifier = Modifier.fillMaxWidth(), singleLine = true,
                            )
                            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(stringResource(R.string.assist_tone), style = MaterialTheme.typography.labelLarge)
                                tones.forEachIndexed { index, res ->
                                    FilterChip(selected = index == toneIndex, enabled = readyToEdit,
                                        onClick = { toneIndex = index }, label = { Text(stringResource(res)) })
                                }
                            }
                            route?.let { current ->
                                val serviceName = stringResource(if (current.managed) R.string.assist_gateway else R.string.assist_direct)
                                val label = listOf(serviceName, stringResource(current.provider.nameRes), current.model).joinToString(" · ")
                                Text(stringResource(R.string.assist_scope, label), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        if (result != null) {
                            Surface(
                                color = if (stale) MaterialTheme.colorScheme.surfaceContainerLow
                                    else MaterialTheme.colorScheme.primaryContainer.copy(alpha = .32f),
                                shape = RoundedCornerShape(20.dp),
                            ) {
                                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(stringResource(if (stale) R.string.assist_old else R.string.assist_unsent),
                                            style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                                        if (!stale) {
                                            TextButton(onClick = { editingDraft = !editingDraft }, enabled = !busy) {
                                                Text(stringResource(if (editingDraft) R.string.assist_final else R.string.assist_edit))
                                            }
                                        }
                                    }
                                    if (editingDraft && !stale) {
                                        OutlinedTextField(
                                            value = result.text,
                                            onValueChange = { if (it.length <= 5000) draft = result.copy(text = it, reviewed = false) },
                                            label = { Text(stringResource(R.string.assist_result)) },
                                            modifier = Modifier.fillMaxWidth(), maxLines = 10,
                                        )
                                    } else {
                                        Text(result.text, style = MaterialTheme.typography.bodyLarge, fontSize = 19.sp, lineHeight = 29.sp)
                                    }
                                    if (!stale) {
                                        val review = result.review
                                        if (review != null) {
                                            HorizontalDivider()
                                            Text(stringResource(R.string.assist_review), style = MaterialTheme.typography.labelLarge,
                                                color = MaterialTheme.colorScheme.primary)
                                            Text(review, style = MaterialTheme.typography.bodyLarge)
                                        } else Text(stringResource(R.string.assist_edited))
                                        val nums = remember(result.text) { ReplyRules.numbers(result.text) }
                                        if (nums.isNotEmpty() || sourceNumbers.isNotEmpty()) NumberLine(R.string.assist_result_numbers, nums)
                                        if (result.requiresCheck) {
                                            Text(stringResource(R.string.assist_number_warning), style = MaterialTheme.typography.bodySmall)
                                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                                Checkbox(
                                                    checked = result.reviewed,
                                                    onCheckedChange = { draft = result.copy(reviewed = it) },
                                                    enabled = readyToEdit && result.text.isNotBlank(),
                                                )
                                                Text(stringResource(R.string.assist_verify), style = MaterialTheme.typography.bodyMedium)
                                            }
                                        }
                                    }
                                }
                            }
                            if (onInsertDraft != null && !stale) {
                                OutlinedButton(
                                    onClick = {
                                        if (usable) { onInsertDraft(result.text); onDismiss() }
                                    }, enabled = usable, modifier = Modifier.fillMaxWidth(),
                                ) { Text(stringResource(R.string.assist_insert)) }
                            }
                        }
                        if (!expanded && stale) {
                            TextButton(onClick = { expanded = true }) { Text(stringResource(R.string.assist_correct)) }
                        }
                    }
                    Column(
                        Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        failure?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, maxLines = 3)
                        }
                        when {
                            busy -> {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(stringResource(R.string.assist_working), modifier = Modifier.weight(1f))
                                    TextButton(onClick = {
                                        stop()
                                        failure = resources.getString(R.string.assist_work_cancelled)
                                    }) { Text(stringResource(R.string.assist_stop)) }
                                }
                            }
                            editingDraft -> Button(onClick = { editingDraft = false }, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.assist_final))
                            }
                            expanded || stale || result == null -> Button(
                                onClick = { if (result?.edited == true) confirmReplace = true else generate() },
                                enabled = route != null && arguments.valid, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) { Text(stringResource(if (result == null) R.string.assist_generate else R.string.assist_regenerate)) }
                            else -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedButton(onClick = { if (usable) showPrivatePhrase(context, result.text) }, enabled = usable, modifier = Modifier.weight(1f)) {
                                    Text(stringResource(R.string.assist_show))
                                }
                                Button(onClick = {
                                    if (usable) {
                                        clipboard.setText(AnnotatedString(result.text))
                                        Toast.makeText(context, R.string.assist_copied, Toast.LENGTH_SHORT).show()
                                    }
                                }, enabled = usable, modifier = Modifier.weight(1.5f)) {
                                    Icon(LumoIcons.Copy, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.assist_copy))
                                }
                            }
                        }
                    }
                }
        }
        if (confirmExit || confirmReplace) {
            val replace = confirmReplace
            AlertDialog(
                onDismissRequest = { confirmExit = false; confirmReplace = false },
                title = { Text(stringResource(if (replace) R.string.assist_replace else R.string.assist_discard_title)) },
                text = { Text(stringResource(if (replace) R.string.assist_replace_body else R.string.assist_discard_body)) },
                confirmButton = {
                    TextButton(onClick = {
                        if (replace) { confirmReplace = false; generate() } else { stop(); onDismiss() }
                    }) { Text(stringResource(if (replace) R.string.assist_regenerate else R.string.assist_leave)) }
                },
                dismissButton = {
                    TextButton(onClick = { confirmExit = false; confirmReplace = false }) { Text(stringResource(R.string.assist_stay)) }
                },
            )
        }
    }
}

@Composable
private fun NumberLine(@StringRes label: Int, values: List<String>) {
    val content = values.takeIf { it.isNotEmpty() }?.joinToString("  ·  ") ?: stringResource(R.string.assist_no_numbers)
    Text(stringResource(label) + "   " + content, color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.labelLarge)
}
