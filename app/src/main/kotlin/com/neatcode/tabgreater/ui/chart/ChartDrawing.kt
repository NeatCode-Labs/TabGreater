package com.neatcode.tabgreater.ui.chart

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Star
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.neatcode.tabgreater.feature.chart.DrawingAction
import com.neatcode.tabgreater.feature.chart.DrawingStyle
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.neatcode.tabgreater.R
import com.neatcode.tabgreater.core.model.TGDimens
import com.neatcode.tabgreater.feature.chart.DrawingCatalogue
import com.neatcode.tabgreater.feature.chart.DrawingGroup
import com.neatcode.tabgreater.feature.chart.DrawingState
import com.neatcode.tabgreater.feature.chart.DrawingTool
import com.neatcode.tabgreater.feature.chart.MagnetMode
import com.neatcode.tabgreater.ui.components.ImmersiveDialogWindow
import com.neatcode.tabgreater.ui.components.TGBottomSheet
import com.neatcode.tabgreater.ui.components.TGSheetOption
import com.neatcode.tabgreater.ui.icons.TGIcons
import com.neatcode.tabgreater.ui.theme.TG
import com.neatcode.tabgreater.ui.theme.TGType
import java.util.Locale

// ---------------------------------------------------------------------------------- labels

/** The UI label of every drawing tool, keyed by its overlay template name. */
internal val DrawingToolLabels: Map<String, Int> = mapOf(
    "segment" to R.string.chart_draw_tool_segment,
    "rayLine" to R.string.chart_draw_tool_ray_line,
    "straightLine" to R.string.chart_draw_tool_straight_line,
    "arrow" to R.string.chart_draw_tool_arrow,
    "horizontalStraightLine" to R.string.chart_draw_tool_horizontal_straight_line,
    "horizontalRayLine" to R.string.chart_draw_tool_horizontal_ray_line,
    "horizontalSegment" to R.string.chart_draw_tool_horizontal_segment,
    "verticalStraightLine" to R.string.chart_draw_tool_vertical_straight_line,
    "verticalRayLine" to R.string.chart_draw_tool_vertical_ray_line,
    "verticalSegment" to R.string.chart_draw_tool_vertical_segment,
    "priceLine" to R.string.chart_draw_tool_price_line,
    "parallelStraightLine" to R.string.chart_draw_tool_parallel_straight_line,
    "priceChannelLine" to R.string.chart_draw_tool_price_channel_line,
    "fibonacciLine" to R.string.chart_draw_tool_fibonacci_line,
    "fibonacciExtension" to R.string.chart_draw_tool_fibonacci_extension,
    "fibonacciSegment" to R.string.chart_draw_tool_fibonacci_segment,
    "fibonacciCircle" to R.string.chart_draw_tool_fibonacci_circle,
    "fibonacciSpiral" to R.string.chart_draw_tool_fibonacci_spiral,
    "fibonacciSpeedResistanceFan" to R.string.chart_draw_tool_fibonacci_speed_resistance_fan,
    "gannBox" to R.string.chart_draw_tool_gann_box,
    "rect" to R.string.chart_draw_tool_rect,
    "circle" to R.string.chart_draw_tool_circle,
    "triangle" to R.string.chart_draw_tool_triangle,
    "parallelogram" to R.string.chart_draw_tool_parallelogram,
    "brush" to R.string.chart_draw_tool_brush,
    "threeWaves" to R.string.chart_draw_tool_three_waves,
    "fiveWaves" to R.string.chart_draw_tool_five_waves,
    "eightWaves" to R.string.chart_draw_tool_eight_waves,
    "anyWaves" to R.string.chart_draw_tool_any_waves,
    "abcd" to R.string.chart_draw_tool_abcd,
    "xabcd" to R.string.chart_draw_tool_xabcd,
    "simpleAnnotation" to R.string.chart_draw_tool_simple_annotation,
    "simpleTag" to R.string.chart_draw_tool_simple_tag,
)

/** Label resource of the tool called [name]; a generic "Drawing" for anything outside the catalogue. */
@StringRes
internal fun drawingToolLabelRes(name: String?): Int =
    name?.let(DrawingToolLabels::get) ?: R.string.chart_draw_tool_unknown

