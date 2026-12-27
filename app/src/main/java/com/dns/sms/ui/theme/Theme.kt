package com.dns.sms.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import com.dns.sms.settings.ThemeMode

private val DarkScheme = darkColorScheme(
    primary = AccentBlue,
    onPrimary = OnDark,
    secondary = AccentBlue,
    onSecondary = OnDark,
    background = DarkSmsColors.background,
    onBackground = OnDark,
    surface = DarkSmsColors.bars,
    onSurface = OnDark,
    surfaceVariant = DarkSmsColors.cards,
    onSurfaceVariant = MutedGray,
    surfaceContainer = DarkSmsColors.bars,
    surfaceContainerHigh = DarkSmsColors.cards,
    outline = MutedGray,
    outlineVariant = DarkSmsColors.cards,
)

private val LightScheme = lightColorScheme(
    primary = LightAccent,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD6E4FB),
    onPrimaryContainer = Color(0xFF0B2A5B),
    secondary = LightAccent,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDDE3EC),
    onSecondaryContainer = Color(0xFF1B2433),
    background = LightSmsColors.background,
    onBackground = Color(0xFF1B1F27),
    surface = LightSmsColors.bars,
    onSurface = Color(0xFF1B1F27), // 16:1 on white
    surfaceVariant = LightSmsColors.cards,
    onSurfaceVariant = LightSmsColors.muted,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF7F8FA),
    surfaceContainer = LightSmsColors.bars,
    surfaceContainerHigh = Color.White, // dialogs and menus
    surfaceContainerHighest = LightSmsColors.cards,
    outline = Color(0xFF727987),
    outlineVariant = Color(0xFFD5D9E0),
)

/** Whether [mode] draws dark right now ([ThemeMode.SYSTEM] follows the phone). */
@Composable
fun isDarkTheme(mode: ThemeMode): Boolean = when (mode) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

@Composable
fun SmsTheme(darkTheme: Boolean = true, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalSmsColors provides if (darkTheme) DarkSmsColors else LightSmsColors) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkScheme else LightScheme,
            typography = SmsTypography,
            content = content,
        )
    }
}
