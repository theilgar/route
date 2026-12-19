package com.marsrut.studio

import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar

/**
 * The route editor dock mode and its three tabs: Yol Çək (waypoints, routed between), Nöqtələr (raw
 * points) and Qısalt (replace a span with a drawn or suggested shorter one). Owns the editing state;
 * MainActivity forwards map taps and drags to it while the dock is [DockMode.Editor].
 */
internal class RouteEditorController(private val host: DockHost) {
    private var routeTransport = TransportProfile.CAR
    /** Yol Çək: the stops the route is routed through, A first and B last. */
    var routeWaypoints = mutableListOf<RouteWaypoint>()
        private set
    /** Nöqtələr: the point selected on the map, or -1. */
    var selectedVertexIdx = -1
        private set
    var shortcut = ShortcutState()
        private set
    private var lastLiveDragMs = 0L
    private val rebuildTask = LatestTask { !host.activity.isDestroyed }
    /** Shared by the Qısalt "draw" preview and its "alternative" search: either one replaces the other. */
    private val shortcutTask = LatestTask { !host.activity.isDestroyed }

    private val ctx get() = host.activity
    private val palette: ThemePalette get() = host.palette
    private val editorMode: EditMode? get() = (host.dock as? DockMode.Editor)?.mode
    private fun dp(v: Float): Int = UiKit.dp(ctx, v)

    /** A stop from a search result, added at the end (Yol Çək). */
    fun addStop(route: RouteModel, stop: RouteWaypoint) {
        host.undo.push(route)
        routeWaypoints.add(stop)
        rebuildRouteFromWaypoints(route)
    }

    /** While drawing a shortcut, takes back the last via point change; false when there is none to take back. */
    fun undoViaPoint(routeId: String): Boolean {
        if (editorMode != EditMode.SHORTCUT || shortcut.sub != ShortcutSubMode.DRAW || shortcut.viaUndoStack.isEmpty()) return false
        val prevVias = shortcut.viaUndoStack.removeAt(shortcut.viaUndoStack.lastIndex)
        shortcut.viaPoints = prevVias.toMutableList()
        val route = WorkspaceOps.findRoute(WorkspaceOps.activeProfile(host.state), routeId)
        if (route != null) recomputeShortcutDrawPreview(route)
        host.showToast("Ara nöqtə geri alındı")
        return true
    }

    /** After undo put [prev] back in place of the route: re-derive what the open tab shows from it. */
    fun onRouteRestored(prev: RouteModel) {
        // A rebuild or shortcut request still in flight was computed on the route before the undo:
        // its result would bring the undone edit back, or offer candidates for the old geometry.
        rebuildTask.cancel()
        shortcutTask.cancel()
        shortcut.loading = false
        if (editorMode == EditMode.ROUTE) {
            routeWaypoints = RouteGeometry.deriveWaypointsFromRoute(prev, 12).toMutableList()
        } else if (editorMode == EditMode.SHORTCUT) {
            shortcut.startIdx = shortcut.startIdx.coerceIn(0, (prev.points.lastIndex - 1).coerceAtLeast(0))
            shortcut.endIdx = shortcut.endIdx.coerceIn((shortcut.startIdx + 1).coerceAtMost(prev.points.lastIndex.coerceAtLeast(1)), prev.points.lastIndex.coerceAtLeast(1))
            shortcut.candidates = emptyList()
            shortcut.computedSpanKey = ""
        }
        selectedVertexIdx = -1
    }

    /** Selects shortcut alternative [index] when the Qısalt Alt tab is open; false in any other tab or mode. */
    fun selectAlternative(index: Int): Boolean {
        if (editorMode != EditMode.SHORTCUT || shortcut.sub != ShortcutSubMode.ALT) return false
        if (index in shortcut.candidates.indices) {
            shortcut.selectedIdx = index
            host.renderDock()
            host.syncOverlays()
        }
        return true
    }

    // ---- Focused 3-Mode Editor (Yol Çək | Nöqtələr | Qısalt / Alt)

    fun enter(mode: EditMode) {
        val route = host.selectedRoute() ?: return
        host.dock = DockMode.Editor(mode)
        selectedVertexIdx = -1

        if (mode == EditMode.ROUTE) {
            routeWaypoints = RouteGeometry.deriveWaypointsFromRoute(route, maxHandles = 12).toMutableList()
        } else if (mode == EditMode.SHORTCUT) {
            initShortcutStateForRoute(route, preserveSub = false)
        }
        host.renderDock()
        host.syncOverlays()
    }

    fun exit() {
        host.dock = DockMode.RouteCard
        selectedVertexIdx = -1
        shortcut = ShortcutState()
        host.renderDock()
        host.syncOverlays()
        host.renderWorkspace()
    }

