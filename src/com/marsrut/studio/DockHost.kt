package com.marsrut.studio

import android.app.Activity

/**
 * What a dock mode's controller needs from the map screen ([MainActivity]). Controllers change the
 * workspace or their own data, then ask for a redraw: [renderDock] for the panel, [syncOverlays] for
 * the map, or [refreshWorkspaceAndMap] after workspace data changed (it also saves).
 */
internal interface DockHost {
    val activity: Activity
    val kit: DockKit
    var dock: DockMode
    val state: AppState
    val undo: UndoHistory
    fun selectedRoute(): RouteModel?
    fun renderDock()
    fun syncOverlays()
    fun refreshWorkspaceAndMap()
    fun showToast(msg: String, isError: Boolean = false)
}
