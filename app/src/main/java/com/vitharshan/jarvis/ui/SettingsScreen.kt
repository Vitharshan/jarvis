package com.vitharshan.jarvis.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.vitharshan.jarvis.R
import com.vitharshan.jarvis.core.JarvisCore
import com.vitharshan.jarvis.core.Prefs
import com.vitharshan.jarvis.voice.VoiceOutput
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
    core: JarvisCore,
    resumeTick: Int,
    onBack: () -> Unit,
    requestPerms: (Array<String>) -> Unit,
    openIntent: (Intent) -> Unit,
) {
    val p = core.prefs
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    Column(
        Modifier
            .fillMaxSize()
            .background(Hud.Bg)
            .systemBarsPadding()
            .imePadding()
    ) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(painterResource(R.drawable.ic_back), contentDescription = "Back", tint = Hud.Cyan)
            }
            Text("SYSTEM SETTINGS", fontFamily = Orbitron, fontSize = 16.sp, color = Hud.Cyan, letterSpacing = 2.sp)
        }
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // ------------------------------------------------ Brain
            Section("BRAIN")
            var brain by remember { mutableStateOf(p.brain) }
            Choice("AI provider", listOf("gemini" to "Gemini (Google)", "claude" to "Claude (Anthropic)"), brain) {
                brain = it; p.brain = it
            }
            if (brain == "gemini") {
                Hint("Free key: open aistudio.google.com on any browser, sign in with your Google account, tap \"Get API key\", then copy it here.")
                PrefField("Gemini API key", p.geminiKey, password = true) { p.geminiKey = it.trim() }
                ModelPicker("Gemini model", p.geminiModel, { p.geminiModel = it }) {
                    core.gemini.listModels { id -> id.contains("flash") && !id.contains("tts") && !id.contains("image") && !id.contains("live") && !id.contains("embedding") }
                }
                Toggle("Live web search", "Lets Jarvis look up news, scores and prices. Needs billing turned on for your Google key (your AI Pro Cloud credits can cover it).", p.webSearch) { p.webSearch = it }
            } else {
                Hint("Get a key at console.anthropic.com (pay as you go, separate from a Claude subscription).")
                PrefField("Anthropic API key", p.anthropicKey, password = true) { p.anthropicKey = it.trim() }
                PrefField("Claude model", p.claudeModel) { p.claudeModel = it.trim() }
                Toggle("Live web search", "Uses Claude's built-in web search.", p.webSearch) { p.webSearch = it }
            }

            var testResult by remember { mutableStateOf("") }
            HudButton(if (testResult == "Testing…") "Testing…" else "Test connection") {
                if (testResult != "Testing…") {
                    testResult = "Testing…"
                    scope.launch { testResult = core.connectionTest() }
                }
            }
            if (testResult.isNotEmpty() && testResult != "Testing…") {
                Text(
                    testResult, color = Hud.Text, fontSize = 14.sp,
                    modifier = Modifier.fillMaxWidth().hudFrame(corner = 6.dp).padding(12.dp)
                )
            }

            // ------------------------------------------------ Voice
            Section("VOICE")
            var engine by remember { mutableStateOf(p.voiceEngine) }
            Choice("Voice engine", listOf("gemini" to "Gemini voice", "phone" to "Phone voice"), engine) {
                engine = it; p.voiceEngine = it
            }
            if (engine == "gemini") {
                Hint("Natural voice from Google, using the same Gemini key. If it's unavailable, Jarvis uses the phone voice.")
                var voice by remember { mutableStateOf(p.geminiVoice) }
                Dropdown("Gemini voice", "$voice", VoiceOutput.GEMINI_VOICES.map { it.first to "${it.first} — ${it.second}" }) {
                    voice = it; p.geminiVoice = it
                }
                PrefField("Speaking style", p.voiceStyle, singleLine = false) { p.voiceStyle = it }
                ModelPicker("Voice model", p.geminiTtsModel, { p.geminiTtsModel = it; p.ttsFormat = "" }) {
                    core.gemini.listModels { id -> id.contains("tts") }
                }
            } else {
                var pv by remember { mutableStateOf(p.phoneVoice) }
                val voices = remember { core.voice.phoneVoices() }
                Dropdown(
                    "Phone voice", pv.ifBlank { "Automatic (British)" },
                    listOf("" to "Automatic (British)") + voices.map { it.name to "${it.name} (${it.locale.displayCountry})" }
                ) { pv = it; p.phoneVoice = it; core.voice.applyPhoneVoice() }
            }
            HudButton("Test voice") {
                scope.launch { core.say("Good day, ${p.honorific}. All systems are online and at your service.") }
            }
            var lang by remember { mutableStateOf(p.speechLang) }
            Choice(
                "I speak English as",
                listOf("" to "Auto", "en-IN" to "India/SL", "en-GB" to "UK", "en-US" to "US"), lang
            ) { lang = it; p.speechLang = it }

            // ------------------------------------------------ You
            Section("ABOUT YOU")
            PrefField("Your name", p.userName) { p.userName = it.trim() }
            PrefField("Jarvis calls you", p.honorific) { p.honorific = it.trim() }
            var city by remember { mutableStateOf(p.homeCity) }
            var cityMsg by remember { mutableStateOf("") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = city, onValueChange = { city = it }, label = { Text("Home city (used if location is off)") },
                    singleLine = true, colors = hudFieldColors(), modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                HudButton("Set") {
                    scope.launch {
                        val g = core.weather.geocode(city)
                        if (g != null) {
                            p.homeCity = g.first; p.homeLat = g.second.toFloat(); p.homeLon = g.third.toFloat()
                            city = g.first; cityMsg = "Saved: ${g.first}"
                        } else cityMsg = "Couldn't find that place."
                    }
                }
            }
            if (cityMsg.isNotEmpty()) Hint(cityMsg)

            // ------------------------------------------------ Wake word
            Section("\"HEY JARVIS\"")
            Toggle("Always listen for \"Hey Jarvis\"", "Runs offline on the phone. Nothing is sent anywhere until you speak a command.", p.wakeEnabled) { p.wakeEnabled = it }
            var sens by remember { mutableFloatStateOf(p.wakeSensitivity) }
            Text("Sensitivity: ${(sens * 100).toInt()}%  (raise if he misses you, lower if he wakes by accident)", color = Hud.TextDim, fontSize = 14.sp)
            Slider(
                value = sens, onValueChange = { sens = it }, onValueChangeFinished = { p.wakeSensitivity = sens },
                colors = SliderDefaults.colors(thumbColor = Hud.Cyan, activeTrackColor = Hud.Cyan, inactiveTrackColor = Hud.CyanDim)
            )
            Toggle("Keep listening after a question", "If Jarvis asks you something, he listens for your answer without the wake word.", p.followUp) { p.followUp = it }

            // ------------------------------------------------ Proactive
            Section("ALERTS & BRIEFINGS")
            Toggle("Rain alerts", "Spoken warning when rain is likely within the next two hours.", p.rainAlerts) { p.rainAlerts = it }
            Toggle("Morning briefing", "Weather, reminders, calendar and a tip for the day.", p.morningBriefing) { p.morningBriefing = it }
            PrefField("Morning briefing time (HH:mm)", p.morningTime, keyboard = KeyboardType.Number) {
                if (Prefs.parseTime(it) != null) p.morningTime = it
            }
            Toggle("Evening briefing", "Tomorrow's weather and plans.", p.eveningBriefing) { p.eveningBriefing = it }
            PrefField("Evening briefing time (HH:mm)", p.eveningTime, keyboard = KeyboardType.Number) {
                if (Prefs.parseTime(it) != null) p.eveningTime = it
            }
            Toggle("Battery alerts", "At 20% and 10%, and when fully charged.", p.batteryAlerts) { p.batteryAlerts = it }
            Toggle("Water reminders", "Every 2 hours between 9:00 and 21:00.", p.hydration) { p.hydration = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) {
                    PrefField("Quiet from", p.quietStart, keyboard = KeyboardType.Number) { if (Prefs.parseTime(it) != null) p.quietStart = it }
                }
                Box(Modifier.weight(1f)) {
                    PrefField("Quiet until", p.quietEnd, keyboard = KeyboardType.Number) { if (Prefs.parseTime(it) != null) p.quietEnd = it }
                }
            }
            Hint("During quiet hours alerts are silent notifications only. Reminders you set still speak.")

            // ------------------------------------------------ Permissions
            Section("PERMISSIONS")
            androidx.compose.runtime.key(resumeTick) {
                PermissionRows(ctx, requestPerms, openIntent)
            }

            // ------------------------------------------------ Memory
            Section("WHAT JARVIS REMEMBERS")
            var mem by remember { mutableStateOf(p.memories) }
            if (mem.isEmpty()) Hint("Nothing yet. Say \"Jarvis, remember that I prefer tea\".")
            mem.forEach { fact ->
                Row(Modifier.fillMaxWidth().hudFrame(corner = 6.dp).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(fact, color = Hud.Text, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    Text("FORGET", color = Hud.Red, fontSize = 12.sp, modifier = Modifier.clickable {
                        p.memories = p.memories.filterNot { it == fact }; mem = p.memories
                    }.padding(6.dp))
                }
            }
            Spacer(Modifier.height(30.dp))
        }
    }
}

