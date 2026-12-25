package com.neatcode.tabgreater.ui.chart

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neatcode.tabgreater.R
import com.neatcode.tabgreater.core.model.IndexCaps
import com.neatcode.tabgreater.core.model.IndexSample
import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.PriceFormat
import com.neatcode.tabgreater.ui.components.TGBottomSheet
import com.neatcode.tabgreater.ui.settings.openUrl
import com.neatcode.tabgreater.ui.theme.TG
import com.neatcode.tabgreater.ui.theme.TGType
import java.time.Instant

internal const val COINGECKO_URL = "https://www.coingecko.com"

/** The chart remains mounted while its overview is open, including its zoom and live drawing. */
@Composable
internal fun IndexChartSummary(
    index: MarketIndex,
    sample: IndexSample,
    plottedThrough: Long,
    archive: Boolean,
    sharing: Boolean,
) {
    val expired by remember(sample.fetchedAtMs) { indexExpired(sample.fetchedAtMs) }
        .collectAsStateWithLifecycle(initialValue = false)
    val caption = when {
        archive -> R.string.index_daily_archive
        sample.fetchedAtMs > plottedThrough -> R.string.index_through
        expired -> R.string.index_daily_previous
        else -> R.string.index_daily_samples
    }
    val stamp = stringResource(caption, historyDate.format(Instant.ofEpochMilli(plottedThrough)))
    val color = if (archive || expired) TG.Warning else TG.TextSecondary
    if (sharing) {
        Text(
            "$stamp · ${stringResource(R.string.index_source)}",
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            style = TGType.subLabel, color = color,
        )
        return
    }

    var open by rememberSaveable(index) { mutableStateOf(false) }
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth()) {
        BoxWithConstraints(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { open = true }
                .heightIn(min = 40.dp).padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 2.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (maxWidth / LocalDensity.current.fontScale < 180.dp) {
                Column {
                    OverviewLabel()
                    Text(stamp, style = TGType.subLabel, color = color)
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stamp, Modifier.weight(1f), style = TGType.subLabel, color = color)
                    OverviewLabel()
                }
            }
        }
        if (!open) {
            Text(
                text = stringResource(R.string.index_source),
                style = TGType.subLabel.copy(textDecoration = TextDecoration.Underline),
                color = TG.Accent,
                modifier = Modifier
                    .padding(start = 16.dp, end = 8.dp, bottom = 4.dp)
                    .clickable(role = Role.Button) { context.openUrl(COINGECKO_URL) }
                    .padding(vertical = 2.dp),
            )
        }
    }
    if (open) IndexOverviewSheet(index, sample, archive, expired) { open = false }
}

@Composable
private fun OverviewLabel() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.index_overview), style = TGType.tabActive, color = TG.Accent)
        Icon(Icons.Filled.KeyboardArrowDown, null, Modifier.size(18.dp), tint = TG.Accent)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun IndexOverviewSheet(
    index: MarketIndex,
    sample: IndexSample,
    archive: Boolean,
    expired: Boolean,
    onDismiss: () -> Unit,
) {
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val maxContentHeight = with(LocalDensity.current) { windowHeight.toDp() * 0.65f }
    val value = index.value(sample.caps)
    val amount = if (index.dominance) index.format(value)
        else stringResource(R.string.index_usd_value, PriceFormat.formatPrice(value, 0))
    val timestamp = when {
        archive -> R.string.index_archived
        expired -> R.string.index_stale
        else -> R.string.index_updated
    }
    TGBottomSheet(
        onDismiss = onDismiss, title = null,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.index_overview_title, index.symbol), Modifier.weight(1f), style = TGType.sheetTitle)
            IconButton(onClick = onDismiss) {
                Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.action_close))
            }
        }
        Column(
            Modifier.fillMaxWidth().heightIn(max = maxContentHeight)
                .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(index.title, style = TGType.sheetItem)
                BasicText(amount, style = TGType.price, maxLines = 1,
                    autoSize = TextAutoSize.StepBased(11.sp, 22.sp, 0.5.sp))
                Text(stringResource(timestamp, sampleTime(sample.fetchedAtMs)), style = TGType.subLabel,
                    color = if (archive || expired) TG.Warning else TG.TextSecondary)
            }
            IndexBasket(index, sample.caps)
            val context = LocalContext.current
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.index_source),
                    style = TGType.tabActive.copy(textDecoration = TextDecoration.Underline),
                    color = TG.Accent,
                    modifier = Modifier
                        .clickable(role = Role.Button) { context.openUrl(COINGECKO_URL) }
                        .padding(vertical = 4.dp),
                )
                sample.sourceTimeMs?.let {
                    Text(stringResource(R.string.index_source_updated, sampleTime(it)), style = TGType.subLabel)
                }
            }
            IndexMethod()
        }
    }
}

@Composable
private fun IndexMethod() {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val status = stringResource(if (expanded) R.string.chart_expanded else R.string.chart_collapsed)
    Column {
        HorizontalDivider(color = TG.Outline)
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded = !expanded }
                .semantics { stateDescription = status }.heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.index_method), Modifier.weight(1f), style = TGType.sheetItem)
            Icon(if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                null, Modifier.size(18.dp))
        }
        if (expanded) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.index_note), style = TGType.sheetItemSupport)
                Text(stringResource(R.string.index_candle_limits), style = TGType.sheetItemSupport)
                Text(stringResource(R.string.index_analysis_limits), style = TGType.sheetItemSupport)
            }
        }
    }
}

@Composable
internal fun IndexBasket(index: MarketIndex, caps: IndexCaps) {
    // “Rest” after the first three assets is not the OTHERS basket. Always show the
    // selected index's actual constituents, including the excluded share for context.
    val slices = when (index) {
        MarketIndex.OTHERS, MarketIndex.OTHERS_D -> listOf(
            stringResource(R.string.index_top_ten) to caps.topTen,
            "OTHERS" to MarketIndex.OTHERS.value(caps),
        )
        MarketIndex.TOTAL2 -> listOf("BTC" to caps.bitcoin, index.symbol to index.value(caps))
        MarketIndex.TOTAL3 -> listOf("BTC" to caps.bitcoin, "ETH" to caps.ethereum, index.symbol to index.value(caps))
        else -> listOf(
            "BTC" to caps.bitcoin, "ETH" to caps.ethereum, "USDT" to caps.tether,
            stringResource(R.string.index_others) to (caps.total - caps.bitcoin - caps.ethereum - caps.tether),
        )
    }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(TG.Surface).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(stringResource(R.string.index_basket), style = TGType.pair)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val perRow = if (maxWidth / LocalDensity.current.fontScale < 230.dp) 2 else 4
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                slices.chunked(perRow).forEach { group ->
                    Row(Modifier.fillMaxWidth()) {
                        group.forEach { (label, amount) ->
                            val selected = label == index.symbol.removeSuffix(".D")
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(label, style = TGType.subLabel)
                                Text(PriceFormat.formatPrice(amount / caps.total * 100, 2) + "%",
                                    style = TGType.chartHeaderValue, color = if (selected) TG.Accent else TG.TextPrimary)
                            }
                        }
                    }
                }
            }
        }
    }
}
