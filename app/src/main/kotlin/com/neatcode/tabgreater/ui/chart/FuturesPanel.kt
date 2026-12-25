package com.neatcode.tabgreater.ui.chart

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neatcode.tabgreater.R
import com.neatcode.tabgreater.core.model.DerivativesMetrics
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketHours
import com.neatcode.tabgreater.core.model.PriceBasis
import com.neatcode.tabgreater.core.model.PriceFormat
import com.neatcode.tabgreater.core.model.TGDimens
import com.neatcode.tabgreater.core.model.Timeframe
import com.neatcode.tabgreater.ui.components.TGBottomSheet
import com.neatcode.tabgreater.ui.theme.TG
import com.neatcode.tabgreater.ui.theme.TGType
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun futuresButtonWidth() = with(LocalDensity.current) {
    // Scale from the actual label size. Android scales large display text nonlinearly.
    maxOf(74.dp, 10.sp.toDp() * 4.2f + 32.dp)
}

/** The whole surface is a button. Its second line always names the chart's active price. */
@Composable
internal fun FuturesDisclosure(selected: PriceBasis, expanded: Boolean, onClick: () -> Unit) {
    val status = stringResource(if (expanded) R.string.chart_expanded else R.string.chart_collapsed)
    val action = stringResource(if (expanded) R.string.chart_collapse_futures else R.string.chart_expand_futures)
    val basis = when (selected) {
        PriceBasis.LAST -> R.string.chart_last
        PriceBasis.MARK -> R.string.chart_basis_mark
        PriceBasis.INDEX -> R.string.chart_basis_index
    }
    val shape = RoundedCornerShape(8.dp)
    val largeText = LocalDensity.current.fontScale > 1.1f
    val height = with(LocalDensity.current) { maxOf(TGDimens.STATUS_TOUCH_DP.dp, 12.sp.toDp() * 2.4f + 4.dp) }
    Row(
        Modifier.width(futuresButtonWidth()).height(height)
            .semantics { stateDescription = status }
            .clickable(onClickLabel = action, role = Role.Button, onClick = onClick)
            .padding(vertical = if (largeText) 2.dp else 4.dp)
            .background(if (expanded) TG.Accent.copy(alpha = .1f) else TG.ChipFill, shape)
            .border(1.dp, if (expanded) TG.Accent else TG.Outline, shape)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            val sizing = TextAutoSize.StepBased(10.sp, 12.sp, 0.5.sp)
            val line = Modifier.weight(1f, fill = false)
            BasicText(stringResource(R.string.chart_futures), modifier = line,
                style = TGType.toolbarChip.copy(lineHeight = 1.1.em), autoSize = sizing, maxLines = 1)
            BasicText(stringResource(basis), modifier = line,
                style = TGType.chartHeaderValue.copy(color = TG.Accent, lineHeight = 1.1.em), autoSize = sizing, maxLines = 1)
        }
        Icon(if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
            contentDescription = null, modifier = Modifier.size(18.dp), tint = TG.TextPrimary)
    }
}

