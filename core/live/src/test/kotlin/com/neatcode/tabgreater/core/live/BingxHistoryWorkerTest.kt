package com.neatcode.tabgreater.core.live

import com.neatcode.tabgreater.core.exchange.ExchangeFailureKind
import com.neatcode.tabgreater.core.exchange.ExchangeHttpException
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.MarketKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class BingxHistoryWorkerTest {
    @Test fun delayedRecheckForBadSchedulesPreservesProviderWaitsAndAccessRefusals() {
        val now = 1_797_370_200_000L
        fun next(kind: ExchangeFailureKind, wait: Long? = null) =
            nextHistoryCheck(ExchangeHttpException(ExchangeId.BINGX, 502, "test", kind, wait), now)
        assertEquals(now + 3_600_000, next(ExchangeFailureKind.INVALID_RESPONSE))
        assertEquals(now + 900_000, next(ExchangeFailureKind.RATE_LIMITED))
        assertEquals(now + 111_000, next(ExchangeFailureKind.DEFERRED, 111_000))
        assertEquals(now + 12_345_678, next(ExchangeFailureKind.MARKET_PAUSED, 12_345_678))
        assertEquals(null, next(ExchangeFailureKind.FORBIDDEN))
        assertEquals(null, next(ExchangeFailureKind.REGION_RESTRICTED))
        assertEquals(null, next(ExchangeFailureKind.INVALID_MARKET))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun onlyWatchedSupportedContractsAreScheduledAndDisablingCancelsAll() = runTest {
        val dxy = MarketKey("bingx:PERP_DXY/USDT")
        val dow = MarketKey("bingx:PERP_DJI/USDT")
        val keys = MutableStateFlow(setOf(MarketKey("binance:BTC/USDT"), MarketKey("bingx:BAD/USDT")))
        val enabled = MutableStateFlow(true)
        val emitted = mutableListOf<Set<MarketKey>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            watchedBingxMarkets(keys, enabled, setOf(dxy, dow)).toList(emitted)
        }
        keys.value += dxy
        keys.value += MarketKey("kraken:BTC/EUR")
        keys.value += dow
        enabled.value = false
        keys.value -= dxy
        enabled.value = true
        keys.value -= dow
        assertEquals(listOf(emptySet(), setOf(dxy), setOf(dxy, dow), emptySet(), setOf(dow), emptySet()), emitted)
    }
}
