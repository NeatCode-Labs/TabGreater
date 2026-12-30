package com.neatcode.tabgreater.widget

import android.content.Context
import android.util.Log
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import com.neatcode.tabgreater.core.data.db.TickerSnapshotDao
import com.neatcode.tabgreater.core.data.repo.MarketRepository
import com.neatcode.tabgreater.core.data.repo.Sparkline
import com.neatcode.tabgreater.core.data.repo.SparklineRepository
import com.neatcode.tabgreater.core.live.MarketDataRepository
import com.neatcode.tabgreater.core.live.PriceFreshness
import com.neatcode.tabgreater.core.live.WidgetRefresher
import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.SparkPeriod
import com.neatcode.tabgreater.core.model.Ticker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The `:widget` side of the [WidgetRefresher] seam: it turns the newest ticker into a
 * [WidgetRenderModel] and asks Glance to repaint.
 *
 * The refresher is cache-only. [TickerResolver] picks the authoritative ticker, and when only
 * a price repaint is requested, pairs keep their previous candle points from Glance state.
 *
 * Everything it does is reconciled against the widgets the host actually owns ([BoundWidgetIds]),
 * so a configuration left behind by a force-stop or a device restore is dropped instead of keeping
 * the live service resident for a widget that is on no home screen.
 */