    private fun initShortcutStateForRoute(route: RouteModel, preserveSub: Boolean) {
        val pts = route.points
        if (pts.size < 2) {
            host.showToast("Qısaltmaq üçün ən az 2 nöqtə lazımdır", isError = true)
            host.dock = DockMode.Editor(EditMode.ROUTE)
            return
        }
        val prevSub = if (preserveSub) shortcut.sub else ShortcutSubMode.PICK
        val sIdx = 0
        val eIdx = (pts.lastIndex).coerceAtLeast(1)
        shortcut = ShortcutState(
            routeId = route.id,
            sub = prevSub,
            activeHandle = 1,
            startIdx = sIdx,
            endIdx = eIdx,
            profile = TransportProfile.CAR,
            strategy = RouteStrategy.SHORTEST
        )
    }

    fun buildDock(box: LinearLayout, palette: ThemePalette, route: RouteModel, editMode: EditMode) {
        val undoCnt = host.undo.count(route.id)
        val canStepUndo = undoCnt > 0 || (editMode == EditMode.SHORTCUT && shortcut.sub == ShortcutSubMode.DRAW && shortcut.viaUndoStack.isNotEmpty())

        // Header: title + Undo + Done
        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(UiKit.makeText(ctx, "Redaktor", TextSize.TITLE, palette.text, bold = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        topRow.addView(host.kit.chip(if (undoCnt > 0) "Geri al ($undoCnt)" else "Geri al", AppIcon.UNDO, DockBtn.SECONDARY, enabled = canStepUndo) {
            if (canStepUndo) host.performStepUndo(route.id) else host.showToast("Geri alınacaq addım yoxdur")
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6f) })
        topRow.addView(host.kit.chip("Bitti", AppIcon.CHECK, DockBtn.PRIMARY) { exit() })
        box.addView(topRow)

        val modes = listOf(EditMode.ROUTE, EditMode.VERTEX, EditMode.SHORTCUT)
        box.addView(UiKit.makeSegmentedControl(
            ctx, palette,
            listOf(AppIcon.ROUTES to "Yol Çək", AppIcon.POINTS to "Nöqtələr", AppIcon.BRANCH to "Qısalt"),
            modes.indexOf(editMode).coerceAtLeast(0)
        ) { i ->
            enter(modes[i])
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(UiKit.HEIGHT_LG)).apply {
            topMargin = dp(10f)
        })

        box.addView(UiKit.makeDivider(ctx, palette, 8f))

        when (editMode) {
            EditMode.ROUTE -> buildRouteDrawEditor(box, palette, route)
            EditMode.VERTEX -> buildVertexEditor(box, palette, route)
            EditMode.SHORTCUT -> buildShortcutEditor(box, palette, route)
        }
    }

    private fun buildRouteDrawEditor(box: LinearLayout, palette: ThemePalette, route: RouteModel) {
        host.kit.addChipStrip(box, 0f, host.kit.transportChips(routeTransport) { p ->
            routeTransport = p
            if (routeWaypoints.size >= 2) rebuildRouteFromWaypoints(route) else host.renderDock()
        })
        box.addView(UiKit.makeText(ctx, "Xəritəyə toxunaraq dayancaq artırın, markerləri və «+» tutacaqları sürüşdürün · ${routeWaypoints.size} dayancaq", TextSize.CAPTION, palette.textMuted).apply {
            setPadding(0, dp(7f), 0, 0)
        })
        // Trash, not the undo arrow: "Geri al" in the header is the host.undo.
        host.kit.addButtonRow(box, 8f,
            host.kit.button("Son dayancağı sil", AppIcon.TRASH, DockBtn.DANGER, enabled = routeWaypoints.isNotEmpty()) {
                if (routeWaypoints.isNotEmpty()) {
                    host.undo.push(route)
                    routeWaypoints.removeAt(routeWaypoints.lastIndex)
                    rebuildRouteFromWaypoints(route)
                } else host.showToast("Silinəcək dayancaq yoxdur")
            } to 1f,
            host.kit.button("Yolu yenilə", AppIcon.ROUTES, DockBtn.SECONDARY, enabled = routeWaypoints.size >= 2) {
                if (routeWaypoints.size >= 2) rebuildRouteFromWaypoints(route)
                else host.showToast("Ən az 2 dayancaq qoyun", isError = true)
            } to 1f)
    }

    private fun buildVertexEditor(box: LinearLayout, palette: ThemePalette, route: RouteModel) {
        val total = route.points.size
        box.addView(UiKit.makeText(ctx, TextSize.SMALL, palette.textMuted).apply {
            text = if (selectedVertexIdx in 0 until total) {
                "Seçilmiş nöqtə #${selectedVertexIdx + 1} / $total (${RouteFormat.routeDistanceText(route)})"
            } else {
                "Qırmızı nöqtəyə toxunun və ya sürüşdürün. Yaxınlaşdırıb (zoom) '+' ilə ara nöqtə artırın."
            }
            setPadding(0, 0, 0, dp(8f))
        })

        if (selectedVertexIdx in 0 until total) {
            host.kit.addButtonRow(box, 0f,
                host.kit.button("Redaktə et", AppIcon.EDIT, DockBtn.PRIMARY) { openSelectedVertexModal(route, selectedVertexIdx) } to 1f,
                host.kit.button("Sil", AppIcon.TRASH, DockBtn.DANGER) { deleteVertexAt(route, selectedVertexIdx) } to 1f,
                host.kit.button("Kəs", AppIcon.SCISSORS, DockBtn.WARNING) { truncateRouteAfter(route, selectedVertexIdx) } to 1f)
        }
    }

    private fun buildShortcutEditor(box: LinearLayout, palette: ThemePalette, route: RouteModel) {
        // Sub-tabs: 1-2 Seç | Əl ilə çək | Alternativlər
        val subs = listOf(
            ShortcutSubMode.PICK to "1–2 Seç",
            ShortcutSubMode.DRAW to "Əl ilə çək",
            ShortcutSubMode.ALT to "Alternativlər"
        )
        box.addView(UiKit.makeSegmentedControl(
            ctx, palette, subs.map { null to it.second },
            subs.indexOfFirst { it.first == shortcut.sub }.coerceAtLeast(0), compact = true
        ) { idx ->
            val sub = subs[idx].first
            shortcut.sub = sub
            if (sub == ShortcutSubMode.ALT) {
                val key = "${shortcut.startIdx}:${shortcut.endIdx}:${shortcut.profile.id}:${shortcut.strategy.id}"
                if (shortcut.computedSpanKey != key || shortcut.candidates.isEmpty()) {
                    fetchShortcutAltCandidates(route)
                    return@makeSegmentedControl
                }
            }
            host.renderDock()
            host.syncOverlays()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(UiKit.HEIGHT_MD)))

        val maxIdx = route.points.lastIndex.coerceAtLeast(1)
        when (shortcut.sub) {
            ShortcutSubMode.PICK -> {
                // One row per handle: tappable "N · #idx" pill + slider. 1 = start (accent), 2 = end (red).
                fun handleRow(handle: Int, color: Int, soft: Int, idx: Int, clamp: (Int) -> Int, set: (Int) -> Unit, topPadDp: Float) {
                    val active = shortcut.activeHandle == handle
                    val row = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(topPadDp), 0, 0)
                    }
                    row.addView(UiKit.makeChipButton(
                        ctx, palette, "$handle · #${idx + 1}", null,
                        if (active) color else soft,
                        if (active) UiKit.WHITE else color,
                        0, 99f, 10f, 4f, 11.5f
                    ) { shortcut.activeHandle = handle; host.renderDock(); host.syncOverlays() })
                    val sb = SeekBar(ctx).apply {
                        max = maxIdx
                        progress = clamp(idx)
                        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                                if (fromUser) {
                                    set(clamp(p))
                                    host.syncOverlays()
                                }
                            }
                            override fun onStartTrackingTouch(s: SeekBar?) { shortcut.activeHandle = handle }
                            override fun onStopTrackingTouch(s: SeekBar?) { host.renderDock() }
                        })
                    }
                    UiKit.styleSeekBar(sb, palette, color)
                    row.addView(sb, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    box.addView(row)
                }
                handleRow(1, palette.accent, palette.accentSoft, shortcut.startIdx,
                    { it.coerceIn(0, (shortcut.endIdx - 1).coerceAtLeast(0)) }, { shortcut.startIdx = it }, 6f)
                handleRow(2, palette.danger, palette.dangerSoft, shortcut.endIdx,
                    { it.coerceIn((shortcut.startIdx + 1).coerceAtMost(maxIdx), maxIdx) }, { shortcut.endIdx = it }, 0f)

