package com.neatcode.tabgreater.ui.theme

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
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neatcode.tabgreater.R
import com.neatcode.tabgreater.core.model.TGColors
import com.neatcode.tabgreater.core.model.TGLightColors

/** The app's colour tokens as Compose colours (source of truth: core/model TGColors). */
@Immutable
class ThemeColors internal constructor(val dark: Boolean) {
    val Background = Color(if (dark) TGColors.BACKGROUND else TGLightColors.BACKGROUND)
    val Surface = Color(if (dark) TGColors.SURFACE else TGLightColors.SURFACE)
    val NavSurface = Color(if (dark) TGColors.NAV_SURFACE else TGLightColors.NAV_SURFACE)
    val Scrim = Color(TGColors.SCRIM)
    val ChipFill = Color(if (dark) TGColors.CHIP_FILL else TGLightColors.CHIP_FILL)
    val Outline = Color(if (dark) TGColors.OUTLINE else TGLightColors.OUTLINE)
    val TextPrimary = Color(if (dark) TGColors.TEXT_PRIMARY else TGLightColors.TEXT_PRIMARY)
    val TextSecondary = Color(if (dark) TGColors.TEXT_SECONDARY else TGLightColors.TEXT_SECONDARY)
    val TextTertiary = Color(if (dark) TGColors.TEXT_TERTIARY else TGLightColors.TEXT_TERTIARY)
    val Accent = Color(if (dark) TGColors.ACCENT else TGLightColors.ACCENT)
    val NavPill = Color(if (dark) TGColors.NAV_PILL else TGLightColors.NAV_PILL)
    val Up = Color(if (dark) TGColors.UP else TGLightColors.UP)
    val Down = Color(if (dark) TGColors.DOWN else TGLightColors.DOWN)
    val Warning = Color(if (dark) TGColors.WARNING else TGLightColors.WARNING)
    val AccentFill = Color(TGColors.ACCENT)
    val OnAccent = if (dark) Scrim else Color.White
    val OnEmphasis = Color.White
    internal val type = ThemeTypography(this)
}

/** `includeFontPadding = false` everywhere: this vertical rhythm is too tight for legacy font padding. */
val Tight = PlatformTextStyle(includeFontPadding = false)

/** Righteous by Astigmatic, SIL Open Font License 1.1 (LICENSES/OFL-1.1-Righteous.txt). */
val Brand: FontFamily = FontFamily(Font(R.font.righteous_regular, FontWeight.Normal))