@Composable
private fun PermissionRows(ctx: Context, requestPerms: (Array<String>) -> Unit, openIntent: (Intent) -> Unit) {
    val pkg = Uri.parse("package:" + ctx.packageName)
    fun has(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    PermRow("Microphone", "To hear \"Hey Jarvis\" and your commands", has(Manifest.permission.RECORD_AUDIO)) {
        requestPerms(arrayOf(Manifest.permission.RECORD_AUDIO))
    }
    if (Build.VERSION.SDK_INT >= 33) {
        PermRow("Notifications", "For reminders and alerts (also shown on your watch)", has(Manifest.permission.POST_NOTIFICATIONS)) {
            requestPerms(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
    }
    PermRow("Location", "For local weather and rain alerts", has(Manifest.permission.ACCESS_COARSE_LOCATION)) {
        requestPerms(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }
    PermRow("Contacts", "To call or message people by name", has(Manifest.permission.READ_CONTACTS)) {
        requestPerms(arrayOf(Manifest.permission.READ_CONTACTS))
    }
    PermRow("Phone calls", "To place calls directly", has(Manifest.permission.CALL_PHONE)) {
        requestPerms(arrayOf(Manifest.permission.CALL_PHONE))
    }
    PermRow("Calendar", "For briefings and \"what's on today?\"", has(Manifest.permission.READ_CALENDAR)) {
        requestPerms(arrayOf(Manifest.permission.READ_CALENDAR))
    }
    PermRow("Display over other apps", "Lets Jarvis open apps, alarms and calls from the background", Settings.canDrawOverlays(ctx)) {
        openIntent(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg))
    }
    val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
    PermRow("Unrestricted battery", "Stops Android from putting Jarvis to sleep", pm.isIgnoringBatteryOptimizations(ctx.packageName)) {
        openIntent(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg))
    }
    if (Build.VERSION.SDK_INT >= 31) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager
        PermRow("Exact alarms", "So reminders fire on the minute", am.canScheduleExactAlarms()) {
            openIntent(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg))
        }
    }
    Hint("Samsung tip: Settings > Battery > Background usage limits > Never sleeping apps > add Jarvis. Without this, One UI may stop Jarvis overnight.")
    HudButton("Open Jarvis app info") {
        openIntent(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg))
    }
}

