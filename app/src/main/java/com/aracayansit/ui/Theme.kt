package com.aracayansit.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Ayna renk paleti: ikonla aynı gece mavisi, camgöbeği → mor → pembe. */
object AynaColors {
    val Background = Color(0xFF070B16)
    val BackgroundEnd = Color(0xFF130A2C)
    val Surface = Color(0xFF111729)
    val SurfaceHigh = Color(0xFF182038)
    val Outline = Color(0x22FFFFFF)
    val Text = Color(0xFFF5F7FF)
    val TextMuted = Color(0xFF9AA3BF)
    val Cyan = Color(0xFF67E8F9)
    val Sky = Color(0xFF67C8FF)
    val Indigo = Color(0xFF6366F1)
    val Violet = Color(0xFF8B5CF6)
    val Lavender = Color(0xFFC4B5FD)
    val Pink = Color(0xFFF472B6)
    val Green = Color(0xFF34D399)
    val Amber = Color(0xFFFBBF24)
    val Red = Color(0xFFF87171)

    val accent = Brush.linearGradient(listOf(Cyan, Violet, Pink))
    val accentSoft = Brush.linearGradient(listOf(Cyan.copy(alpha = 0.18f), Violet.copy(alpha = 0.18f), Pink.copy(alpha = 0.18f)))
    val background = Brush.verticalGradient(listOf(Background, BackgroundEnd))
}

private val colorScheme = darkColorScheme(
    primary = AynaColors.Violet,
    onPrimary = Color.White,
    secondary = AynaColors.Cyan,
    tertiary = AynaColors.Pink,
    background = AynaColors.Background,
    onBackground = AynaColors.Text,
    surface = AynaColors.Surface,
    onSurface = AynaColors.Text,
    surfaceVariant = AynaColors.SurfaceHigh,
    onSurfaceVariant = AynaColors.TextMuted,
    outline = AynaColors.Outline,
    error = AynaColors.Red,
)

private val typography = Typography(
    displaySmall = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp),
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 21.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.3.sp),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
)

@Composable
fun AynaTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colorScheme, typography = typography) {
        // Rengi belirtilmemiş bütün yazılar (başlıklar dahil) beyaz olsun.
        CompositionLocalProvider(LocalContentColor provides AynaColors.Text, content = content)
    }
}
