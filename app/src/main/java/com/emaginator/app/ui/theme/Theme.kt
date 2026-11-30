package com.emaginator.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.emaginator.app.R

/**
 * Inter is the closest freely-licensed match to Apple's SF Pro (which can't be bundled in
 * Android apps). Tight tracking on large sizes gives the same iOS feel.
 */
val InterFamily = FontFamily(
    Font(R.font.inter_300, FontWeight.Light),
    Font(R.font.inter_400, FontWeight.Normal),
    Font(R.font.inter_500, FontWeight.Medium),
    Font(R.font.inter_600, FontWeight.SemiBold),
    Font(R.font.inter_700, FontWeight.Bold),
)

object Palette {
    val Ink = Color(0xFF07080B)
    val Graphite = Color(0xFF12141A)
    val Accent = Color(0xFFFF8A3D)       // warm signature orange
    val AccentSoft = Color(0xFFFFB27A)
    val Text = Color(0xFFF5F5F7)
    val TextDim = Color(0xB3F5F5F7)
    val TextFaint = Color(0x73F5F5F7)
    val GlassFill = Color(0x1FFFFFFF)
    val GlassFillStrong = Color(0x33FFFFFF)
    val GlassStroke = Color(0x40FFFFFF)
    val GlassDark = Color(0x66101216)
}

private fun style(size: Int, weight: FontWeight, tracking: Double = 0.0, line: Int = (size * 1.25).toInt()) =
    TextStyle(
        fontFamily = InterFamily,
        fontWeight = weight,
        fontSize = size.sp,
        lineHeight = line.sp,
        letterSpacing = tracking.em,
    )

private val AppTypography = Typography(
    displayLarge = style(48, FontWeight.Bold, -0.03),
    displayMedium = style(40, FontWeight.Bold, -0.025),
    displaySmall = style(34, FontWeight.SemiBold, -0.02),
    headlineLarge = style(30, FontWeight.SemiBold, -0.02),
    headlineMedium = style(26, FontWeight.SemiBold, -0.015),
    headlineSmall = style(22, FontWeight.SemiBold, -0.01),
    titleLarge = style(20, FontWeight.SemiBold, -0.01),
    titleMedium = style(17, FontWeight.SemiBold, -0.005),
    titleSmall = style(15, FontWeight.Medium),
    bodyLarge = style(17, FontWeight.Normal, -0.005),
    bodyMedium = style(15, FontWeight.Normal),
    bodySmall = style(13, FontWeight.Normal),
    labelLarge = style(15, FontWeight.Medium),
    labelMedium = style(13, FontWeight.Medium, 0.01),
    labelSmall = style(11, FontWeight.SemiBold, 0.04),
)

private val Colors = darkColorScheme(
    primary = Palette.Accent,
    onPrimary = Color.Black,
    secondary = Palette.AccentSoft,
    background = Palette.Ink,
    onBackground = Palette.Text,
    surface = Palette.Graphite,
    onSurface = Palette.Text,
    onSurfaceVariant = Palette.TextDim,
)

@Composable
fun EmaginatorTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, typography = AppTypography, content = content)
}
