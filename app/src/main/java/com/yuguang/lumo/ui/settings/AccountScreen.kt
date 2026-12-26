package com.yuguang.lumo.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yuguang.lumo.R
import com.yuguang.lumo.data.remote.Membership
import com.yuguang.lumo.data.remote.StudyCard
import com.yuguang.lumo.ui.components.glass
import com.yuguang.lumo.ui.theme.LumoIcons
import java.text.DateFormat
import java.util.Date

@Composable
fun MemberEntry(onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(
            Brush.linearGradient(listOf(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.secondaryContainer)),
        ).clickable(onClick = onClick).padding(18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(LumoIcons.Translate, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.member_entry), style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer)
            Text(stringResource(R.string.member_sub), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Icon(LumoIcons.ChevronRight, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
    }
}

@Composable
fun AccountScreen(onBack: () -> Unit, vm: AccountViewModel = hiltViewModel()) {
    val gateway by vm.gateway.collectAsStateWithLifecycle()
    val local by vm.local.collectAsStateWithLifecycle(emptyList())
    var openError by remember { mutableStateOf(false) }
    val member = vm.member
    LifecycleResumeEffect(vm, member?.playId, member?.billingEnabled) {
        if (member != null && member.billingEnabled) {
            vm.play.connect(member.playId, vm::verify)
            vm.play.restore(false)
        }
        onPauseOrDispose { vm.stop() }
    }
    SettingPageScaffold(title = stringResource(R.string.member_title), onBack = onBack) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState())
                .navigationBarsPadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (vm.origin(gateway) == null || (gateway.enabled && !gateway.ready)) {
                Text(stringResource(R.string.member_offline))
            } else {
                Text(stringResource(R.string.member_origin, vm.origin(gateway).orEmpty().toUri().authority.orEmpty()),
                    style = MaterialTheme.typography.labelMedium)
                key(gateway.revision) {
                    if (!vm.hasLogin) {
                        if (vm.exempt) Text(
                            stringResource(R.string.member_device_access),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        SignIn(vm)
                    } else {
                        member?.let { MembershipPanel(it, vm) { openError = true } }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(enabled = !vm.busy, onClick = vm::reload) { Text(stringResource(R.string.member_refresh)) }
                            TextButton(enabled = !vm.busy && !vm.play.processing, onClick = vm::logout) { Text(stringResource(R.string.member_logout)) }
                        }
                        DeleteAccount(vm)
                    }
                }
            }
            vm.message?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.onSurface) }
            if (openError) Text(stringResource(R.string.member_open_error), color = MaterialTheme.colorScheme.error)
            key(gateway.revision, vm.member?.name) { StudyDeck(local, vm) }
        }
    }
}

@Composable
private fun SignIn(vm: AccountViewModel) {
    var create by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().glass().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(if (create) R.string.member_create else R.string.member_signin),
                style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(enabled = !vm.busy, onClick = { create = !create; password = "" }) {
                Text(stringResource(if (create) R.string.member_signin else R.string.member_create))
            }
        }
        OutlinedTextField(name, { name = it.take(32) }, Modifier.fillMaxWidth(), enabled = !vm.busy,
            singleLine = true, label = { Text(stringResource(R.string.member_user)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii))
        OutlinedTextField(password, { password = it.take(128) }, Modifier.fillMaxWidth(), enabled = !vm.busy,
            singleLine = true, label = { Text(stringResource(R.string.member_password)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            visualTransformation = PasswordVisualTransformation())
        Text(stringResource(R.string.member_hint), style = MaterialTheme.typography.bodySmall)
        Button(
            onClick = { vm.login(name, password, create); password = "" },
            modifier = Modifier.fillMaxWidth(),
            enabled = !vm.busy && name.matches(Regex("[a-z0-9][a-z0-9_]{3,31}")) && password.length >= 10,
        ) { Text(stringResource(if (create) R.string.member_signup else R.string.member_signin)) }
    }
}

@Composable
private fun MembershipPanel(member: Membership, vm: AccountViewModel, onOpenError: () -> Unit) {
    val date = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
    val context = LocalContext.current
    val activity = generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }
        .filterIsInstance<android.app.Activity>().firstOrNull()
    val play = vm.play
    Column(Modifier.fillMaxWidth().glass().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.member_nickname, member.name), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.member_plus), style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.primary)
        if (member.exempt) {
            Text(stringResource(R.string.member_owner))
        } else if (member.plus) {
            val until = date.format(Date(member.expires * 1000))
            Text(stringResource(if (member.state == "SUBSCRIPTION_STATE_CANCELED") R.string.member_ended
                else R.string.member_until, until))
        }
        if (member.state == "SUBSCRIPTION_STATE_ON_HOLD" || member.state == "SUBSCRIPTION_STATE_IN_GRACE_PERIOD") {
            Text(stringResource(R.string.member_grace))
        }
        Text(stringResource(R.string.member_plus_desc), style = MaterialTheme.typography.bodyMedium)
        if (member.exempt) return@Column
        if (member.billingEnabled) {
            if (!member.plus) play.price?.let { price ->
                Text(stringResource(R.string.member_price, price), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.member_terms), style = MaterialTheme.typography.bodySmall)
                Button(
                    onClick = { if (activity != null) play.buy(activity) },
                    enabled = activity != null && !vm.busy && !play.processing,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.member_buy)) }
            }
            play.message?.let { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium) }
            TextButton(onClick = { play.restore() }, enabled = !vm.busy && !play.processing) {
                Text(stringResource(R.string.member_restore))
            }
        } else {
            Text(stringResource(R.string.member_off), style = MaterialTheme.typography.bodyMedium)
        }
        TextButton(onClick = {
            val url = Uri.Builder().scheme("https").authority("play.google.com")
                .path("/store/account/subscriptions").appendQueryParameter("sku", PlaySubscriptions.PRODUCT)
                .appendQueryParameter("package", context.packageName).build()
            if (runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url)) }.isFailure) onOpenError()
        }) { Text(stringResource(R.string.member_manage)) }
    }
}

