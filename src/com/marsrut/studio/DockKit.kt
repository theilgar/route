package com.marsrut.studio

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout

/** Look of a button in the map dock (route editors, A → B planner, new Sabit A). */
internal enum class DockBtn { PRIMARY, SECONDARY, DANGER, WARNING }

/** The shared look of the map's bottom-dock panels: action buttons, header chips, button rows and chip strips. */
internal class DockKit(private val ctx: Context, private val paletteOf: () -> ThemePalette) {
    private fun dp(v: Float): Int = UiKit.dp(ctx, v)

    /**
     * The one action-button style of every map-dock panel (13sp, 12dp corners). [enabled] = false
     * looks muted but still takes taps, so the click handler can say why nothing happened.
     */
    fun button(label: String, icon: AppIcon?, kind: DockBtn, enabled: Boolean = true, onClick: () -> Unit): View {
        val p = paletteOf()
        val (fill, fg, stroke) = when {
            !enabled -> Triple(p.cardElevated, p.textMuted, p.border)
            kind == DockBtn.PRIMARY -> Triple(p.accent, UiKit.WHITE, 0)
            kind == DockBtn.DANGER -> Triple(p.dangerSoft, p.danger, p.danger)
            kind == DockBtn.WARNING -> Triple(p.warningSoft, p.warning, p.warning)
            else -> Triple(p.cardElevated, p.text, p.border)
        }
        return UiKit.makeChipButton(ctx, p, label, icon, fill, fg, stroke, 12f, 12f, 8f, TextSize.SMALL.sp, onClick)
    }

    /** Small pill for panel headers (Geri al, Bitti, Çıx, A↔B): same colors as [button]. */
    fun chip(label: String, icon: AppIcon?, kind: DockBtn, enabled: Boolean = true, onClick: () -> Unit): View {
        val p = paletteOf()
        val (fill, fg, stroke) = when {
            !enabled -> Triple(p.cardElevated, p.textMuted, p.border)
            kind == DockBtn.PRIMARY -> Triple(p.accent, UiKit.WHITE, 0)
            kind == DockBtn.DANGER -> Triple(p.dangerSoft, p.danger, p.danger)
            kind == DockBtn.WARNING -> Triple(p.warningSoft, p.warning, p.warning)
            else -> Triple(p.cardElevated, p.text, p.border)
        }
        return UiKit.makeChipButton(ctx, p, label, icon, fill, fg, stroke, UiKit.RADIUS_PILL, 10f, 6f, TextSize.CAPTION.sp, onClick)
    }

    /** A row of [button]s sharing the width by weight, all HEIGHT_MD tall and 8dp apart. */
    fun addButtonRow(box: LinearLayout, topMarginDp: Float, vararg buttons: Pair<View, Float>) {
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.forEachIndexed { i, (v, weight) ->
            row.addView(v, LinearLayout.LayoutParams(0, dp(UiKit.HEIGHT_MD), weight).apply {
                if (i < buttons.lastIndex) marginEnd = dp(8f)
            })
        }
        box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(topMarginDp)
        })
    }

    /** Horizontally scrolling row of chips, 6dp apart (transport, strategies, candidates). */
    fun addChipStrip(box: LinearLayout, topPadDp: Float, chips: List<View>) {
        val scroll = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
        val inner = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(topPadDp), 0, 0) }
        for (c in chips) inner.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(6f)
        })
        scroll.addView(inner)
        box.addView(scroll)
    }

    /** One filter chip per transport profile, [selected] checked; the same in every editor. */
    fun transportChips(selected: TransportProfile, onPick: (TransportProfile) -> Unit): List<View> =
        TransportProfile.values().map { p -> UiKit.makeFilterChip(ctx, paletteOf(), p.labelAz, transportIcon(p), selected == p) { onPick(p) } }

    private fun transportIcon(p: TransportProfile): AppIcon = when (p) {
        TransportProfile.CAR -> AppIcon.CAR
        TransportProfile.FOOT -> AppIcon.FOOT
        TransportProfile.BIKE -> AppIcon.BIKE
        TransportProfile.STRAIGHT -> AppIcon.STRAIGHT
    }
}
