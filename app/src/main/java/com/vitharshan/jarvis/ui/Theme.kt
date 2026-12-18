package com.vitharshan.jarvis.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.vitharshan.jarvis.R

object Hud {
    val Cyan = Color(0xFF2FE6FF)
    val CyanSoft = Color(0xAA2FE6FF)
    val CyanDim = Color(0x552FE6FF)
    val CyanFaint = Color(0x1A2FE6FF)
    val Amber = Color(0xFFFFB547)
    val Red = Color(0xFFFF4D5E)
    val Green = Color(0xFF4DFFB0)
    val Bg = Color(0xFF02070B)
    val BgLift = Color(0xFF061219)
    val Panel = Color(0xB3041016)
    val Text = Color(0xFFD8FBFF)
    val TextDim = Color(0xFF7FB3BF)
}

val Rajdhani = FontFamily(
    Font(R.font.rajdhani_500, FontWeight.Medium),
    Font(R.font.rajdhani_600, FontWeight.SemiBold),
    Font(R.font.rajdhani_700, FontWeight.Bold),
)
val Orbitron = FontFamily(Font(R.font.orbitron_700, FontWeight.Bold))

@Composable
fun JarvisTheme(content: @Composable () -> Unit) {
    val base = Typography()
    val typo = Typography(
        displayLarge = base.displayLarge.copy(fontFamily = Rajdhani),
        headlineMedium = base.headlineMedium.copy(fontFamily = Rajdhani),
        titleLarge = base.titleLarge.copy(fontFamily = Rajdhani, fontWeight = FontWeight.SemiBold),
        titleMedium = base.titleMedium.copy(fontFamily = Rajdhani, fontWeight = FontWeight.SemiBold),
        bodyLarge = base.bodyLarge.copy(fontFamily = Rajdhani, fontWeight = FontWeight.Medium),
        bodyMedium = base.bodyMedium.copy(fontFamily = Rajdhani, fontWeight = FontWeight.Medium),
        bodySmall = base.bodySmall.copy(fontFamily = Rajdhani, fontWeight = FontWeight.Medium),
        labelLarge = base.labelLarge.copy(fontFamily = Rajdhani, fontWeight = FontWeight.SemiBold),
        labelMedium = base.labelMedium.copy(fontFamily = Rajdhani, fontWeight = FontWeight.SemiBold),
        labelSmall = base.labelSmall.copy(fontFamily = Rajdhani, fontWeight = FontWeight.SemiBold),
    )
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Hud.Cyan,
            onPrimary = Hud.Bg,
            secondary = Hud.Amber,
            background = Hud.Bg,
            onBackground = Hud.Text,
            surface = Hud.BgLift,
            onSurface = Hud.Text,
            surfaceVariant = Hud.BgLift,
            onSurfaceVariant = Hud.TextDim,
            outline = Hud.CyanDim,
        ),
        typography = typo,
        content = content
    )
}

@Composable
fun hudFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Hud.Text,
    unfocusedTextColor = Hud.Text,
    focusedBorderColor = Hud.Cyan,
    unfocusedBorderColor = Hud.CyanDim,
    cursorColor = Hud.Cyan,
    focusedLabelColor = Hud.Cyan,
    unfocusedLabelColor = Hud.TextDim,
    focusedContainerColor = Hud.Panel,
    unfocusedContainerColor = Hud.Panel,
    focusedPlaceholderColor = Hud.TextDim,
    unfocusedPlaceholderColor = Hud.TextDim,
)

/** A translucent HUD panel with glowing corner brackets. */
fun Modifier.hudFrame(color: Color = Hud.CyanSoft, corner: Dp = 12.dp, fill: Color = Hud.Panel): Modifier =
    this.drawBehind {
        val c = corner.toPx()
        val w = 1.6.dp.toPx()
        drawRect(fill)
        drawRect(color.copy(alpha = 0.18f), style = Stroke(1.dp.toPx()))
        val r = size.width
        val b = size.height
        // top-left
        drawLine(color, Offset(0f, 0f), Offset(c, 0f), w)
        drawLine(color, Offset(0f, 0f), Offset(0f, c), w)
        // top-right
        drawLine(color, Offset(r - c, 0f), Offset(r, 0f), w)
        drawLine(color, Offset(r, 0f), Offset(r, c), w)
        // bottom-left
        drawLine(color, Offset(0f, b), Offset(c, b), w)
        drawLine(color, Offset(0f, b - c), Offset(0f, b), w)
        // bottom-right
        drawLine(color, Offset(r - c, b), Offset(r, b), w)
        drawLine(color, Offset(r, b - c), Offset(r, b), w)
    }
