package com.vitharshan.jarvis.voice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import android.util.Log
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.max

/**
 * Offline "Hey Jarvis" detector, using the open-source openWakeWord models (Apache-2.0)
 * running on the phone with ONNX Runtime. No internet, no account, no key.
 *
 * Pipeline per 80 ms of 16 kHz audio: raw audio -> mel spectrogram -> speech embedding -> wake word score.
 */
class WakeWordEngine(private val ctx: Context, private val onWake: () -> Unit) {

    @Volatile var threshold = 0.5f
    @Volatile var lastScore = 0f
        private set

    private var env: OrtEnvironment? = null
    private var mel: OrtSession? = null
    private var emb: OrtSession? = null
    private var ww: OrtSession? = null
    @Volatile private var running = false
    @Volatile private var thread: Thread? = null

    /** True if the model files were bundled into the app. */
    fun modelsPresent(): Boolean = try {
        val files = ctx.assets.list("wakeword")?.toSet() ?: emptySet()
        files.containsAll(listOf("melspectrogram.onnx", "embedding_model.onnx", "hey_jarvis.onnx"))
    } catch (e: Exception) {
        false
    }

    private fun load(): Boolean {
        if (ww != null) return true
        if (!modelsPresent()) return false
        return try {
            val e = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(1)
                setInterOpNumThreads(1)
            }
            fun open(name: String) = e.createSession(ctx.assets.open("wakeword/$name").use { it.readBytes() }, opts)
            mel = open("melspectrogram.onnx")
            emb = open("embedding_model.onnx")
            ww = open("hey_jarvis.onnx")
            env = e
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Could not load wake word models", t)
            false
        }
    }

    @Synchronized
    fun start(): Boolean {
        if (running) return true
        if (!load()) return false
        running = true
        val t = Thread({ loop() }, "jarvis-wake")
        thread = t
        t.start()
        return true
    }

    @Synchronized
    fun stop() {
        running = false
        val t = thread
        thread = null
        if (t != null && t !== Thread.currentThread()) {
            try { t.join(1500) } catch (_: InterruptedException) {}
        }
    }

    val isRunning: Boolean get() = running

    @SuppressLint("MissingPermission")
    private fun loop() {
        val me = Thread.currentThread()
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val e = env ?: return
        val melS = mel ?: return
        val embS = emb ?: return
        val wwS = ww ?: return
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                max(minBuf, CHUNK * 2 * 8)
            )
        } catch (t: Throwable) {
            Log.e(TAG, "AudioRecord failed", t); if (thread === me) running = false; return
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release(); if (thread === me) running = false; return
        }
        val melIn = melS.inputNames.first()
        val embIn = embS.inputNames.first()
        val wwIn = wwS.inputNames.first()

        val chunk = ShortArray(CHUNK)
        val raw = FloatArray(CHUNK + 480)            // previous 480 samples + newest 1280
        val melFrames = ArrayDeque<FloatArray>()     // each 32 bins
        repeat(76) { melFrames.addLast(FloatArray(32) { 1f }) }
        val embeddings = ArrayDeque<FloatArray>()    // each 96 values
        var chunks = 0
        var lastFire = 0L

        try {
            rec.startRecording()
            while (running && thread === me) {
                var read = 0
                while (read < CHUNK && running && thread === me) {
                    val n = rec.read(chunk, read, CHUNK - read)
                    if (n <= 0) break
                    read += n
                }
                if (!running || thread !== me) break
                if (read < CHUNK) {
                    Thread.sleep(20)
                    continue
                }
                System.arraycopy(raw, CHUNK, raw, 0, 480)
                for (i in 0 until CHUNK) raw[480 + i] = chunk[i].toFloat()

                // 1) mel spectrogram for the newest audio
                val melOut = run1(e, melS, melIn, raw, longArrayOf(1, raw.size.toLong()))
                val frames = melOut.size / 32
                for (f in 0 until frames) {
                    val frame = FloatArray(32) { b -> melOut[f * 32 + b] / 10f + 2f }
                    melFrames.addLast(frame)
                }
                while (melFrames.size > 120) melFrames.removeFirst()

                // 2) embedding from the last 76 mel frames
                val window = FloatArray(76 * 32)
                val start = melFrames.size - 76
                for (f in 0 until 76) System.arraycopy(melFrames[start + f], 0, window, f * 32, 32)
                val emb96 = run1(e, embS, embIn, window, longArrayOf(1, 76, 32, 1))
                embeddings.addLast(emb96.copyOf(96))
                while (embeddings.size > 16) embeddings.removeFirst()

                // 3) wake word score from the last 16 embeddings
                chunks++
                if (embeddings.size == 16 && chunks > 20) {
                    val feats = FloatArray(16 * 96)
                    for (i in 0 until 16) System.arraycopy(embeddings[i], 0, feats, i * 96, 96)
                    val score = run1(e, wwS, wwIn, feats, longArrayOf(1, 16, 96)).firstOrNull() ?: 0f
                    lastScore = score
                    val now = System.currentTimeMillis()
                    if (score >= threshold && now - lastFire > 2500) {
                        lastFire = now
                        Log.i(TAG, "Wake word detected, score=$score")
                        running = false
                        onWake()
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Wake loop crashed", t)
        } finally {
            try { rec.stop() } catch (_: Exception) {}
            rec.release()
            if (thread === me) running = false
        }
    }

    private fun run1(env: OrtEnvironment, s: OrtSession, input: String, data: FloatArray, shape: LongArray): FloatArray {
        OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape).use { t ->
            s.run(mapOf(input to t)).use { res ->
                val out = res.get(0) as OnnxTensor
                val fb = out.floatBuffer
                val arr = FloatArray(fb.remaining())
                fb.get(arr)
                return arr
            }
        }
    }

    companion object {
        private const val TAG = "JarvisWake"
        const val RATE = 16000
        const val CHUNK = 1280

        /** Maps the 0..1 "sensitivity" slider to a detection threshold. */
        fun thresholdFor(sensitivity: Float): Float = (0.8f - sensitivity * 0.5f).coerceIn(0.25f, 0.8f)

        @Suppress("unused")
        private fun rms(s: ShortArray): Float = s.fold(0f) { a, v -> a + abs(v.toFloat()) } / s.size
    }
}
