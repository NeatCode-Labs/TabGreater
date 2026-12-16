package com.neatcode.tabgreater.core.live

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import com.neatcode.tabgreater.core.data.db.BingxCandleDao
import com.neatcode.tabgreater.core.data.db.BingxHistorySync
import com.neatcode.tabgreater.core.data.repo.WatchlistRepository
import com.neatcode.tabgreater.core.data.settings.AppSettings
import com.neatcode.tabgreater.core.exchange.ExchangeFailureKind
import com.neatcode.tabgreater.core.exchange.ExchangeHttpException
import com.neatcode.tabgreater.core.exchange.bingx.BingxAdapter
import com.neatcode.tabgreater.core.exchange.bingx.BingxHistoryDownloader
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.Timeframe
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal fun watchedBingxMarkets(
    allKeys: Flow<Set<MarketKey>>, enabled: Flow<Boolean>, supported: Set<MarketKey>,
): Flow<Set<MarketKey>> = combine(allKeys, enabled) { keys, download ->
    if (download) keys.intersect(supported) else emptySet()
}.distinctUntilChanged()

/** One unique chain per supported contract, independent of which watchlist is visible. */
class BingxHistoryScheduler(
    private val context: Context,
    private val watchlists: WatchlistRepository,
    private val settings: AppSettings,
    private val adapter: BingxAdapter,
) {
    private val manager get() = WorkManager.getInstance(context)

    private fun selected(known: Set<MarketKey>) =
        watchedBingxMarkets(watchlists.observeAllKeys(), settings.bingxHistoryEnabled, known)

    fun start(scope: CoroutineScope) = scope.launch {
        val supported = adapter.listMarkets().mapTo(mutableSetOf()) { it.key }
        var previous: Set<MarketKey>? = null
        selected(supported).collect { active ->
            // Reconcile after process death. KEEP preserves work already waiting for an opening.
            for (key in (previous ?: supported) - active) {
                manager.cancelUniqueWork(name(key))
            }
            for (key in active - previous.orEmpty()) {
                if (previous == null) restoreDelayedWork(key)
                manager.enqueueUniqueWork(name(key), ExistingWorkPolicy.KEEP, request(key, 0).build())
            }
            previous = active
        }
    }

    suspend fun active(key: MarketKey): Boolean = key in selected(setOf(key)).first()

    suspend fun scheduleNext(key: MarketKey, at: Long) {
        currentCoroutineContext().ensureActive()
        if (!active(key)) return
        val delay = (at - System.currentTimeMillis()).coerceAtLeast(1_000L)
        manager.enqueueUniqueWork(name(key), ExistingWorkPolicy.APPEND, request(key, delay).build()).await()
    }

    private fun name(key: MarketKey) = "bingx-history-" + key.value

    // KEEP alone leaves an older process's timers solely with JobScheduler, which can
    // batch a due network job for many minutes even with the app active. Re-register
    // that same delayed request with WorkManager, preserving ID, enqueue time and constraints.
    private suspend fun restoreDelayedWork(key: MarketKey) {
        val pending = manager.getWorkInfosForUniqueWorkFlow(name(key)).first().firstOrNull {
            it.state == WorkInfo.State.ENQUEUED && it.initialDelayMillis > 0 && it.runAttemptCount == 0
        } ?: return
        manager.updateWork(request(key, pending.initialDelayMillis).setId(pending.id).build())
    }

    private fun request(key: MarketKey, delayMs: Long) =
        OneTimeWorkRequestBuilder<BingxHistoryWorker>()
            .setInputData(workDataOf(INPUT_KEY to key.value))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)

    internal companion object {
        const val INPUT_KEY = "market"
    }
}

/** Never let a temporarily empty calendar or malformed public reply orphan a watched pair. */
internal fun nextHistoryCheck(error: ExchangeHttpException, now: Long): Long? {
    val wait = when (error.kind) {
        ExchangeFailureKind.MARKET_PAUSED, ExchangeFailureKind.RATE_LIMITED,
        ExchangeFailureKind.DEFERRED -> error.retryAfterMs ?: 900_000L
        ExchangeFailureKind.INVALID_RESPONSE -> 60 * 60_000L
        else -> return null
    }
    return now + wait.coerceIn(1_000L, Long.MAX_VALUE - now)
}

class BingxHistoryWorker(
    context: Context,
    params: WorkerParameters,
    private val scheduler: BingxHistoryScheduler,
    private val history: BingxHistoryDownloader,
    private val dao: BingxCandleDao,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val key = inputData.getString(BingxHistoryScheduler.INPUT_KEY)?.let(MarketKey::parseOrNull)
            ?: return Result.failure()
        return try {
            if (!scheduler.active(key)) return Result.success()
            val checkpoints = dao.historySync(key.value).associate { Timeframe.fromId(it.frame) to it.syncedAt }
            val next = try {
                history.refresh(key, checkpoints) { frame, at ->
                    dao.markSynced(BingxHistorySync(key.value, frame.id, at))
                } ?: return Result.success()
            } catch (e: ExchangeHttpException) {
                if (e.kind == ExchangeFailureKind.TRANSIENT) return Result.retry()
                // Explicit access refusals and invalid markets are terminal.
                nextHistoryCheck(e, System.currentTimeMillis()) ?: return Result.failure()
            }
            scheduler.scheduleNext(key, next)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("BingXHistory", "History download interrupted", e)
            Result.retry()
        }
    }
}
