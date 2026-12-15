package com.neatcode.tabgreater.ui.chart

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.neatcode.tabgreater.ui.theme.TG

/** Leave the slot in place at either end so the adjacent items never move under a finger. */
@Composable
internal fun ChartScrollArrow(
    visible: Boolean,
    icon: ImageVector,
    label: String,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier.then(if (visible) Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (visible) Icon(icon, label, Modifier.size(24.dp), tint = TG.TextSecondary)
    }
}

/** The sheet owns the fixed title. Only an overflowing list gets a persistent scroll thumb. */
@Composable
internal fun ChartToolList(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scroll = rememberScrollState()
    val overflow = scroll.canScrollBackward || scroll.canScrollForward
    Column(
        modifier.fillMaxWidth()
            .scrollThumb(scroll, TG.Outline, TG.TextSecondary)
            .verticalScroll(scroll)
            .padding(end = if (overflow) 10.dp else 0.dp),
        content = content,
    )
}

private fun Modifier.scrollThumb(scroll: ScrollState, track: Color, thumb: Color) = drawWithContent {
    drawContent()
    val range = scroll.maxValue
    if (range <= 0 || range == Int.MAX_VALUE || scroll.viewportSize == 0) return@drawWithContent
    val width = 4.dp.toPx()
    val inset = 4.dp.toPx()
    val height = size.height - 2 * inset
    if (height <= 0f) return@drawWithContent
    val x = if (layoutDirection == LayoutDirection.Ltr) size.width - inset - width else inset
    val length = (height * scroll.viewportSize / (scroll.viewportSize + range)).coerceAtLeast(28.dp.toPx()).coerceAtMost(height)
    val offset = (height - length) * scroll.value / range
    val radius = CornerRadius(width / 2)
    drawRoundRect(track, Offset(x, inset), Size(width, height), radius)
    drawRoundRect(thumb, Offset(x, inset + offset), Size(width, length), radius)
}
