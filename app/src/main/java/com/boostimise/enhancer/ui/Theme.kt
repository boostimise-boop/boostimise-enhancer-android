package com.boostimise.enhancer.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

/** The palette of the Boostimise site and the Windows app (core/webui.py). */
object C {
    val Navy = Color(0xFF0B1730)
    val Fg = Navy
    val Primary = Color(0xFF0062E9)
    val Sky = Color(0xFF0A84F0)
    val Muted = Color(0xFFF1F5F9)
    val MutedFg = Color(0xFF62748E)
    val Border = Color(0xFFE5E5E5)
    val Card = Color.White
    val Bg = Color.White
    val Ring = Color(0xFF4DA3FF)
    val Destructive = Color(0xFFE7000B)
    val Emerald = Color(0xFF00BC7D)
    val Emerald700 = Color(0xFF007A55)
    val Amber = Color(0xFFFE9A00)
    val Amber600 = Color(0xFFE17100)
    val Rose = Color(0xFFFF2056)
}

/** ``color`` at ``a`` opacity over white (like bg-primary/10). */
fun tint(color: Color, a: Float, over: Color = Color.White): Color = lerp(over, color, a)

@Composable
fun BxTheme(content: @Composable () -> Unit) {
    @Suppress("UNUSED_VARIABLE") val dark = isSystemInDarkTheme()       // the app is light only, like the site
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = C.Primary, onPrimary = Color.White, secondary = C.Muted, onSecondary = C.Fg,
            background = C.Bg, onBackground = C.Fg, surface = C.Card, onSurface = C.Fg, outline = C.Border,
            surfaceVariant = C.Muted, onSurfaceVariant = C.MutedFg, error = C.Destructive,
        ),
        content = content,
    )
}
