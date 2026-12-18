package com.vitharshan.jarvis.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** Listens for one spoken command using the phone's speech recognizer. */
class SpeechInput(private val ctx: Context) {

    val level = MutableStateFlow(0f)      // 0..1 mic loudness, for the HUD animation
    val partial = MutableStateFlow("")

    fun available(): Boolean = SpeechRecognizer.isRecognitionAvailable(ctx)

    /** Returns the recognised text, or null if nothing was heard. */
    suspend fun listenOnce(language: String): String? = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            val rec = try {
                SpeechRecognizer.createSpeechRecognizer(ctx)
            } catch (e: Exception) {
                null
            }
            if (rec == null) {
                cont.resume(null)
                return@suspendCancellableCoroutine
            }
            partial.value = ""
            fun done(result: String?) {
                level.value = 0f
                try { rec.destroy() } catch (_: Exception) {}
                if (cont.isActive) cont.resume(result)
            }
            rec.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {
                    level.value = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { level.value = 0f }
                override fun onError(error: Int) { done(null) }
                override fun onResults(results: Bundle?) {
                    val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    done(list?.firstOrNull()?.takeIf { it.isNotBlank() })
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let {
                        partial.value = it
                    }
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
                if (language.isNotBlank()) {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language)
                }
            }
            try {
                rec.startListening(intent)
            } catch (e: Exception) {
                done(null)
            }
            cont.invokeOnCancellation {
                try { rec.cancel(); rec.destroy() } catch (_: Exception) {}
            }
        }
    }
}
