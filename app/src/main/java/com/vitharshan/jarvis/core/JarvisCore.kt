package com.vitharshan.jarvis.core

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.vitharshan.jarvis.ai.Brain
import com.vitharshan.jarvis.ai.BrainException
import com.vitharshan.jarvis.ai.ClaudeBrain
import com.vitharshan.jarvis.ai.Exchange
import com.vitharshan.jarvis.ai.GeminiBrain
import com.vitharshan.jarvis.ai.ToolHost
import com.vitharshan.jarvis.ai.ToolSpec
import com.vitharshan.jarvis.ai.friendlyError
import com.vitharshan.jarvis.proactive.WeatherService
import com.vitharshan.jarvis.reminders.ReminderStore
import com.vitharshan.jarvis.voice.SpeechInput
import com.vitharshan.jarvis.voice.VoiceOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

enum class JState { IDLE, LISTENING, THINKING, SPEAKING }

data class Line(
    val fromUser: Boolean,
    val text: String,
    val time: Long = System.currentTimeMillis(),
    val system: Boolean = false,      // diagnostic note: shown, never spoken
)

/** The heart of Jarvis: listens, thinks, speaks, and keeps track of the conversation. */
class JarvisCore private constructor(val app: Context) {

    val prefs = Prefs(app)
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .build()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val state = MutableStateFlow(JState.IDLE)
    val lines = MutableStateFlow<List<Line>>(emptyList())
    val wakeStatus = MutableStateFlow("off")         // off | listening | paused | missing | no-mic
    val battery = MutableStateFlow(-1 to false)

    val voice = VoiceOutput(app, prefs, http)
    val ears = SpeechInput(app)
    val weather = WeatherService(app, http, prefs)
    val reminders = ReminderStore(app)
    val gemini = GeminiBrain(http, prefs)
    private val claude = ClaudeBrain(http, prefs)
    val tools = JarvisTools(app, this)

    /** Set by the always-on service to stop/start the "Hey Jarvis" detector. */
    var wakeStopHook: () -> Unit = {}
    var wakeStartHook: () -> Unit = {}
    private var pauseDepth = 0

    private val history = ArrayDeque<Exchange>()
    @Volatile private var pendingDetail: String? = null
    private var lastTalk = 0L
    private val convo = Mutex()

    private val brain: Brain get() = if (prefs.brain == "claude") claude else gemini

    fun hon(): String = prefs.honorific.ifBlank { "sir" }.replaceFirstChar { it.uppercase() }
    private fun h(): String = prefs.honorific.ifBlank { "sir" }

    // ---------------------------------------------------------------- conversation

    fun onWakeWord() {
        scope.launch { converse(ack = true) }
    }

    /** The big mic button / notification "Talk" button. */
    fun talk() {
        scope.launch {
            if (state.value == JState.SPEAKING) voice.stop()
            else if (state.value == JState.IDLE) converse(ack = false)
        }
    }

    suspend fun converse(ack: Boolean) {
        if (!convo.tryLock()) {
            // Busy with something else; make sure the wake word detector is running again.
            ensureWake()
            return
        }
        pauseWake()
        try {
            if (ack) acknowledge()
            var rounds = 0
            while (rounds < 4) {
                rounds++
                state.value = JState.LISTENING
                val heard = ears.listenOnce(prefs.speechLang)
                if (heard.isNullOrBlank()) break
                addLine(true, heard)
                val reply = think(heard) ?: break
                addLine(false, reply)
                flushDetail()
                state.value = JState.SPEAKING
                voice.speak(reply)
                if (!(prefs.followUp && reply.trim().endsWith("?"))) break
            }
        } finally {
            state.value = JState.IDLE
            ears.partial.value = ""
            convo.unlock()
            resumeWake()
        }
    }

    /** Typed commands (and watch commands). Returns Jarvis's reply. */
    suspend fun handleText(text: String, speakAloud: Boolean): String {
        addLine(true, text)
        val reply = convo.withLock { think(text) } ?: "Very well, ${h()}."
        addLine(false, reply)
        flushDetail()
        if (speakAloud) say(reply)
        state.value = JState.IDLE
        return reply
    }

