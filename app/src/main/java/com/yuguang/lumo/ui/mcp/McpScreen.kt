package com.yuguang.lumo.ui.mcp

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yuguang.lumo.R
import com.yuguang.lumo.domain.mcp.McpServer
import com.yuguang.lumo.ui.components.GlassCard
import com.yuguang.lumo.ui.components.GlassTopBar
import com.yuguang.lumo.ui.components.glass
import com.yuguang.lumo.ui.theme.LocalLumoPalette
import com.yuguang.lumo.ui.theme.LumoIcons

@Composable
fun McpScreen(
    onBack: () -> Unit,
    viewModel: McpViewModel = hiltViewModel(),
) {
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val syncingIds by viewModel.syncingIds.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var editing by remember { mutableStateOf<McpServer?>(null) }
    var showEditor by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.messages.collect { snackbar.showSnackbar(it) }
    }

    Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            GlassTopBar(
                title = stringResource(R.string.mcp_title),
                onBack = onBack,
                actions = {
                    TextButton(onClick = {
                        editing = null
                        showEditor = true
                    }) {
                        Text(stringResource(R.string.mcp_add), maxLines = 1)
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .navigationBarsPadding()
                .imePadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    level = 0.92f,
                    contentPadding = PaddingValues(14.dp),
                ) {
                    Text(
                        stringResource(R.string.mcp_subtitle),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.mcp_security_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (servers.isEmpty()) {
                item {
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        level = 0.9f,
                        contentPadding = PaddingValues(18.dp),
                    ) {
                        Text(
                            stringResource(R.string.mcp_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                items(servers, key = { it.id }) { server ->
                    McpServerCard(
                        server = server,
                        syncing = server.id in syncingIds,
                        onToggle = { viewModel.setEnabled(server.id, it) },
                        onRefresh = { viewModel.refreshTools(server.id) },
                        onEdit = {
                            editing = server
                            showEditor = true
                        },
                        onDelete = { viewModel.delete(server.id) },
                    )
                }
            }
        }
    }

    if (showEditor) {
        val current = editing
        var name by remember(current) { mutableStateOf(current?.name.orEmpty()) }
        var endpoint by remember(current) { mutableStateOf(current?.endpoint.orEmpty()) }
        var auth by remember(current) { mutableStateOf(current?.authHeader.orEmpty()) }
        AlertDialog(
            onDismissRequest = { showEditor = false },
            title = { Text(stringResource(if (current == null) R.string.mcp_add else R.string.mcp_edit)) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text(stringResource(R.string.mcp_field_name)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = endpoint,
                        onValueChange = { endpoint = it },
                        label = { Text(stringResource(R.string.mcp_field_endpoint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = auth,
                        onValueChange = { auth = it },
                        label = { Text(stringResource(R.string.mcp_field_auth)) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.saveServer(current?.id, name, endpoint, auth)
                        showEditor = false
                    },
                    enabled = endpoint.isNotBlank(),
                ) {
                    Text(stringResource(R.string.mcp_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showEditor = false }) {
                    Text(stringResource(R.string.mcp_cancel))
                }
            },
        )
    }
}

@Composable
private fun McpServerCard(
    server: McpServer,
    syncing: Boolean,
    onToggle: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(18.dp)
    val compactPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(shape = shape, level = 0.92f)
            .border(1.dp, LocalLumoPalette.current.glassBorder, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(LumoIcons.Mcp, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
            Column(modifier = Modifier.weight(1f)) {
                Text(server.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(server.endpoint, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Switch(checked = server.enabled, onCheckedChange = onToggle)
        }
        if (server.lastError.isNotBlank()) {
            Text(server.lastError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = server.tools.isNotEmpty()) { expanded = !expanded }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                stringResource(R.string.mcp_tools_count, server.tools.size),
                style = MaterialTheme.typography.labelMedium,
                color = LocalLumoPalette.current.gold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (server.tools.isNotEmpty()) {
                Icon(
                    imageVector = LumoIcons.ChevronDown,
                    contentDescription = null,
                    tint = LocalLumoPalette.current.gold,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
        ) {
            if (syncing) {
                CircularProgressIndicator(
                    modifier = Modifier.padding(horizontal = 8.dp).size(16.dp),
                    strokeWidth = 2.dp,
                )
            } else {
                TextButton(onClick = onRefresh, contentPadding = compactPadding) {
                    Text(stringResource(R.string.mcp_refresh), maxLines = 1)
                }
            }
            TextButton(onClick = onEdit, contentPadding = compactPadding) {
                Text(stringResource(R.string.mcp_edit), maxLines = 1)
            }
            TextButton(onClick = onDelete, contentPadding = compactPadding) {
                Text(stringResource(R.string.mcp_delete), color = MaterialTheme.colorScheme.error, maxLines = 1)
            }
        }
        AnimatedVisibility(visible = expanded && server.tools.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                server.tools.forEach { tool ->
                    Text(
                        "• ${tool.name}: ${tool.description.ifBlank { "—" }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
