package com.example.ui.theme

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

object NorixColors {
    // Primary Brand: Deep Electric Purple
    val primary = Color(0xFF5B4FE9)
    val primaryDark = Color(0xFF3E35B8)
    val primaryLight = Color(0xFF8B82FF)

    // Accent: Luminous Cyan
    val accent = Color(0xFF00E5FF)
    val accentDark = Color(0xFF00B8D4)

    // Surfaces & Backgrounds
    val dark = Color(0xFF0A0E1A)
    val surface = Color(0xFF151A2E)
    val surfaceElevated = Color(0xFF1E2542)
    val surfaceHighest = Color(0xFF283154)
    val outline = Color(0xFF313D66)
    val light = Color(0xFFF5F7FF)

    // Semantic Status Colors
    val success = Color(0xFF00E676)
    val warning = Color(0xFFFFAB00)
    val error = Color(0xFFFF5252)

    val brandGradient: Brush = Brush.linearGradient(
        colors = listOf(primary, accent)
    )

    val connectGradient: Brush = Brush.linearGradient(
        colors = listOf(Color(0xFF7B6FFF), accent)
    )
}
