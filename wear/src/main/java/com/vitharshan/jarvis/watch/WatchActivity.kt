package com.vitharshan.jarvis.watch

import android.app.RemoteInput
import android.content.ActivityNotFoundException
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import androidx.wear.input.RemoteInputIntentHelper
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.coroutines.resume

private val Cyan = Color(0xFF2FE6FF)
private val Amber = Color(0xFFFFB547)
private val Dim = Color(0xFF7FB3BF)

/** Jarvis on the Galaxy Watch: tap, speak, and hear the answer in Jarvis's voice. */
class WatchActivity : ComponentActivity(), DataClient.OnDataChangedListener {

    private val status = mutableStateOf("TAP TO SPEAK")
    private val heard = mutableStateOf("")
    private val reply = mutableStateOf("")
    private val busy = mutableStateOf(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var tts: TextToSpeech? = null
    private var player: MediaPlayer? = null
    private var sentAt = 0L

    private val speechLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val text = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (r.resultCode == RESULT_OK && !text.isNullOrBlank()) send(text) else status.value = "TAP TO SPEAK"
    }

    private val keyboardLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        val text = if (data != null) RemoteInput.getResultsFromIntent(data)?.getCharSequence(KEY_CMD)?.toString() else null
        if (!text.isNullOrBlank()) send(text) else status.value = "TAP TO SPEAK"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this) { s -> if (s == TextToSpeech.SUCCESS) tts?.language = Locale.UK }
        setContent {
            WatchScreen(
                status = status.value, heard = heard.value, reply = reply.value, busy = busy.value,
                onTalk = { listen() }, onType = { typeInstead() }
            )
        }
    }

    override fun onResume() {
        super.onResume()
        Wearable.getDataClient(this).addListener(this)
        if (busy.value) checkLatest()
    }

    /** If the screen was off when the answer arrived, pick it up now. */
    private fun checkLatest() {
        scope.launch {
            try {
                val uri = Uri.Builder().scheme("wear").authority("*").path(PATH_REPLY).build()
                val buf = Wearable.getDataClient(this@WatchActivity).getDataItems(uri).await()
                var best: DataMap? = null
                for (item in buf) {
                    val m = DataMapItem.fromDataItem(item).dataMap
                    if (best == null || m.getLong("ts") > best.getLong("ts")) best = m
                }
                buf.release()
                val b = best
                if (b != null && busy.value && b.getLong("ts") >= sentAt - 5000) handleReply(b)
            } catch (_: Exception) {}
        }
    }

    private fun keepScreenOn(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onPause() {
        Wearable.getDataClient(this).removeListener(this)
        super.onPause()
    }

    override fun onDestroy() {
        scope.cancel()
        try { player?.release() } catch (_: Exception) {}
        tts?.shutdown()
        super.onDestroy()
    }

    private fun listen() {
        stopAudio()
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Yes, sir?")
        try {
            status.value = "LISTENING"
            speechLauncher.launch(i)
        } catch (e: ActivityNotFoundException) {
            typeInstead()
        }
    }

    private fun typeInstead() {
        try {
            val intent = RemoteInputIntentHelper.createActionRemoteInputIntent()
            val input = RemoteInput.Builder(KEY_CMD).setLabel("Command for Jarvis").build()
            RemoteInputIntentHelper.putRemoteInputsExtra(intent, listOf(input))
            keyboardLauncher.launch(intent)
        } catch (e: Exception) {
            status.value = "NO INPUT METHOD"
        }
    }

    private fun send(text: String) {
        heard.value = text
        reply.value = ""
        status.value = "PROCESSING"
        busy.value = true
        keepScreenOn(true)
        val mine = System.currentTimeMillis()
        sentAt = mine
        scope.launch {
            try {
                val nodes = Wearable.getNodeClient(this@WatchActivity).connectedNodes.await()
                val node = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull()
                if (node == null) {
                    status.value = "PHONE NOT CONNECTED"; busy.value = false; keepScreenOn(false); return@launch
                }
                Wearable.getMessageClient(this@WatchActivity)
                    .sendMessage(node.id, PATH_COMMAND, text.toByteArray(Charsets.UTF_8)).await()
                delay(60_000)
                if (busy.value && sentAt == mine) {
                    status.value = "NO REPLY. IS JARVIS RUNNING ON THE PHONE?"
                    busy.value = false
                    keepScreenOn(false)
                }
            } catch (e: Exception) {
                status.value = "COULDN'T REACH PHONE"
                busy.value = false
                keepScreenOn(false)
            }
        }
    }

    override fun onDataChanged(events: DataEventBuffer) {
        for (e in events) {
            if (e.type != DataEvent.TYPE_CHANGED || e.dataItem.uri.path != PATH_REPLY) continue
            val map = DataMapItem.fromDataItem(e.dataItem).dataMap
            if (map.getLong("ts") < sentAt - 5000) continue     // an old answer
            handleReply(map)
        }
    }

    private fun handleReply(map: DataMap) {
        val text = map.getString("text") ?: return
        if (!busy.value && reply.value == text) return
        val asset: Asset? = map.getAsset("audio")
        scope.launch {
            reply.value = text
            busy.value = false
            status.value = "SPEAKING"
            val played = asset != null && playAsset(asset)
            if (!played) speak(text)
            if (status.value == "SPEAKING") status.value = "TAP TO SPEAK"
            keepScreenOn(false)
        }
    }

    private suspend fun playAsset(asset: Asset): Boolean = try {
        val bytes = withContext(Dispatchers.IO) {
            Wearable.getDataClient(this@WatchActivity).getFdForAsset(asset).await().inputStream.use { it.readBytes() }
        }
        val f = File(cacheDir, "reply.wav")
        withContext(Dispatchers.IO) { f.writeBytes(bytes) }
        playFile(f)
    } catch (e: Exception) {
        false
    }

    private suspend fun playFile(f: File): Boolean = suspendCancellableCoroutine { cont ->
        val mp = MediaPlayer()
        player = mp
        fun done(ok: Boolean) {
            try { mp.release() } catch (_: Exception) {}
            if (player === mp) player = null
            if (cont.isActive) cont.resume(ok)
        }
        try {
            mp.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            )
            mp.setDataSource(f.absolutePath)
            mp.setOnCompletionListener { done(true) }
            mp.setOnErrorListener { _, _, _ -> done(false); true }
            mp.setOnPreparedListener { it.start() }
            mp.prepareAsync()
        } catch (e: Exception) {
            done(false)
        }
    }

    private suspend fun speak(text: String) {
        val t = tts ?: return
        suspendCancellableCoroutine { cont ->
            val id = "w" + System.nanoTime()
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) { if (cont.isActive) cont.resume(Unit) }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { if (cont.isActive) cont.resume(Unit) }
            })
            if (t.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS && cont.isActive) cont.resume(Unit)
        }
    }

    private fun stopAudio() {
        try { player?.stop() } catch (_: Exception) {}
        try { tts?.stop() } catch (_: Exception) {}
    }

    companion object {
        const val PATH_COMMAND = "/jarvis/command"
        const val PATH_REPLY = "/jarvis/reply"
        const val KEY_CMD = "cmd"
    }
}

