package com.comfyuiremote.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.comfyuiremote.MainViewModel
import kotlinx.coroutines.launch

@Composable
fun App(vm: MainViewModel) {
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val message = vm.state.message

    LaunchedEffect(message) {
        if (message != null) {
            scope.launch {
                snackbar.currentSnackbarData?.dismiss()
                snackbar.showSnackbar(message, withDismissAction = true, duration = SnackbarDuration.Short)
            }
            vm.messageShown()
        }
    }

    if (vm.state.showSettings) SettingsScreen(vm, snackbar) else MainScreen(vm, snackbar)
}

data class DropdownOption(val id: String?, val label: String)

/** A full-width button that opens a menu of options. */
@Composable
fun Dropdown(
    label: String,
    options: List<DropdownOption>,
    selectedId: String?,
    onSelect: (String?) -> Unit,
    enabled: Boolean = true,
    placeholder: String = "Choose…",
) {
    var open by remember { mutableStateOf(false) }
    val current = options.firstOrNull { it.id == selectedId }?.label ?: placeholder
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Box {
            OutlinedButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                Text(current, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach { opt ->
                    DropdownMenuItem(
                        text = { Text(opt.label) },
                        onClick = {
                            open = false
                            onSelect(opt.id)
                        },
                    )
                }
            }
        }
    }
}
