@file:OptIn(ExperimentalMaterial3Api::class)

package com.comfyuiremote.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.comfyuiremote.MainViewModel
import com.comfyuiremote.ServerDraft
import com.comfyuiremote.UiState
import com.comfyuiremote.data.Server

@Composable
fun SettingsScreen(vm: MainViewModel, snackbar: SnackbarHostState) {
    val s = vm.state
    BackHandler { vm.closeSettings() }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importWorkflow(uri)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = vm::closeSettings) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionTitle("Servers")
            if (s.servers.isEmpty()) {
                Text("No servers yet.", style = MaterialTheme.typography.bodyMedium)
            }
            s.servers.forEach { server -> ServerCard(server, s, vm) }
            OutlinedButton(onClick = vm::startAddServer) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Add server")
            }
            Hint("Start ComfyUI with --listen so other devices on your network can reach it. The address is usually your PC's IP and port 8188, e.g. 192.168.1.50:8188.")

            HorizontalDivider()

            SectionTitle("Workflow")
            Text(s.workflowName ?: "No workflow imported", style = MaterialTheme.typography.bodyLarge)
            Button(onClick = { importer.launch(arrayOf("*/*")) }) {
                Text(if (s.workflow == null) "Import workflow" else "Replace workflow")
            }
            Hint("In ComfyUI, open your workflow and choose Workflow → Export (API). Import that .json file here. The same workflow is used for every server.")

            s.workflow?.let { wf ->
                Dropdown(
                    label = "Picture goes into",
                    options = listOf(DropdownOption(null, "No picture (text-to-image)")) +
                        wf.imageNodes.map { DropdownOption(it.id, it.label) },
                    selectedId = s.imageNodeId,
                    onSelect = vm::setImageNode,
                )
                Dropdown(
                    label = "Prompt goes into",
                    options = listOf(DropdownOption(null, "Don't change the prompt")) +
                        wf.textNodes.map { DropdownOption(it.id, it.label) },
                    selectedId = s.promptNodeId,
                    onSelect = vm::setPromptNode,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Random seed each run")
                        Hint("Gives every seed in the workflow a new random value.")
                    }
                    Switch(checked = s.randomizeSeed, onCheckedChange = vm::setRandomizeSeed)
                }
            }

            HorizontalDivider()
            Hint("Pictures are resized to at most ${MainViewModel.MAX_HEIGHT} px tall before upload.")
        }
    }

    s.serverDraft?.let { draft -> ServerDialog(draft, vm) }
}

@Composable
private fun ServerCard(server: Server, s: UiState, vm: MainViewModel) {
    val selected = server.id == s.selectedServerId
    val testing = server.id in s.testingServers
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, top = 12.dp, end = 4.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            server.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (selected) {
                            Spacer(Modifier.width(6.dp))
                            Icon(
                                Icons.Filled.CheckCircle,
                                contentDescription = "Selected",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    if (server.name.isNotBlank()) {
                        Text(
                            server.url,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(onClick = { vm.startEditServer(server) }) {
                    Icon(Icons.Filled.Edit, contentDescription = "Edit ${server.displayName}")
                }
                IconButton(onClick = { vm.deleteServer(server.id) }) {
                    Icon(Icons.Filled.Delete, contentDescription = "Delete ${server.displayName}")
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { vm.testServer(server) }, enabled = !testing) { Text("Test connection") }
                if (!selected) {
                    TextButton(onClick = { vm.selectServer(server.id) }) { Text("Use this server") }
                }
                if (testing) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            }
            s.serverStatus[server.id]?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun ServerDialog(draft: ServerDraft, vm: MainViewModel) {
    var name by remember(draft.id) { mutableStateOf(draft.name) }
    var url by remember(draft.id) { mutableStateOf(draft.url) }
    AlertDialog(
        onDismissRequest = vm::cancelServerEdit,
        title = { Text(if (draft.isNew) "Add server" else "Edit server") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name (optional)") },
                    placeholder = { Text("Desktop PC") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Address") },
                    placeholder = { Text("192.168.1.50:8188") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { vm.saveServer(name, url) }, enabled = url.isNotBlank()) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = vm::cancelServerEdit) { Text("Cancel") }
        },
    )
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleLarge)
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
