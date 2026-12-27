package com.yuguang.lumo.ui.assist

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yuguang.lumo.R
import com.yuguang.lumo.ui.theme.LumoIcons
import java.util.UUID

private const val TICKET = "phrase.ticket"

/**
 * Keep the phrase out of intents, saved instance state and logs. A recreated activity after
 * process death has no matching ticket, so it stays covered until the owner explicitly exits.
 */
private object PresentationSlot {
    var current by mutableStateOf<Pair<String, String>?>(null)
}

fun showPrivatePhrase(context: Context, text: String) {
    if (text.isBlank()) return
    val id = UUID.randomUUID().toString()
    PresentationSlot.current = id to text
    try {
        context.startActivity(Intent(context, PrivatePhraseActivity::class.java).putExtra(TICKET, id))
    } catch (error: Exception) {
        PresentationSlot.current = null
        throw error
    }
}

/** Only this separate, non-exported, opaque window is handed to the person across the table. */
class PrivatePhraseActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val id = intent.getStringExtra(TICKET)
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                val text = PresentationSlot.current?.takeIf { it.first == id }?.second
                Surface(Modifier.fillMaxSize()) {
                    var flipped by rememberSaveable { mutableStateOf(false) }
                    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { finish() }, modifier = Modifier.testTag("phraseExit")) {
                                Icon(LumoIcons.Close, stringResource(R.string.assist_back))
                            }
                            Spacer(Modifier.weight(1f))
                            if (text != null) {
                                TextButton(
                                    onClick = { flipped = !flipped },
                                    modifier = Modifier.testTag("phraseFlip").semantics { selected = flipped },
                                ) { Text(stringResource(R.string.assist_rotate)) }
                            }
                        }
                        Box(
                            Modifier.weight(1f).fillMaxWidth().rotate(if (flipped) 180f else 0f)
                                .verticalScroll(rememberScrollState()),
                            contentAlignment = Alignment.Center,
                        ) {
                            val short = (text?.length ?: 0) < 160
                            Text(text ?: stringResource(R.string.assist_empty_phrase), Modifier.testTag("phraseText"),
                                fontSize = if (short) 31.sp else 24.sp, lineHeight = if (short) 44.sp else 36.sp,
                                fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        if (isFinishing && PresentationSlot.current?.first == intent.getStringExtra(TICKET)) {
            PresentationSlot.current = null
        }
        super.onDestroy()
    }
}
