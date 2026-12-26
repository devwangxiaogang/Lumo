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
    // Do not use rememberSaveable for the secret token.
    var enabled by remember { mutableStateOf(saved.enabled) }
    var origin by remember { mutableStateOf(saved.origin) }
    var token by remember { mutableStateOf(saved.token) }
    var confirmingClear by remember { mutableStateOf(false) }
    val normalized = GatewayConfig.normalizedOrigin(origin)
    val valid = !enabled || (normalized != null && GatewayConfig.validToken(token))
    AlertDialog(
        onDismissRequest = { if (!viewModel.gatewaySaving) onDismiss() },
        title = { Text(stringResource(R.string.gateway_title)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.gateway_enable), modifier = Modifier.weight(1f))
                    Switch(checked = enabled, onCheckedChange = { enabled = it }, enabled = !viewModel.gatewaySaving)
                }
                Text(stringResource(R.string.gateway_explainer), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = origin,
                    onValueChange = { origin = it },
                    enabled = enabled && !viewModel.gatewaySaving,
                    singleLine = true,
                    isError = enabled && origin.isNotBlank() && normalized == null,
                    label = { Text(stringResource(R.string.gateway_origin)) },
                    placeholder = { Text("https://ai.example.com") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it.trim() },
                    enabled = enabled && !viewModel.gatewaySaving,
                    singleLine = true,
                    isError = enabled && token.isNotBlank() && !GatewayConfig.validToken(token),
                    label = { Text(stringResource(R.string.gateway_token)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(stringResource(R.string.gateway_setup_note), style = MaterialTheme.typography.bodySmall)
                if (!viewModel.secretsEncrypted) {
                    Text(stringResource(R.string.secrets_memory_only), color = MaterialTheme.colorScheme.error)
                }
                if (saved.enabled && saved.ready && enabled) {
                    TextButton(onClick = { confirmingClear = true }, enabled = !viewModel.gatewaySaving) {
                        Text(stringResource(R.string.gateway_clear_keys), color = MaterialTheme.colorScheme.error)
                    }
                }
                viewModel.gatewayError?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid && !viewModel.gatewaySaving,
                onClick = {
                    viewModel.saveGateway(GatewayConfig(enabled, normalized.orEmpty(), token), onDismiss)
                },
            ) { Text(stringResource(R.string.gateway_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !viewModel.gatewaySaving) {
            Text(stringResource(android.R.string.cancel))
        } },
    )
    if (confirmingClear) {
        AlertDialog(
            onDismissRequest = { confirmingClear = false },
            title = { Text(stringResource(R.string.gateway_clear_keys)) },
            text = { Text(stringResource(R.string.gateway_clear_confirm)) },
            confirmButton = {
                TextButton(onClick = { confirmingClear = false; viewModel.clearDirectCredentials() }) {
                    Text(stringResource(R.string.gateway_clear_keys), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmingClear = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}
