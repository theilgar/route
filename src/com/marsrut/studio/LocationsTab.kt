package com.marsrut.studio

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*

/** Konum tab: live card, background-permission warning, saved A points with search and multi-select. */
internal class LocationsTab(
    private val ctx: Context,
    private val cb: WorkspaceCallbacks,
    private val kit: WorkspaceKit,
    private val liveCard: LiveControlCard,
    private val tabHost: WorkspaceTabHost
) {
    /** Multi-select state of the saved points (keys: [locKey] strings). */
    val selection = ListSelection()
    private var searchQuery = ""
    /** Last key set that was animated in; cards only stagger in when the set changes. */
    private var lastAnimatedKeys: List<String>? = null
    private var cardsContainer: LinearLayout? = null
    val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    private fun dp(v: Float): Int = UiKit.dp(ctx, v)

    private fun locKey(lat: Double, lon: Double): String = "%.5f,%.5f".format(java.util.Locale.US, lat, lon)

    fun render(
        state: AppState,
        palette: ThemePalette,
        prof: ProfileWorkspace,
        simStatus: SimUiStatus,
        favLocations: List<SavedLocationItem>
    ) {
        kit.resetTabBody(body, tabHost.bottomInsetPx)

        val curLat = if (simStatus.hasFixedA) simStatus.fixedALat else simStatus.lat
        val curLon = if (simStatus.hasFixedA) simStatus.fixedALon else simStatus.lon
        val curLabel = if (simStatus.active && simStatus.routePlaying && simStatus.activeRouteName.isNotBlank()) {
            simStatus.activeRouteName
        } else {
            simStatus.fixedALabel.ifBlank { "Sabit A Nöqtəsi" }
        }

        val heroCard = liveCard.build(palette, prof, simStatus, curLat, curLon, curLabel, isKonumSection = true)
        body.addView(heroCard)

        val missingBgPerms = !simStatus.batteryOptIgnored || !simStatus.bgLocationGranted || !simStatus.notifGranted
        if (missingBgPerms) {
            val warnCard = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = UiKit.rippleBox(ctx, palette.warningSoft, palette.ripple, 14f, palette.warning, 0.9f)
                setPadding(dp(12f), dp(9f), dp(10f), dp(9f))
                isClickable = true
                isFocusable = true
                setOnClickListener { cb.onOpenBackgroundProtectionConfig() }
            }
            warnCard.addView(ImageView(ctx).apply {
                setImageDrawable(VectorIconDrawable(AppIcon.SHIELD, palette.warning, 2.0f))
            }, LinearLayout.LayoutParams(dp(18f), dp(18f)).apply { marginEnd = dp(9f) })
            warnCard.addView(UiKit.makeText(ctx, "Arxa fonda bağlanmamaq üçün batareya & icazələri aktiv edin", TextSize.CAPTION, palette.text, bold = true).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) }
            })
            warnCard.addView(UiKit.makeBadge(ctx, "Aç", palette.warning, UiKit.WHITE, 99f))
            body.addView(warnCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10f)
            })
        }

        val favKeys = favLocations.map { locKey(it.lat, it.lon) }.toSet()
        selection.retain(favKeys)

        if (selection.active) {
            val chosenItems = favLocations.filter { selection.keys.contains(locKey(it.lat, it.lon)) }
            val singleItem = if (selection.keys.size == 1) chosenItems.firstOrNull() else null
            val singleActions = if (singleItem != null) {
                listOf(
                    BatchQuickAction("Adı", AppIcon.EDIT, palette.surface, palette.text, palette.border) {
                        selection.exit()
                        cb.onRenameSavedPointA(singleItem.lat, singleItem.lon, singleItem.name)
                    },
                    BatchQuickAction("Ünvanı", AppIcon.PIN, palette.surface, palette.text, palette.border) {
                        selection.exit()
                        cb.onEditSavedPointA(singleItem.lat, singleItem.lon, singleItem.name)
                    },
                    BatchQuickAction("B-yə", AppIcon.BRANCH, palette.accentSoft, palette.accent, palette.accent) {
                        selection.exit()
                        cb.onOpenGoToBFromPointA(singleItem.lat, singleItem.lon, singleItem.name)
                    },
                    BatchQuickAction("Xəritə", AppIcon.GPS, palette.infoSoft, palette.info, palette.info) {
                        selection.exit()
                        cb.onPickSavedPointAOnMap(singleItem.lat, singleItem.lon, singleItem.name)
                    }
                )
            } else emptyList()

            body.addView(
                kit.buildBatchSelectionBar(
                    palette = palette,
                    selectedCount = selection.keys.size,
                    totalCount = favKeys.size,
                    onToggleAll = {
                        selection.toggleAll(favKeys)
                        tabHost.rerender(state)
                    },
                    onDeleteSelected = { cb.onDeleteSavedPointsBatch(chosenItems) },
                    singleActions = singleActions
                ),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(10f)
                }
            )
        }

        if (favLocations.size >= 5) {
            body.addView(
                kit.buildInlineSearchInput(palette, "Konum axtar...", searchQuery) { q ->
                    searchQuery = q
                    rebuildCards(state, palette, simStatus)
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(10f)
                }
            )
        } else {
            searchQuery = ""
        }

        body.addView(kit.buildSectionHeaderWithProfile(palette, "SAXLANMIŞ A NÖQTƏLƏRİ (${favLocations.size})", prof.name))

        cardsContainer = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        body.addView(cardsContainer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        rebuildCards(state, palette, simStatus)
    }

    private fun rebuildCards(
        state: AppState,
        palette: ThemePalette,
        simStatus: SimUiStatus
    ) {
        val host = cardsContainer ?: return
        host.removeAllViews()
        val favLocations = simStatus.savedLocations
        val q = searchQuery.trim().lowercase()
        val filtered = if (q.isEmpty()) favLocations else favLocations.filter {
            it.name.lowercase().contains(q) || locKey(it.lat, it.lon).contains(q)
        }

        if (filtered.isEmpty()) {
            host.addView(kit.buildListEmptyCard(palette, AppIcon.GPS, searching = q.isNotEmpty(),
                noMatch = "Axtarışa uyğun konum tapılmadı" to "Başqa ad və ya koordinat yoxlayın.",
                empty = "Hələ saxlanmış sabit A nöqtəsi yoxdur" to
                    "Sabit durmaq istədiyiniz ünvanı əlavə edin, sonra Başlat və ya B ünvanına keçid edin.",
                ctaLabel = "Sabit A Əlavə Et") { cb.onOpenAddPointA() })
            return
        }

        val added = ArrayList<View>()
        for (item in filtered) {
            val k = locKey(item.lat, item.lon)
            val isCurrentFixed = simStatus.active &&
                !simStatus.routePlaying &&
                kotlin.math.abs(simStatus.lat - item.lat) < 0.0002 &&
                kotlin.math.abs(simStatus.lon - item.lon) < 0.0002
            val isPrefSelected = simStatus.hasFixedA &&
                kotlin.math.abs(simStatus.fixedALat - item.lat) < 0.0002 &&
                kotlin.math.abs(simStatus.fixedALon - item.lon) < 0.0002
            val isBatchChecked = selection.active && selection.keys.contains(k)

            val rowCard = kit.buildSelectableListCard(
                palette = palette,
                title = item.name.ifBlank { "Sabit A" },
                subtitle = "%.5f, %.5f".format(java.util.Locale.US, item.lat, item.lon),
                icon = AppIcon.GPS,
                isRunning = isCurrentFixed,
                isSelected = isPrefSelected,
                isBatchMode = selection.active,
                isBatchChecked = isBatchChecked,
                onToggleBatch = {
                    selection.toggle(k)
                    tabHost.rerender(state)
                },
                onShortTap = { cb.onSelectSavedPointA(item.lat, item.lon, item.name) },
                onLongSelect = {
                    selection.startWith(k)
                    tabHost.rerender(state)
                }
            )
            added.add(rowCard)
        }
        lastAnimatedKeys = kit.addListCards(host, added, filtered.map { locKey(it.lat, it.lon) }, q.isNotEmpty(), lastAnimatedKeys)
    }
}