@get:StringRes
internal val DrawingGroup.labelRes: Int
    get() = when (this) {
        DrawingGroup.LINES -> R.string.chart_draw_group_lines
        DrawingGroup.CHANNELS -> R.string.chart_draw_group_channels
        DrawingGroup.FIBONACCI -> R.string.chart_draw_group_fibonacci
        DrawingGroup.SHAPES -> R.string.chart_draw_group_shapes
        DrawingGroup.PATTERNS -> R.string.chart_draw_group_patterns
        DrawingGroup.ANNOTATIONS -> R.string.chart_draw_group_annotations
    }

@get:StringRes
private val MagnetMode.labelRes: Int
    get() = when (this) {
        MagnetMode.NONE -> R.string.chart_draw_magnet_none
        MagnetMode.WEAK -> R.string.chart_draw_magnet_weak
        MagnetMode.STRONG -> R.string.chart_draw_magnet_strong
    }

// ----------------------------------------------------------------------------------- sheet

/** Height of one tool cell, the same as a [TGSheetOption] row. */
private val ToolCellHeight = 44.dp

/** From this window width on the tools sit three to a row (landscape, tablets), else two. */
private val WideSheetFrom = 600.dp

/**
 * The scrolling part of the sheet never takes more than this share of the window. With the handle
 * and the title on top the sheet then stays well clear of the status bar, and because it is never
 * taller than the screen it has a single resting height.
 */
private const val SheetListFraction = 0.6f

/** Used until the window has been measured (its size reads zero on the very first frame). */
private val SheetListFallbackHeight = 420.dp

