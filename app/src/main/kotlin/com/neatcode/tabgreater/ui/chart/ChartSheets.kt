package com.neatcode.tabgreater.ui.chart

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.neatcode.tabgreater.R
import com.neatcode.tabgreater.core.model.Timeframe
import com.neatcode.tabgreater.feature.chart.ChartHistory
import com.neatcode.tabgreater.feature.chart.HistoryTarget
import com.neatcode.tabgreater.feature.chart.CandleType
import com.neatcode.tabgreater.feature.chart.DrawingState
import com.neatcode.tabgreater.feature.chart.DrawingAction
import com.neatcode.tabgreater.feature.chart.IndicatorCatalogue
import com.neatcode.tabgreater.feature.chart.IndicatorSpec
import com.neatcode.tabgreater.feature.chart.IndexChartSeries
import com.neatcode.tabgreater.feature.chart.MagnetMode
import com.neatcode.tabgreater.ui.components.TGBottomSheet
import com.neatcode.tabgreater.ui.components.TGSheetOption
import com.neatcode.tabgreater.ui.icons.TGIcons
import com.neatcode.tabgreater.ui.theme.TG
import com.neatcode.tabgreater.ui.theme.TGType
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Which bottom sheet the chart toolbar has open. */
enum class ChartSheet { CANDLE_TYPE, INDICATORS, DRAWING, IMAGE }

enum class ChartImageAction { SHARE, SAVE }