private val Orbitron = FontFamily(Font(R.font.orbitron_700, FontWeight.Bold))
private val Rajdhani = FontFamily(Font(R.font.rajdhani_600, FontWeight.SemiBold))

@Composable
private fun WatchScreen(status: String, heard: String, reply: String, busy: Boolean, onTalk: () -> Unit, onType: () -> Unit) {
    MaterialTheme {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            WatchRing(busy, Modifier.fillMaxSize().padding(3.dp))
            ScalingLazyColumn(Modifier.fillMaxSize()) {
                item {
                    Text("J.A.R.V.I.S.", fontFamily = Orbitron, fontSize = 12.sp, color = Cyan, letterSpacing = 2.sp)
                }
                item {
                    Box(
                        Modifier
                            .padding(vertical = 6.dp)
                            .size(62.dp)
                            .clip(CircleShape)
                            .background(if (busy) Amber.copy(alpha = 0.25f) else Cyan.copy(alpha = 0.18f))
                            .border(2.dp, if (busy) Amber else Cyan, CircleShape)
                            .clickable { onTalk() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(painterResource(R.drawable.ic_mic), contentDescription = "Talk", tint = if (busy) Amber else Cyan,
                            modifier = Modifier.size(28.dp))
                    }
                }
                item {
                    Text(status, fontFamily = Rajdhani, fontSize = 11.sp, color = if (busy) Amber else Dim,
                        letterSpacing = 1.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                }
                if (heard.isNotBlank()) item {
                    Text("\u201C$heard\u201D", fontFamily = Rajdhani, fontSize = 13.sp, color = Dim,
                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp))
                }
                if (reply.isNotBlank()) item {
                    Text(reply, fontFamily = Rajdhani, fontSize = 15.sp, color = Color.White,
                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp))
                }
                item {
                    Text("KEYBOARD", fontFamily = Rajdhani, fontSize = 11.sp, color = Cyan, letterSpacing = 1.5.sp,
                        modifier = Modifier.clickable { onType() }.padding(8.dp))
                }
            }
        }
    }
}

@Composable
private fun WatchRing(busy: Boolean, modifier: Modifier) {
    val inf = rememberInfiniteTransition(label = "ring")
    val rot by inf.animateFloat(0f, 360f, infiniteRepeatable(tween(if (busy) 1500 else 12000, easing = LinearEasing)), label = "rot")
    val glow by inf.animateFloat(0.3f, 0.7f, infiniteRepeatable(tween(1500), RepeatMode.Reverse), label = "glow")
    val color = if (busy) Amber else Cyan
    Canvas(modifier) {
        val r = size.minDimension / 2f
        val c = center
        drawCircle(Brush.radialGradient(listOf(color.copy(alpha = 0.12f * glow), Color.Transparent), c, r), r, c)
        drawCircle(color.copy(alpha = 0.25f), r - 2f, c, style = Stroke(1.5f))
        rotate(rot, c) {
            for (k in 0 until 3) {
                drawArc(
                    color.copy(alpha = 0.9f), startAngle = k * 120f, sweepAngle = 60f, useCenter = false,
                    topLeft = Offset(c.x - r + 8f, c.y - r + 8f), size = Size((r - 8f) * 2, (r - 8f) * 2),
                    style = Stroke(5f, cap = StrokeCap.Round)
                )
            }
        }
        rotate(-rot * 0.6f, c) {
            for (k in 0 until 24) {
                drawArc(
                    color.copy(alpha = 0.45f), startAngle = k * 15f, sweepAngle = 7f, useCenter = false,
                    topLeft = Offset(c.x - r + 20f, c.y - r + 20f), size = Size((r - 20f) * 2, (r - 20f) * 2),
                    style = Stroke(3f)
                )
            }
        }
    }
}
