package com.vitharshan.jarvis.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Base64
import android.util.Log
import com.vitharshan.jarvis.ai.HttpError
import com.vitharshan.jarvis.ai.postJson
import com.vitharshan.jarvis.core.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale
import kotlin.coroutines.resume

/**
 * Jarvis's voice. Uses Google's Gemini voice when a key is set, and falls back to the phone's
 * built-in (British) voice when offline, rate-limited, or the text is very long.
 */
class VoiceOutput(private val ctx: Context, private val prefs: Prefs, private val http: OkHttpClient) {

    val speaking = MutableStateFlow(false)
    @Volatile var lastError: String? = null
    private val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val lock = Mutex()
    private var player: MediaPlayer? = null
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    private val cacheDir = File(ctx.cacheDir, "voice").apply { mkdirs() }

    init {
        tts = TextToSpeech(ctx.applicationContext) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) applyPhoneVoice()
        }
    }

    fun phoneVoices(): List<Voice> = try {
        tts?.voices?.filter { it.locale.language == "en" }?.sortedBy { it.name } ?: emptyList()
    } catch (e: Exception) {
        emptyList()
    }

    fun applyPhoneVoice() {
        val t = tts ?: return
        try {
            val voices = t.voices ?: emptySet()
            val chosen = voices.firstOrNull { it.name == prefs.phoneVoice }
                ?: PREFERRED_PHONE_VOICES.firstNotNullOfOrNull { n -> voices.firstOrNull { it.name == n } }
                ?: voices.firstOrNull { it.locale == Locale.UK && !it.isNetworkConnectionRequired }
            if (chosen != null) t.voice = chosen else t.language = Locale.UK
            t.setPitch(0.92f)
            t.setSpeechRate(1.0f)
        } catch (e: Exception) {
            Log.w(TAG, "phone voice setup failed", e)
        }
    }

    /** Speaks [text] and returns when finished. */
    suspend fun speak(text: String) {
        val clean = cleanForSpeech(text)
        if (clean.isBlank()) return
        lock.withLock {
            speaking.value = true
            val focus = requestFocus()
            try {
                var played = false
                if (prefs.voiceEngine == "gemini" && prefs.geminiKey.isNotBlank() && clean.length <= 900) {
                    val file = withTimeoutOrNull(20_000) { synthesize(clean) }
                    if (file != null) played = playFile(file)
                }
                if (!played) speakWithPhone(clean)
            } finally {
                abandonFocus(focus)
                speaking.value = false
            }
        }
    }

    fun stop() {
        try { player?.stop() } catch (_: Exception) {}
        try { tts?.stop() } catch (_: Exception) {}
    }

    private fun cacheFile(text: String): File =
        File(cacheDir, sha1("${prefs.geminiTtsModel}|${prefs.geminiVoice}|${prefs.voiceStyle}|$text") + ".wav")

    /** True if this exact phrase is already saved in the Gemini voice (plays instantly). */
    fun isCached(text: String): Boolean = cacheFile(cleanForSpeech(text)).let { it.exists() && it.length() > 100 }

    /** Returns a WAV file of [text] in the Gemini voice (cached), or null on failure. */
    suspend fun synthesize(text: String): File? = withContext(Dispatchers.IO) {
        val key = prefs.geminiKey.trim()
        if (key.isEmpty()) return@withContext null
        val out = cacheFile(text)
        if (out.exists() && out.length() > 100) return@withContext out
        try {
            // Try your chosen voice model, then the lighter one if it's busy or rate-limited.
            val models = listOf(prefs.geminiTtsModel.trim(), "gemini-3.8-flash-lite-tts", "gemini-3.1-flash-tts-preview").distinct()
            var resp: JSONObject? = null
            var lastErr: HttpError? = null
            for (m in models) {
                try {
                    resp = requestTts(m, key, text)
                    break
                } catch (e: HttpError) {
                    if (e.code != 503 && e.code != 429 && e.code != 500 && e.code != 404) throw e
                    lastErr = e
                }
            }
            if (resp == null) throw lastErr ?: HttpError(503, "busy")
            val inline = findInlineData(resp)
            if (inline == null) {
                lastError = "No audio in reply: " + resp.toString().take(200)
                return@withContext null
            }
            val bytes = Base64.decode(inline.optString("data"), Base64.DEFAULT)
            val mime = inline.optString("mimeType").lowercase()
            val wav = if (mime.contains("wav") || isRiff(bytes)) bytes
            else pcmToWav(bytes, Regex("rate=(\\d+)").find(mime)?.groupValues?.get(1)?.toIntOrNull() ?: 24000)
            out.writeBytes(wav)
            trimCache()
            lastError = null
            out
        } catch (e: Exception) {
            Log.w(TAG, "Gemini voice failed: ${e.message}")
            lastError = com.vitharshan.jarvis.ai.technical(e)
            null
        }
    }

    private suspend fun requestTts(model: String, key: String, text: String): JSONObject {
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
        val headers = mapOf("x-goog-api-key" to key)
        return when (prefs.ttsFormat) {
            "classic" -> http.postJson(url, classicBody(text), headers)
            "new" -> http.postJson(url, newBody(text), headers)
            else -> try {
                http.postJson(url, newBody(text), headers).also { prefs.ttsFormat = "new" }
            } catch (e: HttpError) {
                if (e.code != 400) throw e
                http.postJson(url, classicBody(text), headers).also { prefs.ttsFormat = "classic" }
            }
        }
    }

    private fun newBody(text: String): JSONObject {
        val part = JSONObject().put("text", text)
        if (prefs.voiceStyle.isNotBlank()) part.put("speech_metadata", JSONObject().put("style", prefs.voiceStyle))
        return JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(part))))
            .put("generationConfig", JSONObject()
                .put("responseModalities", JSONArray().put("AUDIO"))
                .put("speechConfig", JSONObject().put("voiceConfig", JSONObject().put("voice", prefs.geminiVoice))))
    }

    private fun classicBody(text: String): JSONObject {
        val prompt = if (prefs.voiceStyle.isNotBlank()) "Say this in a voice that is ${prefs.voiceStyle}: $text" else text
        return JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            .put("generationConfig", JSONObject()
                .put("responseModalities", JSONArray().put("AUDIO"))
                .put("speechConfig", JSONObject().put("voiceConfig", JSONObject()
                    .put("prebuiltVoiceConfig", JSONObject().put("voiceName", prefs.geminiVoice)))))
    }

    private fun findInlineData(resp: JSONObject): JSONObject? {
        val parts = resp.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
            ?: return null
        for (i in 0 until parts.length()) {
            val p = parts.getJSONObject(i)
            (p.optJSONObject("inlineData") ?: p.optJSONObject("inline_data"))?.let { return it }
        }
        return null
    }

    private suspend fun playFile(file: File): Boolean = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            val mp = MediaPlayer()
            player = mp
            fun finish(ok: Boolean) {
                try { mp.release() } catch (_: Exception) {}
                if (player === mp) player = null
                if (cont.isActive) cont.resume(ok)
            }
            try {
                mp.setAudioAttributes(attrs())
                mp.setDataSource(file.absolutePath)
                mp.setOnCompletionListener { finish(true) }
                mp.setOnErrorListener { _, _, _ -> finish(false); true }
                mp.setOnPreparedListener { it.start() }
                mp.prepareAsync()
            } catch (e: Exception) {
                finish(false)
            }
            cont.invokeOnCancellation { try { mp.stop(); mp.release() } catch (_: Exception) {} }
        }
    }

    private suspend fun speakWithPhone(text: String) {
        // Wait briefly for the phone's speech engine to start up after boot.
        var waited = 0
        while (!ttsReady && waited < 5000) {
            kotlinx.coroutines.delay(200); waited += 200
        }
        val t = tts ?: return
        if (!ttsReady) return
        suspendCancellableCoroutine { cont ->
            val id = "j" + System.nanoTime()
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) { if (utteranceId == id && cont.isActive) cont.resume(Unit) }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { if (utteranceId == id && cont.isActive) cont.resume(Unit) }
                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    if (utteranceId == id && cont.isActive) cont.resume(Unit)
                }
            })
            val params = android.os.Bundle()
            params.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
            t.speak(text, TextToSpeech.QUEUE_FLUSH, params, id)
            cont.invokeOnCancellation { try { t.stop() } catch (_: Exception) {} }
        }
    }

    private fun attrs(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private fun requestFocus(): Any? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs())
                .build()
            audio.requestAudioFocus(req)
            req
        } else null
    }

    private fun abandonFocus(req: Any?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && req is AudioFocusRequest) {
            audio.abandonAudioFocusRequest(req)
        }
    }

    private fun trimCache() {
        val files = cacheDir.listFiles()?.sortedBy { it.lastModified() } ?: return
        if (files.size > 250) files.take(files.size - 250).forEach { it.delete() }
    }

    companion object {
        private const val TAG = "JarvisVoice"

        /** Google speech engine's British male voices, best first. */
        val PREFERRED_PHONE_VOICES = listOf(
            "en-gb-x-rjs-local", "en-gb-x-gbd-local", "en-gb-x-gbb-local",
            "en-gb-x-rjs-network", "en-gb-x-gbd-network", "en-gb-x-gbb-network"
        )

        val GEMINI_VOICES = listOf(
            "Charon" to "Informative", "Orus" to "Firm", "Iapetus" to "Clear", "Algieba" to "Smooth",
            "Sadaltager" to "Knowledgeable", "Rasalgethi" to "Informative", "Alnilam" to "Firm",
            "Schedar" to "Even", "Algenib" to "Gravelly", "Enceladus" to "Breathy", "Umbriel" to "Easy-going",
            "Achird" to "Friendly", "Zubenelgenubi" to "Casual", "Fenrir" to "Excitable", "Puck" to "Upbeat",
            "Sadachbia" to "Lively", "Gacrux" to "Mature", "Kore" to "Firm", "Zephyr" to "Bright",
            "Aoede" to "Breezy", "Leda" to "Youthful", "Callirrhoe" to "Easy-going", "Autonoe" to "Bright",
            "Despina" to "Smooth", "Erinome" to "Clear", "Laomedeia" to "Upbeat", "Achernar" to "Soft",
            "Pulcherrima" to "Forward", "Vindemiatrix" to "Gentle", "Sulafat" to "Warm"
        )

        fun cleanForSpeech(s: String): String = s
            .replace(Regex("```[\\s\\S]*?```"), " ")
            .replace(Regex("[*_#`>]+"), "")
            .replace(Regex("\\[(.*?)]\\((.*?)\\)"), "$1")
            .replace(Regex("https?://\\S+"), "")
            .replace("°C", " degrees")
            .replace("°", " degrees")
            .replace(Regex("\\s+"), " ")
            .trim()

        fun sha1(s: String): String =
            MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

        private fun isRiff(b: ByteArray) = b.size > 12 && b[0] == 'R'.code.toByte() && b[1] == 'I'.code.toByte() &&
            b[2] == 'F'.code.toByte() && b[3] == 'F'.code.toByte()

        fun pcmToWav(pcm: ByteArray, sampleRate: Int, channels: Int = 1, bits: Int = 16): ByteArray {
            val byteRate = sampleRate * channels * bits / 8
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()); putInt(36 + pcm.size); put("WAVE".toByteArray())
                put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(channels.toShort())
                putInt(sampleRate); putInt(byteRate); putShort((channels * bits / 8).toShort()); putShort(bits.toShort())
                put("data".toByteArray()); putInt(pcm.size)
            }.array()
            return header + pcm
        }
    }
}