/**
 * The "Draw" sheet: the tools in a two-column grid (three on wide windows) grouped under captions,
 * then the magnet as one row of three and the other options. Picking a tool closes the sheet so the
 * canvas is free for the taps that place it; the options keep it open.
 *
 * The sheet skips Material's half-expanded state: it opens at its full (capped) height, and one
 * Back or one swipe down closes it. A half-open sheet would cover the chart toolbar, and a tap
 * meant for the toolbar would arm a tool instead (emulator QA).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DrawingSheet(
    drawingState: DrawingState,
    favorites: Set<String>,
    precise: Boolean,
    onFavorite: (String) -> Unit,
    onPrecision: (Boolean) -> Unit,
    onAction: (DrawingAction) -> Unit,
    magnetMode: MagnetMode,
    drawingsVisible: Boolean,
    onPickTool: (String) -> Unit,
    onMagnetMode: (MagnetMode) -> Unit,
    onDrawingsVisible: (Boolean) -> Unit,
    onDeleteAll: () -> Unit,
    onDismiss: () -> Unit,
    enabled: Boolean = true,
    immersive: Boolean = false,
) {
    val window = LocalWindowInfo.current.containerDpSize
    val columns = if (window.width >= WideSheetFrom) 3 else 2
    val listMaxHeight = if (window.height > 0.dp) window.height * SheetListFraction else SheetListFallbackHeight
    TGBottomSheet(
        onDismiss = onDismiss,
        title = stringResource(R.string.chart_draw_title),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        immersive = immersive,
    ) {
        ChartToolList(Modifier.heightIn(max = listMaxHeight)) {
            if (drawingState.canUndo || drawingState.canRedo) {
                val allowHistory = enabled && !drawingState.drawing && drawingState.editingPoint < 0 &&
                    drawingState.needsTextId == null
                Row(Modifier.fillMaxWidth()) {
                    SheetCell(stringResource(R.string.chart_draw_undo), false, Role.Button,
                        allowHistory && drawingState.canUndo, { onAction(DrawingAction.Undo) }, DrawingIcons.undo)
                    SheetCell(stringResource(R.string.chart_draw_redo), false, Role.Button,
                        allowHistory && drawingState.canRedo, { onAction(DrawingAction.Redo) }, DrawingIcons.redo)
                }
            }
            TGSheetOption(
                label = stringResource(R.string.chart_draw_precision),
                checked = precise,
                onClick = { onPrecision(!precise) },
                enabled = enabled,
            )
            Text(
                stringResource(if (precise) R.string.chart_draw_tip else R.string.chart_draw_direct_tip),
                style = TGType.sheetItemSupport, color = TG.TextSecondary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
            val groups = listOf(R.string.chart_draw_favorites to DrawingCatalogue.offered.filter { it.name in favorites }) +
                DrawingGroup.entries.map { it.labelRes to DrawingCatalogue.inGroup(it) }
            groups.forEach { (title, items) ->
                if (items.isEmpty()) return@forEach
                SheetCaption(stringResource(title))
                CellGrid(items, columns) { tool: DrawingTool ->
                    val favorite = tool.name in favorites
                    val label = stringResource(drawingToolLabelRes(tool.name))
                    SheetCell(
                        label = label,
                        selected = drawingState.drawing && drawingState.tool == tool.name,
                        role = Role.Button,
                        enabled = enabled,
                        onClick = { onPickTool(tool.name) },
                        glyph = DrawingIcons[tool.name],
                        favorite = favorite,
                        holdLabel = stringResource(
                            if (favorite) R.string.chart_draw_favorite_remove else R.string.chart_draw_favorite_add, label,
                        ),
                        onHold = { onFavorite(tool.name) },
                    )
                }
            }
            SheetCaption(stringResource(R.string.chart_draw_group_magnet))
            CellGrid(MagnetMode.entries, MagnetMode.entries.size) { mode: MagnetMode ->
                SheetCell(
                    label = stringResource(mode.labelRes),
                    selected = mode == magnetMode,
                    role = Role.RadioButton,
                    enabled = enabled,
                    onClick = { onMagnetMode(mode) },
                )
            }
            SheetCaption(stringResource(R.string.chart_draw_group_options))
            TGSheetOption(
                label = stringResource(R.string.chart_draw_show),
                checked = drawingsVisible,
                onClick = { onDrawingsVisible(!drawingsVisible) },
                enabled = enabled,
            )
            TGSheetOption(
                label = stringResource(R.string.chart_draw_delete_all),
                checked = false,
                onClick = onDeleteAll,
                trailingText = drawingState.count.takeIf { it > 0 }?.toString(),
                enabled = enabled && drawingState.count > 0,
            )
        }
    }
}

/** [items] laid out [columns] to a row; a short last row keeps its cells at the same width. */
@Composable
private fun <T> CellGrid(items: List<T>, columns: Int, cell: @Composable RowScope.(T) -> Unit) {
    items.chunked(columns).forEach { row ->
        Row(Modifier.fillMaxWidth()) {
            row.forEach { item -> cell(item) }
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

/**
 * One cell of the sheet's grid: a [TGSheetOption] cut to share its row. The current value (the
 * magnet mode, the tool being placed) is marked by an accent label rather than a trailing check,
 * which in a grid would sit right before the next cell's label and read as belonging to it.
 * [selected] is also exposed to accessibility services ([role] `RadioButton` for the magnet).
 */
@Composable
private fun RowScope.SheetCell(
    label: String,
    selected: Boolean,
    role: Role,
    enabled: Boolean,
    onClick: () -> Unit,
    glyph: ImageVector? = null,
    favorite: Boolean = false,
    holdLabel: String? = null,
    onHold: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .weight(1f)
            .heightIn(min = ToolCellHeight)
            .then(if (onHold == null) Modifier.selectable(selected = selected, enabled = enabled, role = role, onClick = onClick)
                else Modifier.combinedClickable(enabled = enabled, role = role, onClick = onClick,
                    onLongClick = onHold, onLongClickLabel = holdLabel))
            .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = when { !enabled -> TG.TextTertiary; selected -> TG.Accent; else -> TG.TextPrimary }
        if (glyph != null) {
            Icon(glyph, contentDescription = null, tint = tint, modifier = Modifier.size(21.dp))
            Spacer(Modifier.width(9.dp))
        }
        Text(
            text = label,
            modifier = Modifier.weight(1f, fill = false),
            style = if (onHold != null) TGType.body else TGType.sheetItem,
            color = tint,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (favorite) Icon(Icons.Outlined.Star, null, tint = TG.Accent, modifier = Modifier.padding(start = 4.dp).size(14.dp))
    }
}

/** A section caption inside the sheet, in the settings screen's accent caps. */
@Composable
private fun SheetCaption(text: String) {
    Text(
        text = text.uppercase(Locale.ROOT),
        style = TGType.sectionHeader,
        maxLines = 1,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 6.dp),
    )
}

// ----------------------------------------------------------------------------------- strip

private val StripShape = RoundedCornerShape(percent = 50)

/** Pills of the strip are taller than the `log` / `auto` pills: they are the only way to act on a drawing. */
internal const val STRIP_HEIGHT_DP = TGDimens.CHIP_H_DP + 8
private val StripPillHeight = STRIP_HEIGHT_DP.dp

/** Gap between the strip and the edges of the plot it sits in. */
internal const val STRIP_MARGIN_DP = 8

/** Where the strip goes while the page has not reported its plot: just under the candle legend. */
internal const val STRIP_FALLBACK_TOP_DP = 48

/** Least gap between the candle legend's bottom edge and the strip. */
internal const val STRIP_LEGEND_GAP_DP = 4

/**
 * Touch target of a strip button. The pill drawn for it stays [STRIP_HEIGHT_DP] tall; the target
 * reaches past it, so the strip's row is this tall and centred on the pills.
 */
internal const val STRIP_TOUCH_DP = 48

/** How far a button's touch target reaches past its pill above and below (and left and right). */
internal const val STRIP_TOUCH_OVERHANG_DP = (STRIP_TOUCH_DP - STRIP_HEIGHT_DP) / 2

/**
 * The strip's place on the canvas, in dp from the canvas' top-left corner, and the widest it may
 * be (`null`: no limit known).
 */
internal data class StripSlot(val startDp: Int, val topDp: Int, val maxWidthDp: Int?)

/**
 * The bottom-left corner of the candle pane's plot ([DrawingState.plotLeft] ..
 * [DrawingState.plotBottom]). Nothing that has to stay readable lives there: the candle legend
 * is at the top of that pane, an indicator's at the top of its own pane below, the price labels
 * are right of [DrawingState.plotWidth] and the time labels under the plot. The strip is also
 * kept [bottomReserveDp] above the canvas' bottom edge, where the `log` / `auto` pills (and, in
 * fullscreen, the toolbar) float over it.
 *
 * A candle pane too short for that (many indicator panes, a landscape window) would put the
 * strip on the legend ([DrawingState.legendBottom]). It then moves down to the bottom-left of the
 * lowest pane, where only indicator lines are, and when even that is not below the legend (no
 * indicator pane) it sits right under the legend: the legend always stays readable.
 *
 * `topDp` is where the pills are drawn; the buttons' touch targets reach
 * [STRIP_TOUCH_OVERHANG_DP] above and below it.
 *
 * @param canvasHeightDp height of the canvas the slot is measured in.
 */
internal fun stripSlot(state: DrawingState, canvasHeightDp: Int, bottomReserveDp: Int): StripSlot {
    if (state.plotWidth <= 0 || state.plotBottom <= 0) {
        return StripSlot(STRIP_MARGIN_DP, STRIP_FALLBACK_TOP_DP, null)
    }
    val lowestTop = canvasHeightDp - bottomReserveDp - STRIP_HEIGHT_DP
    val preferred = minOf(state.plotBottom - STRIP_MARGIN_DP - STRIP_HEIGHT_DP, lowestTop)
    val clearOfLegend = state.legendBottom + STRIP_LEGEND_GAP_DP
    val top = when {
        state.raised && preferred >= clearOfLegend -> clearOfLegend
        state.legendBottom <= 0 || preferred >= clearOfLegend -> preferred   // 0: not reported
        lowestTop >= clearOfLegend -> lowestTop
        else -> clearOfLegend
    }.coerceAtLeast(0)
    val maxWidth = (state.plotWidth - 2 * STRIP_MARGIN_DP).coerceAtLeast(STRIP_HEIGHT_DP)
    return StripSlot(state.plotLeft + STRIP_MARGIN_DP, top, maxWidth)
}

/**
 * The floating strip in the bottom-left corner of the candle pane's plot ([stripSlot]). During
 * placement it shows the current step, live line controls and point actions. A completed
 * selection offers anchor editing, appearance, locking, deletion and dismissal. Undo and redo
 * live in the global drawing sheet because they are not scoped to the current selection.
 * A label that does not fit the plot's width is cut with an ellipsis; the buttons always show.
 *
 * @param canvasHeight height of the canvas box the strip is placed in (top-start aligned).
 * @param bottomReserve what floats over the bottom of that box and must stay uncovered.
 */
@Composable
internal fun DrawingStrip(
    state: DrawingState,
    onAction: (DrawingAction) -> Unit,
    immersive: Boolean,
    onCancel: () -> Unit,
    onToggleLock: () -> Unit,
    onDelete: () -> Unit,
    canvasHeight: Dp,
    bottomReserve: Dp,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (!state.busy) return
    var editing by remember(state.selectedId) { mutableStateOf(false) }
    if (editing && state.selectedId != null) {
        DrawingStyleSheet(state.selectedStyle ?: DrawingStyle(), immersive, { editing = false }) { style ->
            state.selectedId?.let { onAction(DrawingAction.Style(it, style)) }
            editing = false
        }
    }
    val slot = stripSlot(state, canvasHeight.value.toInt(), bottomReserve.value.toInt())
    // The row is as tall as the buttons' touch targets and centred on the pills at slot.topDp.
    // The buttons follow each other with no gap: their pills are then 2 * STRIP_TOUCH_OVERHANG_DP
    // apart, so lock and delete are hard to hit by mistake.
    // Reserve all five 48 dp targets on narrow phones, even with a wide price axis.
    val rowWidth = slot.maxWidthDp?.coerceAtLeast(5 * STRIP_TOUCH_DP)
    val placed = modifier
        .offset(x = slot.startDp.dp, y = (slot.topDp - STRIP_TOUCH_OVERHANG_DP).dp)
        .height(STRIP_TOUCH_DP.dp)
        // The text and gaps between buttons must never forward a tap to the WebView.
        .pointerInput(Unit) { awaitEachGesture { awaitFirstDown().consume() } }
        .then(if (rowWidth != null) Modifier.widthIn(max = rowWidth.dp) else Modifier)
    when {
        state.drawing -> PlacementStrip(state, onAction, onCancel, enabled, placed)

        state.editingPoint >= 0 -> Row(placed, verticalAlignment = Alignment.CenterVertically) {
            val current = state.editingPoint
            val tight = (rowWidth ?: 360) < 292 || LocalDensity.current.fontScale > 1.15f
            val showPrevious = state.pointCount > 1 && (!tight || current > 0)
            val showNext = state.pointCount > 1 && (!tight || current + 1 < state.pointCount)
            if (showPrevious) {
                StripIcon(
                    DrawingIcons.previous, stringResource(R.string.chart_draw_previous),
                    { onAction(DrawingAction.EditPoint(current - 1)) }, enabled = enabled && current > 0,
                )
            }
            val progress = stringResource(R.string.chart_draw_edit_progress, current + 1, state.pointCount)
            val hint = stringResource(R.string.chart_draw_drag)
            val controls = 2 + (if (showNext) 1 else 0) + (if (showPrevious) 1 else 0)
            val compact = ((rowWidth ?: 360) - controls * STRIP_TOUCH_DP) / LocalDensity.current.fontScale < 96f
            Column(
                Modifier.weight(1f, fill = false).clip(RoundedCornerShape(10.dp)).background(TG.ChipFill)
                    .padding(horizontal = 6.dp)
                    .semantics(mergeDescendants = true) { contentDescription = "$hint, $progress" },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (!compact || state.pointCount == 1) {
                    Text(hint, style = TGType.toolbarChip, color = TG.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (state.pointCount > 1) {
                    Text(progress, style = TGType.toolbarChip, color = TG.Accent, maxLines = 1)
                }
            }
            if (showNext) {
                StripIcon(
                    DrawingIcons.next, stringResource(R.string.chart_draw_next_point),
                    { onAction(DrawingAction.EditPoint(current + 1)) }, enabled = enabled && current + 1 < state.pointCount,
                )
            }
            StripIcon(Icons.Outlined.Check, stringResource(R.string.chart_draw_apply_point),
                { onAction(DrawingAction.ApplyPointEdit) }, active = true, enabled = enabled)
            StripIcon(Icons.Outlined.Close, stringResource(R.string.chart_draw_cancel_point),
                { onAction(DrawingAction.CancelPointEdit) }, enabled = enabled)
        }
        else -> Row(placed, verticalAlignment = Alignment.CenterVertically) {
            if (state.pointCount > 0 && !state.selectedLocked) {
                val label = stringResource(if (state.pointCount == 1) R.string.chart_draw_point else R.string.chart_draw_points)
                val edit = { onAction(DrawingAction.EditPoint()) }
                if ((slot.maxWidthDp ?: 360) >= 283 && LocalDensity.current.fontScale <= 1.1f) {
                    Box(
                        Modifier.weight(1f, fill = false).height(STRIP_TOUCH_DP.dp)
                            .clickable(enabled = enabled, role = Role.Button, onClick = edit),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.height(StripPillHeight).clip(StripShape).background(TG.ChipFill)
                                .border(1.dp, TG.Accent, StripShape).padding(horizontal = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(label, style = TGType.toolbarChip, color = TG.Accent, maxLines = 1)
                        }
                    }
                } else {
                    StripIcon(DrawingIcons.point, label, edit, active = true, enabled = enabled)
                }
            }
            StripIcon(TGIcons.Draw, stringResource(R.string.chart_draw_style), { editing = true },
                enabled = enabled && !state.selectedLocked)
            StripIcon(
                imageVector = if (state.selectedLocked) TGIcons.Lock else TGIcons.LockOpen,
                contentDescription = stringResource(
                    if (state.selectedLocked) R.string.cd_chart_draw_unlock else R.string.cd_chart_draw_lock,
                ),
                onClick = onToggleLock,
                active = state.selectedLocked,
                enabled = enabled,
            )
            StripIcon(Icons.Outlined.Delete, stringResource(R.string.cd_chart_draw_delete), onDelete, enabled = enabled)
            StripIcon(Icons.Outlined.Check, stringResource(R.string.chart_draw_deselect),
                { onAction(DrawingAction.Deselect) }, active = true, enabled = enabled)
        }
    }
}

/** Keep the same style controls from the first point to the last, including the extra wave action. */
@Composable
private fun PlacementStrip(
    state: DrawingState,
    onAction: (DrawingAction) -> Unit,
    onCancel: () -> Unit,
    enabled: Boolean,
    modifier: Modifier,
) {
    val tool = stringResource(drawingToolLabelRes(state.tool))
    val waves = state.tool == "anyWaves"
    val previous = state.step > 1 && state.tool != "brush"
    val finishWave = waves && state.step > 2
    val progress = if (state.steps > 0) stringResource(R.string.chart_draw_edit_progress, state.step, state.steps) else null
    val label = when {
        progress != null -> stringResource(R.string.chart_draw_progress, tool, state.step, state.steps)
        state.tool == "brush" -> tool
        else -> stringResource(R.string.chart_draw_placing, tool)
    }
    val measure = rememberTextMeasurer()
    val labelStyle = TGType.toolbarChip
    val density = LocalDensity.current
    fun labelWidth(text: String) = with(density) {
        // Include the gap after the style group, padding and a pixel of rounding headroom.
        measure.measure(text, labelStyle, softWrap = false, maxLines = 1).size.width.toDp() + 21.dp
    }
    BoxWithConstraints(modifier) {
        val target = STRIP_TOUCH_DP.dp
        val fixed = if (state.precise) 2 else 1 // confirm and cancel
        val maxActions = fixed + when {
            waves -> 2
            state.steps > 1 || previous -> 1
            else -> 0
        }
        val available = maxWidth - target * maxActions
        val minimumLabel = progress?.let { labelWidth(it) } ?: 56.dp
        val styleWidth = when {
            state.draftId == null -> 0.dp
            available >= target * 3 + minimumLabel -> target * 3
            else -> (available - minimumLabel).coerceIn(target, 80.dp)
        }
        val actions = fixed + (if (previous) 1 else 0) + (if (finishWave) 1 else 0)
        // The label gives up space to Previous and Finish wave. Neither the style buttons
        // nor the confirm/cancel pair should shift under a finger as the step changes.
        val fullLabelWidth = labelWidth(label)
        val space = minOf(available - styleWidth, fullLabelWidth, 220.dp) + target * (maxActions - actions)
        Row(verticalAlignment = Alignment.CenterVertically) {
            state.draftId?.let { DrawingStyleControls(it, state.draftStyle, styleWidth, enabled, onAction) }
            if (space >= 32.dp) {
                StripLabel(if (fullLabelWidth <= space) label else progress ?: tool, space)
            } else if (space > 0.dp) {
                Spacer(Modifier.width(space))
            }
            if (previous) StripIcon(DrawingIcons.previous, stringResource(R.string.chart_draw_previous),
                { onAction(DrawingAction.PreviousPoint) }, enabled = enabled)
            if (finishWave) StripIcon(DrawingIcons.finish, stringResource(R.string.chart_draw_finish),
                { onAction(DrawingAction.FinishWaves) }, active = true, enabled = enabled)
            val last = state.steps > 0 && state.step == state.steps
            if (state.precise) StripIcon(Icons.Outlined.Check,
                stringResource(if (last) R.string.chart_draw_done else R.string.chart_draw_place),
                { onAction(DrawingAction.PlacePoint) }, active = true, enabled = enabled)
            StripIcon(Icons.Outlined.Close, stringResource(R.string.cd_chart_draw_cancel), onCancel, enabled = enabled)
        }
    }
}

@Composable
private fun StripLabel(text: String, space: Dp) {
    Box(
        modifier = Modifier
            .width(space)
            .padding(start = 4.dp)
            .height(StripPillHeight)
            .clip(RoundedCornerShape(8.dp))
            .background(TG.ChipFill)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = TGType.toolbarChip,
            color = TG.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A strip button: a round [StripPillHeight] pill inside a [STRIP_TOUCH_DP] square touch target. */
@Composable
private fun StripIcon(
    imageVector: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    active: Boolean = false,
    enabled: Boolean = true,
) {
    Box(
        modifier = Modifier
            .size(STRIP_TOUCH_DP.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(StripPillHeight)
                .clip(StripShape)
                .background(TG.ChipFill)
                .border(1.dp, if (enabled && active) TG.Accent else TG.Outline, StripShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = imageVector,
                contentDescription = contentDescription,
                tint = when { !enabled -> TG.TextTertiary; active -> TG.Accent; else -> TG.TextPrimary },
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DrawingStyleSheet(
    original: DrawingStyle,
    immersive: Boolean,
    dismiss: () -> Unit,
    apply: (DrawingStyle) -> Unit,
) {
    var value by remember(original) { mutableStateOf(original) }
    val palette = drawingPalette()
    val labels = stringArrayResource(R.array.chart_draw_palette)
    TGBottomSheet(
        title = stringResource(R.string.chart_draw_style), onDismiss = dismiss, immersive = immersive,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            SheetCaption(stringResource(R.string.chart_draw_color))
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                palette.forEachIndexed { index, color ->
                    Box(
                        Modifier.weight(1f).height(48.dp)
                            .semantics { contentDescription = labels[index] }
                            .selectable(value.color == index, role = Role.RadioButton) { value = value.copy(color = index) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.size(34.dp)
                            .border(2.dp, if (value.color == index) TG.TextPrimary else Color.Transparent, StripShape)
                            .padding(5.dp).background(Color(color), StripShape))
                    }
                }
            }
            SheetCaption(stringResource(R.string.chart_draw_width))
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                (1..4).forEach { width ->
                    Box(
                        Modifier.weight(1f).height(44.dp).semantics { contentDescription = "$width px" }
                            .selectable(value.width == width, role = Role.RadioButton) { value = value.copy(width = width) }
                            .padding(4.dp).background(if (value.width == width) TG.NavPill else TG.ChipFill, StripShape),
                        contentAlignment = Alignment.Center,
                    ) { Box(Modifier.fillMaxWidth(0.6f).height(width.dp).background(Color(palette[value.color]), StripShape)) }
                }
            }
            TGSheetOption(label = stringResource(R.string.chart_draw_dashed), checked = value.dashed,
                onClick = { value = value.copy(dashed = !value.dashed) })
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel), color = TG.TextSecondary) }
                TextButton(onClick = { apply(value) }) { Text(stringResource(android.R.string.ok), color = TG.Accent) }
            }
        }
    }
}

// --------------------------------------------------------------------------------- dialogs

/**
 * Asks for the text of a just-placed "Text" or "Tag" drawing, titled after the tool ([tool], the
 * template name). OK is only enabled with some text; cancelling removes the drawing, which would
 * otherwise sit on the chart empty.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DrawingTextDialog(
    tool: String?,
    onConfirm: (String) -> Unit,
    onCancel: () -> Unit,
    immersive: Boolean = false,
) {
    val textFieldState = rememberTextFieldState()
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(focusRequester) { focusRequester.requestFocus() }
    val canConfirm = textFieldState.text.isNotBlank()

    val title = stringResource(textDialogTitleRes(tool))
    // A landscape phone is 360 dp tall and the keyboard takes ~265 dp of that: the usual
    // title / field / buttons stack cannot fit above it, so the dialog collapses to one row with
    // the title as the field's placeholder.
    val compact = LocalWindowInfo.current.containerDpSize.height < CompactTextDialogBelow
    val confirm = { onConfirm(textFieldState.text.toString().trim()) }

    val field: @Composable (Modifier) -> Unit = { modifier ->
        Box(
            modifier
                .heightIn(min = TextFieldHeight)
                .clip(RoundedCornerShape(TextFieldCorner))
                .background(TG.ChipFill)
                .border(1.dp, TG.Outline, RoundedCornerShape(TextFieldCorner))
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            BasicTextField(
                state = textFieldState,
                modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                textStyle = TGType.sheetItem,
                lineLimits = TextFieldLineLimits.SingleLine,
                cursorBrush = SolidColor(TG.Accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                onKeyboardAction = { if (canConfirm) confirm() },
                decorator = TextFieldDecorator { innerTextField ->
                    if (compact && textFieldState.text.isEmpty()) {
                        Text(text = title, style = TGType.sheetItem, color = TG.TextTertiary)
                    }
                    innerTextField()
                },
            )
        }
    }
    val buttons: @Composable RowScope.() -> Unit = {
        TextButton(onClick = onCancel) {
            Text(text = stringResource(R.string.action_cancel), style = TGType.button)
        }
        TextButton(onClick = confirm, enabled = canConfirm) {
            Text(
                text = stringResource(R.string.action_ok),
                style = TGType.button,
                color = if (canConfirm) TG.Accent else TG.TextTertiary,
            )
        }
    }

    BasicAlertDialog(
        onDismissRequest = onCancel,
        // The immersive window no longer fits system windows, so the keyboard would cover the
        // buttons; the padding lifts the dialog above it (a no-op when the window resizes itself).
        modifier = Modifier.imePadding(),
    ) {
        if (immersive) ImmersiveDialogWindow()
        Surface(
            shape = RoundedCornerShape(TextDialogCorner),
            color = TG.NavSurface,
            contentColor = TG.TextPrimary,
        ) {
            if (compact) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    field(Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    buttons()
                }
            } else {
                Column(Modifier.padding(24.dp)) {
                    Text(text = title, style = TGType.sheetTitle)
                    Spacer(Modifier.height(16.dp))
                    field(Modifier.fillMaxWidth())
                    Spacer(Modifier.height(24.dp))
                    Row(Modifier.align(Alignment.End), content = buttons)
                }
            }
        }
    }
}

/** Below this window height the text dialog is one row (a phone in landscape). */
private val CompactTextDialogBelow = 480.dp
private val TextDialogCorner = 28.dp

/** The text dialog's title: the tool's own label ("Text", "Tag"), "Text" when it is not known. */
@StringRes
internal fun textDialogTitleRes(tool: String?): Int =
    if (tool != null && tool in DrawingToolLabels) drawingToolLabelRes(tool) else R.string.chart_draw_text_title

/**
 * "Delete all drawings?" for the market on screen, named with its exchange ([market], e.g.
 * "Binance BTC/USDT"): drawings are kept per exchange. The delete cannot be undone.
 *
 * @param immersive keep the system bars hidden while the dialog is up (fullscreen chart).
 */
@Composable
internal fun DeleteAllDrawingsDialog(
    market: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    enabled: Boolean = true,
    immersive: Boolean = false,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = TG.NavSurface,
        titleContentColor = TG.TextPrimary,
        textContentColor = TG.TextSecondary,
        title = {
            if (immersive) ImmersiveDialogWindow()
            Text(text = stringResource(R.string.chart_draw_delete_all_title), style = TGType.sheetTitle)
        },
        text = { Text(text = stringResource(R.string.chart_draw_delete_all_body, market), style = TGType.body) },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = enabled) {
                Text(
                    text = stringResource(R.string.chart_draw_delete_all_confirm),
                    style = TGType.button,
                    color = TG.Down,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.action_cancel), style = TGType.button)
            }
        },
    )
}

private val TextFieldHeight = 44.dp
private val TextFieldCorner = 8.dp
