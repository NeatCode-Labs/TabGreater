package com.neatcode.tabgreater.ui.watchlist

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.TGDimens
import com.neatcode.tabgreater.core.model.TileSize
import com.neatcode.tabgreater.ui.theme.TG
import com.neatcode.tabgreater.ui.theme.TGType

/**
 * Only the structural fields of a Small tile that can affect its measured height.
 * Live price digits are normalised to a fixed-width shape (`"38,498.5"` -> `"99,999.9"`, keeping
 * leading zeros so `shrinkZeros` matches) so `TextAutoSize` measures identically to [SmallTile]
 * at every width and fontScale without recomposing neighbouring tiles on every price tick.
 */
@Immutable
internal data class SmallTileHeightKey(
    val exchange: ExchangeId,
    val exchangeLabel: String,
    val statusLabel: String?,
    val pair: String,
    val marketContext: String?,
    val isEventOutcome: Boolean,
    val hasSpark: Boolean,
    val priceShape: String?,
    val changeShape: String?,
)

internal fun TileUiState.toSmallHeightKey(): SmallTileHeightKey = SmallTileHeightKey(
    exchange = key.exchange,
    exchangeLabel = exchangeLabel,
    statusLabel = statusLabel,
    pair = pair,
    marketContext = marketContext,
    isEventOutcome = isEventOutcome,
    hasSpark = (spark?.size ?: 0) >= 2,
    priceShape = priceText?.normalisePriceShape(),
    changeShape = changeText?.normalisePriceShape(),
)

/** Preserves leading zeros (for `shrinkZeros`) and punctuation while collapsing live digits `1..9` to `9`. */
private fun String.normalisePriceShape(): String = buildString(length) {
    for (ch in this@normalisePriceShape) {
        append(if (ch in '1'..'9') '9' else ch)
    }
}

/** One stable Small grid item whose measured height matches its neighbour in the same row. */
@Composable
internal fun SmallTileCell(
    tile: TileUiState,
    peerHeightKey: SmallTileHeightKey,
    selected: Boolean,
    isSelecting: Boolean,
    shrinkZeros: Boolean,
    reorder: ReorderState,
    modifier: Modifier = Modifier,
    reorderEnabled: Boolean = !isSelecting,
    peerWidthAdjustmentPx: Int = 0,
    onOpenChart: (MarketKey) -> Unit,
    onToggleSelection: (Long) -> Unit,
) {
    val itemModifier = Modifier.reorderable(
        state = reorder,
        itemId = tile.itemId,
        enabled = reorderEnabled,
        onClick = {
            when {
                // The release that ends a long press is not a tap.
                reorder.consumeLongPress() -> Unit
                isSelecting -> onToggleSelection(tile.itemId)
                else -> onOpenChart(tile.key)
            }
        },
    )

    Layout(
        modifier = modifier.then(itemModifier),
        content = {
            TickerTile(
                tile = tile,
                size = TileSize.SMALL,
                selected = selected,
                shrinkZeros = shrinkZeros,
            )
            // Lightweight measurement probe: shares the exact layout/typography of SmallTile
            // without TileSurface shadow/border, accent stripe, Sparkline Canvas or semantics.
            Box(
                propagateMinConstraints = true,
                modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
            ) {
                SmallTileHeightProbe(peerHeightKey, shrinkZeros)
            }
        },
    ) { measurables, constraints ->
        val peerWidth = (constraints.maxWidth + peerWidthAdjustmentPx).coerceAtLeast(0)
        val peerPlaceable = measurables[1].measure(
            constraints.copy(minWidth = peerWidth, maxWidth = peerWidth),
        )
        val actual = measurables[0].measure(
            constraints.copy(minHeight = maxOf(constraints.minHeight, peerPlaceable.height)),
        )
        layout(actual.width, actual.height) {
            actual.place(0, 0)
        }
    }
}

/** Compatibility overload used by layout tests passing peer + selectedIds directly. */
@Composable
internal fun SmallTileCell(
    tile: TileUiState,
    peer: TileUiState,
    selectedIds: Set<Long>,
    isSelecting: Boolean,
    shrinkZeros: Boolean,
    reorder: ReorderState,
    modifier: Modifier = Modifier,
    reorderEnabled: Boolean = !isSelecting,
    peerWidthAdjustmentPx: Int = 0,
    onOpenChart: (MarketKey) -> Unit,
    onToggleSelection: (Long) -> Unit,
) {
    SmallTileCell(
        tile = tile,
        peerHeightKey = peer.toSmallHeightKey(),
        selected = tile.itemId in selectedIds,
        isSelecting = isSelecting,
        shrinkZeros = shrinkZeros,
        reorder = reorder,
        modifier = modifier,
        reorderEnabled = reorderEnabled,
        peerWidthAdjustmentPx = peerWidthAdjustmentPx,
        onOpenChart = onOpenChart,
        onToggleSelection = onToggleSelection,
    )
}

@Composable
private fun SmallTileHeightProbe(key: SmallTileHeightKey, shrinkZeros: Boolean) {
    val probeTile = remember(key) {
        TileUiState(
            itemId = 0L,
            key = MarketKey.of(key.exchange, "P", "Q"),
            exchangeLabel = key.exchangeLabel,
            pair = key.pair,
            marketContext = key.marketContext,
            isEventOutcome = key.isEventOutcome,
            priceText = key.priceShape,
            changeText = key.changeShape,
            absChangeText = null,
            highText = null,
            lowText = null,
            volumeText = null,
            isUp = true,
            spark = if (key.hasSpark) PROBE_SPARK else null,
            accent = null,
            statusLabel = key.statusLabel,
        )
    }
    Column(Modifier.tileRowHeight(TGDimens.TILE_ASPECT_SMALL).padding(bottom = 4.dp)) {
        HalfWidthTileHeader(probeTile, contextStyle = TGType.subLabel, drawSparkline = false)
        Spacer(Modifier.weight(1f))
        Column(Modifier.fillMaxWidth().padding(horizontal = TILE_PADDING_DP.dp)) {
            TileMainPrice(probeTile, shrinkZeros)
            TileChange(probeTile, TG.TextPrimary, shrinkZeros, showAmount = false)
        }
    }
}

private val PROBE_SPARK = floatArrayOf(0f, 1f)
