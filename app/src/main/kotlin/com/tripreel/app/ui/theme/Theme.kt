package com.tripreel.app.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

// 主题一：玻璃晨光（现代浅色：冷调米白底 + 纯白大圆角卡片 + 高饱和橙点缀；纸感只保留在影片渲染 FilmOverlay 自带色板）
private val CanvasBg = Color(0xFFF7F6F3)
private val CardWhite = Color(0xFFFFFFFF)
private val Ink = Color(0xFF1D1B18)
private val InkSoft = Color(0xFF635F59)
// 比品牌橙 #E4572E 深一档：白字压上去才够 4.5:1（原色只有 3.7:1）
private val Accent = Color(0xFFC2410C)
private val Teal = Color(0xFF0E7C66)

/** 主 CTA 渐变（首页英雄卡/向导按钮共用）：日落橙，App 内唯一高饱和面。 */
object TripReel {
    val HeroGradient: List<Color> = listOf(Color(0xFFCF4A1C), Color(0xFFB93815))

    /** 语义色：通过 / 注意。Material 色板没有这两个槽位；错误用 colorScheme.error。 */
    val ok: Color @Composable get() = if (LocalDark.current) Color(0xFF6FD68A) else Color(0xFF1F7A34)
    val warn: Color @Composable get() = if (LocalDark.current) Color(0xFFF2C14E) else Color(0xFF8A5A00)
}

private val LocalDark = staticCompositionLocalOf { false }

// 主题二：影院夜色（深色底 + 暖橙强调，衬照片）
private val NightBg = Color(0xFF101418)
private val NightCard = Color(0xFF1A2026)
private val NightText = Color(0xFFE8F0F2)
private val Neon = Color(0xFF2DD4BF)
private val NeonHot = Color(0xFFFF7A5C)

private val PaperScheme = lightColorScheme(
    primary = Accent,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDFD3),
    onPrimaryContainer = Color(0xFF5A1C08),
    secondary = Teal,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCFEDE5),
    onSecondaryContainer = Color(0xFF06382E),
    tertiaryContainer = Color(0xFFFCE8BF),
    onTertiaryContainer = Color(0xFF4A3200),
    background = CanvasBg,
    onBackground = Ink,
    surface = CardWhite,
    onSurface = Ink,
    surfaceVariant = Color(0xFFF1EFEA),
    onSurfaceVariant = InkSoft,
    outline = Color(0xFF8A857D),
    outlineVariant = Color(0xFFD9D5CD),
    error = Color(0xFFB3261E),
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF5F1410),
)

private val NeonScheme = darkColorScheme(
    primary = Neon,
    onPrimary = Color(0xFF04211C),
    primaryContainer = Color(0xFF0F3F39),
    onPrimaryContainer = Color(0xFFB8F5EA),
    background = NightBg,
    onBackground = NightText,
    surface = NightCard,
    onSurface = NightText,
    surfaceVariant = Color(0xFF252D35),
    onSurfaceVariant = Color(0xFFA9B4BB),
    secondary = NeonHot,
    onSecondary = Color(0xFF3A0F04),
    secondaryContainer = Color(0xFF5A2415),
    onSecondaryContainer = Color(0xFFFFDBD0),
    tertiaryContainer = Color(0xFF4A3A12),
    onTertiaryContainer = Color(0xFFFFE3A8),
    outline = Color(0xFF7E8A92),
    outlineVariant = Color(0xFF38434C),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF4A0A06),
    errorContainer = Color(0xFF6B1A15),
    onErrorContainer = Color(0xFFFFDAD6),
)

@Composable
fun TripReelTheme(
    dark: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val scheme = if (dark) NeonScheme else PaperScheme
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !dark
        }
    }
    CompositionLocalProvider(LocalDark provides dark) { MaterialTheme(
        colorScheme = scheme,
        typography = Typography(
            titleLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 22.sp, letterSpacing = (-0.3).sp),
            titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
            bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 22.sp),
            labelSmall = TextStyle(fontSize = 11.sp),
        ),
        shapes = Shapes(
            extraSmall = RoundedCornerShape(8.dp),
            small = RoundedCornerShape(12.dp),
            medium = RoundedCornerShape(18.dp),
            large = RoundedCornerShape(26.dp),
        ),
        content = content,
    ) }
}