                val spanDist = RouteGeometry.coordsDistanceMeters(
                    route.points.subList(shortcut.startIdx, shortcut.endIdx + 1).map { RouteWaypoint(it.latitude, it.longitude) }
                )
                box.addView(UiKit.makeText(ctx, "Aralıq: ${RouteFormat.formatDistance(spanDist)} · indi yuxarıda «Əl ilə çək» və ya «Alternativlər»-i seçin", TextSize.CAPTION, palette.textMuted).apply {
                    setPadding(0, dp(4f), 0, 0)
                })
            }

            ShortcutSubMode.DRAW -> {
                host.kit.addChipStrip(box, 8f, host.kit.transportChips(shortcut.profile) { p ->
                    shortcut.profile = p
                    recomputeShortcutDrawPreview(route)
                })

                box.addView(UiKit.makeText(ctx, if (shortcut.loading) "Yeni parça hesablanır..." else "Xəritəyə toxunaraq 1 → 2 arasına ara nöqtələr (${shortcut.viaPoints.size}) qoyun", TextSize.CAPTION, if (shortcut.loading) palette.info else palette.textMuted).apply {
                    setPadding(0, dp(7f), 0, dp(7f))
                })

                host.kit.addButtonRow(box, 0f,
                    host.kit.button("Təmizlə", AppIcon.TRASH, DockBtn.SECONDARY, enabled = shortcut.viaPoints.isNotEmpty()) {
                        if (shortcut.viaPoints.isNotEmpty()) {
                            shortcut.viaUndoStack.add(shortcut.viaPoints.map { it.copy() })
                            shortcut.viaPoints.clear()
                            recomputeShortcutDrawPreview(route)
                        }
                    } to 1f,
                    host.kit.button("Ləğv et", AppIcon.CLOSE, DockBtn.DANGER) {
                        shortcut.viaPoints.clear()
                        shortcut.viaUndoStack.clear()
                        shortcut.candidates = emptyList()
                        shortcut.sub = ShortcutSubMode.PICK
                        host.renderDock()
                        host.syncOverlays()
                    } to 1f,
                    host.kit.button(if (shortcut.loading) "Gözləyin..." else "Tətbiq et", AppIcon.CHECK, DockBtn.PRIMARY, enabled = !shortcut.loading) {
                        if (!shortcut.loading) applyShortcutChanges(route)
                    } to 1.3f)
            }

            ShortcutSubMode.ALT -> {
                val origSpanM = RouteGeometry.coordsDistanceMeters(
                    route.points.subList(shortcut.startIdx, shortcut.endIdx + 1).map { RouteWaypoint(it.latitude, it.longitude) }
                )
                host.kit.addChipStrip(box, 8f, listOf(RouteStrategy.SHORTEST, RouteStrategy.FASTEST, RouteStrategy.NO_HIGHWAYS).map { st ->
                    UiKit.makeFilterChip(ctx, palette, st.labelAz, null, shortcut.strategy == st) {
                        shortcut.strategy = st
                        fetchShortcutAltCandidates(route)
                    }
                })

                if (shortcut.loading) {
                    box.addView(UiKit.makeText(ctx, "Alternativ qısa yollar axtarılır...", TextSize.CAPTION, palette.info).apply {
                        setPadding(0, dp(8f), 0, dp(8f))
                    })
                } else if (shortcut.candidates.isEmpty()) {
                    box.addView(UiKit.makeText(ctx, "Alternativ yol tapılmadı.", TextSize.CAPTION, palette.danger).apply {
                        setPadding(0, dp(8f), 0, dp(8f))
                    })
                } else {
                    host.kit.addChipStrip(box, 8f, shortcut.candidates.mapIndexed { idx, cand ->
                        val diff = cand.distanceMeters - origSpanM
                        val diffTxt = if (diff <= -5) " (-${RouteFormat.formatDistance(-diff)})" else if (diff >= 5) " (+${RouteFormat.formatDistance(diff)})" else ""
                        UiKit.makeFilterChip(ctx, palette, "${cand.label} · ${RouteFormat.formatDistance(cand.distanceMeters)}$diffTxt", null, idx == shortcut.selectedIdx) {
                            shortcut.selectedIdx = idx
                            host.renderDock()
                            host.syncOverlays()
                        }
                    })
                }

                host.kit.addButtonRow(box, 8f,
                    host.kit.button("Ləğv et", AppIcon.CLOSE, DockBtn.DANGER) {
                        shortcut.sub = ShortcutSubMode.PICK
                        shortcut.candidates = emptyList()
                        host.renderDock()
                        host.syncOverlays()
                    } to 1f,
                    host.kit.button("Tətbiq et", AppIcon.CHECK, DockBtn.PRIMARY, enabled = shortcut.candidates.isNotEmpty()) {
                        if (shortcut.candidates.isNotEmpty()) applyShortcutChanges(route)
                        else host.showToast("Əvvəlcə alternativ seçin", isError = true)
                    } to 1.4f)
            }
        }
    }

    // ---- Async Routing Logic for Yol Çək & Qısalt / Alt

    private fun rebuildRouteFromWaypoints(route: RouteModel) {
        // A shorter list is applied right away; a request still in flight must not overwrite it.
        if (routeWaypoints.size <= 1) rebuildTask.cancel()
        if (routeWaypoints.isEmpty()) {
            route.points.clear()
            route.waypoints = mutableListOf()
            RouteOps.syncRouteEndpoints(route)
            host.refreshWorkspaceAndMap()
            return
        }
        if (routeWaypoints.size == 1) {
            val wp = routeWaypoints[0]
            route.points = mutableListOf(RoutePoint(wp.latitude, wp.longitude, id = RouteOps.generateId(0), name = wp.name))
            route.waypoints = routeWaypoints.toMutableList()
            RouteOps.syncRouteEndpoints(route)
            host.refreshWorkspaceAndMap()
            return
        }

        val snapshotWps = routeWaypoints.map { it.copy() }
        val profile = routeTransport
        val googleKey = host.state.ui.googleRoutesKey
        val engine = host.state.ui.routeEngine
        host.showToast("Yol hesablanır...")

        // recover: straight segments, the same fallback computeQuickRoute uses when no router answers.
        rebuildTask.launch({ NetworkEngines.computeQuickRoute(snapshotWps, profile, googleKey, engine) }, recover = { snapshotWps }) { coords ->
            route.points = coords.mapIndexed { idx, c ->
                RoutePoint(c.latitude, c.longitude, id = RouteOps.generateId(idx), name = c.name)
            }.toMutableList()
            route.waypoints = snapshotWps.toMutableList()
            RouteOps.syncRouteEndpoints(route)
            host.refreshWorkspaceAndMap()
        }
    }

    private fun recomputeShortcutDrawPreview(route: RouteModel) {
        val p1 = route.points.getOrNull(shortcut.startIdx) ?: return
        val p2 = route.points.getOrNull(shortcut.endIdx) ?: return
        val pts = mutableListOf(RouteWaypoint(p1.latitude, p1.longitude))
        pts.addAll(shortcut.viaPoints)
        pts.add(RouteWaypoint(p2.latitude, p2.longitude))

        val profile = shortcut.profile
        val googleKey = host.state.ui.googleRoutesKey
        val engine = host.state.ui.routeEngine
        shortcut.loading = true
        host.renderDock()
        host.syncOverlays()

        shortcutTask.launch({ NetworkEngines.computeQuickRoute(pts, profile, googleKey, engine) }, recover = { pts }) { coords ->
            if (shortcut.routeId != route.id) return@launch
            shortcut.loading = false
            val dist = RouteGeometry.coordsDistanceMeters(coords)
            shortcut.candidates = listOf(
                RouteCandidate("Əl ilə çəkilmiş", profile.labelAz, dist, dist / 10.0, coords)
            )
            shortcut.selectedIdx = 0
            host.renderDock()
            host.syncOverlays()
        }
    }

    private fun fetchShortcutAltCandidates(route: RouteModel) {
        val p1 = route.points.getOrNull(shortcut.startIdx) ?: return
        val p2 = route.points.getOrNull(shortcut.endIdx) ?: return
        val wps = listOf(RouteWaypoint(p1.latitude, p1.longitude), RouteWaypoint(p2.latitude, p2.longitude))
        val spanKey = "${shortcut.startIdx}:${shortcut.endIdx}:${shortcut.profile.id}:${shortcut.strategy.id}"
        // Read on the main thread: the user can switch profile or strategy while the request runs.
        val profile = shortcut.profile
        val strategy = shortcut.strategy
        val googleKey = host.state.ui.googleRoutesKey
        val engine = host.state.ui.routeEngine
        shortcut.loading = true
        shortcut.candidates = emptyList()
        host.renderDock()
        host.syncOverlays()

        shortcutTask.launch({
            NetworkEngines.computeOptimalCandidates(
                waypoints = wps,
                profile = profile,
                strategy = strategy,
                googleKey = googleKey,
                routeEngine = engine
            )
        }, recover = { emptyList() }) { cands ->
            if (shortcut.routeId != route.id) return@launch
            shortcut.loading = false
            shortcut.computedSpanKey = spanKey
            shortcut.candidates = cands
            shortcut.selectedIdx = 0
            host.renderDock()
            host.syncOverlays()
        }
    }

    private fun applyShortcutChanges(route: RouteModel) {
        val chosenCoords = when (shortcut.sub) {
            ShortcutSubMode.DRAW -> {
                val cand = shortcut.candidates.getOrNull(shortcut.selectedIdx)
                if (cand != null && cand.coords.size >= 2) {
                    cand.coords
                } else {
                    val p1 = route.points.getOrNull(shortcut.startIdx) ?: return
                    val p2 = route.points.getOrNull(shortcut.endIdx) ?: return
                    val raw = mutableListOf(RouteWaypoint(p1.latitude, p1.longitude))
                    raw.addAll(shortcut.viaPoints)
                    raw.add(RouteWaypoint(p2.latitude, p2.longitude))
                    raw
                }
            }
            ShortcutSubMode.ALT -> shortcut.candidates.getOrNull(shortcut.selectedIdx)?.coords ?: return
            ShortcutSubMode.PICK -> return
        }

        if (chosenCoords.size < 2) {
            host.showToast("Yeni yol parçası yaratmaq üçün ara nöqtə qoyun", isError = true)
            return
        }

        host.undo.push(route)
        val stitched = RouteGeometry.spliceRouteSpan(route, shortcut.startIdx, shortcut.endIdx, chosenCoords)
        route.points = stitched.toMutableList()
        route.waypoints = RouteGeometry.deriveWaypointsFromRoute(route, 12).toMutableList()
        RouteOps.syncRouteEndpoints(route)

        // Reset shortcut handles cleanly for further chained edits!
        shortcut.viaPoints.clear()
        shortcut.viaUndoStack.clear()
        shortcut.candidates = emptyList()
        shortcut.computedSpanKey = ""
        shortcut.startIdx = 0
        shortcut.endIdx = route.points.lastIndex.coerceAtLeast(1)
        shortcut.sub = ShortcutSubMode.PICK

        host.showToast("Yeni yol hissəsi tətbiq edildi")
        host.refreshWorkspaceAndMap()
    }

    // ---- Vertex Helpers

    private fun openSelectedVertexModal(route: RouteModel, idx: Int) {
        val pt = route.points.getOrNull(idx) ?: return
        DialogViews.showVertexInspectorDialog(
            ctx, palette, idx, route.points.size, pt,
            onSave = { nLat, nLon, nStick, nName ->
                host.undo.push(route)
                pt.latitude = nLat
                pt.longitude = nLon
                pt.stickTime = nStick
                pt.name = nName
                RouteOps.syncRouteEndpoints(route)
                host.refreshWorkspaceAndMap()
            },
            onDelete = { deleteVertexAt(route, idx) },
            onTruncateAfter = { truncateRouteAfter(route, idx) }
        )
    }

    private fun deleteVertexAt(route: RouteModel, idx: Int) {
        if (route.points.size <= 2) {
            host.showToast("Marşrutda ən az 2 nöqtə qalmalıdır", isError = true)
            return
        }
        host.undo.push(route)
        route.points.removeAt(idx)
        selectedVertexIdx = -1
        RouteOps.syncRouteEndpoints(route)
        host.refreshWorkspaceAndMap()
        host.showUndoToast("Nöqtə #${idx + 1} silindi", route.id)
    }

    private fun truncateRouteAfter(route: RouteModel, idx: Int) {
        if (idx < 1 || idx >= route.points.lastIndex) return
        val removed = route.points.lastIndex - idx
        host.undo.push(route)
        route.points = route.points.subList(0, idx + 1).toMutableList()
        selectedVertexIdx = idx
        RouteOps.syncRouteEndpoints(route)
        host.refreshWorkspaceAndMap()
        host.showUndoToast("$removed nöqtə kəsildi", route.id)
    }

    // ---- Map gestures (MainActivity forwards them while the editor is showing)

    fun onMapTap(route: RouteModel, editMode: EditMode, lat: Double, lon: Double) {
        when (editMode) {
            EditMode.ROUTE -> {
                host.undo.push(route)
                if (routeWaypoints.isEmpty() && route.points.isNotEmpty()) {
                    routeWaypoints = RouteGeometry.deriveWaypointsFromRoute(route, 12).toMutableList()
                }
                routeWaypoints.add(RouteWaypoint(lat, lon))
                rebuildRouteFromWaypoints(route)
            }
            EditMode.VERTEX -> {
                selectedVertexIdx = -1
                host.renderDock()
                host.syncOverlays()
            }
            EditMode.SHORTCUT -> {
                when (shortcut.sub) {
                    ShortcutSubMode.PICK -> {
                        if (shortcut.activeHandle == 1) {
                            val idx = RouteGeometry.nearestIndexInRange(route.points, lat, lon, 0, (shortcut.endIdx - 1).coerceAtLeast(0))
                            shortcut.startIdx = idx
                        } else {
                            val idx = RouteGeometry.nearestIndexInRange(route.points, lat, lon, (shortcut.startIdx + 1).coerceAtMost(route.points.lastIndex), route.points.lastIndex)
                            shortcut.endIdx = idx
                        }
                        host.renderDock()
                        host.syncOverlays()
                    }
                    ShortcutSubMode.DRAW -> {
                        shortcut.viaUndoStack.add(shortcut.viaPoints.map { it.copy() })
                        shortcut.viaPoints.add(RouteWaypoint(lat, lon))
                        recomputeShortcutDrawPreview(route)
                    }
                    ShortcutSubMode.ALT -> Unit
                }
            }
        }
    }

    fun onMarkerTap(route: RouteModel, marker: MapMarker) {
        when (marker.kind) {
            MapMarkerKind.START_A, MapMarkerKind.END_B -> {
                if (editorMode == EditMode.VERTEX && route.points.isNotEmpty()) {
                    selectedVertexIdx = if (marker.kind == MapMarkerKind.START_A) 0 else route.points.lastIndex
                    host.renderDock()
                    host.syncOverlays()
                } else if (editorMode == EditMode.ROUTE && marker.kind == MapMarkerKind.END_B) {
                    if (routeWaypoints.size > 2) {
                        UiKit.showConfirmDialog(ctx, palette, "B nöqtəsini sil?", "Son dayancaq (B) marşrutdan silinsin?", "Sil", true) {
                            host.undo.push(route)
                            routeWaypoints.removeAt(routeWaypoints.lastIndex)
                            rebuildRouteFromWaypoints(route)
                        }
                    } else if (route.points.size > 2) {
                        deleteVertexAt(route, route.points.lastIndex)
                    } else {
                        host.showToast("Marşrutda ən az 2 nöqtə qalmalıdır", isError = true)
                    }
                }
            }
            MapMarkerKind.WAYPOINT -> {
                if (editorMode == EditMode.ROUTE && marker.index in 1 until routeWaypoints.lastIndex) {
                    UiKit.showConfirmDialog(ctx, palette, "Dayancağı sil?", "Dayancaq #${marker.index} silinsin?", "Sil", true) {
                        host.undo.push(route)
                        routeWaypoints.removeAt(marker.index)
                        rebuildRouteFromWaypoints(route)
                    }
                }
            }
            MapMarkerKind.VERTEX -> {
                if (editorMode == EditMode.VERTEX && marker.index in 0 until route.points.size) {
                    selectedVertexIdx = marker.index
                    host.renderDock()
                    host.syncOverlays()
                }
            }
            MapMarkerKind.MIDPOINT_ADD -> {
                if (editorMode == EditMode.VERTEX && marker.index in 0 until route.points.lastIndex) {
                    host.undo.push(route)
                    val newPt = RoutePoint(marker.latitude, marker.longitude, id = RouteOps.generateId())
                    route.points.add(marker.index + 1, newPt)
                    selectedVertexIdx = marker.index + 1
                    host.refreshWorkspaceAndMap()
                }
            }
            MapMarkerKind.SHORTCUT_1 -> {
                shortcut.activeHandle = 1
                host.renderDock()
                host.syncOverlays()
            }
            MapMarkerKind.SHORTCUT_2 -> {
                shortcut.activeHandle = 2
                host.renderDock()
                host.syncOverlays()
            }
            MapMarkerKind.SHORTCUT_VIA -> {
                if (editorMode == EditMode.SHORTCUT && shortcut.sub == ShortcutSubMode.DRAW && marker.index in shortcut.viaPoints.indices) {
                    shortcut.viaUndoStack.add(shortcut.viaPoints.map { it.copy() })
                    shortcut.viaPoints.removeAt(marker.index)
                    recomputeShortcutDrawPreview(route)
                }
            }
            else -> Unit
        }
    }

    fun onMarkerDragMove(route: RouteModel, marker: MapMarker, lat: Double, lon: Double) {
        val now = System.currentTimeMillis()
        when (marker.kind) {
            MapMarkerKind.SHORTCUT_1 -> {
                val maxEnd = (shortcut.endIdx - 1).coerceAtLeast(0)
                val newIdx = RouteGeometry.nearestIndexInRange(route.points, lat, lon, 0, maxEnd)
                if (newIdx != shortcut.startIdx && now - lastLiveDragMs >= 32L) {
                    lastLiveDragMs = now
                    shortcut.activeHandle = 1
                    shortcut.startIdx = newIdx
                    host.syncOverlays()
                }
            }
            MapMarkerKind.SHORTCUT_2 -> {
                val minStart = (shortcut.startIdx + 1).coerceAtMost(route.points.lastIndex)
                val newIdx = RouteGeometry.nearestIndexInRange(route.points, lat, lon, minStart, route.points.lastIndex)
                if (newIdx != shortcut.endIdx && now - lastLiveDragMs >= 32L) {
                    lastLiveDragMs = now
                    shortcut.activeHandle = 2
                    shortcut.endIdx = newIdx
                    host.syncOverlays()
                }
            }
            MapMarkerKind.VERTEX, MapMarkerKind.START_A, MapMarkerKind.END_B -> {
                if (editorMode == EditMode.VERTEX && marker.index in route.points.indices) {
                    route.points[marker.index].latitude = lat
                    route.points[marker.index].longitude = lon
                    host.syncOverlays()
                }
            }
            else -> Unit
        }
    }

    fun onMarkerDragEnd(route: RouteModel, marker: MapMarker, lat: Double, lon: Double) {
        when (marker.kind) {
            MapMarkerKind.START_A -> {
                host.undo.push(route)
                if (editorMode == EditMode.ROUTE && routeWaypoints.isNotEmpty()) {
                    routeWaypoints[0].latitude = lat
                    routeWaypoints[0].longitude = lon
                    rebuildRouteFromWaypoints(route)
                } else if (route.points.isNotEmpty()) {
                    route.points[0].latitude = lat
                    route.points[0].longitude = lon
                    RouteOps.syncRouteEndpoints(route)
                    host.refreshWorkspaceAndMap()
                }
            }
            MapMarkerKind.END_B -> {
                host.undo.push(route)
                if (editorMode == EditMode.ROUTE && routeWaypoints.isNotEmpty()) {
                    routeWaypoints[routeWaypoints.lastIndex].latitude = lat
                    routeWaypoints[routeWaypoints.lastIndex].longitude = lon
                    rebuildRouteFromWaypoints(route)
                } else if (route.points.size >= 2) {
                    route.points[route.points.lastIndex].latitude = lat
                    route.points[route.points.lastIndex].longitude = lon
                    RouteOps.syncRouteEndpoints(route)
                    host.refreshWorkspaceAndMap()
                }
            }
            MapMarkerKind.WAYPOINT -> {
                if (marker.index in routeWaypoints.indices) {
                    host.undo.push(route)
                    routeWaypoints[marker.index].latitude = lat
                    routeWaypoints[marker.index].longitude = lon
                    rebuildRouteFromWaypoints(route)
                }
            }
            MapMarkerKind.RESHAPE_PLUS -> {
                if (marker.index in route.points.indices && routeWaypoints.size >= 2) {
                    host.undo.push(route)
                    // Insert new shaping waypoint in chronological order along waypoints
                    val newWp = RouteWaypoint(lat, lon)
                    var bestInsert = routeWaypoints.lastIndex
                    var bestScore = Double.MAX_VALUE
                    for (i in 0 until routeWaypoints.lastIndex) {
                        val a = routeWaypoints[i]
                        val b = routeWaypoints[i + 1]
                        val d = RouteGeometry.haversineMeters(a.latitude, a.longitude, lat, lon) +
                            RouteGeometry.haversineMeters(lat, lon, b.latitude, b.longitude) -
                            RouteGeometry.haversineMeters(a.latitude, a.longitude, b.latitude, b.longitude)
                        if (d < bestScore) {
                            bestScore = d
                            bestInsert = i + 1
                        }
                    }
                    routeWaypoints.add(bestInsert, newWp)
                    rebuildRouteFromWaypoints(route)
                }
            }
            MapMarkerKind.VERTEX -> {
                if (marker.index in route.points.indices) {
                    host.undo.push(route)
                    route.points[marker.index].latitude = lat
                    route.points[marker.index].longitude = lon
                    RouteOps.syncRouteEndpoints(route)
                    host.refreshWorkspaceAndMap()
                }
            }
            MapMarkerKind.SHORTCUT_1 -> {
                shortcut.startIdx = RouteGeometry.nearestIndexInRange(route.points, lat, lon, 0, (shortcut.endIdx - 1).coerceAtLeast(0))
                host.renderDock()
                host.syncOverlays()
            }
            MapMarkerKind.SHORTCUT_2 -> {
                shortcut.endIdx = RouteGeometry.nearestIndexInRange(route.points, lat, lon, (shortcut.startIdx + 1).coerceAtMost(route.points.lastIndex), route.points.lastIndex)
                host.renderDock()
                host.syncOverlays()
            }
            MapMarkerKind.SHORTCUT_VIA -> {
                if (marker.index in shortcut.viaPoints.indices) {
                    shortcut.viaUndoStack.add(shortcut.viaPoints.map { it.copy() })
                    shortcut.viaPoints[marker.index].latitude = lat
                    shortcut.viaPoints[marker.index].longitude = lon
                    recomputeShortcutDrawPreview(route)
                }
            }
            else -> Unit
        }
    }
}
