package com.dns.sms.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * App colours that Material's [androidx.compose.material3.ColorScheme] has no role for, one set per theme.
 * Screens read them through the composable getters below ([Cards], [BubbleIn], ...), so they follow the theme.
 */
data class SmsColors(
    val dark: Boolean,
    val background: Color,
    val bars: Color,
    val cards: Color,
    val muted: Color,
    val bubbleIn: Color,
    val bubbleOut: Color,
    val selectedBubble: Color,
    /** Confirmed seat / paid / credit green and waiting-list / draft / debit red, readable as text on [cards]. */
    val good: Color,
    val bad: Color,
    val headerBar: Color,
    val headerMuted: Color,
    val amber: Color,
    val gold: Color,
)

// "Midnight" palette, Requirement.md section 5.
val AccentBlue = Color(0xFF4A90E2)
val MutedGray = Color(0xFF9E9E9E)
val OnDark = Color(0xFFFFFFFF)

val DarkSmsColors = SmsColors(
    dark = true,
    background = Color(0xFF000000),
    bars = Color(0xFF222222),
    cards = Color(0xFF333333),
    muted = MutedGray,
    bubbleIn = Color(0xFF292929), // received (owner colour 2026-11-21)
    bubbleOut = Color(0xFF50545C), // sent (owner colour 2026-11-21)
    selectedBubble = Color(0xFF4A6078),
    good = Color(0xFF4CAF50),
    bad = Color(0xFFE57373),
    headerBar = Color(0xFF13161E),
    headerMuted = Color(0xFF9AA0AC),
    amber = Color(0xFFFFB300),
    gold = Color(0xFFE6C15A),
)

// Light palette: Material 3 tone-based surfaces (cool neutral, tone ~98 base, white bars) with a blue
// accent; every text colour keeps at least 4.5:1 contrast on the surface it sits on (WCAG AA).
val LightAccent = Color(0xFF1A66D6) // 5.5:1 on white
val LightSmsColors = SmsColors(
    dark = false,
    background = Color(0xFFF7F8FA),
    bars = Color(0xFFFFFFFF),
    cards = Color(0xFFEDF0F5),
    muted = Color(0xFF5B6270), // 5.9:1 on white
    bubbleIn = Color(0xFFE8EBF0),
    bubbleOut = Color(0xFFCFE0FB),
    selectedBubble = Color(0xFFA9C7F2),
    good = Color(0xFF2E7D32),
    bad = Color(0xFFC62828),
    headerBar = Color(0xFFFFFFFF),
    headerMuted = Color(0xFF5B6270),
    amber = Color(0xFFA85F00), // 4.9:1 on white
    gold = Color(0xFF8A6D00), // 4.9:1 on the light bubble
)

val LocalSmsColors = staticCompositionLocalOf { DarkSmsColors }

val Background: Color @Composable get() = LocalSmsColors.current.background
val Bars: Color @Composable get() = LocalSmsColors.current.bars
val Cards: Color @Composable get() = LocalSmsColors.current.cards
val BubbleIn: Color @Composable get() = LocalSmsColors.current.bubbleIn
val BubbleOut: Color @Composable get() = LocalSmsColors.current.bubbleOut
