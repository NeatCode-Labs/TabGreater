package com.neatcode.tabgreater.ui.chart

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** Original 24-unit tool silhouettes. A ring marks a movable end, a line continues past a fixed one. */
internal object DrawingIcons {
    private fun glyph(name: String, data: String) = ImageVector.Builder(
        name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f,
    ).addPath(
        pathData = PathParser().parsePathString(data).toNodes(),
        stroke = SolidColor(Color.Black), strokeLineWidth = 1.65f,
        strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
    ).build()

    val undo by lazy { glyph("Undo", "M9 5L3 11L9 17M3 11H15Q21 11 21 19") }
    val redo by lazy { glyph("Redo", "M15 5L21 11L15 17M21 11H9Q3 11 3 19") }
    val point by lazy { glyph("Point", "M4 12H8M16 12H20M12 4V8M12 16V20M12 5A7 7 0 1 1 12 19A7 7 0 1 1 12 5") }
    val previous by lazy { glyph("Previous point", "M15 5L8 12L15 19") }
    val next by lazy { glyph("Next point", "M9 5L16 12L9 19") }
    val finish by lazy { glyph("Finish", "M2 12L7 17L16 6M11 16L13 18L22 7") }

    private val tools by lazy {
        mapOf(
            "segment" to "M6 17L18 5M6 18a2 2 0 1 1-4 0a2 2 0 1 1 4 0M22 5a2 2 0 1 1-4 0a2 2 0 1 1 4 0",
            "rayLine" to "M6 17L21 2M6 18a2 2 0 1 1-4 0a2 2 0 1 1 4 0M16 9a1.6 1.6 0 1 1-3.2 0a1.6 1.6 0 1 1 3.2 0",
            "straightLine" to "M2 22L22 2M9 17a2 2 0 1 1-4 0a2 2 0 1 1 4 0M19 7a2 2 0 1 1-4 0a2 2 0 1 1 4 0",
            "arrow" to "M3 21L20 4M10 4H20V14",
            "horizontalStraightLine" to "M2 12H10M14 12H22M14 12a2 2 0 1 1-4 0a2 2 0 1 1 4 0",
            "horizontalRayLine" to "M7 12H22M7 12a2 2 0 1 1-4 0a2 2 0 1 1 4 0",
            "verticalStraightLine" to "M12 2V10M12 14V22M14 12a2 2 0 1 1-4 0a2 2 0 1 1 4 0",
            "priceLine" to "M2 12H11L14 8H22V16H14L11 12M16 12H19",
            "parallelStraightLine" to "M2 15L16 3M8 21L22 9M6 12L8 14M15 12L17 14",
            "priceChannelLine" to "M2 12L16 2M5 17L19 7M8 22L22 12",
            "fibonacciLine" to "M3 3H21M3 7H21M3 10H21M3 15H21M3 21H21M4 20L20 4",
            "fibonacciExtension" to "M2 20L9 9L13 15L21 3M12 3H22M12 7H22M15 11H22",
            "fibonacciSegment" to "M3 20L20 3M4 15L8 19M8 11L12 15M11 8L15 12M16 3L21 8",
            "fibonacciCircle" to "M22 12a10 10 0 1 1-20 0a10 10 0 1 1 20 0M18 12a6 6 0 1 1-12 0a6 6 0 1 1 12 0M14 12a2 2 0 1 1-4 0a2 2 0 1 1 4 0",
            "fibonacciSpiral" to "M22 16C22 0 3 0 3 12C3 23 17 23 17 14C17 8 9 8 9 13Q9 16 12 15",
            "fibonacciSpeedResistanceFan" to "M3 21L10 3M3 21L17 3M3 21L22 8M3 21L22 15M3 21H22",
            "gannBox" to "M3 3H21V21H3ZM3 3L21 21M3 21L21 3M3 12H21M12 3V21",
            "rect" to "M3 5H21V19H3Z",
            "circle" to "M21 12a9 9 0 1 1-18 0a9 9 0 1 1 18 0",
            "triangle" to "M12 3L22 20H2Z",
            "parallelogram" to "M8 5H22L16 19H2Z",
            "brush" to "M4 15C-1 8 13 3 9 11S5 23 14 13Q19 7 21 12L17 18",
            "threeWaves" to "M2 20L8 8L14 14L22 3",
            "fiveWaves" to "M2 20L6 12L9 17L14 6L17 11L22 3",
            "eightWaves" to "M2 17L5 10L7 14L10 5L13 10L15 6L17 15L20 11L22 19",
            "anyWaves" to "M2 19L7 7L11 14L16 4M16 14H16.3M19 14H19.3M22 14H22.3",
            "abcd" to "M3 6L9 16L15 9L21 20M2 3H5M19 22H22",
            "xabcd" to "M2 18L7 4L12 16L17 7L22 19L2 18M7 4L17 7",
            "simpleAnnotation" to "M4 6V3H20V6M12 3V17M8 17H16M5 21H19",
            "simpleTag" to "M2 12L10 4H21V20H10ZM9 12a1.4 1.4 0 1 1-2.8 0a1.4 1.4 0 1 1 2.8 0",
        ).mapValues { (name, data) -> glyph(name, data) }
    }

    operator fun get(name: String): ImageVector = tools.getValue(name)
}