@Composable
private fun StudyDeck(local: List<StudyCard>, vm: AccountViewModel) {
    var online by remember { mutableStateOf(false) }
    var blind by remember { mutableStateOf(false) }
    val deck = if (online) vm.cloud else local
    var page by remember(online) { mutableIntStateOf(0) }
    val index = page.coerceIn(0, (deck.size - 1).coerceAtLeast(0))
    val card = deck.getOrNull(index)
    var reveal by remember(card, blind) { mutableStateOf(false) }
    var confirm by remember(card) { mutableStateOf(false) }
    val playing by vm.speaking.collectAsStateWithLifecycle()
    Text(stringResource(R.string.member_practice), style = MaterialTheme.typography.titleLarge)
    if (vm.hasLogin) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(!online, { vm.stop(); online = false }, { Text(stringResource(R.string.member_deck, local.size)) })
        FilterChip(online, { vm.stop(); online = true }, { Text(stringResource(R.string.member_cloud, vm.cloud.size)) })
    }
    if (card == null) {
        Text(stringResource(if (online) R.string.member_empty_cloud else R.string.member_empty), style = MaterialTheme.typography.bodyMedium)
        return
    }
    Column(
        Modifier.fillMaxWidth().glass().padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.member_progress, index + 1, deck.size), Modifier.weight(1f),
                style = MaterialTheme.typography.labelLarge)
            TextButton(onClick = { blind = !blind }) {
                Text(stringResource(if (blind) R.string.member_normal else R.string.member_blind))
            }
        }
        if (!blind || reveal) Text(card.source, style = MaterialTheme.typography.titleLarge)
        else Text(stringResource(R.string.member_blind_hint))
        if (reveal) Text(card.target, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilledTonalButton(onClick = { vm.speak(card) }) {
                Text(stringResource(if (playing == "study-card") R.string.member_stop else R.string.member_speak))
            }
            TextButton(onClick = { reveal = !reveal }) {
                Text(stringResource(if (reveal) R.string.member_hide else R.string.member_show))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(enabled = index > 0, onClick = { vm.stop(); page = index - 1 }) { Text(stringResource(R.string.member_previous)) }
            TextButton(enabled = index < deck.lastIndex, onClick = { vm.stop(); page = index + 1 }) { Text(stringResource(R.string.member_next)) }
        }
        if (online || vm.member?.plus == true) {
            OutlinedButton(onClick = { confirm = true }, enabled = !vm.busy, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if (online) R.string.member_delete else R.string.member_sync))
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(stringResource(if (online) R.string.member_delete else R.string.member_sync)) },
        text = { Text(stringResource(if (online) R.string.member_delete_info else R.string.member_sync_info)) },
        confirmButton = {
            TextButton(onClick = { confirm = false; if (online) vm.remove(card) else vm.save(card) }) {
                Text(stringResource(if (online) R.string.member_delete else R.string.member_sync))
            }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.member_cancel)) } },
    )
}



@Composable
private fun DeleteAccount(vm: AccountViewModel) {
    var open by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    fun dismiss() {
        open = false
        password = ""
    }
    TextButton(enabled = !vm.busy && !vm.play.processing, onClick = { open = true }) {
        Text(stringResource(R.string.member_remove), color = MaterialTheme.colorScheme.error)
    }
    if (open) AlertDialog(
        onDismissRequest = ::dismiss,
        title = { Text(stringResource(R.string.member_remove)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.member_remove_warning))
                OutlinedTextField(
                    password, { password = it.take(128) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation(),
                    label = { Text(stringResource(R.string.member_password)) },
                )
            }
        },
        confirmButton = {
            TextButton(enabled = password.length >= 10, onClick = {
                vm.deleteAccount(password)
                dismiss()
            }) { Text(stringResource(R.string.member_remove_confirm), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = {
            TextButton(onClick = ::dismiss) { Text(stringResource(R.string.member_cancel)) }
        },
    )
}