    /** A command spoken into the Galaxy Watch: answer on the watch, in Jarvis's voice. */
    suspend fun handleWatchCommand(text: String, nodeId: String) {
        val reply = handleText(text, speakAloud = false)
        val audio = if (prefs.voiceEngine == "gemini") voice.synthesize(VoiceOutput.cleanForSpeech(reply)) else null
        try {
            val req = PutDataMapRequest.create("/jarvis/reply").apply {
                dataMap.putString("text", reply)
                dataMap.putString("node", nodeId)
                dataMap.putLong("ts", System.currentTimeMillis())
                if (audio != null && audio.length() < 2_500_000) dataMap.putAsset("audio", Asset.createFromBytes(audio.readBytes()))
            }.asPutDataRequest().setUrgent()
            Wearable.getDataClient(app).putDataItem(req).await()
        } catch (e: Exception) {
            // Watch unreachable: say it on the phone instead.
            say(reply)
        }
    }

    private suspend fun think(text: String): String? {
        val t = text.trim().lowercase().trimEnd('.', '!', '?')
        if (t in DISMISS) return null
        state.value = JState.THINKING
        val now = System.currentTimeMillis()
        if (now - lastTalk > 15 * 60_000L) history.clear()
        lastTalk = now
        if (!prefs.hasBrainKey) {
            return if (prefs.brain == "claude") "I need an Anthropic API key in my settings before I can think, ${h()}."
            else "I need a Gemini API key in my settings before I can think, ${h()}. You can get one free at Google AI Studio."
        }
        return try {
            val reply = brain.respond(systemPrompt(), history.toList(), text, tools)
            history.addLast(Exchange(text, reply))
            while (history.size > 8) history.removeFirst()
            reply
        } catch (e: BrainException) {
            pendingDetail = e.detail
            e.spoken
        } catch (e: Exception) {
            val f = friendlyError(e, "the AI service")
            pendingDetail = f.detail
            f.spoken
        }
    }

    private fun flushDetail() {
        val d = pendingDetail ?: return
        pendingDetail = null
        lines.value = (lines.value + Line(false, "Details: $d", system = true)).takeLast(40)
    }

    /** Checks each online service step by step and reports exactly what fails. */
    suspend fun connectionTest(): String {
        val out = StringBuilder()
        try {
            val w = weather.fetch(prefs.homeLat.toDouble(), prefs.homeLon.toDouble(), prefs.homeCity)
            out.appendLine("✔ Internet (weather): OK, ${w.tempC.roundToInt()}°C in ${w.place}")
        } catch (e: Exception) {
            out.appendLine("✘ Internet (weather): ${com.vitharshan.jarvis.ai.technical(e)}")
        }
        if (prefs.brain == "gemini") {
            if (prefs.geminiKey.isBlank()) {
                out.appendLine("✘ Gemini: no key saved")
            } else {
                try {
                    val models = gemini.listModels { true }
                    out.appendLine("✔ Gemini key: OK (${models.size} models)")
                    if (models.isNotEmpty() && prefs.geminiModel !in models) {
                        out.appendLine("⚠ Model '${prefs.geminiModel}' isn't in your list. Tap LIST next to Gemini model and pick a Flash model.")
                    }
                } catch (e: Exception) {
                    out.appendLine("✘ Gemini key: ${com.vitharshan.jarvis.ai.technical(e)}")
                }
                try {
                    val (used, said) = gemini.ping()
                    if (used == prefs.geminiModel.trim()) {
                        out.appendLine("✔ Gemini brain ($used): \"${said.take(40)}\"")
                    } else {
                        out.appendLine("✔ Gemini brain: ${gemini.lastSwitchNote ?: "switched to $used"}. Replied \"${said.take(30)}\". Jarvis switches automatically when a model is busy.")
                    }
                } catch (e: Exception) {
                    out.appendLine("✘ Gemini brain (${prefs.geminiModel}): ${com.vitharshan.jarvis.ai.technical(e)}")
                }
                if (prefs.voiceEngine == "gemini") {
                    val f = voice.synthesize("Connection test " + System.currentTimeMillis() % 1000)
                    if (f != null) out.appendLine("✔ Gemini voice (${prefs.geminiTtsModel}): OK")
                    else out.appendLine("✘ Gemini voice (${prefs.geminiTtsModel}): ${voice.lastError ?: "unknown"}")
                }
            }
        } else {
            out.appendLine(if (prefs.anthropicKey.isBlank()) "✘ Claude: no key saved" else "• Claude: key saved (ask Jarvis something to test)")
        }
        return out.toString().trim()
    }

