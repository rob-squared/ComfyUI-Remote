package com.comfyuiremote.data

import com.comfyuiremote.net.ComfyException
import org.json.JSONException
import org.json.JSONObject
import kotlin.random.Random

data class NodeInfo(val id: String, val classType: String, val title: String) {
    val label: String get() = "#$id · $title"
}

/**
 * A ComfyUI workflow in API format (Workflow → Export (API)).
 * Knows which nodes can take the picture and the prompt, and builds the graph to send.
 */
class Workflow private constructor(private val graph: JSONObject) {

    val nodes: List<NodeInfo>
    val imageNodes: List<NodeInfo>
    val textNodes: List<NodeInfo>

    init {
        val all = mutableListOf<NodeInfo>()
        for (id in graph.keys()) {
            val n = graph.optJSONObject(id) ?: continue
            val cls = n.optString("class_type")
            if (cls.isEmpty()) continue
            val title = n.optJSONObject("_meta")?.optString("title")?.takeIf { it.isNotBlank() } ?: cls
            all += NodeInfo(id, cls, title)
        }
        nodes = all.sortedWith(compareBy<NodeInfo>({ it.id.toIntOrNull() ?: Int.MAX_VALUE }, { it.id }))
        imageNodes = nodes.filter { inputs(it.id)?.opt("image") is String }
        textNodes = nodes.filter { n ->
            val inp = inputs(n.id)
            inp != null && PROMPT_KEYS.any { inp.opt(it) is String }
        }
    }

    private fun inputs(id: String): JSONObject? = graph.optJSONObject(id)?.optJSONObject("inputs")

    fun title(id: String): String? = nodes.firstOrNull { it.id == id }?.title

    fun textOf(id: String): String =
        inputs(id)?.let { inp -> PROMPT_KEYS.firstNotNullOfOrNull { inp.opt(it) as? String } }.orEmpty()

    fun defaultImageNode(): String? =
        (imageNodes.firstOrNull { it.classType == "LoadImage" } ?: imageNodes.firstOrNull())?.id

    /** Follows a sampler's "positive" input back to the text node that feeds it. */
    fun defaultPromptNode(): String? {
        val textIds = textNodes.map { it.id }.toSet()
        for (n in nodes) {
            val link = inputs(n.id)?.optJSONArray("positive") ?: continue
            traceUp(link.optString(0), textIds)?.let { return it }
        }
        return (textNodes.firstOrNull { !it.title.contains("negative", ignoreCase = true) }
            ?: textNodes.firstOrNull())?.id
    }

    private fun traceUp(start: String, targets: Set<String>): String? {
        val seen = mutableSetOf<String>()
        val queue = ArrayDeque(listOf(start))
        while (queue.isNotEmpty() && seen.size < 100) {
            val id = queue.removeFirst()
            if (!seen.add(id)) continue
            if (id in targets) return id
            val inp = inputs(id) ?: continue
            for (k in inp.keys()) {
                val v = inp.optJSONArray(k) ?: continue
                if (v.length() == 2 && v.opt(1) is Number) queue.add(v.optString(0))
            }
        }
        return null
    }

    fun build(
        imageNodeId: String?,
        imageValue: String?,
        promptNodeId: String?,
        prompt: String,
        randomizeSeeds: Boolean,
    ): JSONObject {
        val g = JSONObject(graph.toString())

        if (imageNodeId != null && imageValue != null) {
            val inp = g.optJSONObject(imageNodeId)?.optJSONObject("inputs")
                ?: throw ComfyException("Picture node #$imageNodeId isn't in the workflow any more.")
            inp.put("image", imageValue)
        }

        if (promptNodeId != null) {
            val inp = g.optJSONObject(promptNodeId)?.optJSONObject("inputs")
                ?: throw ComfyException("Prompt node #$promptNodeId isn't in the workflow any more.")
            for (k in PROMPT_KEYS) if (inp.opt(k) is String) inp.put(k, prompt)
        }

        if (randomizeSeeds) {
            for (id in g.keys()) {
                val inp = g.optJSONObject(id)?.optJSONObject("inputs") ?: continue
                for (k in SEED_KEYS) if (inp.opt(k) is Number) inp.put(k, Random.nextLong(0, MAX_SEED))
            }
        }
        return g
    }

    companion object {
        /** String inputs that hold prompt text (CLIPTextEncode, Flux, SDXL, Qwen Image Edit, etc.). */
        private val PROMPT_KEYS = listOf("text", "prompt", "t5xxl", "clip_l", "text_g", "text_l")
        private val SEED_KEYS = listOf("seed", "noise_seed")
        private const val MAX_SEED = 1L shl 50

        fun parse(text: String): Workflow {
            val root = try {
                JSONObject(text)
            } catch (e: JSONException) {
                throw ComfyException("That file isn't valid JSON.")
            }
            if (root.optJSONArray("nodes") != null && root.has("links")) {
                throw ComfyException(
                    "This is a regular ComfyUI workflow file, not the API format. " +
                        "In ComfyUI choose Workflow → Export (API) and import that file instead."
                )
            }
            val graph = root.optJSONObject("prompt")?.takeIf { looksLikeGraph(it) } ?: root
            if (!looksLikeGraph(graph)) {
                throw ComfyException("No ComfyUI nodes found in that file. Export it with Workflow → Export (API).")
            }
            return Workflow(graph)
        }

        private fun looksLikeGraph(o: JSONObject): Boolean =
            o.keys().asSequence().any { o.optJSONObject(it)?.has("class_type") == true }
    }
}