@Composable
private fun PermRow(title: String, sub: String, granted: Boolean, onGrant: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().hudFrame(corner = 6.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Hud.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(sub, color = Hud.TextDim, fontSize = 13.sp)
        }
        if (granted) Text("ACTIVE", color = Hud.Green, fontSize = 12.sp, letterSpacing = 1.sp)
        else HudButton("GRANT", onGrant)
    }
}

@Composable
private fun Section(title: String) {
    Spacer(Modifier.height(8.dp))
    Text(title, fontFamily = Orbitron, fontSize = 12.sp, letterSpacing = 2.sp, color = Hud.Cyan)
    Box(Modifier.fillMaxWidth().height(1.dp).background(Hud.CyanDim))
}

@Composable
private fun Hint(text: String) {
    Text(text, color = Hud.TextDim, fontSize = 13.sp)
}

@Composable
private fun Toggle(title: String, sub: String, initial: Boolean, onChange: (Boolean) -> Unit) {
    var on by remember { mutableStateOf(initial) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Hud.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(sub, color = Hud.TextDim, fontSize = 13.sp)
        }
        Switch(
            checked = on, onCheckedChange = { on = it; onChange(it) },
            colors = SwitchDefaults.colors(
                checkedThumbColor = Hud.Bg, checkedTrackColor = Hud.Cyan,
                uncheckedThumbColor = Hud.TextDim, uncheckedTrackColor = Hud.BgLift, uncheckedBorderColor = Hud.CyanDim
            )
        )
    }
}

