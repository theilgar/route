package com.marsrut.studio

import android.content.Context
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList

/**
 * Design-system building blocks for the floating joystick overlay. The service is Java, so these
 * are Java-friendly wrappers (SAM interfaces + simple return types) around UiKit / ThemePalette /
 * VectorIconDrawable, keeping the overlay's colors, type scale, buttons and switches identical
 * to the rest of the app.
 */
object JoystickUi {
    fun interface Action { fun run() }
    fun interface BoolAction { fun onChanged(value: Boolean) }
    fun interface IntAction { fun onChanged(value: Int) }

    fun palette(themeName: String): ThemePalette = ThemePalette.of(themeName)

    @JvmOverloads
    fun roundBox(ctx: Context, fill: Int, radiusDp: Float = 14f, stroke: Int = 0, strokeDp: Float = 1f): Drawable =
        UiKit.roundBox(ctx, fill, radiusDp, stroke, strokeDp)

    @JvmOverloads
    fun rippleBox(ctx: Context, fill: Int, ripple: Int, radiusDp: Float = 14f, stroke: Int = 0, strokeDp: Float = 1f): Drawable =
        UiKit.rippleBox(ctx, fill, ripple, radiusDp, stroke, strokeDp)

    @JvmOverloads
    fun icon(icon: AppIcon, color: Int, width: Float = 2f): VectorIconDrawable =
        VectorIconDrawable(icon, color, width)

    @JvmOverloads
    fun text(ctx: Context, value: String, size: TextSize, color: Int, bold: Boolean = false): TextView =
        UiKit.makeText(ctx, value, size, color, bold = bold)

    fun badge(ctx: Context, value: String, bg: Int, fg: Int): TextView =
        UiKit.makeBadge(ctx, value, bg, fg)

    fun chip(
        ctx: Context,
        palette: ThemePalette,
        label: String,
        icon: AppIcon?,
        fill: Int,
        textColor: Int,
        stroke: Int,
        onClick: Action
    ): LinearLayout = UiKit.makeChipButton(
        ctx, palette, label, icon, fill, textColor, stroke,
        radiusDp = 10f, padHDp = 10f, padVDp = 5f, textSp = 11.5f
    ) { onClick.run() }

    fun iconButton(
        ctx: Context,
        palette: ThemePalette,
        icon: AppIcon,
        sizeDp: Float,
        fill: Int,
        iconColor: Int,
        stroke: Int,
        onClick: Action
    ): FrameLayout = UiKit.makeCircleIconButton(
        ctx, palette, icon, sizeDp, fill, iconColor, stroke
    ) { onClick.run() }

    fun divider(ctx: Context, palette: ThemePalette): View = View(ctx).apply {
        setBackgroundColor(UiKit.withAlpha(palette.border, 0xAA))
    }

    /** A settings-style toggle row whose switch can be synced from the service. */
    class JoyToggle(val row: LinearLayout, private val sw: ToggleSwitchView) {
        val isChecked: Boolean get() = sw.isChecked
        fun setChecked(value: Boolean) {
            if (sw.isChecked != value) sw.setChecked(value, animate = false)
        }
    }

    @JvmOverloads
    fun toggleRow(
        ctx: Context,
        palette: ThemePalette,
        icon: AppIcon,
        title: String,
        subtitle: String = "",
        checked: Boolean,
        onChanged: BoolAction
    ): JoyToggle {
        val sw = ToggleSwitchView(ctx, palette, checked)
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = RippleDrawable(ColorStateList.valueOf(palette.ripple), null, UiKit.roundBox(ctx, UiKit.WHITE, 12f))
            setPadding(UiKit.dp(ctx, 12f), UiKit.dp(ctx, 8f), UiKit.dp(ctx, 10f), UiKit.dp(ctx, 8f))
            isClickable = true
            isFocusable = true
            addView(UiKit.makeIconTile(ctx, palette, icon, palette.accent, 18f, 11f),
                LinearLayout.LayoutParams(UiKit.dp(ctx, 34f), UiKit.dp(ctx, 34f)).apply {
                    marginEnd = UiKit.dp(ctx, 10f)
                })
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(UiKit.makeText(ctx, title, TextSize.BODY, palette.text, bold = true, maxLines = 1))
                if (subtitle.isNotEmpty()) {
                    addView(UiKit.makeText(ctx, subtitle, TextSize.CAPTION, palette.textMuted, maxLines = 1))
                }
            }
            addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = UiKit.dp(ctx, 8f)
            })
            addView(sw, LinearLayout.LayoutParams(UiKit.dp(ctx, 52f), UiKit.dp(ctx, 32f)))
            contentDescription = "$title, ${if (checked) "açıq" else "bağlı"}"
            setOnClickListener {
                val next = !sw.isChecked
                contentDescription = "$title, ${if (next) "açıq" else "bağlı"}"
                sw.setChecked(next, animate = true)
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                postDelayed({ onChanged.onChanged(next) }, 180L)
            }
        }
        return JoyToggle(row, sw)
    }

    fun slider(
        ctx: Context,
        palette: ThemePalette,
        minVal: Int,
        maxVal: Int,
        currentVal: Int,
        onChanged: IntAction
    ): SeekBar = UiKit.makeStyledSlider(ctx, palette, minVal, maxVal, currentVal, palette.accent,
        { v -> onChanged.onChanged(v) }, null)
}
