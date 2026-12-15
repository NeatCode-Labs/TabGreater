package com.neatcode.tabgreater.ui.chart

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neatcode.tabgreater.R
import com.neatcode.tabgreater.core.model.TGColors
import com.neatcode.tabgreater.core.model.TGLightColors
import com.neatcode.tabgreater.feature.chart.DrawingAction
import com.neatcode.tabgreater.feature.chart.DrawingStyle
import com.neatcode.tabgreater.ui.theme.TG
import com.neatcode.tabgreater.ui.theme.TGType

@Composable
internal fun drawingPalette() = if (TG.dark) TGColors.DRAWING_PALETTE else TGLightColors.DRAWING_PALETTE

private enum class Picker { COLOR, WIDTH, PATTERN, ALL }

/** Only the transient overlay owns these choices. Its style is committed with the final point. */
@Composable
internal fun DrawingStyleControls(
    draftId: String,
    initial: DrawingStyle?,
    width: Dp,
    enabled: Boolean,
    onAction: (DrawingAction) -> Unit,
) {
    // A second choice may precede the WebView's reply to the first. Always send the whole style.
    var style by remember(draftId) { mutableStateOf(initial?.takeIf { it.valid } ?: DrawingStyle()) }
    val slot = STRIP_TOUCH_DP.dp
    val separate = width >= slot * 3
    var picker by remember(draftId, enabled, separate) { mutableStateOf<Picker?>(null) }
    val palette = drawingPalette()
    val color = Color(palette[style.color])
    val colors = stringArrayResource(R.array.chart_draw_palette)
    val colorLabel = stringResource(R.string.chart_draw_color)
    val widthLabel = stringResource(R.string.chart_draw_width)
    val patternLabel = stringResource(R.string.chart_draw_line_style)
    val thickness = stringResource(R.string.chart_draw_width_value, style.width)
    val pattern = stringResource(if (style.dashed) R.string.chart_draw_dashed else R.string.chart_draw_solid)
    Box(Modifier.size(width, slot), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxWidth().height(32.dp).clip(CircleShape).background(TG.ChipFill)
            .border(1.dp, TG.Outline, CircleShape))
        if (separate) {
            Row {
                StyleButton(colorLabel, colors[style.color], slot, enabled, { picker = Picker.COLOR }) {
                    ColorDot(color)
                }
                StyleButton(widthLabel, thickness, slot, enabled, { picker = Picker.WIDTH }) {
                    BasicText(
                        text = thickness, style = TGType.toolbarChip.copy(color = TG.TextPrimary),
                        autoSize = TextAutoSize.StepBased(10.sp, 12.sp, 0.5.sp), maxLines = 1,
                    )
                }
                StyleButton(patternLabel, pattern, slot, enabled, { picker = Picker.PATTERN }) {
                    StrokeSample(color, style.width, style.dashed)
                }
            }
        } else {
            StyleButton(stringResource(R.string.chart_draw_style), "${colors[style.color]}, $thickness, $pattern",
                width, enabled, { picker = Picker.ALL }) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (width >= 62.dp) ColorDot(color)
                    StrokeSample(color, style.width, style.dashed)
                }
            }
        }
        // A focusable popup eats the outside tap and Back, so neither places nor cancels a point.
        picker?.let { active ->
            val all = active == Picker.ALL
            val choose: (DrawingStyle) -> Unit = { updated ->
                if (style != updated) {
                    style = updated
                    onAction(DrawingAction.DraftStyle(draftId, updated))
                }
                if (!all) picker = null
            }
            StyleMenu(active, style, color, choose, dismiss = { picker = null })
        }
    }
}

