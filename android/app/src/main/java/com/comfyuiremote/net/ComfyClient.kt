package com.comfyuiremote.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ComfyException(message: String) : Exception(message)

data class UploadedImage(val name: String, val subfolder: String, val type: String) {
    /** The value a LoadImage node expects for its "image" input. */
    val loadImageValue: String get() = if (subfolder.isBlank()) name else "$subfolder/$name"
}

data class OutputImage(val filename: String, val subfolder: String, val type: String)

sealed interface HistoryResult {
    data object Pending : HistoryResult
    data class Done(val images: List<OutputImage>) : HistoryResult
    data class Failed(val message: String) : HistoryResult
}

sealed interface ProgressEvent {
    val promptId: String

    data class Progress(override val promptId: String, val value: Int, val max: Int) : ProgressEvent
    data class Executing(override val promptId: String, val nodeId: String?) : ProgressEvent
}

/** Minimal client for the ComfyUI HTTP + WebSocket API. */
class ComfyClient(serverAddress: String) {

    val base: HttpUrl = normalize(serverAddress)

    companion object {
        private val http: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .build()

        private val wsHttp: OkHttpClient = http.newBuilder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()

        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

        fun normalize(input: String): HttpUrl {
            var s = input.trim().trimEnd('/')
            if (s.isEmpty()) throw ComfyException("This server has no address set.")
            if (!s.startsWith("http://", true) && !s.startsWith("https://", true)) s = "http://$s"
            return s.toHttpUrlOrNull() ?: throw ComfyException("\"$input\" isn't a valid server address.")
        }
    }

    private fun url(path: String): HttpUrl.Builder = base.newBuilder().addPathSegments(path)

    // ---- Public API --------------------------------------------------------

    /** Returns a short description of the server, e.g. "ComfyUI 0.3.75 · NVIDIA GeForce RTX 4070 Ti SUPER". */
    suspend fun systemInfo(): String {
        val o = JSONObject(sendText(Request.Builder().url(url("system_stats").build()).get().build()))
        val version = o.optJSONObject("system")?.optString("comfyui_version").orEmpty()
        val device = o.optJSONArray("devices")?.optJSONObject(0)?.optString("name").orEmpty()
            .substringBefore(" : ")
            .replace(Regex("^cuda:\\d+\\s+"), "")
        return listOf(
            if (version.isNotBlank()) "ComfyUI $version" else "ComfyUI",
            device
        ).filter { it.isNotBlank() }.joinToString(" · ")
    }

    suspend fun uploadImage(bytes: ByteArray, fileName: String, mime: String): UploadedImage {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("image", fileName, bytes.toRequestBody(mime.toMediaType()))
            .addFormDataPart("overwrite", "true")
            .addFormDataPart("type", "input")
            .build()
        val o = JSONObject(sendText(Request.Builder().url(url("upload/image").build()).post(body).build()))
        return UploadedImage(o.getString("name"), o.optString("subfolder"), o.optString("type", "input"))
    }

    /** Queues a workflow (API format) and returns its prompt id. */
    suspend fun queuePrompt(workflow: JSONObject, clientId: String): String {
        val payload = JSONObject().put("prompt", workflow).put("client_id", clientId)
        val o = JSONObject(sendText(postJson("prompt", payload)))
        return o.optString("prompt_id").ifBlank {
            throw ComfyException("ComfyUI didn't accept the workflow: ${o.toString().take(300)}")
        }
    }

    suspend fun history(promptId: String): HistoryResult {
        val text = sendText(Request.Builder().url(url("history/$promptId").build()).get().build())
        return parseHistory(JSONObject(text), promptId)
    }

    suspend fun fetchImage(image: OutputImage): ByteArray {
        val u = url("view")
            .addQueryParameter("filename", image.filename)
            .addQueryParameter("subfolder", image.subfolder)
            .addQueryParameter("type", image.type)
            .build()
        return sendBytes(Request.Builder().url(u).get().build())
    }

    /** Removes the prompt from the queue if it's waiting, or interrupts it if it's running. */
    suspend fun cancel(promptId: String) {
        runCatching {
            sendText(postJson("queue", JSONObject().put("delete", JSONArray().put(promptId))))
        }
        sendText(postJson("interrupt", JSONObject().put("prompt_id", promptId)))
    }

