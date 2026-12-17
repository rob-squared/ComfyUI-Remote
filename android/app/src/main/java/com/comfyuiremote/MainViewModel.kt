package com.comfyuiremote

import android.app.Application
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.comfyuiremote.data.ImageUtils
import com.comfyuiremote.data.PreparedImage
import com.comfyuiremote.data.Prefs
import com.comfyuiremote.data.Server
import com.comfyuiremote.data.Workflow
import com.comfyuiremote.net.ComfyClient
import com.comfyuiremote.net.ComfyException
import com.comfyuiremote.net.HistoryResult
import com.comfyuiremote.net.OutputImage
import com.comfyuiremote.net.ProgressEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.WebSocket
import java.io.IOException
import java.util.UUID

enum class Phase { Editing, Running, Result }

class ResultImage(val fileName: String, val bytes: ByteArray, val bitmap: ImageBitmap)

/** Non-null while the add/edit server dialog is open. [isNew] is false when editing. */
data class ServerDraft(val id: String, val name: String, val url: String, val isNew: Boolean)

data class UiState(
    // Servers
    val servers: List<Server> = emptyList(),
    val selectedServerId: String? = null,
    val serverDraft: ServerDraft? = null,
    val serverStatus: Map<String, String> = emptyMap(),
    val testingServers: Set<String> = emptySet(),
    // Workflow
    val workflow: Workflow? = null,
    val workflowName: String? = null,
    val imageNodeId: String? = null,
    val promptNodeId: String? = null,
    val randomizeSeed: Boolean = true,
    // Inputs
    val image: PreparedImage? = null,
    val loadingImage: Boolean = false,
    val prompt: String = "",
    // Run
    val phase: Phase = Phase.Editing,
    val runServerName: String = "",
    val status: String = "",
    val progress: Float? = null,
    val results: List<ResultImage> = emptyList(),
    val error: String? = null,
    // UI
    val message: String? = null,
    val showSettings: Boolean = false,
) {
    val selectedServer: Server? get() = servers.firstOrNull { it.id == selectedServerId }
    val isConfigured: Boolean get() = selectedServer != null && workflow != null
    val needsImage: Boolean get() = imageNodeId != null
    val canSubmit: Boolean
        get() = isConfigured && phase != Phase.Running && !loadingImage && (!needsImage || image != null)
}

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = Prefs(app)

    var state by mutableStateOf(initialState())
        private set

    private var runJob: Job? = null
    private var runToken: Any? = null
    private var activePromptId: String? = null
    private var activeClient: ComfyClient? = null

    private inline fun update(f: UiState.() -> UiState) {
        state = state.f()
    }

    private fun initialState(): UiState {
        val wf = prefs.workflowJson?.let { runCatching { Workflow.parse(it) }.getOrNull() }
        val servers = prefs.servers
        val selected = prefs.selectedServerId?.takeIf { id -> servers.any { it.id == id } } ?: servers.firstOrNull()?.id
        return UiState(
            servers = servers,
            selectedServerId = selected,
            workflow = wf,
            workflowName = if (wf != null) prefs.workflowName else null,
            imageNodeId = wf?.let { resolveNode(it.imageNodes.map { n -> n.id }, prefs.imageNodeId, it.defaultImageNode()) },
            promptNodeId = wf?.let { resolveNode(it.textNodes.map { n -> n.id }, prefs.promptNodeId, it.defaultPromptNode()) },
            randomizeSeed = prefs.randomizeSeed,
            prompt = prefs.lastPrompt,
        )
    }

    private fun resolveNode(valid: List<String>, saved: String?, default: String?): String? = when {
        saved == "" -> null
        saved != null && saved in valid -> saved
        else -> default
    }

    // ---- Navigation / messages ---------------------------------------------

    fun openSettings() = update { copy(showSettings = true) }
    fun closeSettings() = update { copy(showSettings = false, serverDraft = null) }
    fun messageShown() = update { copy(message = null) }

    // ---- Servers -----------------------------------------------------------

    fun selectServer(id: String) {
        prefs.selectedServerId = id
        update { copy(selectedServerId = id, error = null) }
    }

    fun startAddServer() = update {
        copy(serverDraft = ServerDraft(UUID.randomUUID().toString(), "", "", isNew = true))
    }

    fun startEditServer(server: Server) = update {
        copy(serverDraft = ServerDraft(server.id, server.name, server.url, isNew = false))
    }

    fun cancelServerEdit() = update { copy(serverDraft = null) }

    fun saveServer(name: String, url: String) {
        val draft = state.serverDraft ?: return
        val trimmedUrl = url.trim()
        try {
            ComfyClient.normalize(trimmedUrl)
        } catch (e: ComfyException) {
            update { copy(message = e.message) }
            return
        }
        val server = Server(draft.id, name.trim(), trimmedUrl)
        val list = if (draft.isNew) state.servers + server
        else state.servers.map { if (it.id == server.id) server else it }
        prefs.servers = list
        val selected = state.selectedServerId?.takeIf { id -> list.any { it.id == id } } ?: server.id
        prefs.selectedServerId = selected
        update {
            copy(
                servers = list, selectedServerId = selected, serverDraft = null,
                serverStatus = serverStatus - server.id
            )
        }
    }

    fun deleteServer(id: String) {
        val list = state.servers.filterNot { it.id == id }
        prefs.servers = list
        val selected = state.selectedServerId?.takeIf { s -> list.any { it.id == s } } ?: list.firstOrNull()?.id
        prefs.selectedServerId = selected
        update { copy(servers = list, selectedServerId = selected, serverStatus = serverStatus - id) }
    }

    fun testServer(server: Server) {
        update { copy(testingServers = testingServers + server.id, serverStatus = serverStatus - server.id) }
        viewModelScope.launch {
            val result = try {
                "Connected — " + ComfyClient(server.url).systemInfo()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Failed — ${e.message ?: e.toString()}"
            }
            update {
                copy(testingServers = testingServers - server.id, serverStatus = serverStatus + (server.id to result))
            }
        }
    }

    // ---- Workflow settings -------------------------------------------------

    fun importWorkflow(uri: Uri) {
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                val (text, name) = withContext(Dispatchers.IO) {
                    val t = app.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: throw IOException("Couldn't read the file.")
                    t to (ImageUtils.displayName(app, uri) ?: "workflow.json")
                }
                val wf = Workflow.parse(text)
                prefs.workflowJson = text
                prefs.workflowName = name
                prefs.imageNodeId = null
                prefs.promptNodeId = null
                val promptNode = wf.defaultPromptNode()
                update {
                    copy(
                        workflow = wf,
                        workflowName = name,
                        imageNodeId = wf.defaultImageNode(),
                        promptNodeId = promptNode,
                        prompt = if (prompt.isBlank() && promptNode != null) wf.textOf(promptNode) else prompt,
                        message = "Imported $name",
                        error = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { copy(message = e.message ?: "Couldn't import that file.") }
            }
        }
    }

    fun setImageNode(id: String?) {
        prefs.imageNodeId = id ?: ""
        update { copy(imageNodeId = id) }
    }

    fun setPromptNode(id: String?) {
        prefs.promptNodeId = id ?: ""
        update { copy(promptNodeId = id) }
    }

    fun setRandomizeSeed(on: Boolean) {
        prefs.randomizeSeed = on
        update { copy(randomizeSeed = on) }
    }

    // ---- Inputs ------------------------------------------------------------

    fun onPromptChange(text: String) = update { copy(prompt = text) }

    fun onImagePicked(uri: Uri) {
        if (state.phase == Phase.Running) return
        update { copy(loadingImage = true, error = null) }
        viewModelScope.launch {
            try {
                val img = withContext(Dispatchers.Default) {
                    ImageUtils.prepare(getApplication(), uri, MAX_HEIGHT)
                }
                update { copy(image = img, loadingImage = false, phase = Phase.Editing, results = emptyList()) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { copy(loadingImage = false, error = "Couldn't open that picture: ${e.message}") }
            }
        }
    }

    // ---- Running -----------------------------------------------------------

    fun submit() {
        val s = state
        if (s.phase == Phase.Running) return
        val server = s.selectedServer ?: run { update { copy(error = "Add a server in Settings first.") }; return }
        val wf = s.workflow ?: run { update { copy(error = "Import a workflow in Settings first.") }; return }
        val image = s.image
        if (s.needsImage && image == null) {
            update { copy(error = "Choose a picture first.") }
            return
        }
        prefs.lastPrompt = s.prompt

        val token = Any()
        runToken = token
        update {
            copy(
                phase = Phase.Running,
                runServerName = server.displayName,
                status = if (s.needsImage) "Uploading picture…" else "Sending…",
                progress = null,
                error = null,
                results = emptyList(),
            )
        }

        runJob = viewModelScope.launch {
            var socket: WebSocket? = null
            try {
                val client = ComfyClient(server.url)
                activeClient = client
                val clientId = UUID.randomUUID().toString()

                val imageValue = if (s.needsImage && image != null) {
                    client.uploadImage(image.bytes, image.fileName, image.mime).loadImageValue
                } else null

                val graph = wf.build(s.imageNodeId, imageValue, s.promptNodeId, s.prompt, s.randomizeSeed)

                socket = client.openProgressSocket(clientId) { ev ->
                    viewModelScope.launch { onProgress(token, ev) }
                }

                update { copy(status = "Queuing…") }
                val promptId = client.queuePrompt(graph, clientId)
                activePromptId = promptId
                update { copy(status = "Waiting in queue…") }

                val outputs = waitForResult(client, promptId)
                if (outputs.isEmpty()) {
                    throw ComfyException(
                        "The workflow finished but produced no images. Make sure it ends in a Save Image or Preview Image node."
                    )
                }

                update { copy(status = "Downloading result…", progress = null) }
                val results = outputs.map { out ->
                    val bytes = client.fetchImage(out)
                    val bmp = withContext(Dispatchers.Default) {
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    } ?: throw ComfyException("Couldn't decode ${out.filename}.")
                    ResultImage(out.filename, bytes, bmp.asImageBitmap())
                }
                update { copy(phase = Phase.Result, results = results, status = "", progress = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { copy(phase = Phase.Editing, status = "", progress = null, error = e.message ?: e.toString()) }
            } finally {
                socket?.close(1000, null)
                if (runToken === token) {
                    activePromptId = null
                    activeClient = null
                    runToken = null
                }
            }
        }
    }

    private suspend fun waitForResult(client: ComfyClient, promptId: String): List<OutputImage> {
        val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS
        var failures = 0
        while (true) {
            delay(1000)
            val h = try {
                client.history(promptId).also { failures = 0 }
            } catch (e: ComfyException) {
                // Ride out brief Wi-Fi drops while the server keeps working.
                if (++failures >= 10) throw e
                null
            }
            when (h) {
                is HistoryResult.Done -> return h.images
                is HistoryResult.Failed -> throw ComfyException(h.message)
                HistoryResult.Pending, null -> Unit
            }
            if (SystemClock.elapsedRealtime() > deadline) {
                throw ComfyException("Timed out after ${TIMEOUT_MS / 60000} minutes waiting for ComfyUI.")
            }
        }
    }

    private fun onProgress(token: Any, ev: ProgressEvent) {
        if (runToken !== token || state.phase != Phase.Running || ev.promptId != activePromptId) return
        when (ev) {
            is ProgressEvent.Progress ->
                update { copy(progress = if (ev.max > 0) ev.value.toFloat() / ev.max else null) }

            is ProgressEvent.Executing -> {
                val node = ev.nodeId ?: return
                val title = state.workflow?.title(node) ?: "node $node"
                update { copy(status = "Running $title…", progress = null) }
            }
        }
    }

    fun cancel() {
        val client = activeClient
        val pid = activePromptId
        runJob?.cancel()
        runJob = null
        runToken = null
        activePromptId = null
        activeClient = null
        update { copy(phase = Phase.Editing, status = "", progress = null, message = "Cancelled") }
        if (client != null && pid != null) {
            viewModelScope.launch { runCatching { client.cancel(pid) } }
        }
    }

    /** Back to the edit screen with the same picture and prompt. */
    fun redo() = update { copy(phase = Phase.Editing, results = emptyList(), error = null) }

    fun save(result: ResultImage) {
        viewModelScope.launch {
            val msg = try {
                withContext(Dispatchers.IO) {
                    ImageUtils.saveToGallery(getApplication(), result.bytes, result.fileName)
                }
                "Saved to Pictures/ComfyUI Remote"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Couldn't save: ${e.message}"
            }
            update { copy(message = msg) }
        }
    }

    companion object {
        const val MAX_HEIGHT = 1000
        private const val TIMEOUT_MS = 30 * 60 * 1000L
    }
}
