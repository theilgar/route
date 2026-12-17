package com.marsrut.studio

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*

/** Marşrutlar tab: live card, selection bar, search and sort, one-time tips, route cards. */
internal class RoutesTab(
    private val ctx: Context,
    private val cb: WorkspaceCallbacks,
    private val kit: WorkspaceKit,
    private val liveCard: LiveControlCard,
    private val tabHost: WorkspaceTabHost
) {
    /** Multi-select state of the route list (keys: route ids). */
    val selection = ListSelection()
    private var searchQuery = ""
    /** Last id set that was animated in; cards only stagger in when the set changes. */
    private var lastAnimatedIds: List<String>? = null
    private var cardsContainer: LinearLayout? = null
    /** Working speed the card durations were computed with. */
    private var lastCardDurationSpeed = -1.0
    val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    private fun dp(v: Float): Int = UiKit.dp(ctx, v)

    fun render(state: AppState, palette: ThemePalette, undoCounts: Map<String, Int>, simStatus: SimUiStatus) {
        kit.resetTabBody(body, tabHost.bottomInsetPx)

        val prof = WorkspaceOps.activeProfile(state)
        selection.retain(prof.routes.map { it.id }.toSet())

        val curLat = if (simStatus.active) simStatus.lat else simStatus.fixedALat
        val curLon = if (simStatus.active) simStatus.lon else simStatus.fixedALon
        val curLabel = simStatus.fixedALabel.ifBlank { "Sabit A Nöqtəsi" }
        val heroCard = liveCard.build(palette, prof, simStatus, curLat, curLon, curLabel, isKonumSection = false)
        body.addView(heroCard)

        if (selection.active) {
            val singleRoute = if (selection.keys.size == 1) prof.routes.firstOrNull { it.id == selection.keys.first() } else null
            val singleActions = if (singleRoute != null) {
                val rId = singleRoute.id
                val rActive = rId == prof.activeRouteId
                val rUndo = undoCounts[rId] ?: 0
                val rPlaying = tabHost.lastSimStatus.active && tabHost.lastSimStatus.routePlaying && tabHost.lastSimStatus.activeRouteId == rId
                listOf(
                    BatchQuickAction("Xəritə", AppIcon.GPS, palette.infoSoft, palette.info, palette.info) {
                        selection.exit()
                        cb.onOpenMapForRoute(rId)
                    },
                    BatchQuickAction("Adını Dəyiş", AppIcon.EDIT, palette.surface, palette.text, palette.border) {
                        selection.exit()
                        cb.onRenameRoute(rId)
                    },
                    BatchQuickAction("Daha çox", AppIcon.MORE, palette.accentSoft, palette.accent, palette.accent) {
                        selection.exit()
                        tabHost.rerender(state)
                        DialogViews.showRouteCardOverflowSheet(ctx, palette, singleRoute, rActive, rUndo, rPlaying) { action ->
                            when (action) {
                                RouteCardMenuAction.TOGGLE_SIM ->
                                    if (rPlaying) cb.onStopSimulation() else cb.onStartRouteSimulation(rId)
                                RouteCardMenuAction.OPEN_MAP -> cb.onOpenMapForRoute(rId)
                                RouteCardMenuAction.SET_ACTIVE -> cb.onSetActiveRoute(rId)
                                RouteCardMenuAction.OPEN_SHORTCUT -> cb.onOpenMapForShortcut(rId)
                                RouteCardMenuAction.UNDO -> cb.onUndoRouteFromCard(rId)
                                RouteCardMenuAction.RENAME -> cb.onRenameRoute(rId)
                                RouteCardMenuAction.DUPLICATE -> cb.onDuplicateRoute(rId)
                                RouteCardMenuAction.COLOR -> cb.onPickRouteColor(rId)
                                RouteCardMenuAction.DELETE -> cb.onDeleteRoute(rId)
                            }
                        }
                    }
                )
            } else emptyList()

            body.addView(
                kit.buildBatchSelectionBar(
                    palette = palette,
                    selectedCount = selection.keys.size,
                    totalCount = prof.routes.size,
                    onToggleAll = {
                        selection.toggleAll(prof.routes.map { it.id })
                        tabHost.rerender(state)
                    },
                    onDeleteSelected = { cb.onDeleteBatch(selection.keys.toList()) },
                    singleActions = singleActions,
                    multiActions = if (selection.keys.size >= 2) listOf(
                        BatchQuickAction("Birləşdir", AppIcon.BRANCH, palette.accentSoft, palette.accent, palette.accent) {
                            val orderedIds = prof.routes.filter { selection.keys.contains(it.id) }.map { it.id }
                            selection.exit()
                            cb.onMergeSelectedRoutes(orderedIds)
                        }
                    ) else emptyList()
                ),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(10f)
                }
            )
        }

        if (prof.routes.size >= 3) {
            // Search (5+ routes) and a sort chip share one row.
            val tools = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            if (prof.routes.size >= 5) {
                tools.addView(
                    kit.buildInlineSearchInput(palette, "Marşrut axtar...", searchQuery) { q ->
                        searchQuery = q
                        rebuildCards(state, palette, prof, tabHost.lastUndoCounts)
                    },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) }
                )
            } else {
                searchQuery = ""
                tools.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            }
            val sortName = ROUTE_SORTS.firstOrNull { it.first == state.ui.routeSort }?.second ?: "Əlavə sırası"
            tools.addView(UiKit.makeChipButton(ctx, palette, sortName, AppIcon.LIST_CHECK, palette.card, palette.text, palette.border, 99f, 12f, 8f, 13f) {
                UiKit.showActionSheet(ctx, palette, "Sıralama", "Marşrutlar siyahısının düzülüşü",
                    ROUTE_SORTS.map { (mode, label, sub) ->
                        UiKit.SheetAction(if (mode == state.ui.routeSort) AppIcon.CHECK else AppIcon.LIST_CHECK, label, sub,
                            if (mode == state.ui.routeSort) palette.accent else palette.textMuted) { cb.onSetRouteSort(mode) }
                    }, icon = AppIcon.LIST_CHECK)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(UiKit.HEIGHT_LG)))
            body.addView(tools, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10f)
            })
        } else {
            searchQuery = ""
        }

        body.addView(kit.buildSectionHeaderWithProfile(palette, "MARŞRUTLAR (${prof.routes.size})", prof.name))

        cardsContainer = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        body.addView(cardsContainer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        rebuildCards(state, palette, prof, undoCounts)
    }

    private fun rebuildCards(
        state: AppState,
        palette: ThemePalette,
        prof: ProfileWorkspace,
        undoCounts: Map<String, Int>
    ) {
        val host = cardsContainer ?: return
        host.removeAllViews()
        lastCardDurationSpeed = prof.settings.workingSpeed

        val q = searchQuery.trim().lowercase()
        val matched = if (q.isEmpty()) prof.routes else prof.routes.filter { it.name.lowercase().contains(q) }
        // Display order only; the stored route order is never changed.
        val collator = java.text.Collator.getInstance(java.util.Locale("az"))
        val filtered = when (state.ui.routeSort) {
            "name" -> matched.sortedWith { a, b -> collator.compare(a.name, b.name) }
            // Length computed once per route (sortedByDescending would recompute it on every comparison).
            "distance" -> matched.map { it to RouteGeometry.routeDistanceMeters(it) }.sortedByDescending { it.second }.map { it.first }
            "points" -> matched.sortedByDescending { it.points.size }
            else -> matched
        }

        if (filtered.isEmpty()) {
            host.addView(kit.buildListEmptyCard(palette, AppIcon.ROUTES, searching = q.isNotEmpty(),
                noMatch = "Axtarışa uyğun marşrut tapılmadı" to "Başqa marşrut adı yoxlayın.",
                empty = "Marşrut siyahısı boşdur" to "Yeni yol çəkin, AI ilə yaradın və ya .bak faylı açın.",
                ctaLabel = "Yeni Marşrut Yarat") { tabHost.openRouteCreateHub(palette, prof) })
            return
        }

        // One-time hints, shown above the list until dismissed.
        if (q.isEmpty() && !selection.active) {
            val tip = when {
                "swipe_delete" !in state.ui.tipsSeen -> Triple("swipe_delete", "Sürüşdürüb silin",
                    "Marşrut kartını sola çəkin. Səhvən silsəniz, \"Geri al\" ilə qaytarın.")
                "long_select" !in state.ui.tipsSeen && filtered.size >= 2 -> Triple("long_select", "Çoxlu seçim",
                    "Karta uzun basın: bir neçə marşrutu birlikdə seçib idarə edin.")
                else -> null
            }
            if (tip != null) {
                host.addView(UiKit.makeTipCard(ctx, palette, AppIcon.SPARKLES, tip.second, tip.third) { cb.onDismissTip(tip.first) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(10f)
                    })
            }
        }

        val added = ArrayList<View>()
        for (route in filtered) {
            val isActive = route.id == prof.activeRouteId
            val isSimPlayingThis = tabHost.lastSimStatus.active && tabHost.lastSimStatus.routePlaying && tabHost.lastSimStatus.activeRouteId == route.id
            val undoCount = undoCounts[route.id] ?: 0
            val distM = RouteGeometry.routeDistanceMeters(route)
            val estDurSec = distM / (prof.settings.workingSpeed / 3.6).coerceAtLeast(3.0)
            val subtitle = "${RouteFormat.formatDistance(distM)} · ~${RouteFormat.formatDuration(estDurSec)} · ${route.points.size} nöqtə"

            val card = kit.buildSelectableListCard(
                palette = palette,
                title = route.name,
                subtitle = subtitle,
                icon = AppIcon.ROUTES,
                isRunning = isSimPlayingThis,
                isSelected = isActive,
                isBatchMode = selection.active,
                isBatchChecked = selection.active && selection.keys.contains(route.id),
                extraBadgeText = if (!isSimPlayingThis && !isActive && undoCount > 0) "Geri ($undoCount)" else null,
                thumbPoints = route.points,
                tagColor = route.color,
                onToggleBatch = {
                    selection.toggle(route.id)
                    tabHost.rerender(state)
                },
                onShortTap = { cb.onSetActiveRoute(route.id) },
                onLongSelect = {
                    selection.startWith(route.id)
                    tabHost.rerender(state)
                }
            )
            // Swipe left to delete; disabled in batch mode, where taps toggle selection.
            val row: View = if (selection.active) card else UiKit.wrapSwipeToDelete(ctx, palette, card) { cb.onDeleteRoute(route.id) }
            added.add(row)
        }
        lastAnimatedIds = kit.addListCards(host, added, filtered.map { it.id }, q.isNotEmpty(), lastAnimatedIds)
    }

    /** Card subtitles show a duration at the working speed: redraw them when that speed moved. */
    fun refreshIfSpeedChanged(state: AppState, palette: ThemePalette, prof: ProfileWorkspace) {
        if (kotlin.math.abs(lastCardDurationSpeed - prof.settings.workingSpeed) >= 0.5) {
            rebuildCards(state, palette, prof, tabHost.lastUndoCounts)
        }
    }

    private companion object {
        private val ROUTE_SORTS = listOf(
            Triple("manual", "Əlavə sırası", "Marşrutların yaradıldığı və ya idxal olunduğu sıra"),
            Triple("name", "Ad (A–Z)", "Əlifba sırası ilə"),
            Triple("distance", "Məsafə", "Ən uzundan ən qısaya"),
            Triple("points", "Nöqtə sayı", "Ən çox nöqtəlidən aza")
        )
    }
}
