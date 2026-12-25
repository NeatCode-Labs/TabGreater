package com.neatcode.tabgreater.core.live

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.neatcode.tabgreater.core.data.repo.SparklineRepository
import com.neatcode.tabgreater.core.exchange.ExchangeFailureKind
import com.neatcode.tabgreater.core.exchange.exchangeFailureKind
import com.neatcode.tabgreater.core.model.SparkPeriod
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

/**
 * The safety floor: one REST round plus a full widget render every 15 minutes (or immediately when
 * an inexact alarm cannot start [LiveTickerService] in the Play flavor).
 *
 * Self-cancels when zero widgets remain, skips redundant REST/sparkline work while
 * [LiveTickerService] is actively [TickerMode.LIVE], and avoids retrying the whole fleet on a
 * single-market transient error.
 */
class WidgetRefreshWorker(
    context: Context,
    params: WorkerParameters,
    private val marketData: MarketDataRepository,
    private val sparklines: SparklineRepository,
    private val diagnostics: LiveDiagnostics,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val widgets = resolveWidgetRefresher()
        return try {
            val keys = widgets.observeWidgetKeys().first()
            if (keys.isEmpty()) {
                cancel(applicationContext)
                return Result.success()
            }
            val diag = diagnostics.state.value
            if (diag.serviceRunning && diag.mode == TickerMode.LIVE) {
                Log.d(TAG, "skipping worker round while LiveTickerService is LIVE")
                return Result.success()
            }
            var allFailedTransiently = false
            val result = marketData.refreshResult(keys)
            if (result.complete) {
                diagnostics.onRestRound(System.currentTimeMillis())
            } else {
                val error = result.failures.values.firstOrNull() ?: IllegalStateException("Some markets returned no price")
                diagnostics.onError(WHAT_REST_ROUND, error)
                val transient = result.failures.values.any { it.exchangeFailureKind() == ExchangeFailureKind.TRANSIENT }
                allFailedTransiently = result.successful.isEmpty() && transient
            }
            try {
                sparklines.refresh(keys, SparkPeriod.HOURS_24)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                diagnostics.onError("sparkline refresh", e)
            }
            val painted = widgets.refreshAll(true)
            diagnostics.onWidgetRefresh(System.currentTimeMillis(), painted)
            if (allFailedTransiently) Result.retry() else Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "periodic widget refresh failed", e)
            diagnostics.onError("periodic refresh", e)
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "WidgetRefreshWork"

        /** Unique name; the request is kept across app launches so its schedule is not reset. */
        const val UNIQUE_NAME = "widget-refresh"
        private const val IMMEDIATE_NAME = "widget-refresh-now"

        fun enqueue(context: Context) {
            val request = PeriodicWorkRequestBuilder<WidgetRefreshWorker>(
                REPEAT_MINUTES, TimeUnit.MINUTES,
                FLEX_MINUTES, TimeUnit.MINUTES,
            )
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
                )
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(UNIQUE_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        fun enqueueImmediate(context: Context) {
            val request = OneTimeWorkRequestBuilder<WidgetRefreshWorker>()
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
                )
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(IMMEDIATE_NAME, ExistingWorkPolicy.REPLACE, request)
        }

        fun cancel(context: Context) {
            val wm = WorkManager.getInstance(context)
            wm.cancelUniqueWork(UNIQUE_NAME)
            wm.cancelUniqueWork(IMMEDIATE_NAME)
        }

        private const val REPEAT_MINUTES = 15L
        private const val FLEX_MINUTES = 5L
    }
}