/** The app's text roles (design values at fontScale 1.0). */
@Immutable
class ThemeTypography internal constructor(colors: ThemeColors) {
    val exchange = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 9.sp, lineHeight = 11.sp, letterSpacing = 0.5.sp,
        color = colors.TextTertiary, platformStyle = Tight,
    )
    val pair = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 15.sp, lineHeight = 18.sp, color = colors.TextPrimary, platformStyle = Tight,
    )
    val subLabel = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 11.sp, lineHeight = 13.sp, color = colors.TextSecondary, platformStyle = Tight,
    )
    val price = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 22.sp, lineHeight = 24.sp, color = colors.TextPrimary, platformStyle = Tight,
    )
    val change = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 13.sp, lineHeight = 15.sp, platformStyle = Tight,
    )
    val chip = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 12.sp, lineHeight = 14.sp, color = colors.TextSecondary, platformStyle = Tight,
    )
    val tab = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 12.sp, lineHeight = 14.sp, platformStyle = Tight,
    )
    val tabActive = tab.copy(fontWeight = FontWeight.Medium, color = colors.TextPrimary)
    val nav = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 11.sp, lineHeight = 13.sp, platformStyle = Tight,
    )
    val navActive = nav.copy(fontWeight = FontWeight.Medium, color = colors.TextPrimary)
    val fab = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 15.sp, lineHeight = 18.sp, color = colors.Scrim, platformStyle = Tight,
    )
    val appBarTitle = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium,
        fontSize = 18.sp, lineHeight = 22.sp, letterSpacing = 1.sp, color = colors.TextPrimary, platformStyle = Tight,
    )

    /** The brand word mark next to the logo glyph: Righteous (SIL OFL 1.1), mixed case. */
    val brandTitle = TextStyle(
        fontFamily = Brand, fontWeight = FontWeight.Normal,
        fontSize = 22.sp, lineHeight = 26.sp, letterSpacing = 0.5.sp, color = colors.TextPrimary, platformStyle = Tight,
    )

    /** Editable text in the market-search top bar. */
    val searchInput = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 16.sp, lineHeight = 20.sp, color = colors.TextPrimary, platformStyle = Tight,
    )

    /** Empty states and placeholder screens. */
    val body = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 14.sp, lineHeight = 18.sp, color = colors.TextSecondary, platformStyle = Tight,
    )

    // ---- F3: larger tiles ------------------------------------------------------------------

    /** Absolute change line on Compact/Medium/Large tiles: `+1.10 (0.04%)` (colour = trend). */
    val absChange = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 13.sp, lineHeight = 15.sp, platformStyle = Tight,
    )

    /** `High` / `Low` / `Volume` labels in the tile detail micro-rows. */
    val tileDetailLabel = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 8.sp, lineHeight = 10.sp, color = colors.TextTertiary, platformStyle = Tight,
    )

    /** Values in the tile detail micro-rows. */
    val tileDetailValue = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 9.sp, lineHeight = 11.sp, color = colors.TextSecondary, platformStyle = Tight,
    )

    // ---- F3: sheets, manager, settings -----------------------------------------------------

    /** Bottom-sheet title ("Sparkline period", "Watchlists"), 16 sp. */
    val sheetTitle = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium,
        fontSize = 16.sp, lineHeight = 20.sp, color = colors.TextPrimary, platformStyle = Tight,
    )

    /** Bottom-sheet option row ("24 hours", "Compact", "Exchange + Pair"). */
    val sheetItem = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 15.sp, lineHeight = 18.sp, color = colors.TextPrimary, platformStyle = Tight,
    )

    /** Second line of a bottom-sheet option row ("Recommended", "keeps a connection open"). */
    val sheetItemSupport = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 11.sp, lineHeight = 13.sp, color = colors.TextSecondary, platformStyle = Tight,
    )

    /** Watchlist Manager row name. */
    val listTitle = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 17.sp, lineHeight = 20.sp, color = colors.TextPrimary, platformStyle = Tight,
    )

    /** Watchlist Manager row subtitle (`24 hours Â· Small Â· Custom Â· 45/100`), settings subtitles. */
    val listSubtitle = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 12.sp, lineHeight = 14.sp, color = colors.TextSecondary, platformStyle = Tight,
    )

    /** Contextual action bar title in selection mode ("3 selected"). */
    val actionBarTitle = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium,
        fontSize = 18.sp, lineHeight = 22.sp, color = colors.TextPrimary, platformStyle = Tight,
    )

    /** Settings section header (accent caps). */
    val sectionHeader = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium,
        fontSize = 12.sp, lineHeight = 14.sp, letterSpacing = 0.5.sp, color = colors.Accent, platformStyle = Tight,
    )

    /** Settings row title. */
    val settingTitle = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 15.sp, lineHeight = 18.sp, color = colors.TextPrimary, platformStyle = Tight,
    )

    /** Text buttons (dialogs, snackbar "UNDO"). */
    val button = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium,
        fontSize = 14.sp, lineHeight = 16.sp, letterSpacing = 0.5.sp, color = colors.Accent, platformStyle = Tight,
    )

    // ---- F4: chart screen ------------------------------------------------------------------

    /** `24h` / `Ask` / `High` labels in the chart header's 2 Ã— 3 statistics grid. */
    val chartHeaderLabel = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 10.sp, lineHeight = 12.sp, color = colors.TextTertiary, platformStyle = Tight,
    )

    /** Values in the chart header's statistics grid. */
    val chartHeaderValue = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 12.sp, lineHeight = 14.sp, color = colors.TextPrimary, platformStyle = Tight,
    )

    /** The chart header's last price. */
    val chartPrice = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 22.sp, lineHeight = 24.sp, color = colors.TextPrimary, platformStyle = Tight,
    )

    /** Timeframe chips in the chart toolbar and the `log` / `auto` pills over the canvas. */
    val toolbarChip = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 12.sp, lineHeight = 14.sp, color = colors.TextSecondary, platformStyle = Tight,
    )
}

private val DarkColors = ThemeColors(dark = true)
private val LightColors = ThemeColors(dark = false)
private val LocalColors = staticCompositionLocalOf { DarkColors }

val TG: ThemeColors @Composable get() = LocalColors.current
val TGType: ThemeTypography @Composable get() = TG.type

private fun ColorScheme.withColors(colors: ThemeColors) = copy(
    primary = colors.Accent,
    onPrimary = colors.OnAccent,
    primaryContainer = colors.NavPill,
    onPrimaryContainer = colors.TextPrimary,
    secondary = colors.Accent,
    onSecondary = colors.OnAccent,
    secondaryContainer = colors.NavPill,
    onSecondaryContainer = colors.TextPrimary,
    background = colors.Background,
    onBackground = colors.TextPrimary,
    surface = colors.Background,
    onSurface = colors.TextPrimary,
    surfaceTint = colors.Accent,
    surfaceVariant = colors.Surface,
    onSurfaceVariant = colors.TextSecondary,
    surfaceContainer = colors.Surface,
    surfaceContainerLow = colors.Surface,
    surfaceContainerHigh = colors.NavSurface,
    surfaceContainerHighest = colors.NavSurface,
    outline = colors.Outline,
    outlineVariant = colors.Outline,
    error = colors.Down,
    onError = colors.OnEmphasis,
)

private val DarkScheme = darkColorScheme().withColors(DarkColors)
private val LightScheme = lightColorScheme().withColors(LightColors)

private val TGShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(8.dp),
    large = RoundedCornerShape(12.dp),
    extraLarge = RoundedCornerShape(16.dp),
)

@Composable
fun TabGreaterTheme(dark: Boolean = true, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalColors provides if (dark) DarkColors else LightColors) {
        MaterialTheme(
            colorScheme = if (dark) DarkScheme else LightScheme,
            shapes = TGShapes,
            content = content,
        )
    }
}
