package com.neatcode.tabgreater.ui.chart

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neatcode.tabgreater.R
import com.neatcode.tabgreater.core.exchange.ExchangeFailureKind
import com.neatcode.tabgreater.core.exchange.reference.BisRates
import com.neatcode.tabgreater.core.exchange.reference.Reference
import com.neatcode.tabgreater.core.exchange.reference.ReferenceRepository
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.PriceFormat
import com.neatcode.tabgreater.core.model.Timeframe
import com.neatcode.tabgreater.feature.chart.ChartHistory
import com.neatcode.tabgreater.feature.chart.ChartSettings
import com.neatcode.tabgreater.feature.chart.IndexChartSeries
import com.neatcode.tabgreater.ui.settings.openUrl
import com.neatcode.tabgreater.ui.theme.TG
import com.neatcode.tabgreater.ui.theme.TGType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf
import java.time.Instant
import java.util.Locale

@Composable
internal fun ArchiveCaption(
    reference: Reference, history: ChartHistory?, venue: String,
    extraInfo: @Composable () -> Unit = {}, onRetry: () -> Unit,
) {
    var info by rememberSaveable(reference.id) { mutableStateOf(false) }
    val archiveEnd = history?.archiveEnd
    val venueStart = history?.venueStart
    val failed = history?.archiveFailed == true
    val limited = history?.venueFailure != null
    val stale = history?.archiveStale == true
    val partial = history?.archivePartial == true
    val retryAt = history?.venueRetryAt
    var waitingForVenue by remember(retryAt) { mutableStateOf(retryAt != null && retryAt > System.currentTimeMillis()) }
    LaunchedEffect(retryAt) {
        if (retryAt != null) {
            kotlinx.coroutines.delay((retryAt - System.currentTimeMillis()).coerceAtLeast(0L))
            waitingForVenue = false
        }
    }
    val recent = when {
        history?.earlierSource != null && history.earlierThrough == archiveEnd -> requireNotNull(history.earlierSource)
        else -> reference.source
    }
    val warning = failed || limited || stale || partial || archiveEnd != null && venueStart == null
    fun date(timestamp: Long) = historyDate.format(Instant.ofEpochMilli(timestamp))
    if (info) ReferenceInfo(reference, history, extraInfo, onClose = { info = false })
    val label = when {
        failed -> stringResource(R.string.reference_failed, reference.source)
        archiveEnd == null -> stringResource(R.string.reference_earlier, reference.source)
        venueStart == null && history.venueFailure == ExchangeFailureKind.MARKET_PAUSED.name ->
            stringResource(R.string.reference_paused, recent, date(archiveEnd))
        venueStart == null && (history.venueFailure == ExchangeFailureKind.RATE_LIMITED.name ||
            history.venueFailure == ExchangeFailureKind.DEFERRED.name) ->
            stringResource(R.string.reference_rate_limit, recent, date(archiveEnd))
        venueStart == null -> stringResource(R.string.reference_only, recent, date(archiveEnd))
        partial -> stringResource(R.string.reference_partial, recent, date(archiveEnd))
        stale -> stringResource(R.string.reference_stale)
        limited -> stringResource(R.string.reference_limited, reference.source, date(archiveEnd))
        else -> stringResource(R.string.reference_join, history.earlierSource ?: reference.source, venue, date(venueStart),
            Instant.ofEpochMilli(history.archiveStart ?: history.first).atZone(java.time.ZoneOffset.UTC).year.toString())
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).clickable(role = Role.Button) { info = true }
            .padding(start = 16.dp, end = 12.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(Modifier.weight(1f, fill = false)) {
                Text(label, style = TGType.subLabel, color = if (warning) TG.Warning else TG.TextSecondary)
            }
            Icon(Icons.Outlined.Info, contentDescription = stringResource(R.string.reference_about),
                tint = TG.TextSecondary, modifier = Modifier.size(16.dp))
        }
        if (warning && !waitingForVenue) {
            TextButton(onClick = onRetry) { Text(stringResource(R.string.chart_retry)) }
        }
    }
}

private data class LoadedHistory(
    val stale: Boolean,
    val ranges: Map<Timeframe, List<IndexChartSeries>>,
)

