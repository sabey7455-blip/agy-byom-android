package com.agybyom.android.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val BgDark = Color(0xFF0B1120)
val SurfaceDark = Color(0xFF131C31)
val SurfaceVariantDark = Color(0xFF1E293B)
val AccentCyan = Color(0xFF38BDF8)
val AccentViolet = Color(0xFFA78BFA)
val StatusGreen = Color(0xFF34D399)
val StatusAmber = Color(0xFFFBBF24)
val StatusRed = Color(0xFFF87171)
val TextPrimary = Color(0xFFF1F5F9)
val TextSecondary = Color(0xFF94A3B8)

private val DarkColors = darkColorScheme(
    primary = AccentCyan,
    onPrimary = Color(0xFF082F49),
    secondary = AccentViolet,
    onSecondary = Color(0xFF2E1065),
    background = BgDark,
    onBackground = TextPrimary,
    surface = SurfaceDark,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceVariantDark,
    onSurfaceVariant = TextSecondary,
    error = StatusRed
)

@Composable
fun AgyByomTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkColors,
        content = content
    )
}
