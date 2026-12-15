package com.neatcode.tabgreater.exchange

import com.neatcode.tabgreater.core.exchange.ohlc.CandleAggregator
import com.neatcode.tabgreater.core.model.Timeframe
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

/** Check calendar aggregation against Android's java.time implementation, including API 26–33. */
class CandleAggregatorAndroidTest {
    @Test
    fun leapDayBelongsToTheCorrectUtcWeekAndMonth() {
        val leapDay = millis("2024-02-29T23:59:59.999Z")
        val week = CandleAggregator.bucketStart(leapDay, Timeframe.W1)
        val month = CandleAggregator.bucketStart(leapDay, Timeframe.MN1)
        assertEquals(millis("2024-02-26T00:00:00Z"), week)
        assertEquals(millis("2024-03-04T00:00:00Z"), CandleAggregator.nextBucketStart(week, Timeframe.W1))
        assertEquals(millis("2024-02-01T00:00:00Z"), month)
        assertEquals(leapDay + 1, CandleAggregator.nextBucketStart(month, Timeframe.MN1))
    }

    private fun millis(instant: String) = Instant.parse(instant).toEpochMilli()
}
