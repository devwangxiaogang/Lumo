package com.yuguang.lumo.ui.quick

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yuguang.lumo.MainActivity
import com.yuguang.lumo.R
import com.yuguang.lumo.data.IncomingShareBus
import com.yuguang.lumo.ui.chat.MarkdownText
import com.yuguang.lumo.ui.components.GlassChip
import com.yuguang.lumo.ui.components.glass
import com.yuguang.lumo.ui.prefs.ThemeMode
import com.yuguang.lumo.ui.prefs.UiPreferences
import com.yuguang.lumo.ui.theme.AiTheme
import com.yuguang.lumo.ui.theme.LocalLumoPalette
import com.yuguang.lumo.ui.theme.LumoIcons
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * 透明悬浮「语光灵犀条」Activity（支持 Quick Settings 磁贴与系统 ASSIST 手势唤起）。
 *
 * 注意：不在 Manifest 中固定 screenOrientation，避免 API 26+ 透明 Activity 崩溃。
 */
@AndroidEntryPoint
class QuickOverlayActivity : ComponentActivity() {
    @Inject
    lateinit var uiPreferences: UiPreferences

    private val note: QuickNoteViewModel by viewModels()

    private fun mainIntent(action: String? = null): Intent =
        Intent(this, MainActivity::class.java).apply {
            if (action != null) setAction(action)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val mode by uiPreferences.themeMode.collectAsStateWithLifecycle()
            val skin by uiPreferences.skin.collectAsStateWithLifecycle()
            val dark = when (mode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            AiTheme(darkTheme = dark, skin = skin) {
                val vm: QuickOverlayViewModel = hiltViewModel()
                val state = vm.state
                val writing = androidx.compose.runtime.saveable.rememberSaveable {
                    androidx.compose.runtime.mutableStateOf(false)
                }
                if (writing.value) {
                    QuickNoteScreen(vm = note, back = {
                        if (note.saved != 0) finish() else {
                            note.resetDraft()
                            writing.value = false
                        }
                    })
                    return@AiTheme
                }
                BackHandler(enabled = state.promoting) { /* finishing the local transaction */ }
                val palette = LocalLumoPalette.current
                val context = LocalContext.current
                LaunchedEffect(state.promotedId) {
                    val id = state.promotedId ?: return@LaunchedEffect
                    startActivity(
                        mainIntent(IncomingShareBus.ACTION_OPEN_CHAT)
                            .putExtra(IncomingShareBus.EXTRA_CONVERSATION_ID, id),
                    )
                    finish()
                }
                val copiedLabel = stringResource(R.string.quick_overlay_copied)
                val selected = remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
                selected.value?.let { source ->
                    com.yuguang.lumo.ui.assist.ReplyAssistantDialog(source = source, onDismiss = { selected.value = null })
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.25f))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { if (!state.promoting) finish() }
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .imePadding()
                        .padding(horizontal = 16.dp, vertical = 20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val shape = RoundedCornerShape(24.dp)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 560.dp)
                            .glass(shape = shape, level = 0.96f)
                            .border(1.dp, palette.glassBorder, shape)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { /* 消费内部点击，避免误触遮罩关闭 */ }
                            .padding(16.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(LumoIcons.Sparkles, contentDescription = null, tint = palette.gold, modifier = Modifier.size(18.dp))
                            Text(
                                stringResource(R.string.quick_overlay_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                state.modelLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 140.dp),
                            )
                        }
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            GlassChip(text = stringResource(R.string.chat_reply_action), selected = false, onClick = {
                                if (!state.promoting && !state.running) {
                                    if (state.query.isNotBlank()) selected.value = state.query
                                    else Toast.makeText(context, R.string.enter_message, Toast.LENGTH_SHORT).show()
                                }
                            })
                            GlassChip(text = stringResource(R.string.sp_note), selected = false, onClick = {
                                if (!state.promoting && !state.running) {
                                    if (state.query.isBlank()) {
                                        startActivity(mainIntent(IncomingShareBus.ACTION_NOTE))
                                        finish()
                                    } else {
                                        // Keep draft text inside this activity, out of intents and saved navigation arguments.
                                        note.resetDraft()
                                        note.text = state.query
                                        writing.value = true
                                    }
                                }
                            })
                            GlassChip(text = stringResource(R.string.quick_overlay_chat), selected = false, onClick = {
                                if (!state.promoting) {
                                    startActivity(mainIntent())
                                    finish()
                                }
                            })
                            GlassChip(text = stringResource(R.string.quick_overlay_voice), selected = false, onClick = {
                                if (!state.promoting) {
                                    startActivity(mainIntent(IncomingShareBus.ACTION_OPEN_VOICE))
                                    finish()
                                }
                            })
                            GlassChip(text = stringResource(R.string.quick_overlay_translate), selected = false, onClick = {
                                if (!state.promoting) {
                                    startActivity(mainIntent(IncomingShareBus.ACTION_OPEN_TRANSLATE))
                                    finish()
                                }
                            })
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = state.query,
                                onValueChange = vm::updateQuery,
                                placeholder = {
                                    Text(
                                        stringResource(R.string.quick_overlay_hint),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                keyboardActions = KeyboardActions(
                                    onSend = {
                                        if (state.query.isNotBlank() && !state.running && !state.promoting && state.promotedId == null) vm.send()
                                    },
                                ),
                                modifier = Modifier.weight(1f),
                            )
                            Button(
                                onClick = if (state.running) vm::stopReply else vm::send,
                                enabled = state.running || (state.query.isNotBlank() && !state.promoting && state.promotedId == null),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                            ) {
                                Text(stringResource(if (state.running) R.string.stop_generation else R.string.quick_overlay_send), maxLines = 1)
                            }
                        }
                        if (state.lastQuestion.isNotEmpty()) {
                            Text(
                                state.lastQuestion, style = MaterialTheme.typography.bodyMedium,
                                maxLines = 3, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (state.running || state.promoting) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Text(
                                    stringResource(if (state.promoting) R.string.quick_reply_saving else R.string.quick_reply_receiving),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                        (state.error?.takeIf { it.isNotBlank() } ?: state.errorRes?.let { stringResource(it) })?.let { err ->
                            Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        if (!state.running && !state.canPromote && !state.promoting && state.promotedId == null && state.lastQuestion.isNotBlank()) {
                            TextButton(onClick = vm::retryReply) { Text(stringResource(R.string.quick_reply_retry)) }
                        }
                        if (state.answer.isNotBlank()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 260.dp)
                                    .verticalScroll(rememberScrollState()),
                            ) {
                                MarkdownText(
                                    text = state.answer,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    streaming = state.running,
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextButton(
                                    onClick = {
                                        val cm = context.getSystemService(ClipboardManager::class.java)
                                        cm?.setPrimaryClip(ClipData.newPlainText("Lumo", state.answer))
                                        Toast.makeText(context, copiedLabel, Toast.LENGTH_SHORT).show()
                                    },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        stringResource(R.string.quick_overlay_copy),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                OutlinedButton(
                                    enabled = state.canPromote,
                                    onClick = vm::promoteToFullChat,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        stringResource(if (state.promoting) R.string.quick_reply_saving else R.string.quick_overlay_continue),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
