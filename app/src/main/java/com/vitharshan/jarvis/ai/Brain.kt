package com.vitharshan.jarvis.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** A tool Jarvis can use. [params] is a JSON-schema object: {"type":"object","properties":{...},"required":[...]} */
data class ToolSpec(val name: String, val description: String, val params: JSONObject)

interface ToolHost {
    fun specs(): List<ToolSpec>
    suspend fun execute(name: String, args: JSONObject): JSONObject
}

/** One past exchange, kept so Jarvis remembers the last few things you said. */
data class Exchange(val user: String, val assistant: String)

interface Brain {
    suspend fun respond(system: String, history: List<Exchange>, userText: String, tools: ToolHost): String
}

/** An API error with a message Jarvis can say out loud. */
class BrainException(val spoken: String, cause: Throwable? = null) : Exception(spoken, cause)

class HttpError(val code: Int, val body: String) : IOException("HTTP $code: ${body.take(300)}")

private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

/** POSTs JSON and returns the parsed JSON response, throwing [HttpError] on non-2xx. */
suspend fun OkHttpClient.postJson(url: String, body: JSONObject, headers: Map<String, String>): JSONObject =
    withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url).post(body.toString().toRequestBody(JSON_TYPE)).apply {
            headers.forEach { (k, v) -> header(k, v) }
        }.build()
        val text = awaitBody(newCall(req))
        JSONObject(text)
    }

suspend fun OkHttpClient.getJson(url: String, headers: Map<String, String> = emptyMap()): JSONObject =
    withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url).get().apply {
            headers.forEach { (k, v) -> header(k, v) }
        }.build()
        JSONObject(awaitBody(newCall(req)))
    }

private suspend fun awaitBody(call: Call): String = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            response.use {
                val text = it.body?.string() ?: ""
                if (cont.isActive) {
                    if (it.isSuccessful) cont.resume(text) else cont.resumeWithException(HttpError(it.code, text))
                }
            }
        }
    })
}

/** Turns API failures into something Jarvis can say. */
fun friendlyError(e: Throwable, provider: String): BrainException = when {
    e is BrainException -> e
    e is HttpError && e.code == 429 ->
        BrainException("I've reached the $provider usage limit for the moment, sir. Give it a minute and try again.", e)
    e is HttpError && (e.code == 401 || e.code == 403) ->
        BrainException("$provider rejected the API key, sir. Please check it in my settings.", e)
    e is HttpError && e.code == 404 ->
        BrainException("$provider doesn't recognise the model name in my settings, sir.", e)
    e is HttpError && e.code >= 500 ->
        BrainException("$provider's servers are having a moment, sir. Please try again shortly.", e)
    e is HttpError ->
        BrainException("$provider returned an error, sir: ${errorMessage(e.body).take(120)}", e)
    e is IOException ->
        BrainException("I can't reach the network right now, sir.", e)
    else -> BrainException("Something went wrong on my end, sir.", e)
}

fun errorMessage(body: String): String = try {
    JSONObject(body).optJSONObject("error")?.optString("message") ?: body
} catch (e: Exception) {
    body
}
