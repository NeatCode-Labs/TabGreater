package com.neatcode.tabgreater

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.neatcode.tabgreater.core.data.APP_SCOPE
import com.neatcode.tabgreater.core.data.dataModule
import com.neatcode.tabgreater.core.data.popular.CachedPopularPairs
import com.neatcode.tabgreater.core.data.popular.PopularPairsCache
import com.neatcode.tabgreater.core.data.popular.PopularPairsRepository
import com.neatcode.tabgreater.core.data.repo.ChartDrawingRepository
import com.neatcode.tabgreater.core.data.repo.MarketRepository
import com.neatcode.tabgreater.core.data.repo.SparklineRepository
import com.neatcode.tabgreater.core.data.repo.WatchlistRepository
import com.neatcode.tabgreater.core.data.settings.AppSettings
import com.neatcode.tabgreater.core.exchange.DerivativesData
import com.neatcode.tabgreater.core.exchange.ExchangeRegistry
import com.neatcode.tabgreater.core.live.LiveSettings
import com.neatcode.tabgreater.core.live.MarketDataRepository
import com.neatcode.tabgreater.core.live.liveModule
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.feature.chart.ChartArchives
import com.neatcode.tabgreater.feature.chart.ChartBridge
import com.neatcode.tabgreater.feature.chart.ChartPreferences
import com.neatcode.tabgreater.feature.chart.chartModule
import com.neatcode.tabgreater.ui.chart.ChartViewModel
import com.neatcode.tabgreater.ui.manager.WatchlistManagerViewModel
import com.neatcode.tabgreater.ui.search.TickerSearchViewModel
import com.neatcode.tabgreater.ui.settings.SettingsViewModel
import com.neatcode.tabgreater.ui.testing.FakeAppSettings
import com.neatcode.tabgreater.ui.testing.FakeChartPreferences
import com.neatcode.tabgreater.ui.testing.FakeLiveSettings
import com.neatcode.tabgreater.ui.testing.FakeMarketDataRepository
import com.neatcode.tabgreater.ui.testing.FakeMarketRepository
import com.neatcode.tabgreater.ui.testing.FakeSparklineRepository
import com.neatcode.tabgreater.ui.testing.FakeWatchlistRepository
import com.neatcode.tabgreater.ui.watchlist.WatchlistViewModel
import com.neatcode.tabgreater.widget.GlanceWidgetRefresher
import com.neatcode.tabgreater.widget.WidgetConfigStore
import com.neatcode.tabgreater.widget.widgetModule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.koin.android.ext.koin.androidContext
import org.koin.core.parameter.parametersOf
import org.koin.core.qualifier.named
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import java.io.File

/**
 * Verifies that every Koin module wired in [TabGreaterApp] registers and resolves cleanly
 * without missing bindings or circular dependencies.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class KoinModulesTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val mainDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `all five Koin modules resolve core, live, chart, widget and app bindings`() {
        val fakeApp = FakeTestApplication(temp.root)
        val inMemoryOverrides = module {
            single<WatchlistRepository> { FakeWatchlistRepository() }
            single<MarketRepository> { FakeMarketRepository() }
            single<SparklineRepository> { FakeSparklineRepository() }
            single<MarketDataRepository> { FakeMarketDataRepository() }
            single<AppSettings> { FakeAppSettings() }
            single<LiveSettings> { FakeLiveSettings() }
            single<ChartPreferences> { FakeChartPreferences() }
            single<ChartPreferences>(named(ExchangeId.INDICES.id)) { FakeChartPreferences() }
            single<ChartPreferences>(named("reference")) { FakeChartPreferences() }
            single<ChartDrawingRepository> {
                object : ChartDrawingRepository {
                    override suspend fun load(key: MarketKey): String? = null
                    override suspend fun save(key: MarketKey, drawingsJson: String, now: Long) = Unit
                    override suspend fun clear(key: MarketKey) = Unit
                }
            }
            single {
                PopularPairsRepository(
                    cache = object : PopularPairsCache {
                        override suspend fun read(): CachedPopularPairs? = null
                        override suspend fun write(ranking: CachedPopularPairs) = Unit
                    },
                    source = { null },
                )
            }
        }
        val koinApp = koinApplication {
            androidContext(fakeApp)
            modules(appModule, dataModule, liveModule, chartModule, widgetModule, inMemoryOverrides)
        }
        val store = ViewModelStore()
        try {
            val koin = koinApp.koin
            val registry = koin.get<ExchangeRegistry>()
            assertEquals(ExchangeId.entries.toSet(), registry.supported)
            assertTrue("BinanceAdapter must expose DerivativesData", registry.getOrNull(ExchangeId.BINANCE) is DerivativesData)
            assertTrue("GateAdapter must expose DerivativesData", registry.getOrNull(ExchangeId.GATE) is DerivativesData)

            assertNotNull(koin.get<ChartArchives>())
            assertNotNull(koin.get<ChartBridge>())
            assertNotNull(koin.get<ChartPreferences>())
            assertNotNull(koin.get<ChartPreferences>(named(ExchangeId.INDICES.id)))
            assertNotNull(koin.get<ChartPreferences>(named("reference")))
            assertNotNull(koin.get<WidgetConfigStore>())
            assertNotNull(koin.get<GlanceWidgetRefresher>())

            fun <T : ViewModel> resolveVm(key: String, create: () -> T): T =
                ViewModelProvider(
                    store,
                    object : ViewModelProvider.Factory {
                        @Suppress("UNCHECKED_CAST")
                        override fun <V : ViewModel> create(modelClass: Class<V>): V = create() as V
                    },
                )[key, ViewModel::class.java] as T

            assertNotNull(resolveVm("watchlist") { koin.get<WatchlistViewModel>() })
            assertNotNull(resolveVm("manager") { koin.get<WatchlistManagerViewModel>() })
            assertNotNull(resolveVm("settings") { koin.get<SettingsViewModel>() })
            assertNotNull(resolveVm("search") { koin.get<TickerSearchViewModel> { parametersOf(1L) } })
            assertNotNull(resolveVm("chart-bn") { koin.get<ChartViewModel> { parametersOf(MarketKey("binance:PERP_BTC/USDT")) } })
            assertNotNull(resolveVm("chart-gate") { koin.get<ChartViewModel> { parametersOf(MarketKey("gate:PERP_NVDA/USDT")) } })
            assertNotNull(resolveVm("chart-bis") { koin.get<ChartViewModel> { parametersOf(MarketKey("indices:REF_BIS_USD_EER/VALUE")) } })
        } finally {
            store.clear()
            runCatching { koinApp.koin.get<CoroutineScope>(APP_SCOPE).cancel() }
            koinApp.close()
        }
    }

    private class FakeTestApplication(private val root: File) : Application() {
        private val cache = File(root, "cache").apply { mkdirs() }
        private val files = File(root, "files").apply { mkdirs() }
        private val dbs = File(root, "databases").apply { mkdirs() }
        private val apk = File(root, "app.apk").apply { writeBytes(ByteArray(0)) }

        override fun getApplicationContext(): Context = this
        override fun getCacheDir(): File = cache
        override fun getFilesDir(): File = files
        override fun getDatabasePath(name: String): File = File(dbs, name)
        override fun getPackageName(): String = "com.neatcode.tabgreater"
        override fun getApplicationInfo(): ApplicationInfo = ApplicationInfo().apply { sourceDir = apk.absolutePath }
    }
}
