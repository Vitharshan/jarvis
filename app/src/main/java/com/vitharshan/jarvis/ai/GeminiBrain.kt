package com.vitharshan.jarvis.ai

import com.vitharshan.jarvis.core.Prefs
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject

/** Jarvis's brain, powered by Google Gemini (free key from aistudio.google.com). */
class GeminiBrain(private val http: OkHttpClient, private val prefs: Prefs) : Brain {

    // Some models reject thinkingConfig; we learn that once and stop sending it.
    private var sendThinking = true

    override suspend fun respond(system: String, history: List<Exchange>, userText: String, tools: ToolHost): String {
        val key = prefs.geminiKey.trim()
        if (key.isEmpty()) throw BrainException("I need a Gemini API key in my settings before I can think, sir.")
        val contents = JSONArray()
        history.forEach {
            contents.put(textContent("user", it.user))
            contents.put(textContent("model", it.assistant))
        }
        contents.put(textContent("user", userText))

        val decls = JSONArray()
        tools.specs().forEach { t ->
            val d = JSONObject().put("name", t.name).put("description", t.description)
            // Gemini rejects object schemas with no properties, so omit parameters for no-argument tools.
            if ((t.params.optJSONObject("properties")?.length() ?: 0) > 0) d.put("parameters", t.params)
            decls.put(d)
        }

        try {
            repeat(8) {
                val resp = generate(key, system, contents, decls)
                val cand = resp.optJSONArray("candidates")?.optJSONObject(0)
                    ?: throw BrainException("Google declined to answer that one, sir.")
                val content = cand.optJSONObject("content")
                val parts = content?.optJSONArray("parts") ?: JSONArray()

                val calls = mutableListOf<JSONObject>()
                val text = StringBuilder()
                for (i in 0 until parts.length()) {
                    val p = parts.getJSONObject(i)
                    p.optJSONObject("functionCall")?.let { calls += it }
                    if (p.has("text") && !p.optBoolean("thought", false)) text.append(p.getString("text"))
                }
                if (calls.isEmpty()) {
                    val out = text.toString().trim()
                    return out.ifEmpty { "Done, sir." }
                }
                // Send the model's turn back exactly as received (keeps any thought signatures intact).
                contents.put(content)
                val responses = JSONArray()
                for (call in calls) {
                    val name = call.optString("name")
                    val args = call.optJSONObject("args") ?: JSONObject()
                    val result = try {
                        tools.execute(name, args)
                    } catch (e: Exception) {
                        JSONObject().put("error", e.message ?: "failed")
                    }
                    val fr = JSONObject().put("name", name).put("response", result)
                    val id = call.optString("id")
                    if (id.isNotEmpty()) fr.put("id", id)
                    responses.put(JSONObject().put("functionResponse", fr))
                }
                contents.put(JSONObject().put("role", "user").put("parts", responses))
            }
            return "I'm afraid that took more steps than I can manage at once, sir."
        } catch (e: Exception) {
            throw friendlyError(e, "Google")
        }
    }

    private suspend fun generate(key: String, system: String, contents: JSONArray, decls: JSONArray): JSONObject {
        val gen = JSONObject().put("temperature", 0.7).put("maxOutputTokens", 4096)
        if (sendThinking) gen.put("thinkingConfig", JSONObject().put("thinkingLevel", "low"))
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("contents", contents)
            .put("generationConfig", gen)
        if (decls.length() > 0) body.put("tools", JSONArray().put(JSONObject().put("functionDeclarations", decls)))
        val url = "https://generativelanguage.googleapis.com/v1beta/models/${prefs.geminiModel.trim()}:generateContent"
        return try {
            http.postJson(url, body, mapOf("x-goog-api-key" to key))
        } catch (e: HttpError) {
            if (e.code == 400 && sendThinking && e.body.contains("thinking", ignoreCase = true)) {
                sendThinking = false
                gen.remove("thinkingConfig")
                http.postJson(url, body, mapOf("x-goog-api-key" to key))
            } else throw e
        }
    }

    /** Tiny request used by the connection test. Returns the model's reply text. */
    suspend fun ping(): String {
        val key = prefs.geminiKey.trim()
        if (key.isEmpty()) throw BrainException("No Gemini key set.")
        val contents = JSONArray().put(textContent("user", "Reply with exactly one word: Ready"))
        val resp = generate(key, "You are a test endpoint.", contents, JSONArray())
        val parts = resp.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
            ?: return "(empty reply)"
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val pt = parts.getJSONObject(i)
            if (pt.has("text") && !pt.optBoolean("thought", false)) sb.append(pt.getString("text"))
        }
        return sb.toString().trim().ifEmpty { "(empty reply)" }
    }

    /** One-off question answered with Google Search grounding (needs billing on the key). */
    suspend fun searchWeb(query: String): String {
        val key = prefs.geminiKey.trim()
        val body = JSONObject()
            .put("contents", JSONArray().put(textContent("user",
                "Search the web and answer briefly and factually (3-4 sentences max): $query")))
            .put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
        val url = "https://generativelanguage.googleapis.com/v1beta/models/${prefs.geminiModel.trim()}:generateContent"
        val resp = http.postJson(url, body, mapOf("x-goog-api-key" to key))
        val parts = resp.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
            ?: return "No results."
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val p = parts.getJSONObject(i)
            if (p.has("text") && !p.optBoolean("thought", false)) sb.append(p.getString("text"))
        }
        return sb.toString().trim().ifEmpty { "No results." }
    }

    /** Lists model IDs available to this key (for the settings picker). */
    suspend fun listModels(filter: (String) -> Boolean): List<String> {
        val key = prefs.geminiKey.trim()
        val out = mutableListOf<String>()
        var pageToken = ""
        repeat(5) {
            val url = "https://generativelanguage.googleapis.com/v1beta/models?pageSize=200" +
                if (pageToken.isNotEmpty()) "&pageToken=$pageToken" else ""
            val resp = http.getJson(url, mapOf("x-goog-api-key" to key))
            val models = resp.optJSONArray("models") ?: JSONArray()
            for (i in 0 until models.length()) {
                val id = models.getJSONObject(i).optString("name").removePrefix("models/")
                if (id.isNotEmpty() && filter(id)) out += id
            }
            pageToken = resp.optString("nextPageToken")
            if (pageToken.isEmpty()) return out.sorted()
        }
        return out.sorted()
    }

    companion object {
        fun textContent(role: String, text: String): JSONObject =
            JSONObject().put("role", role).put("parts", JSONArray().put(JSONObject().put("text", text)))
    }
}
