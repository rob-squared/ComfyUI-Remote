package com.comfyuiremote.data

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

data class Server(val id: String, val name: String, val url: String) {
    val displayName: String get() = name.ifBlank { url }
}

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var servers: List<Server>
        get() = runCatching {
            val arr = JSONArray(sp.getString("servers", "[]"))
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { Server(it.getString("id"), it.optString("name"), it.optString("url")) }
            }
        }.getOrDefault(emptyList())
        set(value) {
            val arr = JSONArray()
            value.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name).put("url", it.url)) }
            sp.edit { putString("servers", arr.toString()) }
        }

    var selectedServerId: String?
        get() = sp.getString("selected_server", null)
        set(v) = sp.edit { putString("selected_server", v) }

    var workflowJson: String?
        get() = sp.getString("workflow_json", null)
        set(v) = sp.edit { putString("workflow_json", v) }

    var workflowName: String?
        get() = sp.getString("workflow_name", null)
        set(v) = sp.edit { putString("workflow_name", v) }

    /** null = use the default node; "" = explicitly none. */
    var imageNodeId: String?
        get() = sp.getString("image_node", null)
        set(v) = sp.edit { putString("image_node", v) }

    /** null = use the default node; "" = explicitly none. */
    var promptNodeId: String?
        get() = sp.getString("prompt_node", null)
        set(v) = sp.edit { putString("prompt_node", v) }

    var randomizeSeed: Boolean
        get() = sp.getBoolean("randomize_seed", true)
        set(v) = sp.edit { putBoolean("randomize_seed", v) }

    var lastPrompt: String
        get() = sp.getString("last_prompt", "").orEmpty()
        set(v) = sp.edit { putString("last_prompt", v) }
}
