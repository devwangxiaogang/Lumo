package com.yuguang.lumo.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yuguang.lumo.R
import com.yuguang.lumo.domain.model.GatewayConfig

@Composable
fun GatewaySettingsDialog(viewModel: SettingsViewModel, onDismiss: () -> Unit) {
    val saved by viewModel.gateway.collectAsStateWithLifecycle()
    GatewaySettingsForm(
        saved = saved,
        saving = viewModel.gatewaySaving,
        checking = viewModel.gatewayChecking,
        checkMessage = viewModel.gatewayCheckMessage,
        notice = viewModel.gatewayError,
        secretsEncrypted = viewModel.secretsEncrypted,
        onSave = viewModel::saveGateway,
        onCheck = viewModel::checkGateway,
        onClear = viewModel::clearDirectCredentials,
        onDismiss = onDismiss,
    )
}

@Composable
internal fun GatewaySettingsForm(
    saved: GatewayConfig,
    saving: Boolean,
    checking: Boolean,
    checkMessage: String?,
    notice: String?,
    secretsEncrypted: Boolean,
    onSave: (GatewayConfig) -> Unit,
    onCheck: () -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    // Do not use rememberSaveable for the secret token.
    var enabled by remember { mutableStateOf(saved.enabled) }
    var origin by remember { mutableStateOf(saved.origin) }
    var token by remember { mutableStateOf(saved.token) }
    var confirmingClear by remember { mutableStateOf(false) }
    val normalized = GatewayConfig.normalizedOrigin(origin)
    val tokenValid = GatewayConfig.validToken(token.trim())
    val valid = !enabled || (normalized != null && tokenValid)
    val dirty = enabled != saved.enabled || origin.trim() != saved.origin || token.trim() != saved.token
    val status = when {
        !saved.enabled -> R.string.gateway_mode_direct
        saved.ready -> R.string.gateway_mode_enabled
        else -> R.string.gateway_mode_incomplete
    }
    val statusColor = if (saved.enabled && !saved.ready) MaterialTheme.colorScheme.error
        else MaterialTheme.colorScheme.onSurface
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(stringResource(R.string.gateway_title)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    stringResource(R.string.gateway_saved_mode, stringResource(status)),
                    color = statusColor,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.testTag("gateway_saved_status"),
                )
                if (saved.enabled && saved.ready && !dirty) {
                    Text(
                        if (checking) stringResource(R.string.gateway_check_running)
                        else checkMessage ?: stringResource(R.string.gateway_check_unverified),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("gateway_check_status"),
                    )
                    TextButton(onClick = onCheck, enabled = !saving && !checking) {
                        Text(stringResource(R.string.gateway_recheck))
                    }
                }
                notice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (dirty) Text(
                    stringResource(R.string.gateway_unsaved),
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.gateway_enable), modifier = Modifier.weight(1f))
                    Switch(checked = enabled, onCheckedChange = { enabled = it }, enabled = !saving,
                        modifier = Modifier.testTag("gateway_enable"))
                }
                Text(stringResource(R.string.gateway_explainer), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = origin,
                    onValueChange = { origin = it },
                    enabled = !saving,
                    singleLine = true,
                    isError = enabled && normalized == null,
                    supportingText = { if (enabled && normalized == null) Text(stringResource(R.string.gateway_origin_invalid)) },
                    label = { Text(stringResource(R.string.gateway_origin)) },
                    placeholder = { Text("https://server.example:9443") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth().testTag("gateway_origin"),
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it.trim() },
                    enabled = !saving,
                    singleLine = true,
                    isError = enabled && !tokenValid,
                    supportingText = { if (enabled && !tokenValid) Text(stringResource(R.string.gateway_token_invalid)) },
                    label = { Text(stringResource(R.string.gateway_token)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth().testTag("gateway_token"),
                )
                Text(stringResource(R.string.gateway_setup_note), style = MaterialTheme.typography.bodySmall)
                if (!secretsEncrypted) {
                    Text(stringResource(R.string.secrets_memory_only), color = MaterialTheme.colorScheme.error)
                }
                if (saved.enabled && saved.ready && !dirty) {
                    TextButton(onClick = { confirmingClear = true }, enabled = !saving) {
                        Text(stringResource(R.string.gateway_clear_keys), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid && !saving,
                onClick = {
                    val nextOrigin = normalized.orEmpty()
                    val nextToken = token.trim().takeIf { tokenValid }.orEmpty()
                    val value = saved.copy(enabled = enabled, origin = nextOrigin, token = nextToken,
                        speechEnabled = saved.speechEnabled && enabled && nextOrigin == saved.origin && nextToken == saved.token)
                    origin = value.origin
                    token = value.token
                    onSave(value)
                },
                modifier = Modifier.testTag("gateway_save"),
            ) { Text(stringResource(if (saving) R.string.gateway_saving else R.string.gateway_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !saving) {
            Text(stringResource(if (dirty) android.R.string.cancel else R.string.gateway_close))
        } },
    )
    if (confirmingClear) {
        AlertDialog(
            onDismissRequest = { confirmingClear = false },
            title = { Text(stringResource(R.string.gateway_clear_keys)) },
            text = { Text(stringResource(R.string.gateway_clear_confirm)) },
            confirmButton = {
                TextButton(onClick = { confirmingClear = false; onClear() }) {
                    Text(stringResource(R.string.gateway_clear_keys), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmingClear = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}
