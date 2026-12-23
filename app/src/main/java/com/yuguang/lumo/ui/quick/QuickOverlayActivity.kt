package com.yuguang.lumo.ui.quick

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yuguang.lumo.MainActivity
import com.yuguang.lumo.R
import com.yuguang.lumo.data.IncomingShareBus
import com.yuguang.lumo.ui.components.GlassChip
import com.yuguang.lumo.ui.components.glass
import com.yuguang.lumo.ui.prefs.ThemeMode
import com.yuguang.lumo.ui.prefs.UiPreferences
import com.yuguang.lumo.ui.theme.AiTheme
import com.yuguang.lumo.ui.theme.LocalLumoPalette
import com.yuguang.lumo.ui.theme.LumoIcons
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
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
                val palette = LocalLumoPalette.current
                val context = LocalContext.current
                val scope = rememberCoroutineScope()
                val copiedLabel = stringResource(R.string.quick_overlay_copied)

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.25f))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { finish() }
                        .imePadding()
                        .padding(horizontal = 16.dp, vertical = 28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val shape = RoundedCornerShape(24.dp)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .glass(shape = shape, level = 0.96f)
                            .border(1.dp, palette.glassBorder, shape)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { /* 消费内部点击，避免误触遮罩关闭 */ }
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(LumoIcons.Sparkles, contentDescription = null, tint = palette.gold, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(8.dp))
                            Text(
                                stringResource(R.string.quick_overlay_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                state.modelLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GlassChip(text = stringResource(R.string.quick_overlay_chat), selected = false, onClick = {
                                startActivity(Intent(this@QuickOverlayActivity, MainActivity::class.java))
                                finish()
                            })
                            GlassChip(text = stringResource(R.string.quick_overlay_voice), selected = false, onClick = {
                                startActivity(
                                    Intent(this@QuickOverlayActivity, MainActivity::class.java)
                                        .setAction(IncomingShareBus.ACTION_OPEN_VOICE),
                                )
                                finish()
                            })
                            GlassChip(text = stringResource(R.string.quick_overlay_translate), selected = false, onClick = {
                                startActivity(
                                    Intent(this@QuickOverlayActivity, MainActivity::class.java)
                                        .setAction(IncomingShareBus.ACTION_OPEN_TRANSLATE),
                                )
                                finish()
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
                                placeholder = { Text(stringResource(R.string.quick_overlay_hint)) },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            Button(onClick = vm::send, enabled = state.query.isNotBlank() && !state.running) {
                                Text(stringResource(R.string.quick_overlay_send))
                            }
                        }
                        if (state.running && state.answer.isEmpty()) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        }
                        state.error?.let { err ->
                            Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        if (state.answer.isNotBlank()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 260.dp)
                                    .verticalScroll(rememberScrollState()),
                            ) {
                                Text(
                                    state.answer,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                TextButton(onClick = {
                                    val cm = context.getSystemService(ClipboardManager::class.java)
                                    cm?.setPrimaryClip(ClipData.newPlainText("Lumo", state.answer))
                                    Toast.makeText(context, copiedLabel, Toast.LENGTH_SHORT).show()
                                }) {
                                    Text(stringResource(R.string.quick_overlay_copy))
                                }
                                OutlinedButton(onClick = {
                                    scope.launch {
                                        val convId = vm.promoteToFullChat()
                                        startActivity(
                                            Intent(this@QuickOverlayActivity, MainActivity::class.java)
                                                .setAction(IncomingShareBus.ACTION_OPEN_CHAT)
                                                .putExtra(IncomingShareBus.EXTRA_CONVERSATION_ID, convId),
                                        )
                                        finish()
                                    }
                                }) {
                                    Text(stringResource(R.string.quick_overlay_continue))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
