package com.vitharshan.jarvis.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vitharshan.jarvis.R
import com.vitharshan.jarvis.core.JState
import com.vitharshan.jarvis.core.JarvisCore
import com.vitharshan.jarvis.core.Line
import com.vitharshan.jarvis.proactive.WeatherService
import com.vitharshan.jarvis.proactive.WeatherSnapshot
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun HudScreen(core: JarvisCore, onSettings: () -> Unit) {
    val state by core.state.collectAsState()
    val lines by core.lines.collectAsState()
    val level by core.ears.level.collectAsState()
    val partial by core.ears.partial.collectAsState()
    val wake by core.wakeStatus.collectAsState()
    val battery by core.battery.collectAsState()
    val reminders by core.reminders.items.collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var weather by remember { mutableStateOf<WeatherSnapshot?>(core.weather.last) }

    LaunchedEffect(Unit) {
        while (true) { now = System.currentTimeMillis(); delay(1000) }
    }
    LaunchedEffect(Unit) {
        while (true) { weather = core.weather.current(20); delay(10 * 60_000L) }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.radialGradient(listOf(Color(0xFF07202B), Hud.Bg), radius = 1400f))
    ) {
        HudBackdrop(Modifier.fillMaxSize())
        Column(
            Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp)
        ) {
            TopBar(now, battery, weather, onSettings)
            if (!core.prefs.hasBrainKey) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "Add your free Gemini key in Settings to activate my brain, ${core.prefs.honorific}.",
                    color = Hud.Amber, fontSize = 15.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .hudFrame(Hud.Amber)
                        .clickable { onSettings() }
                        .padding(12.dp)
                )
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                HudCore(
                    state, level,
                    Modifier
                        .size(300.dp)
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { core.talk() }
                )
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        when (state) {
                            JState.IDLE -> "STANDING BY"
                            JState.LISTENING -> "LISTENING"
                            JState.THINKING -> "PROCESSING"
                            JState.SPEAKING -> "SPEAKING"
                        },
                        fontFamily = Orbitron, fontSize = 11.sp, letterSpacing = 2.sp,
                        color = Hud.Bg.copy(alpha = 0.85f), fontWeight = FontWeight.Bold
                    )
                }
            }
            Text(
                text = when {
                    partial.isNotBlank() -> "\u201C$partial\u201D"
                    state == JState.IDLE -> when (wake) {
                        "listening" -> "Say \"Hey Jarvis\" or tap the core"
                        "missing" -> "Wake word unavailable. Tap the core to talk"
                        "no-mic" -> "Microphone permission needed (Settings)"
                        else -> "Tap the core to talk"
                    }
                    else -> ""
                },
                color = Hud.TextDim, fontSize = 15.sp, textAlign = TextAlign.Center,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
            )
            InfoStrip(weather, reminders.firstOrNull()?.let {
                SimpleDateFormat("EEE HH:mm", Locale.ENGLISH).format(Date(it.at)) + "  " + it.text
            }, wake)
            Spacer(Modifier.height(10.dp))
            Transcript(lines, Modifier.fillMaxWidth().height(180.dp))
            Spacer(Modifier.height(10.dp))
            InputBar(state, onSend = { t -> core.scope.launch { core.handleText(t, speakAloud = true) } }, onMic = { core.talk() })
            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun TopBar(now: Long, battery: Pair<Int, Boolean>, w: WeatherSnapshot?, onSettings: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("J.A.R.V.I.S.", fontFamily = Orbitron, fontSize = 20.sp, color = Hud.Cyan, letterSpacing = 3.sp)
            Text(
                "PERSONAL ASSISTANT  //  ONLINE", fontFamily = Rajdhani, fontSize = 11.sp,
                color = Hud.TextDim, letterSpacing = 2.sp
            )
        }
        IconButton(onClick = onSettings) {
            Icon(painterResource(R.drawable.ic_settings), contentDescription = "Settings", tint = Hud.Cyan)
        }
    }
    Spacer(Modifier.height(10.dp))
    Row(
        Modifier.fillMaxWidth().hudFrame().padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                SimpleDateFormat("HH:mm", Locale.ENGLISH).format(Date(now)),
                fontFamily = Rajdhani, fontWeight = FontWeight.Bold, fontSize = 40.sp, color = Hud.Text,
                style = TextStyle(lineHeight = 40.sp)
            )
            Text(
                SimpleDateFormat("EEEE, d MMMM", Locale.ENGLISH).format(Date(now)).uppercase(),
                fontSize = 12.sp, color = Hud.TextDim, letterSpacing = 1.5.sp
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            if (w != null) {
                Text("${w.tempC.roundToInt()}°C", fontWeight = FontWeight.Bold, fontSize = 26.sp, color = Hud.Cyan)
                Text(
                    WeatherService.describe(w.code).uppercase() + "  ·  " + w.place.uppercase().take(16),
                    fontSize = 11.sp, color = Hud.TextDim, letterSpacing = 1.sp
                )
            }
            val (pct, charging) = battery
            if (pct >= 0) {
                Text(
                    "PWR $pct%" + if (charging) " ⚡" else "",
                    fontSize = 12.sp, letterSpacing = 1.5.sp,
                    color = if (pct <= 20 && !charging) Hud.Red else Hud.TextDim
                )
            }
        }
    }
}

