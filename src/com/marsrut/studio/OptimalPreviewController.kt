package com.marsrut.studio

import android.view.Gravity
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout

/**
 * The "Optimal" dock mode: alternatives for the whole selected route, computed by car from its
 * waypoints under the chosen strategy; the chosen one can replace the route (with undo).
 */
internal class OptimalPreviewController(private val host: DockHost) {
    /** The preview on show; [start] makes a fresh one. */
    var preview = OptPreviewState()
    private val ctx get() = host.activity
    private val task = LatestTask { !host.activity.isDestroyed }

    private fun dp(v: Float): Int = UiKit.dp(ctx, v)

    fun start(route: RouteModel) {
        val wps = RouteGeometry.deriveWaypointsFromRoute(route, maxHandles = 10)
        if (wps.size < 2) {
            host.showToast("Optimal hesablama üçün ən az 2 nöqtə lazımdır", isError = true)
            return
        }
        preview = OptPreviewState(
            routeId = route.id,
            strategy = RouteStrategy.FASTEST,
            waypoints = wps
        )
        host.dock = DockMode.OptimalPreview
        host.renderDock()
        fetchCandidates()
    }

    private fun fetchCandidates() {
        val route = host.selectedRoute() ?: return
        val wps = preview.waypoints
        val strat = preview.strategy
        val prof = TransportProfile.CAR
        val googleKey = host.state.ui.googleRoutesKey
        val engine = host.state.ui.routeEngine
        preview.loading = true
        host.renderDock()

        task.launch({
            NetworkEngines.computeOptimalCandidates(
                waypoints = wps,
                profile = prof,
                strategy = strat,
                googleKey = googleKey,
                routeEngine = engine
            )
        }, recover = { emptyList() }) { cands ->
            if (host.dock != DockMode.OptimalPreview || preview.routeId != route.id) return@launch
            preview.loading = false
            preview.candidates = cands
            preview.selectedIdx = 0
            host.renderDock()
            host.syncOverlays()
        }
    }

    fun buildDock(box: LinearLayout, palette: ThemePalette, route: RouteModel) {
        val hdr = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        hdr.addView(UiKit.makeText(ctx, "Optimal Marşrut Seçimi", TextSize.TITLE, palette.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        hdr.addView(UiKit.makeChipButton(ctx, palette, "Ləğv et", AppIcon.CLOSE, palette.cardElevated, palette.textMuted, palette.border, 10f, 10f, 6f, 12f) {
            cancel()
        })
        box.addView(hdr)

        // Strategy row
        val stratScroll = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
        val stratRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8f), 0, 0) }
        val gap = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6f) }
        for (st in RouteStrategy.values()) {
            val sel = preview.strategy == st
            stratRow.addView(UiKit.makeChipButton(
                ctx, palette, st.labelAz, null,
                if (sel) palette.accent else palette.cardElevated, if (sel) UiKit.WHITE else palette.text, if (sel) 0 else palette.border,
                10f, 11f, 6f, 12f
            ) {
                preview.strategy = st
                fetchCandidates()
            }, gap)
        }
        stratScroll.addView(stratRow)
        box.addView(stratScroll)

        // Candidate cards
        val origDist = RouteGeometry.routeDistanceMeters(route)
        if (preview.loading) {
            box.addView(UiKit.makeText(ctx, "OSRM, Valhalla və seçilmiş mühərriklərdən yollar hesablanır...", TextSize.SMALL, palette.info).apply {
                setPadding(0, dp(10f), 0, dp(8f))
            })
        } else if (preview.candidates.isEmpty()) {
            box.addView(UiKit.makeText(ctx, "Alternativ tapılmadı. İnternet bağlantısını və ya strategiyanı yoxlayın.", TextSize.SMALL, palette.danger).apply {
                setPadding(0, dp(10f), 0, dp(8f))
            })
        } else {
            val cScroll = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
            val cRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10f), 0, 0) }
            preview.candidates.forEachIndexed { idx, cand ->
                val sel = idx == preview.selectedIdx
                val diff = cand.distanceMeters - origDist
                val diffStr = if (diff <= -5) " (-${RouteFormat.formatDistance(-diff)})" else if (diff >= 5) " (+${RouteFormat.formatDistance(diff)})" else ""
                cRow.addView(UiKit.makeChipButton(
                    ctx, palette, "${cand.label} · ${RouteFormat.formatDistance(cand.distanceMeters)}$diffStr", null,
                    if (sel) palette.info else palette.cardElevated,
                    if (sel) UiKit.WHITE else palette.text,
                    if (sel) 0 else palette.border, 10f, 11f, 7f, 12f
                ) {
                    preview.selectedIdx = idx
                    host.renderDock()
                    host.syncOverlays()
                }, gap)
            }
            cScroll.addView(cRow)
            box.addView(cScroll)

            val btnApply = UiKit.makeChipButton(
                ctx, palette, "Seçilən Yolu Tətbiq Et", AppIcon.CHECK, palette.accent, UiKit.WHITE, 0, 12f, 14f, 10f, 13.5f
            ) {
                val chosen = preview.candidates.getOrNull(preview.selectedIdx) ?: return@makeChipButton
                host.undo.push(route)
                route.points = chosen.coords.mapIndexed { i, c ->
                    RoutePoint(c.latitude, c.longitude, id = RouteOps.generateId(i), name = c.name)
                }.toMutableList()
                route.waypoints = (chosen.waypoints ?: preview.waypoints).toMutableList()
                RouteOps.syncRouteEndpoints(route)
                preview = OptPreviewState()
                host.dock = DockMode.RouteCard
                host.showToast("Optimal marşrut tətbiq edildi")
                host.refreshWorkspaceAndMap()
            }
            box.addView(btnApply, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10f) })
        }
    }

    fun cancel() {
        preview = OptPreviewState()
        host.dock = DockMode.RouteCard
        host.renderDock()
        host.syncOverlays()
    }

    /** A tap on an alternative's line on the map selects it, like its chip. */
    fun selectCandidate(index: Int) {
        if (index !in preview.candidates.indices) return
        preview.selectedIdx = index
        host.renderDock()
        host.syncOverlays()
    }
}
