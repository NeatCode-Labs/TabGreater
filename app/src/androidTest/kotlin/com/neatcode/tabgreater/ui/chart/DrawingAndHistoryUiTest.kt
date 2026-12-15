package com.neatcode.tabgreater.ui.chart

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.feature.chart.ChartHistory
import com.neatcode.tabgreater.feature.chart.DrawingAction
import com.neatcode.tabgreater.feature.chart.DrawingState
import com.neatcode.tabgreater.feature.chart.DrawingStyle
import com.neatcode.tabgreater.feature.chart.HistoryTarget
import com.neatcode.tabgreater.ui.theme.TabGreaterTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class DrawingAndHistoryUiTest {
    @get:Rule val compose = createComposeRule()

    private val selected = DrawingState(
        selectedId = "line", selectedName = "segment", pointCount = 2,
        plotBottom = 270, plotWidth = 256, canUndo = true,
    )
    private val draft = DrawingState(
        drawing = true, tool = "segment", draftId = "draft", precise = true,
        step = 1, steps = 2, plotBottom = 270, plotWidth = 355,
    )
    private var state by mutableStateOf(selected)
    private var enabled by mutableStateOf(true)
    private val events = mutableListOf<DrawingAction>()

    private fun strip(width: Int = 320, textSize: Float = 2f) {
        compose.setContent {
            TabGreaterTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, textSize)) {
                    Box(Modifier.width(width.dp).height(350.dp)) {
                        DrawingStrip(
                            state, { events += it }, false, { events += DrawingAction.Cancel },
                            { events += DrawingAction.ToggleSelectedLock }, { events += DrawingAction.RemoveSelected },
                            350.dp, 40.dp, enabled = enabled,
                        )
                    }
                }
            }
        }
    }

    private fun button(label: String) = compose.onNodeWithContentDescription(label).assertIsDisplayed()
        .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)

    @Test fun smallScreenKeepsEditingSeparateFromDismissalAndGlobalUndo() {
        strip()
        compose.onNodeWithText("Trend line").assertDoesNotExist()
        compose.onNodeWithContentDescription("Undo last change").assertDoesNotExist()
        button("Edit points").assertIsEnabled().performClick()
        button("Drawing style").assertIsEnabled()
        button("Lock drawing").assertIsEnabled().performClick()
        button("Delete drawing").assertIsEnabled().performClick()
        button("Deselect drawing").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(listOf(DrawingAction.EditPoint(), DrawingAction.ToggleSelectedLock,
                DrawingAction.RemoveSelected, DrawingAction.Deselect), events)
            state = selected.copy(selectedLocked = true)
        }
        compose.onNodeWithContentDescription("Edit points").assertDoesNotExist()
        button("Drawing style").assertIsNotEnabled()
        button("Unlock drawing").assertIsEnabled()
        compose.runOnIdle { enabled = false }
        button("Unlock drawing").assertIsNotEnabled()
        button("Delete drawing").assertIsNotEnabled()
        button("Deselect drawing").assertIsNotEnabled()
    }

    @Test fun pointStripCanSwitchSaveAndCancelWithoutHittingTheTip() {
        state = selected.copy(editingPoint = 0)
        strip()
        compose.onNodeWithText("1/2").assertIsDisplayed()
        button("Next point").performClick()
        compose.runOnIdle { state = selected.copy(editingPoint = 1) }
        compose.onNodeWithText("2/2").assertIsDisplayed()
        button("Previous point").performClick()
        button("Save point changes").performClick()
        button("Cancel point changes").performClick()
        compose.runOnIdle {
            assertEquals(listOf(DrawingAction.EditPoint(1), DrawingAction.EditPoint(0),
                DrawingAction.ApplyPointEdit, DrawingAction.CancelPointEdit), events)
        }
    }

    @Test fun namedButtonOpensPrecisionEditorAndPlacementArrowOnlyStepsBack() {
        state = selected.copy(plotWidth = 318)
        strip(width = 360, textSize = 1f)
        compose.onNodeWithText("Edit points").assertIsDisplayed().performClick()
        compose.runOnIdle { state = state.copy(editingPoint = 0) }
        compose.onNodeWithText("Drag anywhere").assertIsDisplayed()
        compose.runOnIdle {
            state = DrawingState(drawing = true, tool = "segment", step = 2, steps = 2, precise = true)
        }
        button("Previous point").performClick()
        button("Finish drawing").performClick()
        compose.runOnIdle {
            assertEquals(listOf(DrawingAction.EditPoint(), DrawingAction.PreviousPoint, DrawingAction.PlacePoint), events)
            state = DrawingState.IDLE
        }
        compose.onNodeWithContentDescription("Finish drawing").assertDoesNotExist()
    }

    @Test fun liveControlsStayPutAndCombineChoicesBeforeTheBridgeReplies() {
        state = draft
        strip(width = 390, textSize = 1f)
        val controls = listOf("Color", "Width", "Line style", "Cancel drawing")
        val bounds = controls.map { button(it).fetchSemanticsNode().boundsInRoot }
        val check = button("Set point").fetchSemanticsNode().boundsInRoot
        button("Color").performClick()
        button("Blue").assertIsSelected()
        button("Gold").performClick()
        compose.runOnIdle { state = draft.copy(step = 2) }
        assertEquals(bounds, controls.map { button(it).fetchSemanticsNode().boundsInRoot })
        assertEquals(check, button("Finish drawing").fetchSemanticsNode().boundsInRoot)
        button("Width").performClick()
        button("4 px").performClick()
        compose.onNodeWithText("4 px").assertIsDisplayed()
        button("Line style").performClick()
        button("Solid line").assertIsSelected()
        button("Dashed line").performClick()
        button("Finish drawing").performClick()
        compose.runOnIdle {
            assertEquals(listOf(
                DrawingAction.DraftStyle("draft", DrawingStyle(color = 3)),
                DrawingAction.DraftStyle("draft", DrawingStyle(3, 4)),
                DrawingAction.DraftStyle("draft", DrawingStyle(3, 4, true)),
                DrawingAction.PlacePoint,
            ), events)
        }
    }

    @Test fun narrowChartHasOneLivePickerAndKeepsAllPointActionsAtLargeText() {
        state = draft.copy(step = 2, plotWidth = 256)
        strip()
        button("Drawing style").performClick()
        button("Green").performClick().assertIsSelected()
        button("3 px").performClick().assertIsSelected()
        button("Dashed line").performClick().assertIsSelected()
        button("Close style controls").performClick()
        button("Previous point").assertIsEnabled()
        button("Finish drawing").assertIsEnabled()
        button("Cancel drawing").performClick()
        compose.runOnIdle {
            assertEquals(listOf(
                DrawingAction.DraftStyle("draft", DrawingStyle(1)),
                DrawingAction.DraftStyle("draft", DrawingStyle(1, 3)),
                DrawingAction.DraftStyle("draft", DrawingStyle(1, 3, true)),
                DrawingAction.Cancel,
            ), events)
        }
    }

    @Test fun changingToolsDiscardsTheOldPickerAndReadsTheNewStyle() {
        state = draft
        strip(width = 390, textSize = 1f)
        button("Color").performClick()
        compose.runOnIdle {
            state = draft.copy(tool = "brush", draftId = "brush", steps = 0, precise = false,
                draftStyle = DrawingStyle(4, 2, true))
        }
        compose.onNodeWithContentDescription("Gold").assertDoesNotExist()
        compose.onNodeWithContentDescription("Set point").assertDoesNotExist()
        button("Line style").performClick()
        button("Dashed line").assertIsSelected()
        button("Solid line").performClick()
        compose.runOnIdle {
            assertEquals(listOf(DrawingAction.DraftStyle("brush", DrawingStyle(4, 2))), events)
            enabled = false
        }
        button("Color").assertIsNotEnabled()
        button("Width").assertIsNotEnabled()
        button("Line style").assertIsNotEnabled()
    }

    @Test fun wavesKeepFinishAndPlacementReachableWithTheSmallestStrip() {
        state = draft.copy(tool = "anyWaves", plotWidth = 240, steps = 0, step = 3)
        strip()
        button("Drawing style").assertIsEnabled()
        button("Previous point").assertIsEnabled()
        button("Finish wave").performClick()
        button("Set point").performClick()
        button("Cancel drawing").assertIsEnabled()
        compose.runOnIdle {
            assertEquals(listOf(DrawingAction.FinishWaves, DrawingAction.PlacePoint), events)
        }
    }

    @Test fun olderFilesWithContinuousDatesAreDifferentFromGaps() {
        val first = 1_735_689_600_000L
        var cutoff by mutableStateOf(first)
        val requests = mutableListOf<Long>()
        compose.setContent {
            TabGreaterTheme {
                val history = ChartHistory(first, first + 60_000L, 2, false, false, false, cutoff)
                ChartSheets(ChartSheet.CANDLE_TYPE, ChartUiState(MarketIndex.TOTAL3.key), {}, {}, {},
                    drawingState = state, history = history, onOpenArchive = { requests += it })
            }
        }
        compose.onNodeWithText("Older candles need a larger file", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Archive through 31 Dec 2024 UTC").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf(first), requests)
            cutoff -= 86_400_000L
        }
        compose.onNodeWithText("A gap separates earlier candles", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Archive through 30 Dec 2024 UTC").performScrollTo().assertIsDisplayed()
    }

    @Test fun historyShowsUtcCoverageAndDisablesJumpsDuringAnEdit() {
        val history = ChartHistory(1_735_689_600_000, 1_735_776_000_000, 2, false, false, false)
        val requests = mutableListOf<HistoryTarget>()
        compose.setContent {
            TabGreaterTheme {
                ChartSheets(ChartSheet.CANDLE_TYPE, ChartUiState(MarketIndex.TOTAL3.key), {}, {}, {},
                    drawingState = state, history = history, onHistory = { requests += it })
            }
        }
        compose.onNodeWithText("1 Jan 2025 – 2 Jan 2025 UTC").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Go to start").performScrollTo().performClick()
        compose.onNodeWithText("Latest").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf(HistoryTarget.START, HistoryTarget.LATEST), requests)
            state = selected.copy(editingPoint = 1)
        }
        compose.onNodeWithText("Go to start").assertIsNotEnabled()
        compose.onNodeWithText("Latest").assertIsNotEnabled()
    }
}
