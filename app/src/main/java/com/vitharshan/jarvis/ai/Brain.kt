package com.vitharshan.jarvis.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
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
class BrainException(val spoken: String, cause: Throwable? = null) : Exception(spoken, cause) {
    /** Technical reason, shown on screen (not spoken) to help fix problems. */
    val detail: String? = cause?.let { technical(it) }
}

fun technical(e: Throwable): String {
    val base = if (e is HttpError) "HTTP ${e.code}: ${errorMessage(e.body).take(200)}"
    else "${e.javaClass.simpleName}: ${e.message ?: ""}".take(200)
    val c = e.cause
    return if (c != null && c !== e && e !is HttpError) "$base (${c.javaClass.simpleName}: ${c.message ?: ""})".take(260) else base
}

class HttpError(val code: Int, val body: String) : IOException("HTTP $code: ${body.take(300)}")

private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

/** POSTs JSON and returns the parsed JSON response, throwing [HttpError] on non-2xx. */
suspend fun OkHttpClient.postJson(url: String, body: JSONObject, headers: Map<String, String>): JSONObject =
    withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url).post(body.toString().toRequestBody(JSON_TYPE)).apply {
            headers.forEach { (k, v) -> header(k, v.trim()) }
        }.build()
        JSONObject(withRetry(req))
    }

suspend fun OkHttpClient.getJson(url: String, headers: Map<String, String> = emptyMap()): JSONObject =
    withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url).get().apply {
            headers.forEach { (k, v) -> header(k, v.trim()) }
        }.build()
        JSONObject(withRetry(req))
    }

/**
 * Sends the request; if the connection itself fails (not an HTTP error), waits a moment and
 * tries once more over plain HTTP/1.1, which gets through some networks that break HTTP/2.
 */
private suspend fun OkHttpClient.withRetry(req: Request): String = try {
    awaitBody(newCall(req))
} catch (e: HttpError) {
    throw e
} catch (e: IOException) {
    delay(1200)
    val h1 = newBuilder().protocols(listOf(Protocol.HTTP_1_1)).retryOnConnectionFailure(true).build()
    awaitBody(h1.newCall(req))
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
    e is HttpError && e.code == 503 ->
        BrainException("$provider's AI is very busy right now, sir. Please try again in a minute.", e)
    e is HttpError && e.code >= 500 ->
        BrainException("$provider's servers are having a moment, sir. Please try again shortly.", e)
    e is HttpError ->
        BrainException("$provider returned an error, sir: ${errorMessage(e.body).take(120)}", e)
    e is UnknownHostException || e.cause is UnknownHostException ->
        BrainException("I can't find $provider's servers, sir. If you use a VPN, an ad blocker, or Private DNS, it may be blocking them.", e)
    e is SSLException || e.cause is SSLException ->
        BrainException("The secure connection to $provider failed, sir. Please check the phone's date and time are set automatically.", e)
    e is InterruptedIOException ->
        BrainException("$provider took too long to answer, sir. Please try again.", e)
    e is ConnectException ->
        BrainException("I couldn't connect to $provider, sir. Something on this network may be blocking it.", e)
    e is IOException ->
        BrainException("I couldn't reach $provider just now, sir.", e)
    else -> BrainException("Something went wrong on my end, sir.", e)
}

fun errorMessage(body: String): String = try {
    JSONObject(body).optJSONObject("error")?.optString("message") ?: body
} catch (e: Exception) {
    body
}
