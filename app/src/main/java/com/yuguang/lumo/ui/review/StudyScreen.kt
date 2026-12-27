package com.yuguang.lumo.ui.review

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.yuguang.lumo.R
import com.yuguang.lumo.data.SpeechReader
import com.yuguang.lumo.ui.theme.LumoIcons
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@HiltViewModel
class StudyViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: StudyDeck,
    private val speech: SpeechReader,
) : ViewModel() {
    internal var page by mutableStateOf<ReviewPage?>(null)
        private set
    internal var error by mutableIntStateOf(0)
        private set
    internal var busy by mutableStateOf(false)
        private set
    private var revision = 0L
    internal val speaking = speech.speaking
    internal fun refresh() {
        val seq = ++revision
        viewModelScope.launch {
            try {
                val current = store.page()
                if (seq == revision) { page = current; error = 0 }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (seq == revision) error = R.string.home_search_failed }
        }
    }

    internal fun rate(answer: Answer, expected: ReviewPage) {
        val current = expected.row ?: return
        if (busy || page != expected) return
        stop()
        busy = true
        revision++
        viewModelScope.launch {
            try {
                val ok = store.rate(current.id, expected.recall, answer)
                page = store.page()
                error = if (ok) 0 else R.string.cue_card_gone
                StudyWidget.refresh(context)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = R.string.home_search_failed }
            finally { busy = false }
        }
    }

    internal fun speak() {
        val current = page?.row ?: return
        error = 0
        speech.toggle(viewModelScope, "practice:" + current.id, current.sourceText,
            forceLocal = true, lang = current.sourceLang, onFailure = { error = R.string.cue_read_error })
    }

    internal fun stop() {
        if (speech.speaking.value?.startsWith("practice:") == true) speech.stop()
    }

    internal fun preview(enabled: Boolean) {
        store.allowPreview(enabled)
        page = page?.copy(showOnHome = enabled)
        StudyWidget.refresh(context)
    }

    override fun onCleared() { stop() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudyScreen(back: () -> Unit, translate: () -> Unit, vm: StudyViewModel = hiltViewModel()) {
    val context = LocalContext.current
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { vm.stop() }
    DisposableEffect(vm) { onDispose { vm.stop() } }
    val page = vm.page
    val item = page?.row
    var reverse by rememberSaveable(item?.id) { mutableStateOf(false) }
    val playing by vm.speaking.collectAsStateWithLifecycle()
    val accent = MaterialTheme.colorScheme.primary
    BackHandler(enabled = reverse) { reverse = false }
    Scaffold(topBar = {
        TopAppBar(title = { Text(stringResource(R.string.cue_today)) }, navigationIcon = {
            IconButton(onClick = back) { Icon(LumoIcons.Back, stringResource(R.string.assist_back)) }
        })
    }) { inset ->
        Column(Modifier.fillMaxSize().padding(inset).verticalScroll(rememberScrollState())
            .padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (vm.error != 0) {
                Text(stringResource(vm.error), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = vm::refresh) { Text(stringResource(R.string.retry)) }
            }
            when {
                page == null -> if (vm.error == 0) LinearProgressIndicator(Modifier.fillMaxWidth())
                item == null -> {
                    Text(stringResource(if (page.nextTime == null) R.string.cue_blank else R.string.cue_none),
                        style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    page.nextTime?.let { due ->
                        Text(stringResource(R.string.cue_next, DateFormat.getDateTimeInstance(DateFormat.SHORT,
                            DateFormat.SHORT).format(Date(due))))
                    }
                    Text(stringResource(R.string.cue_prompt), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = translate, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.nav_translate)) }
                }
                else -> {
                    Text(stringResource(R.string.cue_due, page.dueCount), color = accent, style = MaterialTheme.typography.titleMedium)
                    Surface(onClick = { reverse = !reverse }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
                        color = if (reverse) MaterialTheme.colorScheme.primaryContainer.copy(alpha = .42f)
                            else MaterialTheme.colorScheme.surfaceContainerLow) {
                        Column(Modifier.heightIn(min = 198.dp).padding(22.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            Text(item.sourceLang.uppercase() + "   →   " + item.targetLang.uppercase(), color = accent,
                                style = MaterialTheme.typography.labelLarge)
                            Text(item.sourceText, fontSize = if (reverse) 17.sp else 24.sp,
                                lineHeight = if (reverse) 26.sp else 35.sp, fontWeight = FontWeight.Medium)
                            if (reverse) {
                                HorizontalDivider()
                                Text(item.targetText, fontSize = 23.sp, lineHeight = 34.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Text(stringResource(if (reverse) R.string.cue_back else R.string.cue_flip),
                                style = MaterialTheme.typography.labelLarge, color = accent)
                        }
                    }
                    OutlinedButton(onClick = vm::speak, modifier = Modifier.fillMaxWidth()) {
                        val isPlaying = playing == "practice:" + item.id
                        Icon(if (isPlaying) LumoIcons.Stop else LumoIcons.Speaker, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(if (isPlaying) R.string.stop_reading else R.string.cue_read))
                    }
                    if (reverse) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            Answer.entries.forEach { answer ->
                                val interval = page.recall.rate(answer, 0L).days
                                FilledTonalButton(onClick = { vm.rate(answer, page) }, modifier = Modifier.weight(1f),
                                    enabled = !vm.busy, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 10.dp)) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(stringResource(when (answer) {
                                            Answer.AGAIN -> R.string.cue_again
                                            Answer.GOOD -> R.string.cue_ok
                                            Answer.EASY -> R.string.cue_easy
                                        }))
                                        Text(if (interval == 0) stringResource(R.string.cue_delayed)
                                            else stringResource(R.string.cue_days, interval), style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                    }
                    Text(stringResource(R.string.cue_hint), style = MaterialTheme.typography.bodySmall)
                }
            }
            if (page != null) {
                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.cue_widget_privacy), modifier = Modifier.weight(1f))
                    Switch(checked = page.showOnHome, onCheckedChange = vm::preview, enabled = !vm.busy)
                }
                Text(stringResource(R.string.cue_widget_notice), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = {
                    val manager = AppWidgetManager.getInstance(context)
                    val success = Build.VERSION.SDK_INT >= 26 && manager.isRequestPinAppWidgetSupported &&
                        runCatching { manager.requestPinAppWidget(ComponentName(context, StudyWidget::class.java), null, null) }
                            .getOrDefault(false)
                    if (!success) Toast.makeText(context, R.string.cue_pin_help, Toast.LENGTH_SHORT).show()
                }, modifier = Modifier.fillMaxWidth()) {
                    Icon(LumoIcons.Pin, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.cue_pin))
                }
            }
        }
    }
}