/** Only the coloured selection changes the chart's price; Last always reflects actual contract trades. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FuturesPanel(
    market: Market,
    last: String,
    metrics: DerivativesMetrics,
    timeframe: Timeframe,
    selected: PriceBasis,
    onSelect: (PriceBasis) -> Unit,
    interest: Boolean,
    historyLoaded: Boolean?,
    onInterest: (Boolean) -> Unit,
    compact: Boolean,
    dismissSheet: (() -> Unit)? = null,
) {
    val clock = remember { flow { while (true) { emit(System.currentTimeMillis()); delay(1_000) } } }
    val now by clock.collectAsStateWithLifecycle(initialValue = System.currentTimeMillis())
    val data = metrics.freshAt(now)
    var details by remember(market.key) { mutableStateOf(false) }
    val next = fundingTime(data.nextFundingTime, now)
    val funding = fundingPercent(data.fundingRate)
    val sample = data.openInterest
    val unit = market.underlying ?: market.base
    val qty = if (sample == null) PriceFormat.NO_VALUE else
        stringResource(R.string.chart_interest_value, compactInterest(sample.quantity), unit)
    val estimate = sample?.let { oi -> data.markPrice?.let { oi.quantity * it } }
    val amount = sample?.notional?.let(::compactInterest) ?: estimate?.let { "≈" + compactInterest(it) }
    val largeText = LocalDensity.current.fontScale > 1.1f
    val oi = if (amount == null) qty else stringResource(
        if (largeText) R.string.chart_interest_quote_stacked else R.string.chart_interest_quote, qty, amount,
    )
    val period = when (timeframe) {
        Timeframe.M1 -> Timeframe.M5
        Timeframe.W1, Timeframe.MN1 -> Timeframe.D1
        else -> timeframe
    }
    val oiTitle = when {
        !interest -> stringResource(R.string.chart_interest)
        historyLoaded == null -> stringResource(R.string.chart_interest_loading)
        !historyLoaded -> stringResource(R.string.chart_interest_unavailable)
        else -> stringResource(R.string.chart_interest_history, period.label)
    }
    val oiDescription = stringResource(R.string.chart_interest_toggle)
    val row = Modifier.fillMaxWidth().padding(horizontal = 8.dp)
    val spacing = Arrangement.spacedBy(8.dp)
    @Composable fun priceButtons(item: Modifier) {
        for (basis in listOf(PriceBasis.LAST, PriceBasis.MARK, PriceBasis.INDEX)) {
            val label = when (basis) {
                PriceBasis.LAST -> R.string.chart_last
                PriceBasis.MARK -> R.string.chart_mark
                PriceBasis.INDEX -> R.string.chart_index
            }
            val price = when (basis) {
                PriceBasis.MARK -> data.markPrice
                PriceBasis.INDEX -> data.indexPrice
                PriceBasis.LAST -> null
            }
            val formatted = if (basis == PriceBasis.LAST) last else
                price?.let { PriceFormat.formatPriceCompact(it, market.pricePrecision + 2) } ?: PriceFormat.NO_VALUE
            Metric(
                stringResource(label), formatted, basis == selected,
                item.selectable(selected = basis == selected, role = Role.Tab) { onSelect(basis) },
            )
        }
    }
    @Composable fun valueButtons(fundingMod: Modifier, interestMod: Modifier, splitTime: Boolean) {
        Metric(stringResource(if (splitTime) R.string.chart_funding_stacked else R.string.chart_funding, next), funding, false,
            fundingMod.clickable(role = Role.Button, onClickLabel = stringResource(R.string.chart_futures_details)) {
                details = true
            }, info = true)
        Metric(
            oiTitle + if (!interest) "  ＋" else "  −", oi, interest,
            interestMod.semantics { contentDescription = oiDescription }
                .toggleable(value = interest, role = Role.Checkbox, onValueChange = onInterest),
        )
    }
    @Composable fun RowScope.prices() {
        Row(Modifier.weight(1f).selectableGroup(), horizontalArrangement = spacing) { priceButtons(Modifier.weight(1f)) }
    }
    @Composable fun RowScope.values() {
        valueButtons(Modifier.weight(.38f), Modifier.weight(.62f), splitTime = largeText)
    }
    @Composable fun stacked() {
        Row(row) { prices() }
        Row(row, horizontalArrangement = spacing) { values() }
    }
    if (dismissSheet != null) {
        TGBottomSheet(title = null, onDismiss = dismissSheet,
            modifier = Modifier.statusBarsPadding(),
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.chart_futures), style = TGType.sheetTitle, modifier = Modifier.weight(1f))
                TextButton(onClick = dismissSheet) { Text(stringResource(R.string.action_close), color = TG.Accent) }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val singleColumn = separatePriceRow(maxWidth, LocalDensity.current.fontScale)
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    if (singleColumn) {
                        Column(row.selectableGroup()) { priceButtons(Modifier.fillMaxWidth()) }
                        valueButtons(row, row, splitTime = false)
                    } else {
                        stacked()
                    }
                }
            }
        }
    } else if (compact) {
        Row(row, horizontalArrangement = spacing) {
            prices()
            Row(Modifier.weight(1.25f), horizontalArrangement = spacing) { values() }
        }
    } else {
        stacked()
    }
    if (details) FuturesDetails(market, data, last, funding, next, estimate) { details = false }
}

@Composable
private fun Metric(title: String, value: String, active: Boolean, modifier: Modifier, info: Boolean = false) {
    Column(
        modifier.heightIn(min = TGDimens.STATUS_TOUCH_DP.dp).padding(vertical = 4.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (active) TG.Accent.copy(alpha = .12f) else Color.Transparent)
            .padding(horizontal = 2.dp, vertical = 3.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        val sizing = TextAutoSize.StepBased(10.sp, 12.sp, 0.5.sp)
        val largeText = LocalDensity.current.fontScale > 1.1f
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            BasicText(title, style = TGType.toolbarChip.copy(
                    color = if (active) TG.Accent else TG.TextSecondary, textAlign = TextAlign.Center,
                ),
                maxLines = if (largeText) 2 else 1, modifier = Modifier.weight(1f, fill = false),
                autoSize = sizing, overflow = TextOverflow.Ellipsis)
            if (info) Icon(Icons.Outlined.Info, contentDescription = null, tint = TG.TextSecondary, modifier = Modifier.size(13.dp))
        }
        BasicText(value, style = TGType.chartHeaderValue.copy(textAlign = TextAlign.Center),
            maxLines = if ('\n' in value || value.length > 32) 2 else 1, autoSize = sizing, overflow = TextOverflow.Ellipsis)
    }
}

private val fundingDate = DateTimeFormatter.ofPattern("dd MMM · HH:mm:ss z", Locale.US)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FuturesDetails(
    market: Market, data: DerivativesMetrics, last: String, rate: String, countdown: String,
    estimate: Double?, onDismiss: () -> Unit,
) {
    val unit = market.underlying ?: market.base
    val open = data.openInterest
    fun number(value: Double?) = value?.let { PriceFormat.formatPriceCompact(it, 10) } ?: PriceFormat.NO_VALUE
    fun localTime(time: Long?) = time?.let { fundingDate.format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())) }
        ?: PriceFormat.NO_VALUE
    val notional = open?.notional ?: estimate
    TGBottomSheet(title = stringResource(R.string.chart_futures_details), onDismiss = onDismiss,
        modifier = Modifier.statusBarsPadding(),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(market.displayName ?: market.key.fallbackLabel, style = TGType.pair, color = TG.Accent)
            for ((label, value) in listOf(
                R.string.chart_last to last,
                R.string.chart_mark to number(data.markPrice),
                R.string.chart_index to number(data.indexPrice),
                R.string.chart_funding_rate to rate,
                R.string.chart_next_funding to localTime(data.nextFundingTime),
                R.string.chart_countdown to countdown,
                R.string.chart_interest to (if (open == null) PriceFormat.NO_VALUE else "${number(open.quantity)} $unit"),
                R.string.chart_interest_quote_value to (if (notional == null) PriceFormat.NO_VALUE else
                    (if (open?.notional == null) "≈" else "") + PriceFormat.formatPrice(notional, 2) + " USDT"),
                R.string.chart_interest_time to localTime(open?.timestamp),
            )) {
                if (LocalDensity.current.fontScale > 1.15f) {
                    Column {
                        Text(stringResource(label), style = TGType.sheetItemSupport)
                        Text(value, style = TGType.pair)
                    }
                } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(label), style = TGType.sheetItemSupport, modifier = Modifier.weight(1f))
                    Text(value, style = TGType.pair)
                }
            }
            Text(
                stringResource(
                    if (market.tradingSchedule == MarketHours.TRADFI_SESSION) {
                        R.string.chart_futures_note_tradfi
                    } else {
                        R.string.chart_futures_note
                    },
                ),
                style = TGType.sheetItemSupport,
            )
        }
    }
}
