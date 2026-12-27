package com.neatcode.tabgreater.core.live

import com.neatcode.tabgreater.core.exchange.ExchangeFailureKind
import com.neatcode.tabgreater.core.exchange.ExchangeHttpException
import com.neatcode.tabgreater.core.exchange.exchangeFailureKind
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Diagnostic only. Retry and backoff still use ExchangeFailureKind. Never retain exception text. */
enum class PriceRequestProblem { DNS, CONNECTION, TIMEOUT, SECURE_CONNECTION, SERVER }

fun Throwable.priceRequestProblem(): PriceRequestProblem? {
    if (exchangeFailureKind() != ExchangeFailureKind.TRANSIENT) return null
    // An adapter can wrap a transport failure. Bound the walk even for a cyclic cause chain.
    for (error in generateSequence(this) { it.cause }.take(8)) {
        when (error) {
            is UnknownHostException -> return PriceRequestProblem.DNS
            is ConnectException, is NoRouteToHostException -> return PriceRequestProblem.CONNECTION
            is SocketTimeoutException -> return PriceRequestProblem.TIMEOUT
            is SSLException -> return PriceRequestProblem.SECURE_CONNECTION
            is ExchangeHttpException -> return when (error.code) {
                408, 504 -> PriceRequestProblem.TIMEOUT
                in 500..599 -> PriceRequestProblem.SERVER
                else -> null
            }
        }
    }
    return null
}
