package com.neatcode.tabgreater.ui.watchlist

import org.junit.Assert.assertEquals
import org.junit.Test
import com.neatcode.tabgreater.R
import com.neatcode.tabgreater.core.exchange.ExchangeFailureKind
import com.neatcode.tabgreater.core.live.MarketState
import com.neatcode.tabgreater.core.live.PriceRequestProblem
import com.neatcode.tabgreater.core.model.MarketKey

class PriceStatusFormattingTest {

    @Test
    fun `a validated VPN without an internet network cannot confirm prices`() {
        fun state(airplane: Boolean, vararg links: PriceConnection) =
            priceConnection(true, airplane, true, false, false, links.asList())

        // A persistent VPN can keep the same Network, INTERNET and VALIDATED for this entire sequence.
        assertEquals(PriceConnection.ONLINE, state(false, PriceConnection.ONLINE))
        assertEquals(PriceConnection.AIRPLANE, state(true))
        assertEquals(PriceConnection.OFFLINE, state(false))
        assertEquals(PriceConnection.UNVERIFIED, state(false, PriceConnection.UNVERIFIED))
        assertEquals(PriceConnection.ONLINE, state(false, PriceConnection.ONLINE))
        // Wi-Fi can work through the VPN even while airplane mode stays on.
        assertEquals(PriceConnection.ONLINE, state(true, PriceConnection.ONLINE))
    }

    @Test
    fun `VPN handover preserves other internet links and portal or blocking notices`() {
        val wifi = PriceConnection.ONLINE
        val mobile = PriceConnection.UNVERIFIED
        val portal = PriceConnection.SIGN_IN
        assertEquals(PriceConnection.ONLINE, priceConnection(true, false, true, false, false, listOf(mobile, wifi)))
        assertEquals(PriceConnection.ONLINE, priceConnection(true, false, true, false, false, listOf(wifi, portal)))
        assertEquals(PriceConnection.SIGN_IN, priceConnection(true, false, true, false, false, listOf(portal)))
        assertEquals(PriceConnection.SIGN_IN, priceConnection(true, false, true, true, false, listOf(wifi)))
        assertEquals(PriceConnection.UNVERIFIED, priceConnection(true, false, false, false, false, listOf(wifi)))
        assertEquals(PriceConnection.BLOCKED, priceConnection(true, false, true, false, true, listOf(wifi)))
        assertEquals(PriceConnection.ONLINE, priceConnection(true, true, true, false, false, null))
        assertEquals(null, priceConnection(true, false, null, false, false, listOf(wifi)))
    }

    @Test
    fun `airplane mode only explains the absence of a default network`() {
        fun state(network: Boolean, airplane: Boolean, validated: Boolean?, signIn: Boolean = false, blocked: Boolean = false) =
            priceConnection(network, airplane, validated, signIn, blocked)

        assertEquals(PriceConnection.AIRPLANE, state(false, true, null))
        assertEquals(PriceConnection.OFFLINE, state(false, false, null))
        for (airplane in listOf(false, true)) {
            assertEquals(PriceConnection.ONLINE, state(true, airplane, true))
            assertEquals(null, state(true, airplane, null))
            assertEquals(PriceConnection.UNVERIFIED, state(true, airplane, false))
            assertEquals(PriceConnection.SIGN_IN, state(true, airplane, false, signIn = true))
            assertEquals(PriceConnection.BLOCKED, state(true, airplane, true, blocked = true))
        }
    }

    @Test
    fun `specific network diagnostics and exchange replies replace generic request text`() {
        val issue = PriceRefreshIssue(
            MarketKey("binance:BTC/USDT"), PriceIssueKind.ERROR, failure = ExchangeFailureKind.TRANSIENT,
        )
        val messages = mapOf(
            PriceRequestProblem.DNS to R.string.price_status_issue_dns,
            PriceRequestProblem.TIMEOUT to R.string.price_status_issue_timeout,
            PriceRequestProblem.CONNECTION to R.string.price_status_issue_connection,
            PriceRequestProblem.SECURE_CONNECTION to R.string.price_status_issue_secure,
            PriceRequestProblem.SERVER to R.string.price_status_issue_server,
        )
        for ((problem, message) in messages) {
            assertEquals(message, issue.copy(requestProblem = problem).explanationRes(0))
        }
        for (notice in PriceConnection.entries) {
            assertEquals(null, issue.explanationRes(0, notice))
            assertEquals(null, issue.copy(kind = PriceIssueKind.OLD).explanationRes(0, notice))
            assertEquals(null, issue.copy(kind = PriceIssueKind.UNCONFIRMED).explanationRes(0, notice))
            assertEquals(R.string.price_status_issue_rate_limit,
                issue.copy(failure = ExchangeFailureKind.RATE_LIMITED).explanationRes(0, notice))
            assertEquals(R.string.price_status_issue_region,
                issue.copy(failure = ExchangeFailureKind.REGION_RESTRICTED).explanationRes(0, notice))
            assertEquals(R.string.price_status_issue_server,
                issue.copy(requestProblem = PriceRequestProblem.SERVER).explanationRes(0, notice))
        }
        val dns = issue.copy(requestProblem = PriceRequestProblem.DNS)
        assertEquals(null, dns.explanationRes(0, PriceConnection.AIRPLANE))
        assertEquals(R.string.price_status_issue_dns, dns.explanationRes(0, PriceConnection.UNVERIFIED))
    }

    @Test
    fun `a recent reply carrying an earlier trade is distinct from losing price updates`() {
        val now = 420_000_000L
        val issue = PriceRefreshIssue(
            key = MarketKey("hyperliquid:AAPL/USDC"),
            kind = PriceIssueKind.OLD,
            lastTradeAtEpochMs = now - 4 * 86_400_000L,
            lastTradePrice = "355.76 USDC",
            lastPriceReceivedAtEpochMs = now - 1_000L,
        )
        assertEquals(null, issue.explanationRes(now))
        assertEquals(R.string.price_status_issue_old, issue.explanationRes(now + MarketState.STALE_AFTER_MS))
        assertEquals(R.string.price_status_issue_old, issue.copy(lastPriceReceivedAtEpochMs = null).explanationRes(now))
        val error = issue.copy(kind = PriceIssueKind.ERROR)
        assertEquals(R.string.price_status_issue_error, error.explanationRes(now))
        assertEquals(R.string.price_status_issue_rate_limit, error.copy(failure = ExchangeFailureKind.RATE_LIMITED).explanationRes(now))
    }

    @Test
    fun `trade age is calculated from the exchange timestamp`() {
        val now = 10_000_000L

        assertEquals("12s", formatTradeAge(now, now - 12_000L))
        assertEquals("2m 5s", formatTradeAge(now, now - 125_000L))
        assertEquals("3h 4m", formatTradeAge(now, now - (3 * 60 + 4) * 60_000L))
        assertEquals("2d 1h", formatTradeAge(now, now - (49 * 60) * 60_000L))
        assertEquals("0s", formatTradeAge(now, now + 1_000L))
    }
}