/** The chart's bottom sheets; nothing is drawn while [sheet] is `null`. */
@Composable
fun ChartSheets(
    sheet: ChartSheet?,
    state: ChartUiState,
    onDismiss: () -> Unit,
    onCandleType: (CandleType) -> Unit,
    onToggleIndicator: (String) -> Unit,
    tradeCandles: Boolean = true,
    indexSeries: IndexChartSeries? = null,
    indexOnly: Boolean = false,
    dailyCloses: Boolean = false,
    drawingState: DrawingState = DrawingState.IDLE,
    onFavorite: (String) -> Unit = {},
    onPrecision: (Boolean) -> Unit = {},
    onDrawingAction: (DrawingAction) -> Unit = {},
    onPickTool: (String) -> Unit = {},
    onMagnetMode: (MagnetMode) -> Unit = {},
    onDrawingsVisible: (Boolean) -> Unit = {},
    onDeleteAllDrawings: () -> Unit = {},
    history: ChartHistory? = null,
    onChooseDate: (() -> Unit)? = null,
    onOpenArchive: (Long) -> Unit = {},
    onHistory: (HistoryTarget) -> Unit = {},
    indexRanges: List<IndexChartSeries> = emptyList(),
    onIndexRange: (Long?) -> Unit = {},
    onImageAction: (ChartImageAction) -> Unit = {},
    enabled: Boolean = true,
    immersive: Boolean = false,
) {
    when (sheet) {
        null -> Unit
        ChartSheet.IMAGE -> ChartImageSheet(
            title = stringResource(R.string.chart_image_title, state.pair, state.settings.timeframe.label),
            onDismiss = onDismiss,
            onSelect = { action -> onDismiss(); onImageAction(action) },
            enabled = enabled,
            immersive = immersive,
        )
        ChartSheet.CANDLE_TYPE -> CandleTypeSheet(
            dailyCloses = dailyCloses,
            selected = state.settings.candleType,
            indexSeries = indexSeries,
            timeframe = state.settings.timeframe,
            history = history,
            onChooseDate = onChooseDate?.let { open -> { onDismiss(); open() } },
            onOpenArchive = { onDismiss(); onOpenArchive(it) },
            indexRanges = indexRanges,
            onIndexRange = { onDismiss(); onIndexRange(it) },
            navigationEnabled = enabled && !drawingState.drawing && drawingState.editingPoint < 0,
            onHistory = { target -> onDismiss(); onHistory(target) },
            onSelect = { type ->
                onCandleType(type)
                onDismiss()
            },
            onDismiss = onDismiss,
            enabled = enabled,
            immersive = immersive,
        )
        ChartSheet.INDICATORS -> IndicatorsSheet(
            indexOnly = indexOnly, dailyCloses = dailyCloses,
            selected = state.settings.indicators,
            tradeCandles = tradeCandles,
            indexSeries = indexSeries,
            onToggle = onToggleIndicator,
            onDismiss = onDismiss,
            enabled = enabled,
            immersive = immersive,
        )
        ChartSheet.DRAWING -> DrawingSheet(
            drawingState = drawingState,
            precise = state.settings.precisionDrawing,
            favorites = state.settings.favoriteTools,
            onFavorite = onFavorite,
            onPrecision = onPrecision,
            onAction = { action -> onDismiss(); onDrawingAction(action) },
            magnetMode = state.settings.magnetMode,
            drawingsVisible = state.settings.drawingsVisible,
            onPickTool = { name ->
                onDismiss()
                onPickTool(name)
            },
            onMagnetMode = onMagnetMode,
            onDrawingsVisible = onDrawingsVisible,
            onDeleteAll = {
                onDismiss()
                onDeleteAllDrawings()
            },
            onDismiss = onDismiss,
            enabled = enabled,
            immersive = immersive,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CandleTypeSheet(
    dailyCloses: Boolean,
    selected: CandleType,
    indexSeries: IndexChartSeries?,
    timeframe: Timeframe,
    history: ChartHistory?,
    onChooseDate: (() -> Unit)?,
    onOpenArchive: (Long) -> Unit,
    indexRanges: List<IndexChartSeries>,
    onIndexRange: (Long?) -> Unit,
    navigationEnabled: Boolean,
    onHistory: (HistoryTarget) -> Unit,
    onSelect: (CandleType) -> Unit,
    onDismiss: () -> Unit,
    enabled: Boolean,
    immersive: Boolean = false,
) {
    TGBottomSheet(
        onDismiss = onDismiss, title = stringResource(R.string.chart_type_title), immersive = immersive,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (indexSeries?.snapshots == true) {
                Text(stringResource(when {
                    indexSeries.monthlyInput -> R.string.reference_monthly_type
                    indexSeries.weeklyInput -> R.string.reference_weekly_type
                    indexSeries.referenceKey != null -> R.string.reference_daily_type
                    else -> R.string.index_daily_type
                }), style = TGType.sheetItemSupport,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
            } else {
                CandleType.entries.forEach { type ->
                    TGSheetOption(
                        label = stringResource(type.labelRes),
                        checked = type == selected,
                        onClick = { onSelect(type) },
                        enabled = enabled,
                    )
                }
            }
            if (history != null) {
                val datedHistory = if (indexSeries?.referenceKey != null) {
                    history.copy(first = indexSeries.firstSampleMs, last = indexSeries.lastSampleMs)
                } else history.archiveStart?.let { history.copy(first = it) } ?: history
                HistorySection(datedHistory, timeframe, navigationEnabled, onHistory, onChooseDate, onOpenArchive)
                if (indexRanges.size > 1) {
                    val current = indexRanges.indexOfFirst { it.points.first().timestamp == history.first }
                    Text(stringResource(R.string.index_chart_gap), style = TGType.sheetItemSupport,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))
                    for (n in listOf(current - 1, current + 1)) {
                        val range = indexRanges.getOrNull(n) ?: continue
                        val first = range.points.first().timestamp
                        TGSheetOption(
                            label = stringResource(R.string.chart_history_dates,
                                historyDate.format(Instant.ofEpochMilli(range.firstSampleMs)),
                                historyDate.format(Instant.ofEpochMilli(range.lastSampleMs))),
                            checked = false,
                            onClick = { onIndexRange(first.takeUnless { n == 0 }) },
                            enabled = navigationEnabled,
                        )
                    }
                }
            }
        }
    }
}

internal val historyDate = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US).withZone(ZoneOffset.UTC)

@Composable
private fun HistorySection(
    history: ChartHistory, timeframe: Timeframe, enabled: Boolean, onHistory: (HistoryTarget) -> Unit,
    onChooseDate: (() -> Unit)?, onOpenArchive: (Long) -> Unit,
) {
    val dates = stringResource(
        R.string.chart_history_dates,
        historyDate.format(Instant.ofEpochMilli(history.first)),
        historyDate.format(Instant.ofEpochMilli(history.last)),
    )
    val paged = history.more && timeframe.seconds < Timeframe.D1.seconds
    HorizontalDivider(color = TG.Outline, modifier = Modifier.padding(vertical = 8.dp))
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
        Text(pluralStringResource(R.plurals.chart_history_count, history.count, history.count), style = TGType.sheetItem)
        Text(dates, style = TGType.sheetItemSupport, modifier = Modifier.padding(top = 4.dp))
        if (history.failed) {
            Text(stringResource(R.string.chart_history_failed), style = TGType.sheetItemSupport, color = TG.Warning)
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        TextButton(
            onClick = { onHistory(HistoryTarget.START) }, modifier = Modifier.weight(1f),
            enabled = enabled && !history.loading,
        ) {
            Text(stringResource(if (paged) R.string.chart_history_earlier else R.string.chart_history_oldest))
        }
        if (onChooseDate != null) {
            TextButton(onClick = onChooseDate, modifier = Modifier.weight(1.25f), enabled = enabled && !history.loading) {
                Text(stringResource(R.string.chart_history_date))
            }
        }
        TextButton(onClick = { onHistory(HistoryTarget.LATEST) }, modifier = Modifier.weight(1f), enabled = enabled) {
            Text(stringResource(R.string.chart_history_latest))
        }
    }
    history.earlierEnd?.let { before ->
        val note = if (before == history.first) R.string.chart_history_file else R.string.chart_history_gap
        Text(stringResource(note), style = TGType.sheetItemSupport,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))
        TGSheetOption(
            label = stringResource(R.string.chart_history_archive, historyDate.format(Instant.ofEpochMilli(before - 1))),
            checked = false,
            enabled = enabled && !history.loading,
            onClick = { onOpenArchive(before) },
        )
    }
}

