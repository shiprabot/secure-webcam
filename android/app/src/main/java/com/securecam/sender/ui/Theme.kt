package com.securecam.sender.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** SecureCam design tokens: slate surfaces with cyan / emerald accents. */
object Brand {
    val Bg = Color(0xFF0F172A)          // app background
    val Card = Color(0xFF1E293B)        // elevated cards and sheets
    val Stroke = Color(0xFF334155)
    val Cyan = Color(0xFF38BDF8)        // primary accent
    val OnCyan = Color(0xFF04202E)
    val Emerald = Color(0xFF10B981)     // healthy / connected
    val Amber = Color(0xFFF59E0B)
    val Red = Color(0xFFEF4444)
    val TextHi = Color(0xFFF1F5F9)
    val TextLo = Color(0xFF94A3B8)
    val Glass = Color(0xB30F172A)       // translucent floating bars
    val GlassBorder = Color(0x26FFFFFF)
}

private val Scheme = darkColorScheme(
    primary = Brand.Cyan,
    onPrimary = Brand.OnCyan,
    secondary = Brand.Emerald,
    onSecondary = Color(0xFF03241B),
    background = Brand.Bg,
    onBackground = Brand.TextHi,
    surface = Brand.Card,
    onSurface = Brand.TextHi,
    surfaceVariant = Brand.Card,
    onSurfaceVariant = Brand.TextLo,
    outline = Brand.Stroke,
    outlineVariant = Brand.Stroke,
    error = Brand.Red,
    onError = Color.White,
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun SecureCamTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, shapes = AppShapes, content = content)
}
