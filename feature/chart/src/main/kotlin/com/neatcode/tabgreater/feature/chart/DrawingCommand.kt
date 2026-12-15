package com.neatcode.tabgreater.feature.chart

import kotlinx.serialization.builtins.serializer

/**
 * A one-shot instruction to the chart's drawing layer. [seq] grows with every command a screen
 * issues, so issuing the same [action] twice is still two commands.
 */
data class DrawingCommand(val seq: Int, val action: DrawingAction)

/** What a [DrawingCommand] asks the drawing layer to do; each maps to one `tg.*` call. */
sealed interface DrawingAction {
    /** Start placing an overlay of template [name]; an overlay still being placed is cancelled first. */
    data class StartTool(val name: String, val precise: Boolean = false) : DrawingAction
    data object PlacePoint : DrawingAction
    /** -1 chooses the first visible anchor. Adjustments stay provisional until confirmed. */
    data class EditPoint(val index: Int = -1) : DrawingAction
    data object ApplyPointEdit : DrawingAction
    data object CancelPointEdit : DrawingAction
    data object PreviousPoint : DrawingAction
    data object FinishWaves : DrawingAction
    data object Undo : DrawingAction
    data object Redo : DrawingAction
    /** Change the preview only. Completing the overlay commits its points and style together. */
    data class DraftStyle(val id: String, val value: DrawingStyle) : DrawingAction
    data class Style(val id: String, val value: DrawingStyle) : DrawingAction

    /** Discard the overlay being placed, if any. */
    data object Cancel : DrawingAction

    data object RemoveSelected : DrawingAction
    data object ToggleSelectedLock : DrawingAction
    data object Deselect : DrawingAction

    /** [Cancel] and [Deselect] at once: the canvas as a picture, without handles or a half-placed tool. */
    data object ClearFocus : DrawingAction

    /** Remove every drawing of the current market. */
    data object ClearAll : DrawingAction

    /** Give annotation [id] its [text]. */
    data class SetText(val id: String, val text: String) : DrawingAction

    /** Remove overlay [id] (an annotation whose text dialog was cancelled). */
    data class RemoveDrawing(val id: String) : DrawingAction
}

/** The JavaScript that carries out [action]; every call is guarded so a page mid-reload ignores it. */
internal fun DrawingAction.toJs(): String = when (this) {
    is DrawingAction.StartTool -> "window.tg&&tg.startDrawing(${jsString(name)}${if (precise) ",true" else ""})"
    DrawingAction.PlacePoint -> "window.tg&&tg.placePoint()"
    is DrawingAction.EditPoint -> "window.tg&&tg.editPoint($index)"
    DrawingAction.ApplyPointEdit -> "window.tg&&tg.applyPointEdit()"
    DrawingAction.CancelPointEdit -> "window.tg&&tg.cancelPointEdit()"
    DrawingAction.PreviousPoint -> "window.tg&&tg.previousPoint()"
    DrawingAction.FinishWaves -> "window.tg&&tg.finishWaves()"
    DrawingAction.Undo -> "window.tg&&tg.undoDrawing()"
    DrawingAction.Redo -> "window.tg&&tg.redoDrawing()"
    is DrawingAction.DraftStyle -> "window.tg&&tg.setDraftStyle(${jsString(id)},${ChartProtocol.json.encodeToString(DrawingStyle.serializer(), value)})"
    is DrawingAction.Style -> "window.tg&&tg.setDrawingStyle(${jsString(id)},${ChartProtocol.json.encodeToString(DrawingStyle.serializer(), value)})"
    DrawingAction.Cancel -> "window.tg&&tg.cancelDrawing()"
    DrawingAction.RemoveSelected -> "window.tg&&tg.removeSelectedDrawing()"
    DrawingAction.ToggleSelectedLock -> "window.tg&&tg.toggleSelectedLock()"
    DrawingAction.Deselect -> "window.tg&&tg.deselectDrawing()"
    DrawingAction.ClearFocus -> "window.tg&&(tg.cancelDrawing(),tg.deselectDrawing())"
    DrawingAction.ClearAll -> "window.tg&&tg.clearDrawings()"
    is DrawingAction.SetText -> "window.tg&&tg.setDrawingText(${jsString(id)},${jsString(text)})"
    is DrawingAction.RemoveDrawing -> "window.tg&&tg.removeDrawing(${jsString(id)})"
}

/** [value] as a JSON string literal, which is also a valid JavaScript string literal. */
internal fun jsString(value: String): String = ChartProtocol.json.encodeToString(String.serializer(), value)
