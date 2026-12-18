package com.vitharshan.jarvis.ai

import com.vitharshan.jarvis.core.Prefs
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject

/** Optional brain: Anthropic's Claude (needs a pay-as-you-go key from console.anthropic.com). */
class ClaudeBrain(private val http: OkHttpClient, private val prefs: Prefs) : Brain {

    override suspend fun respond(system: String, history: List<Exchange>, userText: String, tools: ToolHost): String {
        val key = prefs.anthropicKey.trim()
        if (key.isEmpty()) throw BrainException("I need an Anthropic API key in my settings to use Claude, sir.")
        val messages = JSONArray()
        history.forEach {
            messages.put(JSONObject().put("role", "user").put("content", it.user))
            messages.put(JSONObject().put("role", "assistant").put("content", it.assistant))
        }
        messages.put(JSONObject().put("role", "user").put("content", userText))

        val toolArr = JSONArray()
        tools.specs().filter { it.name != "web_search" }.forEach { t ->
            toolArr.put(JSONObject().put("name", t.name).put("description", t.description).put("input_schema", t.params))
        }
        if (prefs.webSearch) {
            toolArr.put(JSONObject().put("type", "web_search_20250305").put("name", "web_search").put("max_uses", 3))
        }

        try {
            repeat(8) {
                val body = JSONObject()
                    .put("model", prefs.claudeModel.trim())
                    .put("max_tokens", 1024)
                    .put("system", system)
                    .put("messages", messages)
                if (toolArr.length() > 0) body.put("tools", toolArr)
                val resp = http.postJson(
                    "https://api.anthropic.com/v1/messages", body,
                    mapOf("x-api-key" to key, "anthropic-version" to "2023-06-01")
                )
                val content = resp.optJSONArray("content") ?: JSONArray()
                val stop = resp.optString("stop_reason")
                when (stop) {
                    "tool_use" -> {
                        messages.put(JSONObject().put("role", "assistant").put("content", content))
                        val results = JSONArray()
                        for (i in 0 until content.length()) {
                            val block = content.getJSONObject(i)
                            if (block.optString("type") != "tool_use") continue
                            val result = try {
                                tools.execute(block.getString("name"), block.optJSONObject("input") ?: JSONObject())
                            } catch (e: Exception) {
                                JSONObject().put("error", e.message ?: "failed")
                            }
                            results.put(
                                JSONObject().put("type", "tool_result")
                                    .put("tool_use_id", block.getString("id"))
                                    .put("content", result.toString())
                            )
                        }
                        messages.put(JSONObject().put("role", "user").put("content", results))
                    }
                    "pause_turn" -> {
                        messages.put(JSONObject().put("role", "assistant").put("content", content))
                    }
                    else -> {
                        val sb = StringBuilder()
                        for (i in 0 until content.length()) {
                            val block = content.getJSONObject(i)
                            if (block.optString("type") == "text") sb.append(block.optString("text"))
                        }
                        return sb.toString().trim().ifEmpty { "Done, sir." }
                    }
                }
            }
            return "I'm afraid that took more steps than I can manage at once, sir."
        } catch (e: Exception) {
            throw friendlyError(e, "Anthropic")
        }
    }
}
