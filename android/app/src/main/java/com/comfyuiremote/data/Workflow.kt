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
        textNodes = nodes.filter { textKeys(it.id).isNotEmpty() }
    }

    private fun inputs(id: String): JSONObject? = graph.optJSONObject(id)?.optJSONObject("inputs")

    /** For an If/Else switch node, the input it currently passes through ("on_true" / "on_false"). */
    private fun activeSwitchKey(inp: JSONObject): String? {
        val s = inp.opt("switch") as? Boolean ?: return null
        if (!inp.has("on_true") && !inp.has("on_false")) return null
        return if (s) "on_true" else "on_false"
    }

    /**
     * The inputs of a node that hold prompt text. Covers text encoders ("text", "prompt", …),
     * String / Primitive nodes ("value", "string") that feed an encoder through a link, and the
     * active branch of an If/Else switch when that branch is typed-in text.
     */
    private fun textKeys(id: String): List<String> {
        val inp = inputs(id) ?: return emptyList()
        activeSwitchKey(inp)?.let { key -> return if (inp.opt(key) is String) listOf(key) else emptyList() }
        val cls = graph.optJSONObject(id)?.optString("class_type").orEmpty()
        val keys = if (STRING_NODE.containsMatchIn(cls)) PROMPT_KEYS + STRING_VALUE_KEYS else PROMPT_KEYS
        return keys.filter { inp.opt(it) is String }
    }

    fun title(id: String): String? = nodes.firstOrNull { it.id == id }?.title

    fun textOf(id: String): String =
        textKeys(id).firstOrNull()?.let { inputs(id)?.optString(it) }.orEmpty()

    fun defaultImageNode(): String? =
        (imageNodes.firstOrNull { it.classType == "LoadImage" } ?: imageNodes.firstOrNull())?.id

    /**
     * Follows a sampler's "positive" input back to the text node that feeds it, passing through
     * encoders whose text comes from a separate String/Primitive node.
     */
    fun defaultPromptNode(): String? {
        val textIds = textNodes.map { it.id }.toSet()
        for (n in nodes) {
            val link = inputs(n.id)?.optJSONArray("positive") ?: continue
            traceUp(link.optString(0), textIds)?.let { return it }
        }
        // No sampler link to follow: take the first text node that doesn't feed a "negative" input.
        val negative = nodes.mapNotNull { n ->
            inputs(n.id)?.optJSONArray("negative")?.let { traceUp(it.optString(0), textIds) }
        }.toSet()
        return (textNodes.firstOrNull { it.id !in negative && !it.title.contains("negative", ignoreCase = true) }
            ?: textNodes.firstOrNull { it.id !in negative }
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
            // A switch only passes one branch through, so don't wander into the other one.
            val keys = activeSwitchKey(inp)?.let { listOf(it) } ?: inp.keys().asSequence().toList()
            for (k in keys) {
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
            for (k in textKeys(promptNodeId)) inp.put(k, prompt)

            // Workflows often hold the same prompt in more than one place (e.g. a switch's
            // typed-in text and a prompt enhancer's input). Update every copy so it doesn't
            // matter which branch is switched on.
            val original = textOf(promptNodeId)
            if (original.isNotBlank()) {
                for (n in textNodes) {
                    if (n.id == promptNodeId) continue
                    val other = g.optJSONObject(n.id)?.optJSONObject("inputs") ?: continue
                    for (k in PROMPT_KEYS + STRING_VALUE_KEYS + listOf("on_true", "on_false")) {
                        if (other.opt(k) == original) other.put(k, prompt)
                    }
                }
            }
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
        /** Extra string inputs that count as prompt text on String / Primitive / Text nodes. */
        private val STRING_VALUE_KEYS = listOf("value", "string", "text_multiline", "prompt_text")
        private val STRING_NODE = Regex("string|text|prompt|primitive", RegexOption.IGNORE_CASE)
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
