package com.neatcode.tabgreater.ui.chart

import com.neatcode.tabgreater.core.model.Timeframe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HistoryRequestTest {
    @Test fun aLongerIntervalKeepsTheDayAndStaysIntraday() {
        val end = 1_735_689_600_000L
        val hourly = HistoryRequest(end, Timeframe.H1)
        for (frame in listOf(Timeframe.M1, Timeframe.M5, Timeframe.M15, Timeframe.M30)) {
            assertEquals(hourly, HistoryRequest(end, frame).coarser())
        }
        assertEquals(HistoryRequest(end, Timeframe.H4), hourly.coarser())
        assertNull(hourly.coarser()?.coarser())
    }
}