@Composable
private fun StyleMenu(
    picker: Picker, style: DrawingStyle, color: Color, choose: (DrawingStyle) -> Unit, dismiss: () -> Unit,
) {
    val all = picker == Picker.ALL
    val slot = STRIP_TOUCH_DP.dp
    val columns = when (picker) {
        Picker.WIDTH -> 4
        Picker.PATTERN -> 3
        else -> 6
    }
    DropdownMenu(
        expanded = true, onDismissRequest = dismiss,
        containerColor = TG.NavSurface, shape = RoundedCornerShape(16.dp),
    ) {
        Column(Modifier.width(slot * columns + 16.dp).padding(horizontal = 8.dp)) {
            if (all) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.chart_draw_style), style = TGType.sheetTitle,
                        modifier = Modifier.weight(1f).padding(start = 8.dp))
                    Box(Modifier.size(slot).clip(CircleShape).clickable(role = Role.Button, onClick = dismiss),
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.Close, stringResource(R.string.chart_draw_close_style),
                            Modifier.size(20.dp), tint = TG.TextPrimary)
                    }
                }
            }
            if (all || picker == Picker.COLOR) {
                if (!all) PickerLabel(stringResource(R.string.chart_draw_color))
                val names = stringArrayResource(R.array.chart_draw_palette)
                Row(Modifier.fillMaxWidth().selectableGroup()) {
                    drawingPalette().forEachIndexed { index, value ->
                        StyleChoice(names[index], index == style.color, Modifier.weight(1f),
                            { choose(style.copy(color = index)) }) {
                            ColorDot(Color(value), 24.dp)
                        }
                    }
                }
            }
            // Let both headings use the full row at large font scales.
            if (all && LocalDensity.current.fontScale <= 1.3f) {
                Row(Modifier.fillMaxWidth()) {
                    WidthChoices(style, color, choose, Modifier.weight(4f))
                    PatternChoices(style, color, choose, Modifier.weight(2f))
                }
            } else {
                if (all || picker == Picker.WIDTH) WidthChoices(style, color, choose)
                if (all || picker == Picker.PATTERN) PatternChoices(style, color, choose)
            }
        }
    }
}

@Composable
private fun WidthChoices(
    style: DrawingStyle, color: Color, choose: (DrawingStyle) -> Unit, modifier: Modifier = Modifier,
) {
    Column(modifier) {
        PickerLabel(stringResource(R.string.chart_draw_width))
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            for (level in 1..4) {
                StyleChoice(stringResource(R.string.chart_draw_width_value, level),
                    level == style.width, Modifier.weight(1f), { choose(style.copy(width = level)) }) {
                    StrokeSample(color, level, false)
                }
            }
        }
    }
}

@Composable
private fun PatternChoices(
    style: DrawingStyle, color: Color, choose: (DrawingStyle) -> Unit, modifier: Modifier = Modifier,
) {
    Column(modifier) {
        PickerLabel(stringResource(R.string.chart_draw_line_style))
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            for (dashed in listOf(false, true)) {
                StyleChoice(stringResource(if (dashed) R.string.chart_draw_dashed else R.string.chart_draw_solid),
                    dashed == style.dashed, Modifier.weight(1f), { choose(style.copy(dashed = dashed)) }) {
                    StrokeSample(color, style.width, dashed)
                }
            }
        }
    }
}

@Composable
private fun StyleButton(
    label: String, description: String, width: Dp, enabled: Boolean, click: () -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(Modifier.size(width, STRIP_TOUCH_DP.dp).clip(CircleShape)
        .semantics { contentDescription = label; stateDescription = description }
        .clickable(enabled = enabled, role = Role.Button, onClick = click),
        contentAlignment = Alignment.Center, content = content)
}

@Composable
private fun PickerLabel(label: String) {
    Text(label, style = TGType.sheetItemSupport, color = TG.TextSecondary, modifier = Modifier.padding(horizontal = 6.dp))
}

@Composable
private fun StyleChoice(
    label: String, selected: Boolean, modifier: Modifier, click: () -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier.height(STRIP_TOUCH_DP.dp)
        .semantics { contentDescription = label }
        .selectable(selected, role = Role.RadioButton, onClick = click),
        contentAlignment = Alignment.Center) {
        val shape = RoundedCornerShape(10.dp)
        val highlight = if (selected) Modifier.background(TG.NavPill, shape).border(1.dp, TG.Accent, shape) else Modifier
        Box(Modifier.size(40.dp).then(highlight), contentAlignment = Alignment.Center, content = content)
    }
}

@Composable
private fun ColorDot(color: Color, size: Dp = 16.dp) {
    Box(Modifier.size(size).background(color, CircleShape))
}

@Composable
private fun StrokeSample(color: Color, thickness: Int, dashed: Boolean) {
    Canvas(Modifier.size(26.dp, thickness.dp)) {
        val dash = if (dashed) PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())) else null
        drawLine(color, Offset(0f, center.y), Offset(size.width, center.y), strokeWidth = size.height, pathEffect = dash)
    }
}