/**
 * The 11 built-in indicators as checkable rows, each showing the parameters it is calculated
 * with (`5 · 10 · 30 · 60`). The sheet stays open so several can be toggled in one visit.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun IndicatorsSheet(
    indexOnly: Boolean, dailyCloses: Boolean,
    selected: List<IndicatorSpec>,
    tradeCandles: Boolean,
    indexSeries: IndexChartSeries?,
    onToggle: (String) -> Unit,
    onDismiss: () -> Unit,
    enabled: Boolean,
    immersive: Boolean = false,
) {
    TGBottomSheet(
        onDismiss = onDismiss, title = stringResource(R.string.chart_indicators_title), immersive = immersive,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        ChartToolList {
            IndicatorCatalogue.entries.forEach { spec ->
                val restriction = if (indexOnly) archiveRestriction(spec, dailyCloses) else indexSeries?.restriction(spec)
                val reason = when (restriction) {
                    IndexRestriction.VOLUME -> stringResource(R.string.index_no_volume)
                    IndexRestriction.RANGE -> stringResource(when {
                        indexSeries == null -> R.string.index_needs_range
                        indexSeries.monthlyInput || indexSeries.referenceKey != null && !indexSeries.weeklyInput ->
                            R.string.reference_needs_week
                        indexSeries.weeklyInput -> R.string.reference_needs_month
                        else -> R.string.index_needs_range
                    })
                    IndexRestriction.HISTORY -> pluralStringResource(R.plurals.index_needs_bars, spec.firstResultAt, spec.firstResultAt)
                    null -> if (!tradeCandles && spec.requiresTrades) stringResource(R.string.chart_volume_last_only) else null
                }
                TGSheetOption(
                    label = spec.name,
                    checked = reason == null && selected.any { it.name == spec.name },
                    onClick = { onToggle(spec.name) },
                    trailingText = reason ?: (indexSeries?.effectiveSpec(spec) ?: spec).paramsLabel,
                    enabled = enabled && reason == null,
                )
            }
        }
    }
}

/** Let users cancel without capturing the chart or clearing a drawing selection. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChartImageSheet(
    title: String,
    onDismiss: () -> Unit,
    onSelect: (ChartImageAction) -> Unit,
    enabled: Boolean,
    immersive: Boolean,
) {
    TGBottomSheet(
        onDismiss = onDismiss, title = title, immersive = immersive,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            ImageActionRow(Icons.Outlined.Share, stringResource(R.string.chart_share_image), enabled) {
                onSelect(ChartImageAction.SHARE)
            }
            val label = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) R.string.chart_save_gallery
                else R.string.chart_save_document
            ImageActionRow(TGIcons.Download, stringResource(label), enabled) { onSelect(ChartImageAction.SAVE) }
        }
    }
}

@Composable
private fun ImageActionRow(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(24.dp), tint = if (enabled) TG.TextSecondary else TG.TextTertiary)
        Text(label, Modifier.padding(start = 16.dp), style = TGType.sheetItem,
            color = if (enabled) TG.TextPrimary else TG.TextTertiary)
    }
}

/** `5 · 10 · 30 · 60`, or `null` for an indicator without parameters. */
private val IndicatorSpec.paramsLabel: String?
    get() = calcParams.takeIf { it.isNotEmpty() }?.joinToString(" · ")

private val CandleType.labelRes: Int
    get() = when (this) {
        CandleType.CANDLE_SOLID -> R.string.chart_type_candles
        CandleType.CANDLE_STROKE -> R.string.chart_type_hollow
        CandleType.OHLC -> R.string.chart_type_ohlc
        CandleType.AREA -> R.string.chart_type_area
    }
