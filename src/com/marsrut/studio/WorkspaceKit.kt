package com.marsrut.studio

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.graphics.drawable.GradientDrawable
import android.widget.*

/** What the workspace tabs read from, and ask of, [WorkspaceScreens]. */
internal interface WorkspaceTabHost {
    val bottomInsetPx: Int
    val lastUndoCounts: Map<String, Int>
    val lastSimStatus: SimUiStatus
    /** Re-renders with the last undo counts and status (after a selection or search change). */
    fun rerender(state: AppState)
    fun openRouteCreateHub(palette: ThemePalette, prof: ProfileWorkspace)
}

/**
 * Multi-select state of one list: a long press starts it, taps toggle items, the top-bar
 * button or Back leaves it. The Konum and Marşrut lists each own one.
 */
internal class ListSelection {
    var active = false
        private set
    val keys = mutableSetOf<String>()

    fun exit() { active = false; keys.clear() }
    /** Top-bar selection button. */
    fun toggleMode() { active = !active; if (!active) keys.clear() }
    fun toggle(key: String) { if (!keys.remove(key)) keys.add(key) }
    /** Long press: enter select mode (starting empty) with [key] selected. */
    fun startWith(key: String) {
        if (!active) { active = true; keys.clear() }
        keys.add(key)
    }
    /** "Hamısı" selects every item; "Heç biri" (everything already selected) clears. */
    fun toggleAll(all: Collection<String>) { if (keys.containsAll(all)) keys.clear() else keys.addAll(all) }
    /** Forgets items that are gone; leaves select mode when the list is empty. */
    fun retain(existing: Set<String>) { keys.retainAll(existing); if (existing.isEmpty()) exit() }
}

/** One button in the single-selection row of [WorkspaceKit.buildBatchSelectionBar]. */
internal data class BatchQuickAction(
    val label: String,
    val icon: AppIcon,
    val bgColor: Int,
    val textColor: Int,
    val borderColor: Int,
    val onClick: () -> Unit
)

/**
 * Builders shared by the workspace tabs: list cards, selection bar, search field, empty states,
 * section headers and the grouped settings box.
 */
internal class WorkspaceKit(private val ctx: Context, private val cb: WorkspaceCallbacks) {
    private fun dp(v: Float): Int = UiKit.dp(ctx, v)
    private fun dpF(v: Float): Float = UiKit.dpF(ctx, v)

    /** True on first render or when [now] contains an item [before] did not (removals alone don't animate). */
    private fun hasNewItems(now: List<String>, before: List<String>?): Boolean =
        before == null || now.any { it !in before }

