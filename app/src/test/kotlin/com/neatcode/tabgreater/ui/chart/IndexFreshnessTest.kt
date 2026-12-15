package com.neatcode.tabgreater.ui.chart

import com.neatcode.tabgreater.core.model.MarketIndex
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class IndexFreshnessTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `a visible sample expires without a new ranking and is checked again on resume`() = runTest {
        val fetched = 1_798_000_000_000L
        val visible = indexExpired(fetched) { fetched + MarketIndex.DAY_MS - 300L + currentTime }
        assertEquals(listOf(false, true), visible.toList())
        assertEquals(300L, currentTime)
        assertEquals(listOf(true), visible.toList())
        assertEquals(listOf(true), indexExpired(fetched) { fetched - 1L }.toList())
        assertEquals(300L, currentTime)
    }
}