    /** Opens the progress WebSocket. Events arrive on an OkHttp background thread. */
    fun openProgressSocket(clientId: String, onEvent: (ProgressEvent) -> Unit): WebSocket {
        val req = Request.Builder().url(url("ws").addQueryParameter("clientId", clientId).build()).build()
        return wsHttp.newWebSocket(req, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching {
                    val o = JSONObject(text)
                    val d = o.optJSONObject("data") ?: return
                    val pid = d.optString("prompt_id")
                    when (o.optString("type")) {
                        "progress" -> onEvent(ProgressEvent.Progress(pid, d.optInt("value"), d.optInt("max")))
                        "executing" -> {
                            val node = d.opt("node")
                            onEvent(
                                ProgressEvent.Executing(
                                    pid,
                                    if (node == null || node == JSONObject.NULL) null else node.toString()
                                )
                            )
                        }
                    }
                }
            }
            // Binary messages are live preview frames; failures just mean no progress bar.
        })
    }

    // ---- Internals ---------------------------------------------------------

    private fun postJson(path: String, body: JSONObject): Request =
        Request.Builder().url(url(path).build()).post(body.toString().toRequestBody(JSON_TYPE)).build()

    private suspend fun execute(req: Request): Response =
        try {
            http.newCall(req).await()
        } catch (e: IOException) {
            throw ComfyException("Couldn't reach $base — ${e.message ?: e.javaClass.simpleName}")
        }

    private suspend fun sendText(req: Request): String = execute(req).use { r ->
        val body = withContext(Dispatchers.IO) { r.body?.string().orEmpty() }
        if (!r.isSuccessful) throw ComfyException(httpError(r.code, body))
        body
    }

    private suspend fun sendBytes(req: Request): ByteArray = execute(req).use { r ->
        if (!r.isSuccessful) {
            val body = withContext(Dispatchers.IO) { r.body?.string().orEmpty() }
            throw ComfyException(httpError(r.code, body))
        }
        withContext(Dispatchers.IO) { r.body?.bytes() ?: ByteArray(0) }
    }

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        enqueue(object : Callback {
            override fun onResponse(call: Call, response: Response) {
                cont.resume(response) { _ -> response.close() }
            }

            override fun onFailure(call: Call, e: IOException) {
                if (!cont.isCancelled) cont.resumeWithException(e)
            }
        })
        cont.invokeOnCancellation { runCatching { cancel() } }
    }

    private fun parseHistory(root: JSONObject, promptId: String): HistoryResult {
        val entry = root.optJSONObject(promptId) ?: return HistoryResult.Pending
        val status = entry.optJSONObject("status")

        if (status?.optString("status_str") == "error") {
            val msgs = status.optJSONArray("messages")
            if (msgs != null) {
                for (i in 0 until msgs.length()) {
                    val m = msgs.optJSONArray(i) ?: continue
                    when (m.optString(0)) {
                        "execution_interrupted" -> return HistoryResult.Failed("Cancelled on the server.")
                        "execution_error" -> {
                            val d = m.optJSONObject(1) ?: continue
                            val where = d.optString("node_type").ifBlank { "Node" } + " (node ${d.optString("node_id")})"
                            return HistoryResult.Failed("$where failed: ${d.optString("exception_message").trim()}")
                        }
                    }
                }
            }
            return HistoryResult.Failed("ComfyUI reported an error while running the workflow.")
        }

        val outputs = entry.optJSONObject("outputs") ?: return HistoryResult.Pending
        val saved = mutableListOf<OutputImage>()
        val previews = mutableListOf<OutputImage>()
        for (nodeId in outputs.keys()) {
            val images = outputs.optJSONObject(nodeId)?.optJSONArray("images") ?: continue
            for (i in 0 until images.length()) {
                val img = images.optJSONObject(i) ?: continue
                val out = OutputImage(img.optString("filename"), img.optString("subfolder"), img.optString("type", "output"))
                if (out.filename.isBlank()) continue
                if (out.type == "output") saved += out else previews += out
            }
        }
        // Prefer saved images; fall back to Preview Image output if that's all the workflow has.
        return HistoryResult.Done(saved.ifEmpty { previews })
    }

    private fun httpError(code: Int, body: String): String {
        val parts = mutableListOf<String>()
        runCatching {
            val o = JSONObject(body)
            val err = o.optJSONObject("error")
            if (err != null) {
                parts += listOf(err.optString("message"), err.optString("details"))
                    .filter { it.isNotBlank() }.joinToString(": ")
            } else {
                o.optString("error").takeIf { it.isNotBlank() }?.let { parts += it }
            }
            o.optJSONObject("node_errors")?.let { ne ->
                for (id in ne.keys()) {
                    val n = ne.optJSONObject(id) ?: continue
                    val errs = n.optJSONArray("errors") ?: continue
                    for (i in 0 until errs.length()) {
                        val e = errs.optJSONObject(i) ?: continue
                        parts += "Node $id (${n.optString("class_type")}): ${e.optString("message")} ${e.optString("details")}".trim()
                    }
                }
            }
        }
        val detail = parts.filter { it.isNotBlank() }.ifEmpty { listOf(body.take(300).ifBlank { "no details" }) }
        return "Server returned HTTP $code — ${detail.joinToString("\n")}"
    }
}
