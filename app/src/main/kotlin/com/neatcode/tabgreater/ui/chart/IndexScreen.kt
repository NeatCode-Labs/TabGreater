package com.neatcode.tabgreater.ui.chart

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neatcode.tabgreater.R
import com.neatcode.tabgreater.core.data.popular.PopularPairsRepository
import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.PriceFormat
import com.neatcode.tabgreater.ui.settings.openUrl
import com.neatcode.tabgreater.ui.theme.TG
import com.neatcode.tabgreater.ui.theme.TGType
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private val indexDate = DateTimeFormatter.ofPattern("dd MMM yyyy · HH:mm", Locale.US)
internal fun sampleTime(ms: Long): String = indexDate.format(Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC)) + " UTC"

/** Recheck on resume and expire on time even when a failed refresh emits no new sample. */
internal fun indexExpired(fetchedAtMs: Long, clock: () -> Long = System::currentTimeMillis) = flow {
    val age = clock() - fetchedAtMs
    if (age in 0 until MarketIndex.DAY_MS) {
        emit(false)
        delay(MarketIndex.DAY_MS - age)
    }
    emit(true)
}

/** The same chart, controls and back action as a trading pair. */
@Composable
internal fun IndexScreen(initial: MarketIndex, onBack: () -> Unit, modifier: Modifier, debuggable: Boolean) {
    val repository = koinInject<PopularPairsRepository>()
    val ranking by remember(repository) { repository.observeIndices() }.collectAsStateWithLifecycle(initialValue = null)
    val samples = ranking?.samples.orEmpty()
    val latest = samples.lastOrNull()
    val model: ChartViewModel = koinViewModel(key = initial.key.value) { parametersOf(initial.key) }
    val state by model.state.collectAsStateWithLifecycle()
    val history = remember(initial, samples) { analysisRanges(initial, samples) }
    val ranges = history[state.settings.timeframe] ?: history.values.firstOrNull().orEmpty()
    var rangeStart by rememberSaveable(initial, state.settings.timeframe) { mutableStateOf<Long?>(null) }
    val series = ranges.firstOrNull { it.points.first().timestamp == rangeStart } ?: ranges.firstOrNull()
    val olderRange = series != null && series !== ranges.first()
    // A week or month with only one reading has no candle yet. Keep the current value
    // in the header, and date the last plotted reading separately. Respect archived ranges.
    val shown = headerSample(samples, series, olderRange)
    val header = state.copy(
        pair = initial.symbol,
        exchangeLabel = if (LocalDensity.current.fontScale >= 1.3f) stringResource(R.string.index_header_short)
            else state.exchangeLabel,
        priceText = shown?.let { initial.format(initial.value(it.caps)) } ?: PriceFormat.NO_VALUE,
    )
    val archive = olderRange || ranking?.latestFromArchive == true
    if (series != null && shown != null) {
        MarketChart(
            viewModel = model, state = header.copy(settings = series.settings(state.settings)),
            onBack = onBack, modifier = modifier, debuggable = debuggable,
            indexSeries = series, periods = history.keys.toList(),
            indexRanges = ranges, onIndexRange = { rangeStart = it },
        ) { sharing ->
            IndexChartSummary(initial, shown, series.lastSampleMs, archive, sharing)
        }
        return
    }

    val context = LocalContext.current
    val notices = remember { SnackbarHostState() }
    LaunchedEffect(model) {
        model.events.collect { notices.showSnackbar(context.describe(it)) }
    }
    Box(modifier.fillMaxSize().background(TG.Background)) {
        Column {
            ChartHeader(state = header, compactStats = false, onToggleStar = model::toggleStar, onBack = onBack)
            HorizontalDivider(color = TG.Outline)
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(initial.title, style = TGType.appBarTitle)
                Text(
                    stringResource(when {
                        ranking == null -> R.string.index_wait
                        latest == null -> R.string.index_missing
                        samples.size == 1 -> R.string.index_first
                        else -> R.string.index_disconnected
                    }),
                    style = TGType.body,
                )
                ranking?.rankingFetchedAtMs?.let {
                    Text(stringResource(R.string.index_next, sampleTime(it + MarketIndex.DAY_MS)), style = TGType.subLabel)
                }
                if (latest != null) {
                    IndexChartSummary(initial, latest, latest.fetchedAtMs, archive, sharing = false)
                } else {
                    Text(
                        text = stringResource(R.string.index_source),
                        style = TGType.subLabel.copy(textDecoration = TextDecoration.Underline),
                        color = TG.Accent,
                        modifier = Modifier
                            .clickable(role = Role.Button) { context.openUrl(COINGECKO_URL) }
                            .padding(vertical = 4.dp),
                    )
                }
            }
        }
        SnackbarHost(notices, Modifier.align(Alignment.BottomCenter))
    }
}
