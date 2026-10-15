package com.finclave.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val GreenPrimary = Color(0xFF10B981)
val GreenOnPrimary = Color(0xFF052E22)
val GreenContainer = Color(0xFF065F46)
val GreenOnContainer = Color(0xFFD1FAE5)

val DarkBackground = Color(0xFF0F172A)
val DarkSurface = Color(0xFF1E293B)
val DarkSurfaceVariant = Color(0xFF334155)
val DarkTextPrimary = Color(0xFFF8FAFC)
val DarkTextSecondary = Color(0xFF94A3B8)
val DarkOutline = Color(0xFF475569)

val AccentBlue = Color(0xFF38BDF8)
val AccentAmber = Color(0xFFF59E0B)
val AccentRed = Color(0xFFF87171)

/** Money coming in. Money going out uses the normal text colour: most rows are spending. */
val CreditGreen = GreenPrimary

private val DarkColors = darkColorScheme(
    primary = GreenPrimary,
    onPrimary = GreenOnPrimary,
    primaryContainer = GreenContainer,
    onPrimaryContainer = GreenOnContainer,
    secondary = AccentBlue,
    onSecondary = DarkBackground,
    secondaryContainer = DarkSurfaceVariant,
    onSecondaryContainer = DarkTextPrimary,
    tertiary = AccentAmber,
    background = DarkBackground,
    onBackground = DarkTextPrimary,
    surface = DarkBackground,
    onSurface = DarkTextPrimary,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkTextSecondary,
    surfaceContainerLowest = DarkBackground,
    surfaceContainerLow = Color(0xFF172033),
    surfaceContainer = DarkSurface,
    surfaceContainerHigh = Color(0xFF243247),
    surfaceContainerHighest = DarkSurfaceVariant,
    outline = DarkOutline,
    outlineVariant = DarkSurfaceVariant,
    error = AccentRed,
    onError = DarkBackground,
)

/** FinClave is dark-only for now; the palette matches the Phase 0 logger. */
@Composable
fun FinClaveTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = DarkColors, content = content)
}