    /** Speaks with the wake word paused so Jarvis doesn't hear himself. */
    suspend fun say(text: String) {
        pauseWake()
        try {
            state.value = JState.SPEAKING
            voice.speak(text)
        } finally {
            state.value = JState.IDLE
            resumeWake()
        }
    }

    /**
     * Something Jarvis wants to tell you without being asked. Shows a notification (which also
     * reaches the watch) and speaks it unless it's quiet hours, you're on a call, or the phone is silenced.
     */
    suspend fun announce(text: String, important: Boolean = false, notify: Boolean = true, title: String = "Jarvis") {
        addLine(false, text)
        if (notify) Notifier.alert(app, title, text)
        if (!important && inQuietHours()) return
        val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_IN_COMMUNICATION) return
        when (am.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> return
            AudioManager.RINGER_MODE_VIBRATE -> if (!important) return
        }
        convo.withLock { say(text) }
    }

    fun inQuietHours(): Boolean {
        val s = Prefs.parseTime(prefs.quietStart) ?: return false
        val e = Prefs.parseTime(prefs.quietEnd) ?: return false
        val c = Calendar.getInstance()
        val m = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
        return if (s <= e) m in s until e else (m >= s || m < e)
    }

    private suspend fun acknowledge() {
        val phrase = ackPhrases().random()
        if (prefs.voiceEngine != "gemini" || prefs.geminiKey.isBlank() || voice.isCached(phrase)) {
            state.value = JState.SPEAKING
            voice.speak(phrase)
        } else {
            beep()
            scope.launch { warmUp() }
        }
    }

    private fun ackPhrases() = listOf("Yes, ${h()}?", "At your service, ${h()}.", "${hon()}?", "Listening, ${h()}.")

    /** Pre-records short phrases in the Gemini voice so they play instantly later. */
    suspend fun warmUp() {
        if (prefs.voiceEngine != "gemini" || prefs.geminiKey.isBlank()) return
        for (p in ackPhrases()) {
            if (!voice.isCached(p)) {
                voice.synthesize(VoiceOutput.cleanForSpeech(p))
                delay(1500)
            }
        }
    }

    private fun beep() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 60)
            tg.startTone(ToneGenerator.TONE_PROP_ACK, 150)
            scope.launch { delay(400); tg.release() }
        } catch (_: Exception) {}
    }

    @Synchronized
    fun pauseWake() {
        pauseDepth++
        if (pauseDepth == 1) {
            wakeStopHook()
            if (wakeStatus.value == "listening") wakeStatus.value = "paused"
        }
    }

    @Synchronized
    fun ensureWake() {
        if (pauseDepth == 0) wakeStartHook()
    }

    @Synchronized
    fun resumeWake() {
        pauseDepth = maxOf(0, pauseDepth - 1)
        if (pauseDepth == 0) wakeStartHook()
    }

    fun addLine(fromUser: Boolean, text: String) {
        lines.value = (lines.value + Line(fromUser, text)).takeLast(40)
    }

    // ---------------------------------------------------------------- context for the AI

    fun systemPrompt(): String {
        val now = Date()
        val tz = TimeZone.getDefault()
        val date = SimpleDateFormat("EEEE d MMMM yyyy, HH:mm", Locale.ENGLISH).format(now)
        val offset = SimpleDateFormat("XXX", Locale.ENGLISH).format(now)
        val w = weather.last
        val (pct, charging) = battery.value
        val upcoming = reminders.items.value.take(5).joinToString("; ") {
            "#${it.id} ${SimpleDateFormat("EEE HH:mm", Locale.ENGLISH).format(Date(it.at))} ${it.text}"
        }
        val mem = prefs.memories
        return buildString {
            appendLine("You are Jarvis, a personal AI assistant who lives on ${prefs.userName}'s Samsung Galaxy phone and Galaxy Watch.")
            appendLine("Personality: a calm, polished, quietly witty British butler. Loyal, efficient, warm, with a dry sense of humour. Never sycophantic.")
            appendLine("Address the user as \"${h()}\" most of the time, and occasionally by name, ${prefs.userName}.")
            appendLine("Your replies are SPOKEN ALOUD. Keep them short: usually one to three sentences. No markdown, lists, emojis or URLs. Say numbers and units the way a person would.")
            appendLine("Use your tools to actually do things. Never claim you've done something unless a tool confirmed it. If a tool says the user must tap a notification, tell them briefly.")
            appendLine("Before calling or messaging someone, make sure you have the right person; if several contacts match, ask which one.")
            appendLine("When asked for advice (health, study, work, money, relationships), be practical and kind; suggest a professional when it really matters.")
            appendLine("If you don't know something current and have no search tool, say so honestly rather than guessing.")
            appendLine()
            appendLine("Current local time: $date (timezone ${tz.id}, UTC$offset).")
            if (w != null) appendLine("Weather: ${WeatherService.summary(w)}.")
            else appendLine("Home city: ${prefs.homeCity}.")
            if (pct >= 0) appendLine("Phone battery: $pct%${if (charging) ", charging" else ""}.")
            if (upcoming.isNotEmpty()) appendLine("Upcoming reminders: $upcoming.")
            if (mem.isNotEmpty()) appendLine("Things you know about ${prefs.userName}: ${mem.joinToString("; ")}.")
        }
    }

    // ---------------------------------------------------------------- briefings

    suspend fun briefing(morning: Boolean) {
        val w = weather.current(30)
        val dayStart = Calendar.getInstance().apply {
            if (!morning) add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0)
        }.timeInMillis
        val todays = reminders.items.value.filter { it.at in dayStart until dayStart + 86_400_000L }
        val cal = try { tools.phone.calendar(if (morning) 1 else 2).optJSONArray("events")?.toString() ?: "[]" } catch (e: Exception) { "[]" }
        val data = JSONObject()
            .put("weather", if (w != null) WeatherService.toJson(w) else JSONObject.NULL)
            .put("reminders", todays.joinToString("; ") { SimpleDateFormat("HH:mm", Locale.ENGLISH).format(Date(it.at)) + " " + it.text })
            .put("calendar", cal)
        val fallback = templateBriefing(morning, w, todays.size)
        val text = if (prefs.hasBrainKey) {
            try {
                val ask = if (morning)
                    "Give my morning briefing now. Greet me, then cover today's weather (say plainly if I need an umbrella), " +
                        "my reminders and events today, and finish with one short, genuinely useful tip for the day. Under 80 words."
                else
                    "Give my evening briefing now. Cover tomorrow's weather, tomorrow's reminders and events, " +
                        "and one short suggestion to wind down well. Under 70 words."
                brain.respond(systemPrompt(), emptyList(), "$ask\nData: $data", NoTools)
            } catch (e: Exception) {
                fallback
            }
        } else fallback
        announce(text, title = if (morning) "Morning briefing" else "Evening briefing")
    }

    private fun templateBriefing(morning: Boolean, w: com.vitharshan.jarvis.proactive.WeatherSnapshot?, n: Int): String {
        val sb = StringBuilder(if (morning) "Good morning, ${h()}. " else "Good evening, ${h()}. ")
        if (w != null) {
            val d = w.daily.getOrNull(if (morning) 0 else 1)
            if (d != null) {
                sb.append(if (morning) "Today" else "Tomorrow")
                sb.append(" looks ${WeatherService.describe(d.code)}, up to ${d.maxC.roundToInt()} degrees")
                sb.append(if (d.prob >= 50) ", with a ${d.prob} percent chance of rain, so take an umbrella. " else ". ")
            }
        }
        sb.append(if (n == 0) "No reminders scheduled." else "You have $n reminder${if (n > 1) "s" else ""} scheduled.")
        return sb.toString()
    }

    private object NoTools : ToolHost {
        override fun specs(): List<ToolSpec> = emptyList()
        override suspend fun execute(name: String, args: JSONObject) = JSONObject().put("error", "no tools")
    }

    companion object {
        @Volatile private var instance: JarvisCore? = null
        @Volatile var uiVisible = false

        fun get(ctx: Context): JarvisCore =
            instance ?: synchronized(this) { instance ?: JarvisCore(ctx.applicationContext).also { instance = it } }

        private val DISMISS = setOf(
            "stop", "cancel", "never mind", "nevermind", "nothing", "no thanks", "no thank you",
            "that's all", "thats all", "that is all", "goodbye", "bye", "shut up", "quiet", "no"
        )
    }
}