class GlanceWidgetRefresher internal constructor(
    private val context: Context,
    private val configs: WidgetConfigStore,
    private val marketData: MarketDataRepository,
    private val markets: MarketRepository,
    snapshots: TickerSnapshotDao,
    private val sparklines: SparklineRepository,
    private val boundIds: BoundWidgetIds = boundWidgetIds(context),
) : WidgetRefresher {

    private val tickers = TickerResolver(marketData, snapshots)
    private val renderLock = Mutex()

    /**
     * Bumped whenever the host says the widget set may have changed (`onUpdate`, `onDeleted`,
     * `onRestored`). [observeWidgetKeys] is derived from a DataStore flow that does not move when
     * only the *binding* changed, so this is what makes it re-check the bound ids.
     */
    private val revision = MutableStateFlow(0)

    /** Re-runs the bound-id reconciliation for every current collector of [observeWidgetKeys]. */
    fun notifyWidgetsChanged() {
        revision.update { it + 1 }
    }

    override fun observeWidgetKeys(): Flow<Set<MarketKey>> =
        combine(configs.observeAll(), revision) { stored, _ ->
            reconcileConfigs(stored, boundIds.current())
                .values
                .mapTo(LinkedHashSet()) { it.key }
        }.distinctUntilChanged()

    override suspend fun refreshAll(includeSparklines: Boolean): Int =
        refreshAll(includeSparklines, force = false)

    /**
     * @param force repaint even when the model is byte-for-byte the one already on screen. The
     *   manual "↻" tap uses it so the widget always reacts visibly; the 1-2 s service loop keeps
     *   the default and skips the Binder round trip when nothing moved.
     * @return how many widgets were actually repainted.
     */
    suspend fun refreshAll(includeSparklines: Boolean, force: Boolean): Int = renderLock.withLock {
        runCatching { configs.purgeInvalid() }
        val stored = configs.observeAll().first()
        val bound = boundIds.current()
        val live = reconcileConfigs(stored, bound)
        dropOrphans(stored.keys - live.keys)

        val manager = GlanceAppWidgetManager(context)
        val indexed = try {
            manager.getGlanceIds(TickerWidget::class.java).associateBy(manager::getAppWidgetId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "cannot enumerate widgets by class", e)
            emptyMap()
        }
        val targets = widgetTargets(bound, indexed) { id ->
            try {
                manager.getGlanceIdBy(id)
            } catch (e: IllegalArgumentException) {
                // The launcher removed this widget between enumeration and lookup.
                Log.w(TAG, "widget $id no longer bound", e)
                null
            }
        }
        val changed = mutableListOf<GlanceId>()
        for ((appWidgetId, glanceId) in targets) {
            val config = live[appWidgetId]
            if (config == null) {
                // Retired exchange or cleared config: wipe stale Glance render model so the widget
                // resets to "Tap to configure" instead of staying frozen on a dead price.
                if (clearZombieState(appWidgetId, glanceId)) {
                    TickerWidget().update(context, glanceId)
                }
                continue
            }
            if (writeState(glanceId, config, includeSparklines, force)) {
                changed += glanceId
            }
        }
        if (changed.isNotEmpty()) {
            val widget = TickerWidget()
            for (glanceId in changed) {
                widget.update(context, glanceId)
            }
        }
        changed.size
    }

    /**
     * Repaints exactly one widget, used right after the configuration screen saves — at that
     * point the widget may not be enumerable yet, so a failure here is expected and harmless
     * (the provider's `onUpdate` paints it moments later).
     */
    suspend fun refreshOne(appWidgetId: Int, includeSparklines: Boolean) = renderLock.withLock {
        val config = configs.get(appWidgetId) ?: return@withLock
        val manager = GlanceAppWidgetManager(context)
        val glanceId = runCatching { manager.getGlanceIdBy(appWidgetId) }.getOrElse { e ->
            Log.w(TAG, "widget $appWidgetId not bound yet", e)
            return@withLock
        }
        if (writeState(glanceId, config, includeSparklines, force = false)) {
            TickerWidget().update(context, glanceId)
        }
    }

    internal suspend fun deleteConfigs(appWidgetIds: IntArray) = renderLock.withLock {
        for (id in appWidgetIds) {
            SparklineCache.forget(id)
            configs.remove(id)
        }
    }

    /** The newest price for one market, for the configuration screen's live preview. */
    internal suspend fun tickerFor(key: MarketKey): Ticker? = tickers.resolve(key)

    /** The cached 24 h sparkline for one market — no network, the same read the widget itself does. */
    internal suspend fun historyFor(key: MarketKey): Sparkline =
        runCatching {
            sparklines.cached(key, MarketIndex.chartPeriod(key, SparkPeriod.HOURS_24))
        }.getOrElse { Sparkline.EMPTY }

    /** The price precision of one market, or `null` while the instrument list is not cached yet. */
    internal suspend fun precisionFor(key: MarketKey): Int? =
        runCatching { markets.getMarket(key)?.pricePrecision }.getOrNull()

    /** Cached market metadata used to preserve the human-facing name and contract context. */
    internal suspend fun marketFor(key: MarketKey): Market? =
        runCatching { markets.getMarket(key) }.getOrNull()

    /** Configurations whose widget no longer exists; keeping them keeps the live service resident. */
    private suspend fun dropOrphans(orphans: Set<Int>) {
        if (orphans.isEmpty()) return
        for (id in orphans) {
            SparklineCache.forget(id)
            runCatching { configs.remove(id) }
        }
        Log.i(TAG, "dropped ${orphans.size} orphaned widget config(s)")
    }

    private suspend fun clearZombieState(appWidgetId: Int, glanceId: GlanceId): Boolean {
        val hadModel = previousModel(glanceId) != null
        if (!hadModel) return false
        SparklineCache.forget(appWidgetId)
        return try {
            updateAppWidgetState(context, glanceId) { it.remove(TickerWidget.MODEL) }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "zombie widget clear failed", e)
            false
        }
    }

    private suspend fun writeState(
        glanceId: GlanceId,
        config: WidgetConfig,
        includeSparklines: Boolean,
        force: Boolean,
    ): Boolean {
        val previous = previousModel(glanceId)
        val ticker = tickers.resolve(config.key)
        val market = marketFor(config.key)
        val period = MarketIndex.chartPeriod(config.key, SparkPeriod.HOURS_24)
        val history = sparklines.cached(config.key, period)
        val priceState = marketData.currentState(config.key)
        val model = WidgetModelFactory.buildFromHistory(
            config = config,
            ticker = ticker,
            pricePrecision = market?.pricePrecision,
            market = market,
            history = history,
            priceState = priceState,
            now = System.currentTimeMillis(),
            previous = previous,
            includeSparklines = includeSparklines,
            confirmedAtEpochMs = priceState?.confirmedAtEpochMs,
            isStale = priceState?.freshness != PriceFreshness.CURRENT,
        )
        val storageChanged = model != previous
        if (storageChanged) {
            try {
                updateAppWidgetState(context, glanceId) { it[TickerWidget.MODEL] = WidgetJson.format.encodeToString(model) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "widget state write failed", e)
                return false
            }
        }
        return force || storageChanged
    }

    private suspend fun previousModel(glanceId: GlanceId): WidgetRenderModel? = try {
        getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId)[TickerWidget.MODEL]
            ?.let { WidgetJson.format.decodeFromString<WidgetRenderModel>(it) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "widget state read failed", e)
        null
    }

    private companion object {
        const val TAG = "TickerWidget"
    }
}
