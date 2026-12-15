package com.neatcode.tabgreater.ui.watchlist

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.TileSize
import com.neatcode.tabgreater.ui.theme.TG
import com.neatcode.tabgreater.ui.theme.TabGreaterTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class IndexTileLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test fun dailyChartIsLabelledAndDoesNotUseTheColourOfAnUnrelatedGain() {
        val tile = previewTile().copy(
            key = MarketIndex.TOTAL3.key,
            exchangeLabel = "MARKET INDICES",
            pair = "TOTAL3",
            priceText = "$641.27B",
            changeText = "+0.10%",
            absChangeText = null,
            highText = null, lowText = null, volumeText = null,
            spark = FloatArray(31) { 700f - it * 2 + it % 4 * 3 },
            sparkMatchesPeriod = false,
            statusLabel = "Daily · 30D chart",
        )
        val size = mutableStateOf(TileSize.SMALL)
        val width = mutableStateOf(360)
        var neutral = 0
        var up = 0
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2.5f, 1f)) {
                TabGreaterTheme {
                    neutral = TG.TextSecondary.toArgb()
                    up = TG.Up.toArgb()
                    val cardWidth = if (size.value.columns == 2) (width.value - 20) / 2 else width.value - 12
                    TickerTile(tile, size.value, Modifier.width(cardWidth.dp).testTag("index"))
                }
            }
        }
        for (dp in listOf(360, 384)) for (layout in TileSize.entries) {
            compose.runOnIdle { size.value = layout; width.value = dp }
            val label = compose.onNodeWithText(tile.statusLabel!!).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val title = compose.onNodeWithText(tile.pair).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("Source overlaps title at $dp dp in $layout", label.bottom <= title.top)
            compose.onNodeWithText(tile.priceText!!).assertIsDisplayed()
            compose.onNodeWithText(tile.changeText!!).assertIsDisplayed()
            if (layout.columns == 2) {
                val pixels = compose.onNodeWithTag("index").captureToImage().toPixelMap()
                var linePixels = 0
                for (y in 0 until pixels.height / 2) for (x in pixels.width * 2 / 3 until pixels.width) {
                    val pixel = pixels[x, y].toArgb()
                    if (pixel == neutral) linePixels++
                    assertTrue("Chart inherited 24 h gain at $dp dp in $layout", pixel != up)
                }
                assertTrue("Missing neutral chart at $dp dp in $layout", linePixels > 20)
            }
        }
    }
}