    fun buildBatchSelectionBar(
        palette: ThemePalette,
        selectedCount: Int,
        totalCount: Int,
        onToggleAll: () -> Unit,
        onDeleteSelected: () -> Unit,
        singleActions: List<BatchQuickAction>,
        multiActions: List<BatchQuickAction> = emptyList()
    ): LinearLayout {
        val batchOuter = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.roundBox(ctx, palette.cardElevated, 14f, palette.accent, 0.9f)
            setPadding(dp(12f), dp(9f), dp(10f), dp(9f))
        }
        val topBatchRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topBatchRow.addView(UiKit.makeText(ctx, "$selectedCount seçilib", TextSize.SMALL, palette.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        topBatchRow.addView(
            UiKit.makeChipButton(
                ctx, palette,
                if (selectedCount == totalCount && totalCount > 0) "Heç biri" else "Hamısı",
                null, palette.surface, palette.text, 0, 9f, 9f, 5f, 12f
            ) { onToggleAll() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6f)
            }
        )
        if (selectedCount > 0) {
            topBatchRow.addView(
                UiKit.makeChipButton(ctx, palette, "Sil", AppIcon.TRASH, palette.danger, UiKit.WHITE, 0, 9f, 9f, 5f, 11.8f) {
                    onDeleteSelected()
                }
            )
        }
        batchOuter.addView(topBatchRow)

        val rowActions = when {
            selectedCount == 1 -> singleActions
            selectedCount > 1 -> multiActions
            else -> emptyList()
        }
        if (rowActions.isNotEmpty()) {
            val actionRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(8f), 0, 0)
            }
            rowActions.forEachIndexed { idx, act ->
                val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < rowActions.lastIndex) marginEnd = dp(6f)
                }
                actionRow.addView(
                    UiKit.makeChipButton(
                        ctx, palette, act.label, act.icon,
                        act.bgColor, act.textColor, act.borderColor,
                        9f, 7f, 5.5f, 11.2f
                    ) { act.onClick() },
                    lp
                )
            }
            batchOuter.addView(actionRow)
        }
        return batchOuter
    }

    fun buildInlineSearchInput(
        palette: ThemePalette,
        hint: String,
        initialQuery: String,
        onQueryChanged: (String) -> Unit
    ): EditText {
        var current = initialQuery
        return UiKit.makeEditText(ctx, palette, hint, initialQuery).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.BODY.sp)
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused),
                    UiKit.roundBox(ctx, palette.card, UiKit.RADIUS_PILL, palette.accent, 1.5f))
                addState(intArrayOf(), UiKit.roundBox(ctx, palette.card, UiKit.RADIUS_PILL, palette.border, 1f))
            }
            minimumHeight = dp(UiKit.HEIGHT_LG)
            setPadding(dp(16f), dp(9f), dp(16f), dp(9f))
            val icSz = dp(18f)
            setCompoundDrawablesRelative(
                VectorIconDrawable(AppIcon.SEARCH, palette.textMuted, 2.0f).apply { setBounds(0, 0, icSz, icSz) },
                null, null, null
            )
            compoundDrawablePadding = dp(10f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val v = s?.toString() ?: ""
                    if (v != current) {
                        current = v
                        onQueryChanged(v)
                    }
                }
            })
        }
    }

    fun buildSectionHeaderWithProfile(
        palette: ThemePalette,
        titleText: String,
        profileName: String
    ): LinearLayout {
        val secHdr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2f), dp(16f), dp(2f), dp(8f))
        }
        secHdr.addView(UiKit.makeText(ctx, titleText.uppercase(java.util.Locale("az")), TextSize.MICRO, palette.textMuted, bold = true).apply {
            letterSpacing = 0.09f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        secHdr.addView(
            UiKit.makeChipButton(ctx, palette, profileName, AppIcon.USER, palette.card, palette.textMuted, palette.border, 99f, 9f, 4f, 11.2f) {
                cb.onOpenProfileManager()
            }
        )
        return secHdr
    }

    private fun buildUnifiedEmptyCard(
        palette: ThemePalette,
        icon: AppIcon,
        title: String,
        subtitle: String,
        ctaLabel: String? = null,
        onCta: (() -> Unit)? = null
    ): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = UiKit.roundBox(ctx, palette.card, UiKit.RADIUS_MD + 4f).apply {
                setStroke(dp(1.2f), palette.border, dpF(6f), dpF(5f))
            }
            setPadding(dp(22f), dp(30f), dp(22f), dp(28f))
            // Icon sits in a soft accent disc ringed by a faint halo.
            val halo = FrameLayout(ctx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(UiKit.withAlpha(palette.accent, 0x14))
                }
                addView(FrameLayout(ctx).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(UiKit.withAlpha(palette.accent, 0x26))
                        setStroke(dp(1f), UiKit.withAlpha(palette.accent, 0x40))
                    }
                    addView(ImageView(ctx).apply {
                        setImageDrawable(VectorIconDrawable(icon, palette.accent, 1.9f))
                    }, FrameLayout.LayoutParams(dp(28f), dp(28f), Gravity.CENTER))
                }, FrameLayout.LayoutParams(dp(60f), dp(60f), Gravity.CENTER))
            }
            addView(halo, LinearLayout.LayoutParams(dp(84f), dp(84f)))
            addView(UiKit.makeText(ctx, title, TextSize.TITLE, palette.text, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(12f), 0, dp(4f))
            })
            addView(UiKit.makeText(ctx, subtitle, TextSize.SMALL, palette.textMuted).apply {
                setLineSpacing(0f, 1.15f)
                gravity = Gravity.CENTER
                if (ctaLabel != null) setPadding(0, 0, 0, dp(16f))
            })
            if (ctaLabel != null && onCta != null) {
                addView(UiKit.makeChipButton(ctx, palette, ctaLabel, AppIcon.PLUS, palette.accent, UiKit.WHITE, 0) {
                    onCta()
                })
            }
        }
    }

    /** Clears a list tab (Konum / Marşrut); the bottom padding keeps the last card clear of the FAB. */
    fun resetTabBody(body: LinearLayout, bottomInsetPx: Int) {
        body.removeAllViews()
        body.setPadding(dp(16f), dp(14f), dp(16f), dp(96f) + bottomInsetPx)
    }

    /** Empty list: "nothing matches" while searching, otherwise the first-use card with its button. */
    fun buildListEmptyCard(
        palette: ThemePalette,
        icon: AppIcon,
        searching: Boolean,
        noMatch: Pair<String, String>,
        empty: Pair<String, String>,
        ctaLabel: String,
        onCta: () -> Unit
    ): LinearLayout =
        if (searching) buildUnifiedEmptyCard(palette, icon, noMatch.first, noMatch.second)
        else buildUnifiedEmptyCard(palette, icon, empty.first, empty.second, ctaLabel, onCta)

    /**
     * Adds list cards 8dp apart. They stagger in only when the unfiltered list gained items since
     * [lastKeys] (not while searching); returns the keys to compare against next time.
     */
    fun addListCards(host: LinearLayout, cards: List<View>, keys: List<String>, searching: Boolean, lastKeys: List<String>?): List<String>? {
        for (card in cards) {
            host.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8f)
            })
        }
        if (searching) return lastKeys
        if (hasNewItems(keys, lastKeys)) UiKit.staggerIn(cards)
        return keys
    }

    fun buildSelectableListCard(
        palette: ThemePalette,
        title: String,
        subtitle: String,
        icon: AppIcon,
        isRunning: Boolean,
        isSelected: Boolean,
        isBatchMode: Boolean,
        isBatchChecked: Boolean,
        extraBadgeText: String? = null,
        thumbPoints: List<RoutePoint>? = null,
        tagColor: Int = 0,
        onToggleBatch: () -> Unit,
        onShortTap: () -> Unit,
        onLongSelect: () -> Unit
    ): LinearLayout {
        val highlighted = isBatchChecked || isRunning || isSelected
        val stroke = if (highlighted) palette.accent else palette.border
        val bg = if (isRunning || isBatchChecked) palette.accentSoft else palette.card

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.rippleBox(ctx, bg, palette.ripple, UiKit.RADIUS_MD + 2f,
                if (highlighted) UiKit.withAlpha(stroke, 0xB3) else stroke, if (highlighted) 1.4f else 1f)
            if (isRunning) UiKit.applyShadow(this, palette.accent, 3f)
            setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
            isClickable = true
            isFocusable = true
            isLongClickable = true
            setOnClickListener {
                if (isBatchMode) onToggleBatch() else onShortTap()
            }
            setOnLongClickListener { v ->
                v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                v.animate().cancel()
                v.scaleX = 1f
                v.scaleY = 1f
                onLongSelect()
                true
            }
        }
        UiKit.attachPressSpring(card, 0.985f)

        if (isBatchMode) {
            // Round selection mark: outlined ring when unchecked, filled accent disc with check when checked.
            val mark = FrameLayout(ctx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    if (isBatchChecked) setColor(palette.accent)
                    else setStroke(dp(2f), palette.textMuted)
                }
                if (isBatchChecked) {
                    addView(ImageView(ctx).apply {
                        setImageDrawable(VectorIconDrawable(AppIcon.CHECK, UiKit.WHITE, 3f))
                    }, FrameLayout.LayoutParams(dp(14f), dp(14f), Gravity.CENTER))
                }
                isClickable = true
                setOnClickListener { onToggleBatch() }
            }
            card.addView(mark, LinearLayout.LayoutParams(dp(24f), dp(24f)).apply {
                marginStart = dp(6f)
                marginEnd = dp(14f)
            })
        } else {
            val iconActive = isRunning || isSelected
            // Active items get a solid gradient tile; idle ones a soft tinted tile in the accent hue.
            val tint = if (tagColor != 0) tagColor else palette.accent
            val indicator = FrameLayout(ctx).apply {
                background = if (iconActive) UiKit.gradientBox(ctx, UiKit.readableUnderWhite(tint, 3.0), 13f)
                    else UiKit.roundBox(ctx, UiKit.withAlpha(tint, 0x1F), 13f, UiKit.withAlpha(tint, 0x2E), 1f)
                // Routes show a miniature of their own shape; anything else (or a degenerate route) the icon.
                val thumb = thumbPoints?.let {
                    if (iconActive) RouteThumbDrawable(it, UiKit.WHITE, 0xCCFFFFFF.toInt(), UiKit.WHITE, ctx.resources.displayMetrics.density)
                    else RouteThumbDrawable(it, UiKit.shade(tint, 0.25f), tint, palette.danger, ctx.resources.displayMetrics.density)
                }?.takeIf { it.isDrawable }
                if (thumb != null) {
                    addView(ImageView(ctx).apply { setImageDrawable(thumb) },
                        FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                } else {
                    addView(ImageView(ctx).apply {
                        setImageDrawable(VectorIconDrawable(icon, if (iconActive) UiKit.WHITE else tint, 2.0f))
                    }, FrameLayout.LayoutParams(dp(20f), dp(20f), Gravity.CENTER))
                }
            }
            val tileSz = dp(if (thumbPoints != null) 48f else 42f)
            card.addView(indicator, LinearLayout.LayoutParams(tileSz, tileSz).apply {
                marginEnd = dp(12f)
            })
        }

        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleLine = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        titleLine.addView(UiKit.makeText(ctx, title, TextSize.LARGE, palette.text, bold = true, maxLines = 1).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        when {
            isRunning -> {
                val b = UiKit.makeBadge(ctx, "İŞLƏYİR", palette.accent, UiKit.WHITE, 99f)
                UiKit.startPulseLoop(b)
                titleLine.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(6f)
                })
            }
            isSelected -> {
                titleLine.addView(
                    UiKit.makeBadge(ctx, "SEÇİLMİŞ", palette.cardElevated, palette.accent, 99f),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = dp(6f)
                    }
                )
            }
            !extraBadgeText.isNullOrBlank() -> {
                titleLine.addView(
                    UiKit.makeBadge(ctx, extraBadgeText, palette.warningSoft, palette.warning, 99f),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = dp(6f)
                    }
                )
            }
        }
        col.addView(titleLine)
        col.addView(UiKit.makeText(ctx, subtitle, TextSize.SMALL, palette.textMuted, maxLines = 1).apply {
            setPadding(0, dp(3f), 0, 0)
        })
        card.addView(col)
        if (!isBatchMode) {
            // Trailing chevron signals the card opens something on tap.
            card.addView(ImageView(ctx).apply {
                setImageDrawable(VectorIconDrawable(AppIcon.CHEVRON_RIGHT, UiKit.withAlpha(palette.textMuted, 0xB3), 2.0f))
            }, LinearLayout.LayoutParams(dp(18f), dp(18f)).apply { marginStart = dp(8f) })
        }
        return card
    }

    /** Settings-style group: small caps header over a rounded card that [fill] populates. */
    fun makeGroupBox(palette: ThemePalette, header: String, fill: (LinearLayout) -> Unit): LinearLayout {
        val outer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(14f)
            }
        }
        outer.addView(UiKit.makeText(ctx, header.uppercase(java.util.Locale("az")), TextSize.MICRO, palette.textMuted, bold = true).apply {
            letterSpacing = 0.09f
            setPadding(dp(8f), 0, 0, dp(8f))
        })
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.roundBox(ctx, palette.card, UiKit.RADIUS_MD + 4f, palette.border, 1f)
            setPadding(dp(4f), dp(6f), dp(4f), dp(6f))
        }
        fill(card)
        outer.addView(card)
        return outer
    }
}
