package com.vitharshan.jarvis.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import com.vitharshan.jarvis.core.JState
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** The animated holographic core: rotating rings that react to listening, thinking and speaking. */
@Composable
fun HudCore(state: JState, level: Float, modifier: Modifier = Modifier) {
    val inf = rememberInfiniteTransition(label = "core")
    val rotSlow by inf.animateFloat(0f, 360f, infiniteRepeatable(tween(30000, easing = LinearEasing)), label = "slow")
    val rotMid by inf.animateFloat(360f, 0f, infiniteRepeatable(tween(18000, easing = LinearEasing)), label = "mid")
    val rotFast by inf.animateFloat(0f, 360f, infiniteRepeatable(tween(8000, easing = LinearEasing)), label = "fast")
    val rotSpin by inf.animateFloat(0f, 360f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "spin")
    val pulse by inf.animateFloat(
        0f, 1f, infiniteRepeatable(tween(1600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "pulse"
    )
    val talk by inf.animateFloat(0f, 1f, infiniteRepeatable(tween(230), RepeatMode.Reverse), label = "talk")
    val scan by inf.animateFloat(0f, 1f, infiniteRepeatable(tween(3200, easing = LinearEasing)), label = "scan")
    val lvl by animateFloatAsState(level, tween(110), label = "lvl")

    val accent = when (state) {
        JState.THINKING -> Hud.Amber
        else -> Hud.Cyan
    }
    val energy = when (state) {
        JState.IDLE -> 0.15f + pulse * 0.1f
        JState.LISTENING -> 0.45f + lvl * 0.55f
        JState.THINKING -> 0.5f + pulse * 0.3f
        JState.SPEAKING -> 0.55f + talk * 0.4f
    }

    Canvas(modifier) {
        val c = center
        val r = size.minDimension / 2f

        // ambient glow
        drawCircle(
            Brush.radialGradient(listOf(accent.copy(alpha = 0.10f + energy * 0.12f), Color.Transparent), c, r),
            r, c
        )

        // crosshair
        val gap = r * 0.36f
        drawLine(accent.copy(alpha = 0.18f), Offset(c.x - r, c.y), Offset(c.x - gap, c.y), 1f)
        drawLine(accent.copy(alpha = 0.18f), Offset(c.x + gap, c.y), Offset(c.x + r, c.y), 1f)
        drawLine(accent.copy(alpha = 0.18f), Offset(c.x, c.y - r), Offset(c.x, c.y - gap), 1f)
        drawLine(accent.copy(alpha = 0.18f), Offset(c.x, c.y + gap), Offset(c.x, c.y + r), 1f)

        // 1) outer tick ring
        rotate(rotSlow, c) {
            for (i in 0 until 120) {
                val a = i * 3f
                val major = i % 10 == 0
                val len = if (major) r * 0.07f else r * 0.03f
                drawLine(
                    accent.copy(alpha = if (major) 0.9f else 0.35f),
                    polar(c, r * 0.97f, a), polar(c, r * 0.97f - len, a),
                    if (major) 2.5f else 1.2f
                )
            }
        }

        // 2) thin ring + scanning sweep
        drawCircle(accent.copy(alpha = 0.30f), r * 0.86f, c, style = Stroke(1.2f))
        arc(accent.copy(alpha = 0.55f), c, r * 0.86f, scan * 360f, 40f, 3f)

        // 3) dashed ring, counter-rotating
        rotate(rotMid, c) {
            for (k in 0 until 36) arc(accent.copy(alpha = 0.55f), c, r * 0.78f, k * 10f, 5.5f, r * 0.03f, StrokeCap.Butt)
        }

        // 4) three bold arcs (spin fast while thinking)
        rotate(if (state == JState.THINKING) rotSpin else rotFast, c) {
            for (k in 0 until 3) arc(accent.copy(alpha = 0.95f), c, r * 0.68f, k * 120f, 72f, r * 0.045f)
        }

        // 5) inner segmented ring
        rotate(-rotSlow * 2f, c) {
            for (k in 0 until 4) arc(accent.copy(alpha = 0.7f), c, r * 0.56f, k * 90f + 10f, 70f, 2.2f)
        }

        // 6) audio bars around the core
        val bars = 48
        for (i in 0 until bars) {
            val a = i * (360f / bars)
            val wobble = (sin((i * 0.9f + talk * 6f + lvl * 9f).toDouble()).toFloat() + 1f) / 2f
            val h = r * (0.03f + energy * 0.10f * (0.4f + 0.6f * wobble))
            drawLine(accent.copy(alpha = 0.25f + energy * 0.5f), polar(c, r * 0.44f, a), polar(c, r * 0.44f + h, a), 2.2f, StrokeCap.Round)
        }

        // 7) glowing core
        val coreR = r * (0.22f + energy * 0.08f)
        drawCircle(
            Brush.radialGradient(
                listOf(Color.White.copy(alpha = 0.95f), accent.copy(alpha = 0.85f), accent.copy(alpha = 0.0f)),
                c, coreR * 1.7f
            ),
            coreR * 1.7f, c
        )
        drawCircle(accent, coreR, c, style = Stroke(2.5f))
        drawCircle(Color.White.copy(alpha = 0.5f), coreR * 0.55f, c, style = Stroke(1.2f))
    }
}

private fun polar(c: Offset, radius: Float, deg: Float): Offset {
    val rad = (deg - 90f) * PI.toFloat() / 180f
    return Offset(c.x + radius * cos(rad), c.y + radius * sin(rad))
}

private fun DrawScope.arc(
    color: Color, c: Offset, radius: Float, start: Float, sweep: Float, width: Float,
    cap: StrokeCap = StrokeCap.Round
) {
    drawArc(
        color = color,
        startAngle = start - 90f,
        sweepAngle = sweep,
        useCenter = false,
        topLeft = Offset(c.x - radius, c.y - radius),
        size = Size(radius * 2, radius * 2),
        style = Stroke(width = width, cap = cap)
    )
}
