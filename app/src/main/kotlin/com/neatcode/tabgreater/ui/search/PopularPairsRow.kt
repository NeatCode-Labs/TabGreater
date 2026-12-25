package com.neatcode.tabgreater.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.neatcode.tabgreater.R
import com.neatcode.tabgreater.core.data.popular.DEFAULT_POPULAR_PAIRS
import com.neatcode.tabgreater.core.model.TGDimens
import com.neatcode.tabgreater.ui.settings.openUrl
import com.neatcode.tabgreater.ui.theme.TG
import com.neatcode.tabgreater.ui.theme.TGType

private val ChipShape = RoundedCornerShape(percent = 50)
private const val COINGECKO_URL = "https://www.coingecko.com"

/**
 * Quick-add chips under the "+ Ticker" search field: the top coins by market cap against USDT.
 * Tapping one types the pair into the search field, so the normal results list then shows that
 * pair on every exchange and the user multi-selects as usual.
 *
 * The ranking comes from CoinGecko; prominent clickable attribution is shown directly alongside
 * the row as well as on the About screen, README and NOTICE.
 *
 * A tapped ticker is typed into the same query field, so the regular results list applies the
 * current type/source filters to it.
 */
@Composable
fun PopularPairsRow(
    pairs: List<String>,
    onPairClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (pairs.isEmpty()) return
    val context = LocalContext.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(TG.Background),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = TGDimens.CHIP_ROW_DP.dp)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                pairs.forEachIndexed { index, pair ->
                    if (index > 0) Spacer(Modifier.width(8.dp))
                    PopularPairChip(pair = pair, onClick = { onPairClick(pair) })
                }
            }
        }
        Text(
            text = stringResource(R.string.index_source),
            style = TGType.subLabel.copy(textDecoration = TextDecoration.Underline),
            color = TG.Accent,
            modifier = Modifier
                .padding(horizontal = 12.dp, vertical = 2.dp)
                .clickable(role = Role.Button) { context.openUrl(COINGECKO_URL) }
                .padding(vertical = 2.dp),
        )
    }
}

@Composable
private fun PopularPairChip(pair: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .heightIn(min = TGDimens.CHIP_H_DP.dp)
            .clip(ChipShape)
            .background(TG.ChipFill)
            .border(1.dp, TG.Outline, ChipShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = pair, style = TGType.chip, maxLines = 1)
    }
}

@Preview(widthDp = 360, backgroundColor = 0xFF141515, showBackground = true)
@Composable
private fun PopularPairsRowPreview() {
    PopularPairsRow(pairs = DEFAULT_POPULAR_PAIRS, onPairClick = {})
}
