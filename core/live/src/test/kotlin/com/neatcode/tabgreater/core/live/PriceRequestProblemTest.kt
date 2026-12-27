package com.neatcode.tabgreater.core.live

import com.neatcode.tabgreater.core.exchange.ExchangeFailureKind
import com.neatcode.tabgreater.core.exchange.ExchangeHttpException
import com.neatcode.tabgreater.core.exchange.canRetryAutomatically
import com.neatcode.tabgreater.core.exchange.exchangeFailureKind
import com.neatcode.tabgreater.core.model.ExchangeId
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PriceRequestProblemTest {
    private fun http(code: Int) = ExchangeHttpException(ExchangeId.BINANCE, code, "test")

    @Test fun `transport and HTTP details retain the original retry classification`() {
        val failures = listOf(
            UnknownHostException() to PriceRequestProblem.DNS,
            IOException("wrapped", UnknownHostException()) to PriceRequestProblem.DNS,
            NoRouteToHostException() to PriceRequestProblem.CONNECTION,
            ConnectException() to PriceRequestProblem.CONNECTION,
            SocketTimeoutException() to PriceRequestProblem.TIMEOUT,
            SSLHandshakeException("test") to PriceRequestProblem.SECURE_CONNECTION,
            http(408) to PriceRequestProblem.TIMEOUT,
            http(504) to PriceRequestProblem.TIMEOUT,
            http(502) to PriceRequestProblem.SERVER,
            http(503) to PriceRequestProblem.SERVER,
        )
        for ((failure, detail) in failures) {
            assertEquals(detail, failure.priceRequestProblem())
            assertEquals(ExchangeFailureKind.TRANSIENT, failure.exchangeFailureKind())
            assertTrue(failure.canRetryAutomatically())
        }
    }

    @Test fun `do not guess from error text or replace a specific exchange response`() {
        assertNull(IOException("timeout DNS unavailable").priceRequestProblem())
        listOf(400, 403, 404, 418, 429, 451).forEach { assertNull(http(it).priceRequestProblem()) }
        val denied = ExchangeHttpException(ExchangeId.BINANCE, 503, "limited", ExchangeFailureKind.RATE_LIMITED)
        assertNull(denied.priceRequestProblem())
        val first = IOException()
        first.initCause(IOException(first))
        assertNull(first.priceRequestProblem())
    }
}
