package com.neatcode.tabgreater.widget

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neatcode.tabgreater.core.model.TGColors
import com.neatcode.tabgreater.core.model.TGLightColors

/**
 * The app's shared colour tokens for the configuration UI. The preview and launcher widget
 * use their [WidgetPalette] foreground colours and the background chosen in [WidgetConfig].
 */
@Immutable
internal class WidgetConfigColors(dark: Boolean) {
    val Background = Color(if (dark) TGColors.BACKGROUND else TGLightColors.BACKGROUND)
    val Surface = Color(if (dark) TGColors.SURFACE else TGLightColors.SURFACE)
    val NavSurface = Color(if (dark) TGColors.BACKGROUND else TGLightColors.NAV_SURFACE)
    val ChipFill = Color(if (dark) TGColors.CHIP_FILL else TGLightColors.CHIP_FILL)
    val Outline = Color(if (dark) TGColors.OUTLINE else TGLightColors.OUTLINE)
    val TextPrimary = Color(if (dark) TGColors.TEXT_PRIMARY else TGLightColors.TEXT_PRIMARY)
    val TextSecondary = Color(if (dark) TGColors.TEXT_SECONDARY else TGLightColors.TEXT_SECONDARY)
    val TextTertiary = Color(if (dark) TGColors.TEXT_TERTIARY else TGLightColors.TEXT_TERTIARY)
    val Accent = Color(if (dark) TGColors.ACCENT else TGLightColors.ACCENT)
    val AccentFill = Color(if (dark) TGColors.ACCENT else TGLightColors.ACCENT_FILL)
    val Scrim = Color(if (dark) TGColors.SCRIM else TGLightColors.SCRIM)
    val Down = Color(if (dark) TGColors.DOWN else TGLightColors.DOWN)
    val CheckerDark = Color(TGColors.CHIP_FILL)
    val CheckerLight = Color(TGColors.SURFACE)
    val type = WidgetConfigTypography(this)
}

private val Tight = PlatformTextStyle(includeFontPadding = false)

@Immutable
internal class WidgetConfigTypography(colors: WidgetConfigColors) {
    val title = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium,
        fontSize = 18.sp, lineHeight = 22.sp, color = colors.TextPrimary, platformStyle = Tight,
    )
    val sectionHeader = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium,
        fontSize = 12.sp, lineHeight = 14.sp, letterSpacing = 0.5.sp, color = colors.Accent, platformStyle = Tight,
    )
    val exchange = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 9.sp, lineHeight = 11.sp, letterSpacing = 0.5.sp, color = colors.TextTertiary, platformStyle = Tight,
    )
    val pair = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 15.sp, lineHeight = 18.sp, color = colors.TextPrimary, platformStyle = Tight,
    )
    val price = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 22.sp, lineHeight = 24.sp, color = colors.TextPrimary, platformStyle = Tight,
    )
    val change = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 13.sp, lineHeight = 15.sp, platformStyle = Tight,
    )
    val meta = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 9.sp, lineHeight = 11.sp, color = colors.TextTertiary, platformStyle = Tight,
    )
    val row = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 15.sp, lineHeight = 18.sp, color = colors.TextPrimary, platformStyle = Tight,
    )
    val subtitle = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 12.sp, lineHeight = 14.sp, color = colors.TextSecondary, platformStyle = Tight,
    )
    val searchInput = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 16.sp, lineHeight = 20.sp, color = colors.TextPrimary, platformStyle = Tight,
    )
    val button = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 15.sp, lineHeight = 18.sp, color = colors.Scrim, platformStyle = Tight,
    )

    /** The search scope tabs, as the app's watchlist tab row sets its labels. */
    val tab = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 12.sp, lineHeight = 14.sp, platformStyle = Tight,
    )
    val tabActive = tab.copy(fontWeight = FontWeight.Medium, color = colors.TextPrimary)

    /** An accent text button, the app's dialog / "UNDO" style. */
    val textButton = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium,
        fontSize = 14.sp, lineHeight = 16.sp, letterSpacing = 0.5.sp, color = colors.Accent, platformStyle = Tight,
    )
}

private val DarkColors = WidgetConfigColors(dark = true)
private val LightColors = WidgetConfigColors(dark = false)
private val LocalColors = staticCompositionLocalOf { DarkColors }

internal val TW: WidgetConfigColors @Composable get() = LocalColors.current
internal val TWType: WidgetConfigTypography @Composable get() = TW.type

// Preview renderers take their actual foreground colours from WidgetPalette.
internal val WidgetPreviewType = DarkColors.type

private fun ColorScheme.withColors(colors: WidgetConfigColors) = copy(
    primary = colors.Accent,
    onPrimary = if (colors === DarkColors) colors.Scrim else colors.Surface,
    secondary = colors.Accent,
    background = colors.Background,
    onBackground = colors.TextPrimary,
    surface = colors.Background,
    surfaceContainerHigh = colors.Surface,
    onSurface = colors.TextPrimary,
    surfaceVariant = colors.Surface,
    onSurfaceVariant = colors.TextSecondary,
    outline = colors.Outline,
    outlineVariant = colors.Outline,
    error = colors.Down,
    onError = Color.White,
)

private val DarkScheme = darkColorScheme().withColors(DarkColors)
private val LightScheme = lightColorScheme().withColors(LightColors)

private val WidgetShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(8.dp),
    large = RoundedCornerShape(12.dp),
    extraLarge = RoundedCornerShape(16.dp),
)

@Composable
internal fun WidgetConfigTheme(dark: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalColors provides if (dark) DarkColors else LightColors) {
        MaterialTheme(
            colorScheme = if (dark) DarkScheme else LightScheme,
            shapes = WidgetShapes,
            content = content,
        )
    }
}
