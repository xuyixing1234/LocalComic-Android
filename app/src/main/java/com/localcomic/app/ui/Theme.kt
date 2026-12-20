package com.localcomic.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// ---------- 书架（白色底） ----------
val HomeBg = Color(0xFFFFFFFF)
val CardBg = Color(0xFFF6F5F3)
val Stroke = Color(0xFFEDEAE5)
val TextMain = Color(0xFF1E1B18)
val TextSub = Color(0xFF918B83)
val Accent = Color(0xFFC0763C)
val AccentSoft = Color(0xFFF7EADC)

// ---------- 阅读（深色底，漫画图更耐看） ----------
val ReaderBg = Color(0xFF101014)
val PageBg = Color(0xFF1B1B21)
/** 还没解码出来的页占位色：比底色亮一点点，滚动时有「正在来」的感觉而不是死黑 */
val PageSkeleton = Color(0xFF23232B)
val ReaderTextSub = Color(0xFF9B9B9B)
val ReaderBar = Color(0xF217171C)

private val Colors = lightColorScheme(
    primary = Accent,
    onPrimary = Color.White,
    primaryContainer = AccentSoft,
    onPrimaryContainer = Color(0xFF6B3F18),
    secondary = CardBg,
    onSecondary = TextMain,
    background = HomeBg,
    onBackground = TextMain,
    surface = HomeBg,
    onSurface = TextMain,
    surfaceVariant = CardBg,
    onSurfaceVariant = TextSub,
    outline = Stroke,
    outlineVariant = Stroke,
    error = Color(0xFFD9534F)
)

@Composable
fun LocalComicTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, typography = Typography(), content = content)
}