@Composable
private fun PrefField(
    label: String, initial: String, password: Boolean = false, singleLine: Boolean = true,
    keyboard: KeyboardType = KeyboardType.Text, onChange: (String) -> Unit,
) {
    var v by remember { mutableStateOf(initial) }
    OutlinedTextField(
        value = v,
        onValueChange = { v = it; onChange(it) },
        label = { Text(label) },
        singleLine = singleLine,
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else keyboard),
        colors = hudFieldColors(),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun Choice(title: String, options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Column {
        Text(title, color = Hud.TextDim, fontSize = 13.sp)
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { (id, label) ->
                val on = id == selected
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (on) Hud.Cyan else Hud.Panel)
                        .border(1.dp, if (on) Hud.Cyan else Hud.CyanDim, RoundedCornerShape(6.dp))
                        .clickable { onSelect(id) }
                        .padding(vertical = 10.dp, horizontal = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(label, color = if (on) Hud.Bg else Hud.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun Dropdown(title: String, current: String, items: List<Pair<String, String>>, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Column(
            Modifier.fillMaxWidth().hudFrame(corner = 6.dp).clickable { open = true }.padding(12.dp)
        ) {
            Text(title, color = Hud.TextDim, fontSize = 13.sp)
            Text("$current  ▾", color = Hud.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            items.forEach { (id, label) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { open = false; onSelect(id) })
            }
        }
    }
}

@Composable
private fun ModelPicker(title: String, initial: String, onPick: (String) -> Unit, load: suspend () -> List<String>) {
    var value by remember { mutableStateOf(initial) }
    var options by remember { mutableStateOf<List<String>>(emptyList()) }
    var open by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    Box {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = value, onValueChange = { value = it; onPick(it.trim()) }, label = { Text(title) },
                singleLine = true, colors = hudFieldColors(), modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            HudButton("List") {
                scope.launch {
                    msg = "Loading…"
                    options = try { load() } catch (e: Exception) { emptyList() }
                    msg = if (options.isEmpty()) "Couldn't load models. Check the key." else ""
                    open = options.isNotEmpty()
                }
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { id ->
                DropdownMenuItem(text = { Text(id) }, onClick = { open = false; value = id; onPick(id) })
            }
        }
    }
    if (msg.isNotEmpty()) Hint(msg)
}

@Composable
fun HudButton(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0x332FE6FF))
            .border(1.dp, Hud.Cyan, RoundedCornerShape(6.dp))
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label.uppercase(), color = Hud.Cyan, fontSize = 13.sp, letterSpacing = 1.5.sp, fontWeight = FontWeight.Bold)
    }
}
