package com.myplayer.cinema.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object CinemaColors {
    val Background = Color(0xFF0A0B0D)
    val BackgroundSoft = Color(0xFF141519)
    val Surface = Color(0xFF17191D)
    val SurfaceHigh = Color(0xFF1F2228)
    val Ink = Color(0xFFF3F5F7)
    val InkDim = Color(0xB8F3F5F7)
    val Muted = Color(0x85F3F5F7)
    val Faint = Color(0x57F3F5F7)
    val Hair = Color(0x1CFFFFFF)
    val HairStrong = Color(0x38FFFFFF)
    val Glass = Color(0x1AFFFFFF)
    val GlassHigh = Color(0x26FFFFFF)
    val Accent = Color(0xFFE8EDF5)
    val OnAccent = Color(0xFF0A0B0D)
    val Danger = Color(0xFFFF6B6B)
    val Success = Color(0xFF7BE3A3)
    val Scrim = Color(0xCC000000)
}

private val CinemaScheme = darkColorScheme(
    primary = CinemaColors.Accent,
    onPrimary = CinemaColors.OnAccent,
    secondary = CinemaColors.Ink,
    onSecondary = CinemaColors.Background,
    background = CinemaColors.Background,
    onBackground = CinemaColors.Ink,
    surface = CinemaColors.Surface,
    onSurface = CinemaColors.Ink,
    surfaceVariant = CinemaColors.SurfaceHigh,
    onSurfaceVariant = CinemaColors.InkDim,
    error = CinemaColors.Danger,
    onError = Color.Black,
    outline = CinemaColors.HairStrong,
)

private val CinemaTypography = Typography(
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 22.sp, color = CinemaColors.Ink),
    bodyMedium = TextStyle(fontSize = 13.sp, lineHeight = 19.sp, color = CinemaColors.InkDim),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 17.sp, color = CinemaColors.Muted),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, color = CinemaColors.Ink),
    titleSmall = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, color = CinemaColors.Ink),
    labelLarge = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, color = CinemaColors.Ink),
)

@Composable
fun CinemaTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = CinemaScheme,
        typography = CinemaTypography,
        content = content,
    )
}
