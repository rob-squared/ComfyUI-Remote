@file:OptIn(ExperimentalMaterial3Api::class)

package com.comfyuiremote.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.comfyuiremote.MainViewModel
import com.comfyuiremote.Phase
import com.comfyuiremote.UiState

@Composable
fun MainScreen(vm: MainViewModel, snackbar: SnackbarHostState) {
    val s = vm.state
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) vm.onImagePicked(uri)
    }
    val pick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }

    BackHandler(enabled = s.phase == Phase.Result) { vm.redo() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("ComfyUI Remote") },
                actions = {
                    IconButton(onClick = vm::openSettings, enabled = s.phase != Phase.Running) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings")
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
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (s.phase) {
                Phase.Editing -> EditContent(s, vm, pick)
                Phase.Running -> RunningContent(s, vm)
                Phase.Result -> ResultContent(s, vm)
            }
        }
    }
}

@Composable
private fun EditContent(s: UiState, vm: MainViewModel, pick: () -> Unit) {
    if (s.servers.isEmpty() || s.workflow == null) {
        SetupCard(
            text = when {
                s.servers.isEmpty() && s.workflow == null -> "Add your ComfyUI server and import a workflow to get started."
                s.servers.isEmpty() -> "Add your ComfyUI server to get started."
                else -> "Import a workflow (API format) to get started."
            },
            onOpen = vm::openSettings,
        )
    }

    if (s.servers.isNotEmpty()) {
        Dropdown(
            label = "Server",
            options = s.servers.map { DropdownOption(it.id, it.displayName) },
            selectedId = s.selectedServerId,
            onSelect = { id -> if (id != null) vm.selectServer(id) },
        )
    }

    if (s.workflow == null || s.needsImage) {
        ImagePicker(s, pick)
    }

    OutlinedTextField(
        value = s.prompt,
        onValueChange = vm::onPromptChange,
        label = { Text("Prompt") },
        enabled = s.workflow == null || s.promptNodeId != null,
        minLines = 3,
        modifier = Modifier.fillMaxWidth(),
        supportingText = {
            val wf = s.workflow
            if (wf != null) {
                val node = s.promptNodeId?.let { id -> wf.nodes.firstOrNull { it.id == id }?.label }
                Text(
                    if (node != null) "Goes into $node · change in Settings"
                    else "Prompt isn't sent — choose a prompt node in Settings"
                )
            }
        },
    )

    s.error?.let { ErrorCard(it) }

    Button(
        onClick = vm::submit,
        enabled = s.canSubmit,
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp),
    ) {
        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text("Submit")
    }
}

@Composable
private fun ImagePicker(s: UiState, pick: () -> Unit) {
    val img = s.image
    OutlinedCard(onClick = pick, modifier = Modifier.fillMaxWidth()) {
        if (img == null) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(220.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (s.loadingImage) {
                    CircularProgressIndicator()
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(40.dp))
                        Spacer(Modifier.height(8.dp))
                        Text("Tap to choose a picture")
                    }
                }
            }
        } else {
            Column {
                Box(contentAlignment = Alignment.Center) {
                    Image(
                        bitmap = img.preview,
                        contentDescription = "Selected picture",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp),
                    )
                    if (s.loadingImage) CircularProgressIndicator()
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "${img.width} × ${img.height}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "Tap to change",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun RunningContent(s: UiState, vm: MainViewModel) {
    s.image?.let {
        Image(
            bitmap = it.preview,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 300.dp)
                .alpha(0.5f),
        )
    }
    Text(s.status.ifBlank { "Working…" }, style = MaterialTheme.typography.titleMedium)
    Text(
        "on ${s.runServerName}",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    val p = s.progress
    if (p != null) {
        LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
    } else {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
    OutlinedButton(onClick = vm::cancel, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Filled.Close, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text("Cancel")
    }
}

@Composable
private fun ResultContent(s: UiState, vm: MainViewModel) {
    s.results.forEach { r ->
        Card(modifier = Modifier.fillMaxWidth()) {
            Column {
                Image(
                    bitmap = r.bitmap,
                    contentDescription = "Result",
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "${r.fileName} · ${r.bitmap.width} × ${r.bitmap.height}",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { vm.save(r) }) { Text("Save") }
                }
            }
        }
    }

    if (s.prompt.isNotBlank()) {
        Text(
            "Prompt: ${s.prompt}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    s.servers.takeIf { it.size > 1 }?.let { servers ->
        Dropdown(
            label = "Server",
            options = servers.map { DropdownOption(it.id, it.displayName) },
            selectedId = s.selectedServerId,
            onSelect = { id -> if (id != null) vm.selectServer(id) },
        )
    }

    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClick = vm::redo, modifier = Modifier.weight(1f)) {
            Icon(Icons.Filled.Edit, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Redo")
        }
        Button(onClick = vm::submit, enabled = s.canSubmit, modifier = Modifier.weight(1f)) {
            Icon(Icons.Filled.Refresh, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Run again")
        }
    }
}

@Composable
private fun SetupCard(text: String, onOpen: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(text)
            Button(onClick = onOpen) { Text("Open settings") }
        }
    }
}

@Composable
private fun ErrorCard(text: String) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(
                Icons.Filled.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
            )
            Text(text, color = MaterialTheme.colorScheme.onErrorContainer)
        }
    }
}
