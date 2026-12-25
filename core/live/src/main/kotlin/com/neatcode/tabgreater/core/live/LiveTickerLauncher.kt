package com.neatcode.tabgreater.core.live

import android.content.Context
import android.util.Log
import androidx.core.content.ContextCompat
import com.neatcode.tabgreater.core.data.APP_SCOPE
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.core.Koin
import org.koin.core.context.GlobalContext

/**
 * Entry points other modules use to (re)start [LiveTickerService] without knowing its class:
 * app launch, widget placement/removal, boot and package-replaced receivers.
 *
 * Stopping never calls `startForegroundService(ACTION_STOP)`: removing the last widget directly
 * cancels all alarms, cancels the periodic WorkManager safety net, and calls `stopService`.
 */
object LiveTickerLauncher {

    private const val TAG = "LiveLauncher"

    /**
     * Starts the service and schedules the 15-minute WorkManager floor only when at least one
     * widget is placed; otherwise ensures background alarms/workers are cancelled.
     */
    fun ensureRunning(context: Context) {
        val app = context.applicationContext
        val koin = koinOrNull() ?: return
        koin.get<CoroutineScope>(APP_SCOPE).launch {
            if (shouldRun(koin)) {
                scheduleSafetyNet(app)
                start(app, ACTION_START)
            } else {
                stopAndCancelAll(app)
            }
        }
    }

    /** Called when widgets are added, removed or reconfigured: starts, re-targets or stops cleanly. */
    fun onWidgetsChanged(context: Context) {
        val app = context.applicationContext
        val koin = koinOrNull() ?: return
        koin.get<CoroutineScope>(APP_SCOPE).launch {
            if (shouldRun(koin)) {
                scheduleSafetyNet(app)
                start(app, ACTION_START)
            } else {
                stopAndCancelAll(app)
            }
        }
    }

    /**
     * Enqueues the periodic [WidgetRefreshWorker]. Idempotent (`KEEP` under a unique name), so
     * callers may invoke it freely whenever widgets are active.
     */
    fun scheduleSafetyNet(context: Context) {
        WidgetRefreshWorker.enqueue(context.applicationContext)
    }

    private fun stopAndCancelAll(context: Context) {
        WidgetRefreshWorker.cancel(context)
        LiveAlarmScheduler(context).cancelAll()
        runCatching { context.stopService(LiveTickerService.intent(context, ACTION_STOP)) }
            .onFailure { Log.w(TAG, "stopService failed", it) }
    }

    private suspend fun shouldRun(koin: Koin): Boolean = try {
        koin.widgetRefresher().observeWidgetKeys().first().isNotEmpty()
    } catch (e: Exception) {
        Log.w(TAG, "could not decide whether to run", e)
        false
    }

    private fun start(context: Context, action: String) {
        try {
            ContextCompat.startForegroundService(context, LiveTickerService.intent(context, action))
        } catch (e: IllegalStateException) {
            Log.w(TAG, "foreground start not allowed", e)
        }
    }

    private fun koinOrNull(): Koin? = GlobalContext.getKoinApplicationOrNull()?.koin
}

/**
 * The widget seam, resolved lazily: `:widget` binds a [WidgetRefresher], builds and tests without
 * widgets fall back to [NoWidgets]. Resolving it optionally keeps `:core:live` self-contained.
 */
internal fun Koin.widgetRefresher(): WidgetRefresher = getOrNull<WidgetRefresher>() ?: NoWidgets

/** Same, for callers that only have an Android component (the service, the worker). */
internal fun resolveWidgetRefresher(): WidgetRefresher =
    GlobalContext.getKoinApplicationOrNull()?.koin?.widgetRefresher() ?: NoWidgets
