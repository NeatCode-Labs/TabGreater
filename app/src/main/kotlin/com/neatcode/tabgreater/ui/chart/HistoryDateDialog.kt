package com.neatcode.tabgreater.ui.chart

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neatcode.tabgreater.R
import com.neatcode.tabgreater.core.exchange.ChartDownload
import com.neatcode.tabgreater.ui.theme.TG
import com.neatcode.tabgreater.ui.theme.TGType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import com.neatcode.tabgreater.core.model.Timeframe
import java.time.Instant
import java.time.ZoneOffset

/** A retry at a coarser resolution always keeps the same UTC day. */
internal data class HistoryRequest(val before: Long, val frame: Timeframe) {
    fun coarser(): HistoryRequest? = when {
        frame.millis < Timeframe.H1.millis -> copy(frame = Timeframe.H1)
        frame == Timeframe.H1 -> copy(frame = Timeframe.H4)
        else -> null
    }
}

/** DatePicker returns UTC midnight. The exclusive cursor is the start of the following UTC day. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HistoryDateDialog(initial: Long, onOpen: (Long) -> Unit, onDismiss: () -> Unit) {
    val day = Timeframe.D1.millis
    val today = remember { System.currentTimeMillis() / day * day }
    val lastYear = Instant.ofEpochMilli(today - day).atZone(ZoneOffset.UTC).year
    val available = remember(today) {
        object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis < today
        }
    }
    val picker = rememberDatePickerState(
        initialDisplayedMonthMillis = minOf(initial, today - day),
        yearRange = 2009..lastYear,
        initialDisplayMode = DisplayMode.Input,
        selectableDates = available,
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                enabled = picker.selectedDateMillis != null,
                onClick = { picker.selectedDateMillis?.let { onOpen(it + day) } },
            ) { Text(stringResource(R.string.chart_history_show)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    ) {
        DatePicker(
            state = picker,
            title = {
                Text(stringResource(R.string.chart_history_end),
                    modifier = Modifier.padding(start = 24.dp, top = 16.dp, end = 16.dp))
            },
        )
    }
}

/** One request owns its own approval and progress. Leaving its chart cancels the waiter and I/O. */
internal class HistoryDownload : ChartDownload {
    data class Offer(val downloadMb: Int, val cacheMb: Int)

    private val approved = CompletableDeferred<Boolean>()
    private val offer = MutableStateFlow<Offer?>(null)
    private val progress = MutableStateFlow<Int?>(null)

    override suspend fun confirm(networkBytes: Int, cacheBytes: Int): Boolean {
        fun mb(bytes: Int) = (bytes + 999_999) / 1_000_000
        offer.value = Offer(mb(networkBytes), mb(cacheBytes))
        return approved.await()
    }

    override fun progress(received: Int, total: Int) {
        progress.value = (received.toLong() * 100 / total).toInt().coerceIn(0, 100)
    }

    @Composable
    fun Prompt(onCancel: () -> Unit) {
        val request by offer.collectAsStateWithLifecycle()
        val size = request ?: return
        val current by progress.collectAsStateWithLifecycle()
        AlertDialog(
            onDismissRequest = onCancel,
            containerColor = TG.NavSurface,
            titleContentColor = TG.TextPrimary,
            textContentColor = TG.TextSecondary,
            title = {
                Text(
                    if (current == null) stringResource(R.string.chart_archive_confirm)
                    else stringResource(R.string.chart_archive_progress, current ?: 0),
                    style = TGType.sheetTitle,
                )
            },
            text = {
                Text(stringResource(R.string.chart_archive_body, size.downloadMb, size.cacheMb), style = TGType.body)
            },
            confirmButton = {
                if (current == null) TextButton(onClick = { approved.complete(true) }) {
                    Text(stringResource(R.string.chart_archive_download), style = TGType.button)
                }
            },
            dismissButton = {
                TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel), style = TGType.button) }
            },
        )
    }
}