@Composable
private fun InfoStrip(w: WeatherSnapshot?, nextReminder: String?, wake: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val rain = w?.let { WeatherService.rainChanceNextHours(it, 3) }
        Chip("RAIN 3H", if (rain != null) "$rain%" else "--", if ((rain ?: 0) >= 60) Hud.Amber else Hud.Cyan, Modifier.weight(1f))
        Chip("WAKE", when (wake) { "listening" -> "ON"; "paused" -> "BUSY"; "off" -> "OFF"; else -> "N/A" },
            if (wake == "listening" || wake == "paused") Hud.Green else Hud.TextDim, Modifier.weight(1f))
        Chip("NEXT", nextReminder ?: "No reminders", Hud.Cyan, Modifier.weight(2.2f))
    }
}

@Composable
private fun Chip(label: String, value: String, color: Color, modifier: Modifier) {
    Column(modifier.hudFrame(corner = 8.dp).padding(horizontal = 10.dp, vertical = 6.dp)) {
        Text(label, fontSize = 10.sp, color = Hud.TextDim, letterSpacing = 1.5.sp)
        Text(value, fontSize = 14.sp, color = color, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Transcript(lines: List<Line>, modifier: Modifier) {
    val listState = rememberLazyListState()
    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) listState.animateScrollToItem(lines.size - 1)
    }
    Box(modifier.hudFrame().padding(horizontal = 12.dp, vertical = 8.dp)) {
        if (lines.isEmpty()) {
            Text(
                "Systems online. Awaiting your command.",
                color = Hud.TextDim, fontSize = 15.sp, modifier = Modifier.align(Alignment.Center)
            )
        }
        LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(lines) { l ->
                Row {
                    Text(
                        when { l.system -> "SYS  "; l.fromUser -> "YOU  "; else -> "JARVIS  " },
                        fontFamily = Orbitron, fontSize = 9.sp, letterSpacing = 1.sp,
                        color = when { l.system -> Hud.Amber; l.fromUser -> Hud.TextDim; else -> Hud.Cyan },
                        modifier = Modifier.width(62.dp).padding(top = 4.dp)
                    )
                    Text(
                        l.text,
                        color = when { l.system -> Hud.Amber; l.fromUser -> Hud.TextDim; else -> Hud.Text },
                        fontSize = if (l.system) 13.sp else 15.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun InputBar(state: JState, onSend: (String) -> Unit, onMic: () -> Unit) {
    var text by remember { mutableStateOf("") }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            placeholder = { Text("Type a command…") },
            singleLine = true,
            colors = hudFieldColors(),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = {
                if (text.isNotBlank()) { onSend(text.trim()); text = "" }
            }),
            trailingIcon = {
                IconButton(onClick = { if (text.isNotBlank()) { onSend(text.trim()); text = "" } }) {
                    Icon(painterResource(R.drawable.ic_send), contentDescription = "Send", tint = Hud.Cyan)
                }
            },
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(12.dp))
        val active = state == JState.LISTENING || state == JState.SPEAKING
        Box(
            Modifier
                .size(60.dp)
                .clip(CircleShape)
                .background(if (active) Hud.Cyan else Hud.Panel)
                .border(2.dp, Hud.Cyan, CircleShape)
                .clickable { onMic() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painterResource(R.drawable.ic_mic), contentDescription = "Talk",
                tint = if (active) Hud.Bg else Hud.Cyan, modifier = Modifier.size(28.dp)
            )
        }
    }
}

/** Faint grid and a slow scan line behind everything. */
@Composable
private fun HudBackdrop(modifier: Modifier) {
    val inf = rememberInfiniteTransition(label = "bg")
    val scan by inf.animateFloat(0f, 1f, infiniteRepeatable(tween(7000, easing = LinearEasing)), label = "scan")
    Canvas(modifier) {
        val step = 36.dp.toPx()
        var x = 0f
        while (x < size.width) { drawLine(Hud.CyanFaint, Offset(x, 0f), Offset(x, size.height), 1f); x += step }
        var y = 0f
        while (y < size.height) { drawLine(Hud.CyanFaint, Offset(0f, y), Offset(size.width, y), 1f); y += step }
        val sy = scan * size.height
        drawRect(
            Brush.verticalGradient(listOf(Color.Transparent, Hud.Cyan.copy(alpha = 0.06f), Color.Transparent), sy - 60f, sy + 60f),
            topLeft = Offset(0f, sy - 60f),
            size = androidx.compose.ui.geometry.Size(size.width, 120f)
        )
    }
}
