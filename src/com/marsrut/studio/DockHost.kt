package com.marsrut.studio

import android.app.Activity

/**
 * What a dock mode's controller needs from the map screen ([MainActivity]). Controllers change the
 * workspace or their own data, then ask for a redraw: [renderDock] for the panel, [syncOverlays] for
 * the map, or [refreshWorkspaceAndMap] after workspace data changed (it also saves).
 */
internal interface DockHost {
    val activity: Activity
    val palette: ThemePalette
    val kit: DockKit
    var dock: DockMode
    val state: AppState
    val undo: UndoHistory
    fun selectedRoute(): RouteModel?
    fun renderDock()
    fun syncOverlays()
    fun refreshWorkspaceAndMap()
    /** Redraws the workspace list behind the map (undo counts changed). */
    fun renderWorkspace()
    fun showToast(msg: String, isError: Boolean = false)
    /** Toast with a "Geri al" action that runs [performStepUndo] for [routeId]. */
    fun showUndoToast(msg: String, routeId: String)
    /** One step back on [routeId]: the last shortcut via point while drawing, else the last route snapshot. */
    fun performStepUndo(routeId: String)
}