@Composable
internal fun ReferenceScreen(
    reference: Reference = Reference.BroadDollar,
    onBack: () -> Unit,
    modifier: Modifier,
    debuggable: Boolean,
) {
    val repository = koinInject<ReferenceRepository>()
    var attempt by remember { mutableIntStateOf(0) }
    var info by rememberSaveable(reference.id) { mutableStateOf(false) }
    var result by remember(reference, attempt) { mutableStateOf<LoadedHistory?>(null) }
    var failed by remember(reference, attempt) { mutableStateOf(false) }
    LaunchedEffect(reference, attempt) {
        try {
            result = withContext(Dispatchers.Default) {
                val data = repository.history(reference)
                LoadedHistory(data.stale, referenceRanges(reference, data.readings, data.monthlyPrefix).also { check(it.isNotEmpty()) })
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: Exception) {
            android.util.Log.w("ReferenceHistory", "Could not load ${reference.source}", e)
            failed = true
        }
    }
    val loaded = result
    val about: () -> Unit = { info = true }
    if (info) ReferenceInfo(reference, null, onClose = { info = false })
    val label = reference.label
    val header = ChartUiState(
        key = reference.key, pair = reference.label, exchangeLabel = reference.source.uppercase(Locale.ROOT),
        market = Market(reference.key, reference.id, reference.precision, displayName = "$label · ${reference.source}"),
    )
    if (loaded == null) {
        Column(modifier.fillMaxSize().background(TG.Background)) {
            ChartHeader(header, compactStats = false, onBack = onBack, onToggleStar = {}, referenceInfo = about)
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (failed) {
                    Text(stringResource(R.string.reference_unavailable, reference.source), style = TGType.body)
                    TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.chart_retry)) }
                } else {
                    CircularProgressIndicator(color = TG.Accent)
                    Text(stringResource(R.string.reference_loading, reference.source), style = TGType.body)
                }
            }
        }
        return
    }

    val model: ChartViewModel = koinViewModel(key = reference.key.value) { parametersOf(reference.key) }
    val settings by model.referenceSettings.collectAsStateWithLifecycle(initialValue = ChartSettings(timeframe = Timeframe.MN1))
    val ranges = loaded.ranges[settings.timeframe] ?: loaded.ranges.values.first()
    var selected by rememberSaveable(reference.id) { mutableStateOf<Long?>(null) }
    val series = ranges.firstOrNull { it.rangeStartMs == selected } ?: ranges.first()
    val start = historyDate.format(Instant.ofEpochMilli(series.firstSampleMs))
    val end = historyDate.format(Instant.ofEpochMilli(series.lastSampleMs))
    val amount = PriceFormat.formatPrice(series.points.last().close, reference.precision)
    val subtitleRes = when (reference) {
        Reference.BisDollar -> R.string.reference_bis_broad
        else -> R.string.reference_broad
    }
    MarketChart(
        viewModel = model, state = header.copy(settings = series.settings(settings),
            priceText = amount),
        onBack = onBack, modifier = modifier, debuggable = debuggable,
        indexSeries = series, periods = loaded.ranges.keys.toList(), indexRanges = ranges,
        onIndexRange = { timestamp -> selected = ranges.find { it.points.first().timestamp == timestamp }?.rangeStartMs },
        referenceInfo = about,
    ) {
        Column(Modifier.padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)) {
            Text(stringResource(subtitleRes), style = TGType.subLabel, color = TG.TextPrimary)
            Text(stringResource(R.string.reference_dates, start, end), style = TGType.subLabel)
            if (reference == Reference.BisDollar) {
                Text("${BisRates.ATTRIBUTION} ${BisRates.NON_ENDORSEMENT}", style = TGType.subLabel)
            }
            if (loaded.stale) Text(stringResource(R.string.reference_stale), style = TGType.subLabel, color = TG.Warning)
            if (ranges.size > 1) Text(stringResource(R.string.reference_gap), style = TGType.subLabel, color = TG.Warning)
        }
    }
}

@Composable
private fun ReferenceInfo(
    reference: Reference, data: ChartHistory?, extraInfo: @Composable () -> Unit = {}, onClose: () -> Unit,
) {
    val details = when (reference) {
        Reference.BroadDollar -> R.string.reference_fed_info
        Reference.BisDollar -> R.string.reference_bis_info
        is Reference.Yield -> R.string.reference_yield_info
        is Reference.Fx -> R.string.reference_fx_info
        is Reference.Weekly -> R.string.reference_energy_info
    }
    val standalone = reference == Reference.BroadDollar || reference == Reference.BisDollar
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.reference_about), style = TGType.appBarTitle) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                extraInfo()
                if (data?.archiveEnd != null) {
                    val credit = listOfNotNull(data.earlierSource, reference.source)
                        .distinct().joinToString(" / ")
                    Text(credit + " · " + stringResource(R.string.reference_dates,
                        historyDate.format(Instant.ofEpochMilli(data.archiveStart ?: data.first)),
                        historyDate.format(Instant.ofEpochMilli(requireNotNull(data.archiveEnd)))),
                        style = TGType.subLabel)
                }
                Text(stringResource(details), style = TGType.body)
                if (reference == Reference.BisDollar) {
                    Text("${BisRates.ATTRIBUTION} ${BisRates.NON_ENDORSEMENT}", style = TGType.subLabel)
                    CreditLink("Bank for International Settlements · data.bis.org", "https://data.bis.org")
                }
                if (data?.earlierSource != null && (reference is Reference.Fx || reference is Reference.Yield)) {
                    val rates = reference is Reference.Fx
                    Text(stringResource(if (rates) R.string.fed_rates_info else R.string.fed_yields_info), style = TGType.body)
                    val release = if (rates) "H10" else "H15"
                    CreditLink("Federal Reserve · $release", "https://www.federalreserve.gov/datadownload/Choose.aspx?rel=$release")
                }
                if (!standalone) Text(stringResource(R.string.reference_boundary), style = TGType.body)
                if (reference is Reference.Weekly) {
                    data?.archiveRelease?.let { Text(stringResource(R.string.reference_release, historyDate.format(Instant.ofEpochMilli(it))), style = TGType.subLabel) }
                    Text(stringResource(R.string.reference_weekly_type), style = TGType.body)
                } else {
                    Text(stringResource(R.string.reference_daily_type), style = TGType.body)
                }
                if (standalone) Text(stringResource(R.string.reference_limits), style = TGType.body)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.action_close)) } },
        containerColor = TG.Surface,
    )
}

@Composable
private fun CreditLink(label: String, url: String) {
    val context = LocalContext.current
    Text(label, color = TG.Accent, style = TGType.body,
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { context.openUrl(url) }
            .padding(vertical = 10.dp))
}
