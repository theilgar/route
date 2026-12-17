package com.marsrut.studio

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.*

/** Active Dark / Light color palette applied consistently across native views and modals. */
data class ThemePalette(
    val isDark: Boolean,
    val bg: Int,
    val surface: Int,
    val card: Int,
    val cardElevated: Int,
    val border: Int,
    val text: Int,
    val textMuted: Int,
    val accent: Int,
    val accentDark: Int,
    val accentSoft: Int,
    val danger: Int,
    val dangerSoft: Int,
    val warning: Int,
    val warningSoft: Int,
    val info: Int,
    val infoSoft: Int,
    val purple: Int,
    val purpleSoft: Int,
    val ripple: Int,
    val overlayScrim: Int
) {
    companion object {
        /** Wallpaper accents (Material You) for light/dark; 0 = use the built-in emerald. */
        var dynamicAccentLight: Int = 0
        var dynamicAccentDark: Int = 0
        /** Pure-black variant of the dark palette (set from UiConfig.amoled). */
        var amoled: Boolean = false

        /** Last computed palette with the inputs it was built from (swapped atomically). */
        private class Cached(val theme: String, val amoled: Boolean, val dynL: Int, val dynD: Int, val palette: ThemePalette)
        @Volatile private var cached: Cached? = null

        /** Palette for [themeName] and the current amoled / Material You settings; cached. */
        fun of(themeName: String): ThemePalette {
            val c = cached
            if (c != null && c.theme == themeName && c.amoled == amoled &&
                c.dynL == dynamicAccentLight && c.dynD == dynamicAccentDark) return c.palette
            val p = build(themeName)
            cached = Cached(themeName, amoled, dynamicAccentLight, dynamicAccentDark, p)
            return p
        }

        private fun build(themeName: String): ThemePalette {
            val base = baseOf(themeName).let { if (it.isDark && amoled) it.toAmoled() else it }
            val dyn = if (base.isDark) dynamicAccentDark else dynamicAccentLight
            if (dyn == 0) return base
            // Soft tint = accent blended ~20% over the card surface.
            fun mix(a: Int, b: Int, t: Float) = Color.rgb(
                (Color.red(a) * t + Color.red(b) * (1 - t)).toInt(),
                (Color.green(a) * t + Color.green(b) * (1 - t)).toInt(),
                (Color.blue(a) * t + Color.blue(b) * (1 - t)).toInt()
            )
            return base.copy(
                accent = dyn,
                accentDark = UiKit.shade(dyn, -0.2f),
                accentSoft = mix(dyn, base.card, if (base.isDark) 0.22f else 0.16f)
            )
        }

        /**
         * AMOLED: background and panels pure black (pixels off), cards neutral near-black so they
         * still separate from the background; no blue tint. Accent and status colors unchanged.
         */
        private fun ThemePalette.toAmoled(): ThemePalette = copy(
            bg = 0xFF000000.toInt(),
            surface = 0xFF000000.toInt(),
            card = 0xFF0B0B0F.toInt(),
            cardElevated = 0xFF15151B.toInt(),
            border = 0xFF26262E.toInt(),
            text = 0xFFF4F4F5.toInt(),
            textMuted = 0xFFA1A1AA.toInt(),
            overlayScrim = 0xCC000000.toInt()
        )

        private fun baseOf(themeName: String): ThemePalette {
            return if (themeName == "light") {
                ThemePalette(
                    isDark = false,
                    bg = 0xFFF4F6FA.toInt(),
                    surface = 0xFFFFFFFF.toInt(),
                    card = 0xFFFFFFFF.toInt(),
                    cardElevated = 0xFFEEF2F7.toInt(),
                    border = 0xFFE2E8F0.toInt(),
                    text = 0xFF0F172A.toInt(),
                    textMuted = 0xFF475569.toInt(),
                    accent = 0xFF047857.toInt(),
                    accentDark = 0xFF065F46.toInt(),
                    accentSoft = 0xFFD1FAE5.toInt(),
                    danger = 0xFFB91C1C.toInt(),
                    dangerSoft = 0xFFFEE2E2.toInt(),
                    warning = 0xFFB45309.toInt(),
                    warningSoft = 0xFFFEF3C7.toInt(),
                    info = 0xFF0369A1.toInt(),
                    infoSoft = 0xFFE0F2FE.toInt(),
                    purple = 0xFF7C3AED.toInt(),
                    purpleSoft = 0xFFEDE9FE.toInt(),
                    ripple = 0x1A0F172A,
                    overlayScrim = 0xAA0F172A.toInt()
                )
            } else {
                ThemePalette(
                    isDark = true,
                    bg = 0xFF070C17.toInt(),
                    surface = 0xFF0F1727.toInt(),
                    card = 0xFF141E33.toInt(),
                    cardElevated = 0xFF1B2741.toInt(),
                    border = 0xFF25324D.toInt(),
                    text = 0xFFF1F5F9.toInt(),
                    textMuted = 0xFF94A3B8.toInt(),
                    accent = 0xFF10B981.toInt(),
                    accentDark = 0xFF059669.toInt(),
                    accentSoft = 0xFF133A3A.toInt(),
                    danger = 0xFFEF4444.toInt(),
                    dangerSoft = 0xFF3B1822.toInt(),
                    warning = 0xFFF59E0B.toInt(),
                    warningSoft = 0xFF3D2C14.toInt(),
                    info = 0xFF38BDF8.toInt(),
                    infoSoft = 0xFF13334B.toInt(),
                    purple = 0xFF8B5CF6.toInt(),
                    purpleSoft = 0xFF2B214D.toInt(),
                    ripple = 0x33FFFFFF,
                    overlayScrim = 0xBB020617.toInt()
                )
            }
        }
    }
}

/** Semantic crisp vector icon catalog (zero emojis anywhere in UI). */
enum class AppIcon {
    ROUTES,
    FOLDER,
    PLUS,
    EDIT,
    TRASH,
    BACK,
    SEARCH,
    LAYERS,
    FIT,
    GPS,
    PLAY,
    PAUSE,
    STOP,
    UNDO,
    CHECK,
    CLOSE,
    USER,
    BOLT,
    TOOLS,
    REVERSE,
    CAR,
    FOOT,
    BIKE,
    STRAIGHT,
    BRANCH,
    POINTS,
    SAVE,
    OPEN_FILE,
    CHEVRON_DOWN,
    CHEVRON_UP,
    CHEVRON_RIGHT,
    MORE,
    MOON,
    SUN,
    SPARKLES,
    COPY,
    EXTERNAL,
    LIST_CHECK,
    SHIELD,
    WIFI,
    BELL,
    MENU,
    SCISSORS,
    PIN
}

/** Azerbaijani label read by TalkBack for icon-only buttons. */
fun AppIcon.spokenLabel(): String = when (this) {
    AppIcon.ROUTES -> "Marşrutlar"
    AppIcon.FOLDER -> "Qovluq"
    AppIcon.PLUS -> "Əlavə et"
    AppIcon.EDIT -> "Redaktə et"
    AppIcon.TRASH -> "Sil"
    AppIcon.BACK -> "Geri"
    AppIcon.SEARCH -> "Axtar"
    AppIcon.LAYERS -> "Xəritə qatları"
    AppIcon.FIT -> "Marşrutu ekrana sığdır"
    AppIcon.GPS -> "Mövqeyim"
    AppIcon.PLAY -> "Başlat"
    AppIcon.PAUSE -> "Pauza"
    AppIcon.STOP -> "Dayandır"
    AppIcon.UNDO -> "Geri al"
    AppIcon.CHECK -> "Təsdiqlə"
    AppIcon.CLOSE -> "Bağla"
    AppIcon.USER -> "Profil"
    AppIcon.BOLT -> "Optimal"
    AppIcon.TOOLS -> "Alətlər"
    AppIcon.REVERSE -> "Əks istiqamət"
    AppIcon.CAR -> "Avtomobil"
    AppIcon.FOOT -> "Piyada"
    AppIcon.BIKE -> "Velosiped"
    AppIcon.STRAIGHT -> "Düz xətt"
    AppIcon.BRANCH -> "Qısaltma"
    AppIcon.POINTS -> "Nöqtələr"
    AppIcon.SAVE -> "Yadda saxla"
    AppIcon.OPEN_FILE -> "Fayl aç"
    AppIcon.CHEVRON_DOWN -> "Aç"
    AppIcon.CHEVRON_UP -> "Yığ"
    AppIcon.CHEVRON_RIGHT -> "Daxil ol"
    AppIcon.MORE -> "Daha çox"
    AppIcon.MOON -> "Qaranlıq mövzu"
    AppIcon.SUN -> "Açıq mövzu"
    AppIcon.SPARKLES -> "Ağıllı təklif"
    AppIcon.COPY -> "Kopyala"
    AppIcon.EXTERNAL -> "Xarici tətbiqdə aç"
    AppIcon.LIST_CHECK -> "Siyahı"
    AppIcon.SHIELD -> "Status"
    AppIcon.WIFI -> "Şəbəkə"
    AppIcon.BELL -> "Bildirişlər"
    AppIcon.MENU -> "Menyu"
    AppIcon.SCISSORS -> "Kəs"
    AppIcon.PIN -> "Ünvan"
}

/**
 * Resolution-independent 24x24 geometric Canvas vector drawable for sharp UI icons at any DPI.
 */
class VectorIconDrawable(
    private val icon: AppIcon,
    private var tintColor: Int,
    private val strokeWidthUnits: Float = 2.0f
) : Drawable() {

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = tintColor
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = tintColor
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val size = minOf(b.width(), b.height()).toFloat()
        val dx = b.left + (b.width() - size) * 0.5f
        val dy = b.top + (b.height() - size) * 0.5f
        val scale = size / 24f

        canvas.save()
        canvas.translate(dx, dy)
        canvas.scale(scale, scale)
        strokePaint.color = tintColor
        fillPaint.color = tintColor
        strokePaint.strokeWidth = strokeWidthUnits

        when (icon) {
            AppIcon.PLUS -> {
                canvas.drawLine(12f, 5f, 12f, 19f, strokePaint)
                canvas.drawLine(5f, 12f, 19f, 12f, strokePaint)
            }
            AppIcon.CLOSE -> {
                canvas.drawLine(6f, 6f, 18f, 18f, strokePaint)
                canvas.drawLine(18f, 6f, 6f, 18f, strokePaint)
            }
            AppIcon.BACK -> {
                canvas.drawLine(19f, 12f, 5f, 12f, strokePaint)
                val p = Path().apply {
                    moveTo(11f, 6f); lineTo(5f, 12f); lineTo(11f, 18f)
                }
                canvas.drawPath(p, strokePaint)
            }
            AppIcon.CHECK -> {
                val p = Path().apply {
                    moveTo(5f, 12.5f); lineTo(9.5f, 17f); lineTo(19f, 7f)
                }
                canvas.drawPath(p, strokePaint)
            }
            AppIcon.CHEVRON_DOWN -> {
                val p = Path().apply { moveTo(6f, 9f); lineTo(12f, 15f); lineTo(18f, 9f) }
                canvas.drawPath(p, strokePaint)
            }
            AppIcon.CHEVRON_UP -> {
                val p = Path().apply { moveTo(6f, 15f); lineTo(12f, 9f); lineTo(18f, 15f) }
                canvas.drawPath(p, strokePaint)
            }
            AppIcon.SEARCH -> {
                canvas.drawCircle(10.5f, 10.5f, 6.2f, strokePaint)
                canvas.drawLine(15.2f, 15.2f, 20f, 20f, strokePaint)
            }
            AppIcon.LAYERS -> {
                val p1 = Path().apply { moveTo(12f, 3f); lineTo(21f, 8f); lineTo(12f, 13f); lineTo(3f, 8f); close() }
                val p2 = Path().apply { moveTo(3f, 12.5f); lineTo(12f, 17.5f); lineTo(21f, 12.5f) }
                val p3 = Path().apply { moveTo(3f, 16.8f); lineTo(12f, 21.3f); lineTo(21f, 16.8f) }
                canvas.drawPath(p1, strokePaint)
                canvas.drawPath(p2, strokePaint)
                canvas.drawPath(p3, strokePaint)
            }
            AppIcon.FIT -> {
                val p = Path().apply {
                    moveTo(4f, 8f); lineTo(4f, 4f); lineTo(8f, 4f)
                    moveTo(16f, 4f); lineTo(20f, 4f); lineTo(20f, 8f)
                    moveTo(20f, 16f); lineTo(20f, 20f); lineTo(16f, 20f)
                    moveTo(8f, 20f); lineTo(4f, 20f); lineTo(4f, 16f)
                }
                canvas.drawPath(p, strokePaint)
                canvas.drawCircle(12f, 12f, 2.2f, fillPaint)
            }
            AppIcon.GPS -> {
                canvas.drawCircle(12f, 12f, 6.5f, strokePaint)
                canvas.drawLine(12f, 2.5f, 12f, 5.5f, strokePaint)
                canvas.drawLine(12f, 18.5f, 12f, 21.5f, strokePaint)
                canvas.drawLine(2.5f, 12f, 5.5f, 12f, strokePaint)
                canvas.drawLine(18.5f, 12f, 21.5f, 12f, strokePaint)
                canvas.drawCircle(12f, 12f, 2.3f, fillPaint)
            }
            AppIcon.PLAY -> {
                val p = Path().apply { moveTo(7f, 5f); lineTo(19f, 12f); lineTo(7f, 19f); close() }
                canvas.drawPath(p, fillPaint)
            }
            AppIcon.PAUSE -> {
                canvas.drawRoundRect(6f, 5f, 10f, 19f, 1.5f, 1.5f, fillPaint)
                canvas.drawRoundRect(14f, 5f, 18f, 19f, 1.5f, 1.5f, fillPaint)
            }
            AppIcon.STOP -> {
                canvas.drawRoundRect(6f, 6f, 18f, 18f, 2f, 2f, fillPaint)
            }
            AppIcon.UNDO -> {
                val p = Path().apply {
                    moveTo(9f, 7f); lineTo(4f, 11f); lineTo(9f, 15f)
                    moveTo(4f, 11f); lineTo(15f, 11f)
                    quadTo(20f, 11f, 20f, 15.5f)
                    quadTo(20f, 19f, 15f, 19f)
                    lineTo(11f, 19f)
                }
                canvas.drawPath(p, strokePaint)
            }
            AppIcon.TRASH -> {
                canvas.drawLine(4f, 6.5f, 20f, 6.5f, strokePaint)
                canvas.drawLine(9.5f, 4f, 14.5f, 4f, strokePaint)
                val box = Path().apply {
                    moveTo(6.5f, 6.5f); lineTo(7.5f, 20f); lineTo(16.5f, 20f); lineTo(17.5f, 6.5f)
                }
                canvas.drawPath(box, strokePaint)
                canvas.drawLine(10f, 10.5f, 10f, 16.5f, strokePaint)
                canvas.drawLine(14f, 10.5f, 14f, 16.5f, strokePaint)
            }
            AppIcon.EDIT -> {
                val p = Path().apply {
                    moveTo(14.5f, 4.5f); lineTo(19.5f, 9.5f); lineTo(8.5f, 20.5f); lineTo(3.5f, 20.5f); lineTo(3.5f, 15.5f); close()
                }
                canvas.drawPath(p, strokePaint)
                canvas.drawLine(12.2f, 6.8f, 17.2f, 11.8f, strokePaint)
            }
            AppIcon.ROUTES -> {
                canvas.drawCircle(6f, 17.5f, 2.5f, strokePaint)
                canvas.drawCircle(18f, 6.5f, 2.5f, strokePaint)
                val p = Path().apply {
                    moveTo(8.5f, 17.5f)
                    cubicTo(15f, 17.5f, 9f, 6.5f, 15.5f, 6.5f)
                }
                canvas.drawPath(p, strokePaint)
            }
            AppIcon.FOLDER -> {
                val p = Path().apply {
                    moveTo(3f, 6.5f); lineTo(9.5f, 6.5f); lineTo(11.5f, 9f); lineTo(21f, 9f)
                    lineTo(21f, 19f); lineTo(3f, 19f); close()
                }
                canvas.drawPath(p, strokePaint)
            }
            AppIcon.USER -> {
                canvas.drawCircle(12f, 8f, 3.6f, strokePaint)
                val p = Path().apply {
                    moveTo(5f, 20f); quadTo(12f, 13.5f, 19f, 20f)
                }
                canvas.drawPath(p, strokePaint)
            }
            AppIcon.BOLT -> {
                val p = Path().apply {
                    moveTo(13.5f, 3f); lineTo(5.5f, 13.5f); lineTo(11.5f, 13.5f)
                    lineTo(10.5f, 21f); lineTo(18.5f, 10.5f); lineTo(12.5f, 10.5f); close()
                }
                canvas.drawPath(p, strokePaint)
            }
            AppIcon.TOOLS -> {
                canvas.drawLine(6.5f, 6.5f, 18.5f, 18.5f, strokePaint)
                canvas.drawCircle(7f, 7f, 2.8f, strokePaint)
                canvas.drawLine(17.5f, 6.5f, 6f, 18f, strokePaint)
            }
            AppIcon.REVERSE -> {
                canvas.drawLine(5f, 8.5f, 18.5f, 8.5f, strokePaint)
                val p1 = Path().apply { moveTo(14.5f, 5f); lineTo(19f, 8.5f); lineTo(14.5f, 12f) }
                canvas.drawPath(p1, strokePaint)
                canvas.drawLine(19f, 15.5f, 5.5f, 15.5f, strokePaint)
                val p2 = Path().apply { moveTo(9.5f, 12f); lineTo(5f, 15.5f); lineTo(9.5f, 19f) }
                canvas.drawPath(p2, strokePaint)
            }
            AppIcon.CAR -> {
                val p = Path().apply {
                    moveTo(4f, 14f); lineTo(5.8f, 8.5f); lineTo(18.2f, 8.5f); lineTo(20f, 14f)
                    lineTo(20f, 17.5f); lineTo(4f, 17.5f); close()
                }
                canvas.drawPath(p, strokePaint)
                canvas.drawCircle(7.5f, 17.5f, 1.8f, fillPaint)
                canvas.drawCircle(16.5f, 17.5f, 1.8f, fillPaint)
            }
            AppIcon.FOOT -> {
                canvas.drawCircle(13f, 5f, 1.9f, fillPaint)
                val p = Path().apply {
                    moveTo(12f, 8f); lineTo(10.5f, 14f); lineTo(7.5f, 20f)
                    moveTo(10.5f, 14f); lineTo(15f, 16.5f); lineTo(16f, 20f)
                    moveTo(8f, 11f); lineTo(12f, 9.5f); lineTo(16f, 12f)
                }
                canvas.drawPath(p, strokePaint)
            }
            AppIcon.BIKE -> {
                canvas.drawCircle(6.2f, 16.5f, 3.3f, strokePaint)
                canvas.drawCircle(17.8f, 16.5f, 3.3f, strokePaint)
                val p = Path().apply {
                    moveTo(6.2f, 16.5f); lineTo(11.5f, 16.5f); lineTo(14.5f, 10f); lineTo(8.8f, 10f); close()
                    moveTo(14.5f, 10f); lineTo(17.8f, 16.5f)
                }
                canvas.drawPath(p, strokePaint)
            }
            AppIcon.STRAIGHT -> {
                canvas.drawCircle(5.5f, 17.5f, 2.2f, fillPaint)
                canvas.drawCircle(18.5f, 6.5f, 2.2f, fillPaint)
                canvas.drawLine(7f, 16f, 17f, 8f, strokePaint)
            }
            AppIcon.BRANCH -> {
                canvas.drawCircle(6f, 18f, 2.2f, strokePaint)
                canvas.drawCircle(6f, 6f, 2.2f, strokePaint)
                canvas.drawCircle(18f, 8f, 2.2f, strokePaint)
                canvas.drawLine(6f, 15.8f, 6f, 8.2f, strokePaint)
                val p = Path().apply {
                    moveTo(6f, 15f); cubicTo(6f, 11f, 18f, 12.5f, 18f, 10.2f)
                }
                canvas.drawPath(p, strokePaint)
            }
            AppIcon.POINTS -> {
                canvas.drawCircle(5.5f, 16f, 2.2f, fillPaint)
                canvas.drawCircle(12f, 8f, 2.2f, fillPaint)
                canvas.drawCircle(18.5f, 14f, 2.2f, fillPaint)
                val p = Path().apply { moveTo(5.5f, 16f); lineTo(12f, 8f); lineTo(18.5f, 14f) }
                canvas.drawPath(p, strokePaint)
            }
            AppIcon.SAVE -> {
                val p = Path().apply {
                    moveTo(5f, 4f); lineTo(16.5f, 4f); lineTo(20f, 7.5f); lineTo(20f, 20f); lineTo(5f, 20f); close()
                }
                canvas.drawPath(p, strokePaint)
                canvas.drawRect(8f, 13.5f, 17f, 20f, strokePaint)
                canvas.drawRect(8.5f, 4f, 14.5f, 8.5f, strokePaint)
            }
            AppIcon.OPEN_FILE -> {
                val p = Path().apply {
                    moveTo(3f, 8f); lineTo(9f, 8f); lineTo(11f, 10.5f); lineTo(20f, 10.5f); lineTo(18.5f, 19.5f); lineTo(3f, 19.5f); close()
                }
                canvas.drawPath(p, strokePaint)
                canvas.drawLine(12f, 3.5f, 12f, 9f, strokePaint)
            }
            AppIcon.MOON -> {
                val p = Path().apply {
                    moveTo(15.5f, 4.5f)
                    cubicTo(9.5f, 5.5f, 6.5f, 12.5f, 10.5f, 17.5f)
                    cubicTo(13.5f, 20.5f, 18f, 19.5f, 19.5f, 17.5f)
                    cubicTo(14.5f, 17.5f, 12.5f, 10f, 15.5f, 4.5f)
                    close()
                }
                canvas.drawPath(p, strokePaint)
            }
            AppIcon.SUN -> {
                canvas.drawCircle(12f, 12f, 4.2f, strokePaint)
                for (deg in 0 until 360 step 45) {
                    val rad = Math.toRadians(deg.toDouble())
                    val x1 = 12f + (6.6f * kotlin.math.cos(rad)).toFloat()
                    val y1 = 12f + (6.6f * kotlin.math.sin(rad)).toFloat()
                    val x2 = 12f + (9.2f * kotlin.math.cos(rad)).toFloat()
                    val y2 = 12f + (9.2f * kotlin.math.sin(rad)).toFloat()
                    canvas.drawLine(x1, y1, x2, y2, strokePaint)
                }
            }
            AppIcon.SPARKLES -> {
                val star = Path().apply {
                    moveTo(12f, 3f); quadTo(12f, 11f, 20f, 12f); quadTo(12f, 13f, 12f, 21f)
                    quadTo(12f, 13f, 4f, 12f); quadTo(12f, 11f, 12f, 3f); close()
                }
                canvas.drawPath(star, strokePaint)
            }
            AppIcon.COPY -> {
                canvas.drawRoundRect(8.5f, 8.5f, 19.5f, 19.5f, 2f, 2f, strokePaint)
                val p = Path().apply {
                    moveTo(15.5f, 8.5f); lineTo(15.5f, 5f); lineTo(5f, 5f); lineTo(5f, 15.5f); lineTo(8.5f, 15.5f)
                }
                canvas.drawPath(p, strokePaint)
            }
            AppIcon.EXTERNAL -> {
                val box = Path().apply {
                    moveTo(13f, 5f); lineTo(19f, 5f); lineTo(19f, 11f)
                    moveTo(19f, 5f); lineTo(11f, 13f)
                    moveTo(17f, 14f); lineTo(17f, 19f); lineTo(5f, 19f); lineTo(5f, 7f); lineTo(10f, 7f)
                }
                canvas.drawPath(box, strokePaint)
            }
            AppIcon.LIST_CHECK -> {
                canvas.drawLine(10f, 7f, 20f, 7f, strokePaint)
                canvas.drawLine(10f, 12f, 20f, 12f, strokePaint)
                canvas.drawLine(10f, 17f, 20f, 17f, strokePaint)
                canvas.drawCircle(5.5f, 7f, 1.5f, fillPaint)
                canvas.drawCircle(5.5f, 12f, 1.5f, fillPaint)
                canvas.drawCircle(5.5f, 17f, 1.5f, fillPaint)
            }
            AppIcon.CHEVRON_RIGHT -> {
                val p = Path().apply { moveTo(9f, 6f); lineTo(15f, 12f); lineTo(9f, 18f) }
                canvas.drawPath(p, strokePaint)
            }
            AppIcon.MORE -> {
                canvas.drawCircle(12f, 6f, 1.7f, fillPaint)
                canvas.drawCircle(12f, 12f, 1.7f, fillPaint)
                canvas.drawCircle(12f, 18f, 1.7f, fillPaint)
            }
            AppIcon.SHIELD -> {
                val p = Path().apply {
                    moveTo(12f, 3f); lineTo(19f, 6.2f); lineTo(19f, 11.5f)
                    cubicTo(19f, 16.2f, 15.8f, 19.6f, 12f, 21f)
                    cubicTo(8.2f, 19.6f, 5f, 16.2f, 5f, 11.5f)
                    lineTo(5f, 6.2f); close()
                }
                canvas.drawPath(p, strokePaint)
                val chk = Path().apply { moveTo(9f, 12f); lineTo(11.2f, 14.2f); lineTo(15.5f, 9.8f) }
                canvas.drawPath(chk, strokePaint)
            }
            AppIcon.WIFI -> {
                canvas.drawCircle(12f, 18.2f, 1.6f, fillPaint)
                val p1 = Path().apply { moveTo(8.5f, 15f); quadTo(12f, 12f, 15.5f, 15f) }
                val p2 = Path().apply { moveTo(5.8f, 12f); quadTo(12f, 7f, 18.2f, 12f) }
                val p3 = Path().apply { moveTo(3.2f, 9f); quadTo(12f, 2.2f, 20.8f, 9f) }
                canvas.drawPath(p1, strokePaint)
                canvas.drawPath(p2, strokePaint)
                canvas.drawPath(p3, strokePaint)
            }
            AppIcon.BELL -> {
                val body = Path().apply {
                    moveTo(6f, 16.5f); lineTo(18f, 16.5f)
                    moveTo(7.5f, 16.5f); lineTo(7.5f, 11f)
                    cubicTo(7.5f, 7.2f, 9.4f, 5f, 12f, 5f)
                    cubicTo(14.6f, 5f, 16.5f, 7.2f, 16.5f, 11f)
                    lineTo(16.5f, 16.5f)
                }
                val clapper = Path().apply { moveTo(10f, 16.8f); quadTo(12f, 20.5f, 14f, 16.8f) }
                canvas.drawLine(12f, 3.2f, 12f, 5f, strokePaint)
                canvas.drawPath(body, strokePaint)
                canvas.drawPath(clapper, strokePaint)
            }
            AppIcon.MENU -> {
                canvas.drawLine(4f, 6.5f, 20f, 6.5f, strokePaint)
                canvas.drawLine(4f, 12f, 20f, 12f, strokePaint)
                canvas.drawLine(4f, 17.5f, 20f, 17.5f, strokePaint)
            }
            AppIcon.SCISSORS -> {
                canvas.drawCircle(6f, 6f, 3f, strokePaint)
                canvas.drawCircle(6f, 18f, 3f, strokePaint)
                canvas.drawLine(20f, 4f, 8.12f, 15.88f, strokePaint)
                canvas.drawLine(14.47f, 14.48f, 20f, 20f, strokePaint)
                canvas.drawLine(8.12f, 8.12f, 12f, 12f, strokePaint)
            }
            AppIcon.PIN -> {
                val p = Path().apply {
                    moveTo(4f, 10f)
                    arcTo(RectF(4f, 2f, 20f, 18f), 180f, 180f, false)
                    cubicTo(20f, 15f, 12f, 21.5f, 12f, 21.5f)
                    cubicTo(12f, 21.5f, 4f, 15f, 4f, 10f)
                    close()
                }
                canvas.drawPath(p, strokePaint)
                canvas.drawCircle(12f, 10f, 3f, strokePaint)
            }
        }
        canvas.restore()
    }

    override fun setTint(tintColor: Int) {
        this.tintColor = tintColor
        invalidateSelf()
    }

    override fun setAlpha(alpha: Int) {
        strokePaint.alpha = alpha
        fillPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        strokePaint.colorFilter = colorFilter
        fillPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java", ReplaceWith("PixelFormat.TRANSLUCENT"))
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * Reusable native Android View/Drawable builders matching our Dark/Light design tokens.
 */
object UiKit {
    // ---- Design tokens: every control snaps to these so screens stay visually consistent ----
    const val WHITE = 0xFFFFFFFF.toInt()
    const val RADIUS_SM = 10f
    const val RADIUS_MD = 14f
    const val RADIUS_PILL = 999f
    const val HEIGHT_SM = 32f
    const val HEIGHT_MD = 38f
    const val HEIGHT_LG = 46f

    /** Snaps an arbitrary corner radius to the shared radius scale. */
    fun snapRadius(r: Float): Float = when {
        r >= 40f -> RADIUS_PILL
        r <= 10f -> RADIUS_SM
        else -> RADIUS_MD
    }

    /** Snaps fractional text sizes (11.8sp, 12.2sp...) to whole steps of the type scale. */
    fun snapText(sp: Float): Float = kotlin.math.round(sp).coerceIn(11f, 22f)

    /** Mixes a color toward white (f > 0) or black (f < 0) while keeping its alpha. */
    fun shade(color: Int, f: Float): Int {
        val a = Color.alpha(color)
        fun ch(c: Int): Int = if (f >= 0f) (c + (255 - c) * f).toInt() else (c * (1f + f)).toInt()
        return Color.argb(a, ch(Color.red(color)), ch(Color.green(color)), ch(Color.blue(color)))
    }

    fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    /** Soft colored drop shadow (API 28+); older devices keep the neutral default shadow. */
    fun applyShadow(view: View, color: Int, elevationDp: Float) {
        view.elevation = dpF(view.context, elevationDp)
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            view.outlineSpotShadowColor = color
            view.outlineAmbientShadowColor = color
        }
    }

    /** Vertical gradient pill/box used for primary (filled) actions. */
    fun gradientBox(ctx: Context, color: Int, radiusDp: Float): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(shade(color, 0.10f), shade(color, -0.06f))).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpF(ctx, radiusDp)
        }

    // ---- Typography: Inter (variable, assets/fonts/inter.ttf) on API 26+, system sans below ----
    private var fontRegular: Typeface? = null
    private var fontMedium: Typeface? = null
    private var fontBold: Typeface? = null

    /** Loads the bundled Inter weights once; safe to call repeatedly. */
    fun initFonts(ctx: Context) {
        if (fontRegular != null || android.os.Build.VERSION.SDK_INT < 26) return
        try {
            fun weight(w: Int): Typeface? = Typeface.Builder(ctx.assets, "fonts/inter.ttf")
                .setFontVariationSettings("'wght' $w").build()
            fontRegular = weight(400)
            fontMedium = weight(560)
            fontBold = weight(700)
        } catch (_: Throwable) {
            fontRegular = null; fontMedium = null; fontBold = null
        }
    }

    /** Drop-in for Typeface.create("sans-serif-medium", style): BOLD -> Inter Bold, else Inter Medium. */
    fun font(style: Int): Typeface =
        if (style and Typeface.BOLD != 0) fontBold ?: Typeface.create("sans-serif-medium", Typeface.BOLD)
        else fontMedium ?: Typeface.create("sans-serif-medium", Typeface.NORMAL)

    /**
     * Gives every TextView under [root] without an explicit typeface the regular Inter weight,
     * now and whenever views are added later (screens are rebuilt on every render).
     */
    fun installFontWalker(root: View) {
        val regular = fontRegular ?: return
        fun walk(v: View) {
            if (v is TextView && (v.typeface == null || v.typeface == Typeface.DEFAULT)) v.typeface = regular
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        root.viewTreeObserver.addOnGlobalLayoutListener { walk(root) }
    }

    // ---- Contrast (WCAG) ----
    private fun luminance(c: Int): Double {
        fun ch(x: Int): Double { val v = x / 255.0; return if (v <= 0.03928) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4) }
        return 0.2126 * ch(Color.red(c)) + 0.7152 * ch(Color.green(c)) + 0.0722 * ch(Color.blue(c))
    }

    fun contrast(a: Int, b: Int): Double {
        val la = luminance(a); val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    /** Darkens [fill] in small steps until white text on it reaches [min] contrast (4.5 = WCAG AA). */
    fun readableUnderWhite(fill: Int, min: Double = 4.5): Int {
        var c = fill
        var guard = 0
        while (contrast(c, WHITE) < min && guard++ < 20) c = shade(c, -0.06f)
        return c
    }

    fun dp(ctx: Context, v: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics).toInt()

    fun dpF(ctx: Context, v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics)

    fun roundBox(
        ctx: Context,
        fillColor: Int,
        radiusDp: Float = 14f,
        strokeColor: Int = 0,
        strokeDp: Float = 1f
    ): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpF(ctx, radiusDp)
            setColor(fillColor)
            if (strokeColor != 0 && strokeDp > 0f) {
                setStroke(maxOf(1, dp(ctx, strokeDp)), strokeColor)
            }
        }
    }

    fun rippleBox(
        ctx: Context,
        fillColor: Int,
        rippleColor: Int,
        radiusDp: Float = 12f,
        strokeColor: Int = 0,
        strokeDp: Float = 1f
    ): Drawable {
        val bg = roundBox(ctx, fillColor, radiusDp, strokeColor, strokeDp)
        return RippleDrawable(ColorStateList.valueOf(rippleColor), bg, null)
    }

    fun sheetBox(ctx: Context, fillColor: Int, topRadiusDp: Float = 20f, strokeColor: Int = 0): GradientDrawable {
        val r = dpF(ctx, topRadiusDp)
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            setColor(fillColor)
            if (strokeColor != 0) setStroke(maxOf(1, dp(ctx, 1f)), strokeColor)
        }
    }

    fun attachPressSpring(view: View, pressedScale: Float = 0.95f) {
        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(pressedScale)
                        .scaleY(pressedScale)
                        .setDuration(90L)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(170L)
                        .setInterpolator(OvershootInterpolator(1.6f))
                        .start()
                }
            }
            false
        }
    }

    fun startPulseLoop(dotView: View) {
        val anim = ObjectAnimator.ofPropertyValuesHolder(
            dotView,
            PropertyValuesHolder.ofFloat("alpha", 1f, 0.35f),
            PropertyValuesHolder.ofFloat("scaleX", 1f, 1.32f),
            PropertyValuesHolder.ofFloat("scaleY", 1f, 1.32f)
        ).apply {
            duration = 850L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
        }
        anim.start()
    }

    fun makeChipButton(
        ctx: Context,
        palette: ThemePalette,
        label: String,
        icon: AppIcon? = null,
        fillColor: Int = palette.cardElevated,
        textColor: Int = palette.text,
        strokeColor: Int = palette.border,
        radiusDp: Float = 12f,
        padHDp: Float = 12f,
        padVDp: Float = 8f,
        textSp: Float = 13f,
        onClick: (() -> Unit)? = null
    ): LinearLayout {
        // Callers pass many slightly different sizes; snap them to shared tokens.
        val radius = snapRadius(radiusDp)
        val sp = snapText(textSp)
        val compact = padVDp <= 5.5f
        val minH = when {
            compact -> HEIGHT_SM
            padVDp <= 7f -> HEIGHT_MD
            else -> HEIGHT_LG
        }
        val padH = if (compact) 10f else maxOf(12f, kotlin.math.round(padHDp / 2f) * 2f)
        // Primary = solid colored fill with white label; tonal = soft fill with a colored outline.
        val isPrimary = textColor == WHITE && Color.alpha(fillColor) > 0 && fillColor != palette.card &&
            fillColor != palette.cardElevated && fillColor != palette.surface
        val isTonal = !isPrimary && strokeColor != 0 && strokeColor == textColor
        // A "primary" style call with a neutral fill (disabled state) would put white text on a
        // light card in the light theme; fall back to the muted text color there.
        val fg = if (!isPrimary && textColor == WHITE && Color.alpha(fillColor) > 0 && contrast(fillColor, WHITE) < 3.0)
            palette.textMuted else textColor
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = when {
                isPrimary -> RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), gradientBox(ctx, readableUnderWhite(fillColor), radius), null)
                isTonal -> rippleBox(ctx, fillColor, palette.ripple, radius, withAlpha(strokeColor, 0x59), 1f)
                else -> rippleBox(ctx, fillColor, palette.ripple, radius, strokeColor, 1f)
            }
            if (isPrimary) applyShadow(this, fillColor, if (compact) 2f else 4f)
            minimumHeight = dp(ctx, minH)
            setPadding(dp(ctx, padH), dp(ctx, 4f), dp(ctx, padH), dp(ctx, 4f))
            isClickable = true
            isFocusable = true

            if (icon != null) {
                val iv = ImageView(ctx).apply {
                    setImageDrawable(VectorIconDrawable(icon, fg, if (isPrimary) 2.2f else 2.0f))
                }
                val s = dp(ctx, if (compact) 15f else 17f)
                val lp = LinearLayout.LayoutParams(s, s).apply {
                    if (label.isNotEmpty()) marginEnd = dp(ctx, if (compact) 5f else 7f)
                }
                addView(iv, lp)
            }

            if (label.isNotEmpty()) {
                val tv = TextView(ctx).apply {
                    text = label
                    setTextColor(fg)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
                    typeface = UiKit.font(if (isPrimary) Typeface.BOLD else Typeface.NORMAL)
                    letterSpacing = 0.01f
                    includeFontPadding = false
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                addView(tv)
            }

            if (label.isEmpty() && icon != null) contentDescription = icon.spokenLabel()
            if (onClick != null) setOnClickListener { onClick() }
            attachPressSpring(this, 0.95f)
        }
    }

    fun makeCircleIconButton(
        ctx: Context,
        palette: ThemePalette,
        icon: AppIcon,
        sizeDp: Float = 42f,
        fillColor: Int = palette.surface,
        iconColor: Int = palette.text,
        strokeColor: Int = palette.border,
        radiusDp: Float = 999f,
        onClick: () -> Unit
    ): FrameLayout {
        val sz = dp(ctx, sizeDp)
        val radius = snapRadius(radiusDp)
        // A visible fill + outline means a floating map control: lift it with a soft shadow.
        val floating = Color.alpha(fillColor) > 0 && strokeColor != 0
        return FrameLayout(ctx).apply {
            layoutParams = ViewGroup.LayoutParams(sz, sz)
            background = rippleBox(ctx, fillColor, palette.ripple, radius,
                if (floating) withAlpha(strokeColor, 0x80) else strokeColor, 1f)
            if (floating) applyShadow(this, if (palette.isDark) 0xFF000000.toInt() else 0xFF0F172A.toInt(), 5f)
            isClickable = true
            isFocusable = true
            val iconSz = dp(ctx, sizeDp * 0.46f)
            val iv = ImageView(ctx).apply {
                setImageDrawable(VectorIconDrawable(icon, iconColor, 2.0f))
            }
            addView(iv, FrameLayout.LayoutParams(iconSz, iconSz, Gravity.CENTER))
            contentDescription = icon.spokenLabel()
            setOnClickListener { onClick() }
            attachPressSpring(this, 0.92f)
            if (sizeDp < 48f) expandTouchTarget(this, 48f)
        }
    }

    fun makeStyledSlider(
        ctx: Context,
        palette: ThemePalette,
        minVal: Int,
        maxVal: Int,
        currentVal: Int,
        tintColor: Int = palette.accent,
        onChanged: (Int) -> Unit,
        onStopTracking: ((Int) -> Unit)? = null
    ): SeekBar {
        val safeMax = maxOf(1, maxVal - minVal)
        val initProg = (currentVal - minVal).coerceIn(0, safeMax)
        return SeekBar(ctx).apply {
            max = safeMax
            progress = initProg
            progressTintList = ColorStateList.valueOf(tintColor)
            thumbTintList = ColorStateList.valueOf(tintColor)
            progressBackgroundTintList = ColorStateList.valueOf(palette.border)
            splitTrack = false
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, prog: Int, fromUser: Boolean) {
                    if (fromUser) onChanged(minVal + prog)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {
                    sb?.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    val v = minVal + (sb?.progress ?: initProg)
                    onStopTracking?.invoke(v)
                }
            })
        }
    }

    fun makeBadge(
        ctx: Context,
        textStr: String,
        bgColor: Int,
        textColor: Int,
        radiusDp: Float = 8f
    ): TextView {
        return TextView(ctx).apply {
            text = textStr
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = UiKit.font(Typeface.BOLD)
            letterSpacing = 0.03f
            includeFontPadding = false
            // White badge text needs a fill dark enough to read (bright accents in the dark theme).
            background = roundBox(ctx, if (textColor == WHITE) readableUnderWhite(bgColor) else bgColor,
                if (radiusDp >= 8f) RADIUS_PILL else radiusDp)
            setPadding(dp(ctx, 8f), dp(ctx, 4f), dp(ctx, 8f), dp(ctx, 4f))
            maxLines = 1
        }
    }

    fun makeEditText(
        ctx: Context,
        palette: ThemePalette,
        hintText: String,
        initial: String = "",
        singleLine: Boolean = true,
        inputTypeFlags: Int = InputType.TYPE_CLASS_TEXT
    ): EditText {
        return EditText(ctx).apply {
            hint = hintText
            setText(initial)
            setTextColor(palette.text)
            setHintTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            isSingleLine = singleLine
            inputType = inputTypeFlags
            // Accent outline while focused so the active field is obvious.
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused),
                    roundBox(ctx, palette.bg, RADIUS_MD, palette.accent, 1.5f))
                addState(intArrayOf(), roundBox(ctx, palette.bg, RADIUS_MD, palette.border, 1f))
            }
            minimumHeight = dp(ctx, HEIGHT_LG)
            setPadding(dp(ctx, 14f), dp(ctx, 11f), dp(ctx, 14f), dp(ctx, 11f))
        }
    }

    fun makeDivider(ctx: Context, palette: ThemePalette, verticalMarginDp: Float = 8f): View {
        return View(ctx).apply {
            setBackgroundColor(palette.border)
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxOf(1, dp(ctx, 0.7f))).apply {
                topMargin = dp(ctx, verticalMarginDp)
                bottomMargin = dp(ctx, verticalMarginDp)
            }
            layoutParams = lp
        }
    }

    /** Modern Material 3 single-line/two-line clickable Settings list item. */
    fun makeSettingsRow(
        ctx: Context,
        palette: ThemePalette,
        icon: AppIcon,
        title: String,
        subtitle: String = "",
        trailingValue: String = "",
        iconTint: Int = palette.accent,
        showChevron: Boolean = true,
        onClick: () -> Unit
    ): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = RippleDrawable(ColorStateList.valueOf(palette.ripple), null, roundBox(ctx, UiKit.WHITE, 12f))
            setPadding(dp(ctx, 14f), dp(ctx, 11f), dp(ctx, 14f), dp(ctx, 11f))
            isClickable = true
            isFocusable = true

            val badge = FrameLayout(ctx).apply {
                background = roundBox(ctx, withAlpha(iconTint, 0x26), 12f, withAlpha(iconTint, 0x33), 1f)
                addView(ImageView(ctx).apply {
                    setImageDrawable(VectorIconDrawable(icon, iconTint, 2.0f))
                }, FrameLayout.LayoutParams(dp(ctx, 19f), dp(ctx, 19f), Gravity.CENTER))
            }
            addView(badge, LinearLayout.LayoutParams(dp(ctx, 38f), dp(ctx, 38f)).apply { marginEnd = dp(ctx, 13f) })

            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(ctx).apply {
                    text = title
                    setTextColor(palette.text)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = UiKit.font(Typeface.NORMAL)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                if (subtitle.isNotBlank()) {
                    addView(TextView(ctx).apply {
                        text = subtitle
                        setTextColor(palette.textMuted)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setLineSpacing(0f, 1.08f)
                    })
                }
            }
            addView(col)

            if (trailingValue.isNotBlank()) {
                addView(TextView(ctx).apply {
                    text = trailingValue
                    setTextColor(palette.accent)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = UiKit.font(Typeface.BOLD)
                    maxLines = 1
                    setPadding(dp(ctx, 6f), 0, dp(ctx, 4f), 0)
                })
            }
            if (showChevron) {
                addView(ImageView(ctx).apply {
                    setImageDrawable(VectorIconDrawable(AppIcon.CHEVRON_RIGHT, palette.textMuted, 2.0f))
                }, LinearLayout.LayoutParams(dp(ctx, 18f), dp(ctx, 18f)))
            }
            setOnClickListener { onClick() }
        }
    }

    /**
     * Settings row with a trailing on/off switch. The whole row is the touch target;
     * [onChanged] fires after the knob animation so a full UI rebuild does not cut it off.
     */
    fun makeToggleRow(
        ctx: Context,
        palette: ThemePalette,
        icon: AppIcon,
        title: String,
        subtitle: String = "",
        checked: Boolean,
        iconTint: Int = palette.accent,
        onChanged: (Boolean) -> Unit
    ): LinearLayout {
        val sw = ToggleSwitchView(ctx, palette, checked)
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = RippleDrawable(ColorStateList.valueOf(palette.ripple), null, roundBox(ctx, WHITE, 12f))
            setPadding(dp(ctx, 14f), dp(ctx, 11f), dp(ctx, 12f), dp(ctx, 11f))
            isClickable = true
            isFocusable = true

            val badge = FrameLayout(ctx).apply {
                background = roundBox(ctx, withAlpha(iconTint, 0x26), 12f, withAlpha(iconTint, 0x33), 1f)
                addView(ImageView(ctx).apply {
                    setImageDrawable(VectorIconDrawable(icon, iconTint, 2.0f))
                }, FrameLayout.LayoutParams(dp(ctx, 19f), dp(ctx, 19f), Gravity.CENTER))
            }
            addView(badge, LinearLayout.LayoutParams(dp(ctx, 38f), dp(ctx, 38f)).apply { marginEnd = dp(ctx, 13f) })

            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(ctx).apply {
                    text = title
                    setTextColor(palette.text)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = UiKit.font(Typeface.NORMAL)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                if (subtitle.isNotBlank()) {
                    addView(TextView(ctx).apply {
                        text = subtitle
                        setTextColor(palette.textMuted)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    })
                }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(ctx, 10f) })

            addView(sw, LinearLayout.LayoutParams(dp(ctx, 52f), dp(ctx, 32f)))

            fun describe(on: Boolean) { contentDescription = "$title, ${if (on) "açıq" else "bağlı"}" }
            describe(checked)
            setOnClickListener {
                val next = !sw.isChecked
                describe(next)
                sw.setChecked(next, animate = true)
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                postDelayed({ onChanged(next) }, 180L)
            }
        }
    }

    /**
     * Wraps [card] so dragging it left reveals a red "Sil" backdrop; releasing past 35% of the width
     * slides it out and calls [onDelete]. Taps and long-presses keep working, and the card keeps its
     * press-spring feedback (this listener replaces [attachPressSpring] on the card).
     */
    fun wrapSwipeToDelete(ctx: Context, palette: ThemePalette, card: View, onDelete: () -> Unit): FrameLayout {
        val holder = FrameLayout(ctx)
        val backdrop = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            background = gradientBox(ctx, palette.danger, RADIUS_MD + 2f)
            setPadding(0, 0, dp(ctx, 22f), 0)
            alpha = 0f
            addView(ImageView(ctx).apply {
                setImageDrawable(VectorIconDrawable(AppIcon.TRASH, WHITE, 2.2f))
            }, LinearLayout.LayoutParams(dp(ctx, 20f), dp(ctx, 20f)).apply { marginEnd = dp(ctx, 7f) })
            addView(TextView(ctx).apply {
                text = "Sil"
                setTextColor(WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = UiKit.font(Typeface.BOLD)
            })
        }
        holder.addView(backdrop, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        holder.addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val slop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var dragging = false
        var armed = false
        card.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    dragging = false
                    armed = false
                    v.animate().cancel()
                    v.animate().scaleX(0.985f).scaleY(0.985f).setDuration(90L).setInterpolator(DecelerateInterpolator()).start()
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (!dragging && dx < -slop && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.5f) {
                        dragging = true
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        v.cancelLongPress()
                        v.isPressed = false
                        v.animate().cancel()
                        v.scaleX = 1f
                        v.scaleY = 1f
                    }
                    if (dragging) {
                        val w = v.width.coerceAtLeast(1)
                        v.translationX = minOf(0f, dx)
                        backdrop.alpha = (kotlin.math.abs(v.translationX) / (w * 0.3f)).coerceIn(0f, 1f)
                        val nowArmed = kotlin.math.abs(v.translationX) > w * 0.35f
                        if (nowArmed != armed) {
                            armed = nowArmed
                            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        }
                        true
                    } else false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        dragging = false
                        val w = v.width.toFloat()
                        if (ev.actionMasked == MotionEvent.ACTION_UP && armed) {
                            v.animate().translationX(-w).alpha(0f).setDuration(160L)
                                .setInterpolator(DecelerateInterpolator()).withEndAction { onDelete() }.start()
                        } else {
                            v.animate().translationX(0f).setDuration(220L).setInterpolator(OvershootInterpolator(1.2f)).start()
                            backdrop.animate().alpha(0f).setDuration(200L).start()
                        }
                        true
                    } else {
                        v.animate().cancel()
                        v.animate().scaleX(1f).scaleY(1f).setDuration(170L).setInterpolator(OvershootInterpolator(1.6f)).start()
                        false
                    }
                }
                else -> false
            }
        }
        return holder
    }

    /** Fades and lifts [views] in one after another (first 8 staggered, the rest together). */
    fun staggerIn(views: List<View>) {
        views.forEachIndexed { i, v ->
            v.alpha = 0f
            v.translationY = dpF(v.context, 12f)
            v.animate().alpha(1f).translationY(0f)
                .setStartDelay(minOf(i, 8) * 35L)
                .setDuration(220L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
    }

    /**
     * Grows [view]'s touch area to at least [minDp] square without changing its size or layout,
     * by registering a TouchDelegate on its parent (re-measured on every layout).
     */
    fun expandTouchTarget(view: View, minDp: Float) {
        view.addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ ->
            val parent = v.parent as? ViewGroup ?: return@addOnLayoutChangeListener
            val min = dp(v.context, minDp)
            val padX = maxOf(0, (min - (r - l)) / 2)
            val padY = maxOf(0, (min - (b - t)) / 2)
            val rect = Rect(l - padX, t - padY, r + padX, b + padY)
            val multi = parent.touchDelegate as? MultiTouchDelegate
                ?: MultiTouchDelegate(parent).also { parent.touchDelegate = it }
            multi.put(v, rect)
        }
    }

    /** Dismissible one-time hint card: tinted icon, title, body, close button. */
    fun makeTipCard(ctx: Context, palette: ThemePalette, icon: AppIcon, title: String, body: String, onDismiss: () -> Unit): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            background = roundBox(ctx, withAlpha(palette.info, 0x1A), RADIUS_MD + 2f, withAlpha(palette.info, 0x40), 1f)
            setPadding(dp(ctx, 12f), dp(ctx, 12f), dp(ctx, 6f), dp(ctx, 12f))
            addView(FrameLayout(ctx).apply {
                background = roundBox(ctx, withAlpha(palette.info, 0x2E), 10f)
                addView(ImageView(ctx).apply {
                    setImageDrawable(VectorIconDrawable(icon, palette.info, 2.1f))
                }, FrameLayout.LayoutParams(dp(ctx, 17f), dp(ctx, 17f), Gravity.CENTER))
            }, LinearLayout.LayoutParams(dp(ctx, 32f), dp(ctx, 32f)).apply { marginEnd = dp(ctx, 11f) })
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(ctx).apply {
                    text = title
                    setTextColor(palette.text)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    typeface = UiKit.font(Typeface.BOLD)
                })
                addView(TextView(ctx).apply {
                    text = body
                    setTextColor(palette.textMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setLineSpacing(0f, 1.12f)
                    setPadding(0, dp(ctx, 2f), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(makeCircleIconButton(ctx, palette, AppIcon.CLOSE, 30f, 0, palette.textMuted, 0) {
                animate().alpha(0f).translationX(dpF(ctx, 24f)).setDuration(160L).withEndAction { onDismiss() }.start()
            })
        }
    }

    /** Compact metric tile: tinted icon, bold value, muted caption. */
    fun makeStatTile(ctx: Context, palette: ThemePalette, icon: AppIcon, value: String, caption: String, tint: Int = palette.accent): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBox(ctx, palette.cardElevated, RADIUS_MD, palette.border, 1f)
            setPadding(dp(ctx, 11f), dp(ctx, 10f), dp(ctx, 11f), dp(ctx, 10f))
            addView(FrameLayout(ctx).apply {
                background = roundBox(ctx, withAlpha(tint, 0x26), 9f)
                addView(ImageView(ctx).apply {
                    setImageDrawable(VectorIconDrawable(icon, tint, 2.1f))
                }, FrameLayout.LayoutParams(dp(ctx, 15f), dp(ctx, 15f), Gravity.CENTER))
            }, LinearLayout.LayoutParams(dp(ctx, 26f), dp(ctx, 26f)).apply { bottomMargin = dp(ctx, 8f) })
            addView(TextView(ctx).apply {
                text = value
                setTextColor(palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = UiKit.font(Typeface.BOLD)
                includeFontPadding = false
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            addView(TextView(ctx).apply {
                text = caption
                setTextColor(palette.textMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                maxLines = 1
                setPadding(0, dp(ctx, 3f), 0, 0)
            })
        }
    }

    /** Route tag colors; 0 means "theme accent". */
    val ROUTE_COLORS: List<Pair<Int, String>> = listOf(
        0 to "Standart",
        0xFF3B82F6.toInt() to "Mavi",
        0xFF8B5CF6.toInt() to "Bənövşəyi",
        0xFFEC4899.toInt() to "Çəhrayı",
        0xFFF97316.toInt() to "Narıncı",
        0xFFEAB308.toInt() to "Sarı",
        0xFF14B8A6.toInt() to "Firuzəyi",
        0xFFEF4444.toInt() to "Qırmızı"
    )

    /** Bottom sheet with a 4x2 grid of color swatches; the current one is ringed and checked. */
    fun showColorPicker(ctx: Context, palette: ThemePalette, title: String, current: Int, onPick: (Int) -> Unit) {
        lateinit var dlg: Dialog
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(makeDialogTitle(ctx, palette, AppIcon.SPARKLES, palette.purple, title))
        val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(ctx, 16f), 0, dp(ctx, 4f)) }
        ROUTE_COLORS.chunked(4).forEach { rowItems ->
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            rowItems.forEach { (c, name) ->
                val color = if (c == 0) palette.accent else c
                val sel = c == current
                val cell = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    isClickable = true
                    isFocusable = true
                    contentDescription = name + if (sel) ", seçilib" else ""
                    background = RippleDrawable(ColorStateList.valueOf(palette.ripple), null, roundBox(ctx, WHITE, RADIUS_MD))
                    setPadding(0, dp(ctx, 8f), 0, dp(ctx, 8f))
                    addView(FrameLayout(ctx).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            colors = intArrayOf(shade(color, 0.15f), shade(color, -0.08f))
                            if (sel) setStroke(dp(ctx, 3f), palette.text)
                        }
                        if (sel) addView(ImageView(ctx).apply {
                            setImageDrawable(VectorIconDrawable(AppIcon.CHECK, WHITE, 3f))
                        }, FrameLayout.LayoutParams(dp(ctx, 20f), dp(ctx, 20f), Gravity.CENTER))
                    }, LinearLayout.LayoutParams(dp(ctx, 44f), dp(ctx, 44f)))
                    addView(TextView(ctx).apply {
                        text = name
                        setTextColor(if (sel) palette.text else palette.textMuted)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        setPadding(0, dp(ctx, 5f), 0, 0)
                    })
                    setOnClickListener {
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        dlg.dismiss()
                        onPick(c)
                    }
                }
                row.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            grid.addView(row)
        }
        box.addView(grid)
        dlg = createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    /** Rounded card that groups sheet rows (action, choice and route menus all use it). */
    fun makeSheetGroup(ctx: Context, palette: ThemePalette): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = roundBox(ctx, palette.card, RADIUS_MD + 4f, palette.border, 1f)
        setPadding(dp(ctx, 4f), dp(ctx, 6f), dp(ctx, 4f), dp(ctx, 6f))
    }

    /** Appends [row] to a [makeSheetGroup] card, with a hairline divider between rows. */
    fun addToGroup(ctx: Context, palette: ThemePalette, group: LinearLayout, row: View) {
        if (group.childCount > 0) group.addView(makeDivider(ctx, palette, 2f))
        group.addView(row)
    }

    /** One entry of [showActionSheet]. */
    data class SheetAction(
        val icon: AppIcon,
        val title: String,
        val subtitle: String = "",
        val tint: Int? = null,
        val onClick: () -> Unit
    )

    /** Bottom sheet listing secondary actions as icon rows; tapping a row dismisses and runs it. */
    fun showActionSheet(ctx: Context, palette: ThemePalette, title: String, subtitle: String?, actions: List<SheetAction>, icon: AppIcon? = null) {
        lateinit var dlg: Dialog
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(makeModalHeader(ctx, palette, title, subtitle, icon), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(ctx, 10f) })
        val list = makeSheetGroup(ctx, palette)
        actions.forEach { a ->
            addToGroup(ctx, palette, list, makeSettingsRow(ctx, palette, a.icon, a.title, a.subtitle, "", a.tint ?: palette.accent, true) {
                dlg.dismiss()
                a.onClick()
            })
        }
        box.addView(list)
        dlg = createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    /**
     * Connected pill of equal-width segments with a sliding gradient indicator.
     * [onSelect] fires after the slide so a following UI rebuild does not cut the animation.
     */
    fun makeSegmentedControl(
        ctx: Context,
        palette: ThemePalette,
        items: List<Pair<AppIcon?, String>>,
        selectedIdx: Int,
        compact: Boolean = false,
        onSelect: (Int) -> Unit
    ): FrameLayout {
        val pad = dp(ctx, 3f)
        val labels = ArrayList<TextView>()
        val icons = ArrayList<VectorIconDrawable?>()
        var current = selectedIdx.coerceIn(0, items.size - 1)
        val selFill = readableUnderWhite(palette.accent)
        val indicator = View(ctx).apply {
            background = gradientBox(ctx, selFill, RADIUS_PILL)
            applyShadow(this, selFill, 2f)
        }
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val root = object : FrameLayout(ctx) {
            override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
                super.onSizeChanged(w, h, ow, oh)
                val segW = (w - pad * 2) / items.size
                // Resize the indicator outside the current layout pass.
                post {
                    indicator.layoutParams = LayoutParams(segW, h - pad * 2).apply { leftMargin = pad; topMargin = pad }
                    indicator.translationX = (segW * current).toFloat()
                }
            }
        }
        root.background = roundBox(ctx, palette.cardElevated, RADIUS_PILL, palette.border, 1f)
        root.minimumHeight = dp(ctx, if (compact) HEIGHT_MD else HEIGHT_LG)
        root.addView(indicator, FrameLayout.LayoutParams(0, 0))
        root.addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
            setMargins(pad, pad, pad, pad)
        })

        fun paint(sel: Int) {
            labels.forEachIndexed { i, tv ->
                val c = if (i == sel) WHITE else palette.textMuted
                tv.setTextColor(c)
                tv.typeface = UiKit.font(if (i == sel) Typeface.BOLD else Typeface.NORMAL)
                icons[i]?.setTint(c)
            }
        }

        items.forEachIndexed { i, (ic, label) ->
            // Icon and label are grouped and centered together (a compound drawable would
            // pin the icon to the segment's left edge, away from its label).
            val seg = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(dp(ctx, 6f), 0, dp(ctx, 6f), 0)
                isClickable = true
                isFocusable = true
                contentDescription = label
                background = RippleDrawable(ColorStateList.valueOf(palette.ripple), null, roundBox(ctx, WHITE, RADIUS_PILL))
            }
            if (ic != null) {
                val d = VectorIconDrawable(ic, palette.textMuted, 2.1f)
                icons.add(d)
                seg.addView(ImageView(ctx).apply { setImageDrawable(d) },
                    LinearLayout.LayoutParams(dp(ctx, if (compact) 14f else 16f), dp(ctx, if (compact) 14f else 16f)).apply {
                        marginEnd = dp(ctx, 6f)
                    })
            } else {
                icons.add(null)
            }
            val tv = TextView(ctx).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (compact) 12f else 13f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
            }
            labels.add(tv)
            seg.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            seg.setOnClickListener {
                if (i == current) return@setOnClickListener
                current = i
                seg.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                paint(i)
                val segW = (root.width - pad * 2) / items.size
                indicator.animate().translationX((segW * i).toFloat()).setDuration(180L)
                    .setInterpolator(DecelerateInterpolator()).start()
                root.postDelayed({ onSelect(i) }, 190L)
            }
            row.addView(seg, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }
        paint(current)
        return root
    }

    /**
     * Filter chip: one look for every "pick one of these options" row (transport, strategy,
     * alternatives). Selected = tonal accent fill with an accent outline; idle = neutral card.
     */
    fun makeFilterChip(
        ctx: Context,
        palette: ThemePalette,
        label: String,
        icon: AppIcon?,
        selected: Boolean,
        onClick: () -> Unit
    ): LinearLayout = makeChipButton(
        ctx, palette, label, icon ?: if (selected) AppIcon.CHECK else null,
        if (selected) palette.accentSoft else palette.cardElevated,
        if (selected) palette.accent else palette.text,
        if (selected) palette.accent else palette.border,
        RADIUS_SM, 12f, 6f, 13f, onClick
    ).apply {
        isSelected = selected
        if (selected) (getChildAt(childCount - 1) as? TextView)?.typeface = UiKit.font(Typeface.BOLD)
    }

    /** Applies the app's track/thumb colors to a plain SeekBar. */
    fun styleSeekBar(sb: SeekBar, palette: ThemePalette, color: Int = palette.accent) {
        sb.progressTintList = ColorStateList.valueOf(color)
        sb.thumbTintList = ColorStateList.valueOf(color)
        sb.progressBackgroundTintList = ColorStateList.valueOf(palette.border)
        sb.splitTrack = false
    }

    /** Creates an edge-to-edge bottom sheet Dialog styled cleanly with the current theme. */
    fun createBottomSheet(ctx: Context, palette: ThemePalette, contentView: View): Dialog {
        val dlg = Dialog(ctx)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val screenH = ctx.resources.displayMetrics.heightPixels
        val peekH = (screenH * 0.62f).toInt()
        val fullH = (screenH * 0.92f).toInt()

        // Content scrolls inside a height cap: tall sheets open at ~62% and can be dragged up to ~92%.
        val scroll = object : ScrollView(ctx) {
            var maxH = peekH
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST))
            }
        }.apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(ctx, 18f), 0, dp(ctx, 18f), dp(ctx, 22f))
                addView(contentView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            })
        }

        val sheet = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = sheetBox(ctx, palette.surface, 26f, palette.border)
        }

        // Grab zone: a full-width strip around the handle bar; drag down to close, up to expand.
        val grab = FrameLayout(ctx).apply {
            contentDescription = "Pəncərəni bağlamaq üçün aşağı çəkin"
            addView(View(ctx).apply {
                background = roundBox(ctx, withAlpha(palette.textMuted, 0x66), RADIUS_PILL)
            }, FrameLayout.LayoutParams(dp(ctx, 36f), dp(ctx, 4f), Gravity.CENTER))
        }
        sheet.addView(grab, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 28f)))
        sheet.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        var downY = 0f
        var startMax = peekH
        var vt: android.view.VelocityTracker? = null
        grab.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = ev.rawY
                    startMax = scroll.maxH
                    sheet.animate().cancel()
                    vt?.recycle(); vt = android.view.VelocityTracker.obtain().also { it.addMovement(ev) }
                }
                MotionEvent.ACTION_MOVE -> {
                    vt?.addMovement(ev)
                    val dy = ev.rawY - downY
                    val canGrow = scroll.getChildAt(0).height > scroll.height
                    if (dy < 0 && (canGrow || scroll.maxH > peekH)) {
                        // Dragging up enlarges the sheet (only when content is taller than it).
                        sheet.translationY = 0f
                        scroll.maxH = (startMax - dy.toInt()).coerceIn(peekH, fullH)
                        scroll.requestLayout()
                    } else {
                        sheet.translationY = maxOf(0f, dy)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    vt?.addMovement(ev)
                    vt?.computeCurrentVelocity(1000)
                    val vy = vt?.yVelocity ?: 0f
                    vt?.recycle(); vt = null
                    val dragged = sheet.translationY
                    when {
                        dragged > sheet.height * 0.25f || vy > 1800f -> {
                            sheet.animate().translationY(sheet.height.toFloat()).setDuration(170L)
                                .setInterpolator(DecelerateInterpolator()).withEndAction { dlg.dismiss() }.start()
                        }
                        dragged > 0f -> sheet.animate().translationY(0f).setDuration(220L)
                            .setInterpolator(OvershootInterpolator(1.1f)).start()
                        else -> {
                            // Snap the height to peek or full, whichever is nearer (fast flicks win).
                            val target = if (vy < -1200f || scroll.maxH > (peekH + fullH) / 2) fullH else peekH
                            val anim = ValueAnimator.ofInt(scroll.maxH, target).setDuration(200L)
                            anim.interpolator = DecelerateInterpolator()
                            anim.addUpdateListener { scroll.maxH = it.animatedValue as Int; scroll.requestLayout() }
                            anim.start()
                        }
                    }
                }
            }
            true
        }

        sheet.translationY = dpF(ctx, 24f)
        sheet.alpha = 0f
        sheet.animate().translationY(0f).alpha(1f).setDuration(200L).setInterpolator(DecelerateInterpolator()).start()

        dlg.setContentView(sheet)
        installFontWalker(sheet)
        dlg.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        return dlg
    }

    fun showPromptDialog(
        ctx: Context,
        palette: ThemePalette,
        title: String,
        hintText: String,
        initialValue: String = "",
        confirmLabel: String = "Yadda saxla",
        onConfirm: (String) -> Unit
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(makeDialogTitle(ctx, palette, AppIcon.EDIT, palette.accent, title))

        val et = makeEditText(ctx, palette, hintText, initialValue)
        box.addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(ctx, 12f)
            bottomMargin = dp(ctx, 14f)
        })

        lateinit var dlg: Dialog
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val btnCancel = makeChipButton(
            ctx, palette, "Ləğv et",
            fillColor = palette.cardElevated, textColor = palette.textMuted
        ) { dlg.dismiss() }
        val btnOk = makeChipButton(
            ctx, palette, confirmLabel, AppIcon.CHECK,
            fillColor = palette.accent, textColor = UiKit.WHITE, strokeColor = 0
        ) {
            val v = et.text.toString().trim()
            dlg.dismiss()
            onConfirm(v)
        }
        row.addView(btnCancel, LinearLayout.LayoutParams(0, dp(ctx, HEIGHT_LG), 1f).apply { marginEnd = dp(ctx, 8f) })
        row.addView(btnOk, LinearLayout.LayoutParams(0, dp(ctx, HEIGHT_LG), 1.3f))
        box.addView(row)

        dlg = createBottomSheet(ctx, palette, box)
        dlg.show()
        et.requestFocus()
        et.setSelection(et.text.length)
    }

    fun showConfirmDialog(
        ctx: Context,
        palette: ThemePalette,
        title: String,
        message: String,
        confirmLabel: String = "Təsdiqlə",
        danger: Boolean = true,
        onConfirm: () -> Unit
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(makeDialogTitle(ctx, palette,
            if (danger) AppIcon.TRASH else AppIcon.CHECK,
            if (danger) palette.danger else palette.accent, title))
        box.addView(TextView(ctx).apply {
            text = message
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setLineSpacing(0f, 1.15f)
            setPadding(dp(ctx, 57f), dp(ctx, 2f), 0, dp(ctx, 18f))
        })

        lateinit var dlg: Dialog
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val btnCancel = makeChipButton(ctx, palette, "Ləğv et") { dlg.dismiss() }
        val okFill = if (danger) palette.danger else palette.accent
        val btnOk = makeChipButton(
            ctx, palette, confirmLabel, AppIcon.CHECK,
            fillColor = okFill, textColor = UiKit.WHITE, strokeColor = 0
        ) {
            dlg.dismiss()
            onConfirm()
        }
        row.addView(btnCancel, LinearLayout.LayoutParams(0, dp(ctx, HEIGHT_LG), 1f).apply { marginEnd = dp(ctx, 8f) })
        row.addView(btnOk, LinearLayout.LayoutParams(0, dp(ctx, HEIGHT_LG), 1.2f))
        box.addView(row)

        dlg = createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    /** Dialog title row: soft tinted icon tile followed by the bold title. */
    fun makeDialogTitle(ctx: Context, palette: ThemePalette, icon: AppIcon, tint: Int, title: String): LinearLayout =
        makeModalHeader(ctx, palette, title, null, icon, tint)

    /** Shared bottom-sheet modal header with title and optional muted subtitle. */
    /** The one sheet/dialog header: optional tinted icon tile, 18sp title, muted subtitle. */
    fun makeModalHeader(
        ctx: Context,
        palette: ThemePalette,
        title: String,
        subtitle: String? = null,
        icon: AppIcon? = null,
        tint: Int = palette.accent
    ): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            if (icon != null) {
                addView(FrameLayout(ctx).apply {
                    background = roundBox(ctx, withAlpha(tint, 0x26), RADIUS_MD, withAlpha(tint, 0x40), 1f)
                    addView(ImageView(ctx).apply {
                        setImageDrawable(VectorIconDrawable(icon, tint, 2.1f))
                    }, FrameLayout.LayoutParams(dp(ctx, 22f), dp(ctx, 22f), Gravity.CENTER))
                }, LinearLayout.LayoutParams(dp(ctx, 44f), dp(ctx, 44f)).apply { marginEnd = dp(ctx, 13f) })
            }
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(ctx).apply {
                    text = title
                    setTextColor(palette.text)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f); letterSpacing = -0.01f
                    typeface = UiKit.font(Typeface.BOLD)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
                if (!subtitle.isNullOrBlank()) {
                    addView(TextView(ctx).apply {
                        text = subtitle
                        setTextColor(palette.textMuted)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        setPadding(0, dp(ctx, 3f), 0, 0)
                    })
                }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    /** Shared muted field caption used above inputs inside modals. */
    fun makeFieldLabel(ctx: Context, palette: ThemePalette, txt: String): TextView = TextView(ctx).apply {
        text = txt
        setTextColor(palette.textMuted)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setPadding(dp(ctx, 2f), dp(ctx, 8f), 0, dp(ctx, 4f))
    }
}

/**
 * Floating animated non-blocking banner toast displayed cleanly above content.
 * With an action ("Geri al") it stays longer and shows a tappable accent label.
 */
class ToastOverlay(ctx: Context) : FrameLayout(ctx) {
    private val pill = LinearLayout(ctx)
    private val icon = ImageView(ctx)
    private val label = TextView(ctx)
    private val action = TextView(ctx)
    private val hideRunnable = Runnable { hide() }

    init {
        visibility = GONE
        alpha = 0f
        elevation = UiKit.dpF(ctx, 10f)
        // Room for the pill's drop shadow so it is not clipped at the overlay edge.
        val shadowPad = UiKit.dp(ctx, 8f)
        setPadding(shadowPad, shadowPad, shadowPad, shadowPad)
        clipToPadding = false

        pill.orientation = LinearLayout.HORIZONTAL
        pill.gravity = Gravity.CENTER_VERTICAL
        pill.setPadding(UiKit.dp(ctx, 14f), UiKit.dp(ctx, 9f), UiKit.dp(ctx, 16f), UiKit.dp(ctx, 9f))
        pill.addView(icon, LinearLayout.LayoutParams(UiKit.dp(ctx, 16f), UiKit.dp(ctx, 16f)).apply {
            marginEnd = UiKit.dp(ctx, 8f)
        })
        label.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = UiKit.font(Typeface.NORMAL)
            setTextColor(UiKit.WHITE)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        pill.addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            weight = 1f
        })
        action.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = UiKit.font(Typeface.BOLD)
            letterSpacing = 0.02f
            setPadding(UiKit.dp(ctx, 14f), UiKit.dp(ctx, 4f), UiKit.dp(ctx, 4f), UiKit.dp(ctx, 4f))
            visibility = GONE
            isClickable = true
        }
        pill.addView(action)
        addView(pill, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    private fun hide() {
        animate().alpha(0f).translationY(-UiKit.dpF(context, 12f)).setDuration(200).withEndAction {
            visibility = GONE
        }.start()
    }

    fun show(
        message: String,
        palette: ThemePalette,
        isError: Boolean = false,
        durationMs: Long = 2600L,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null
    ) {
        removeCallbacks(hideRunnable)
        // Theme-aware inverse surface so the banner stays clearly visible in BOTH light and dark mode.
        val fill = when {
            isError -> palette.danger
            palette.isDark -> UiKit.shade(palette.cardElevated, 0.05f)
            else -> 0xFF1E293B.toInt()
        }
        val stroke = if (isError) palette.danger else 0x33FFFFFF
        pill.background = UiKit.roundBox(context, fill, UiKit.RADIUS_PILL, stroke, 1f)
        UiKit.applyShadow(pill, if (isError) palette.danger else 0xFF000000.toInt(), 8f)
        icon.setImageDrawable(VectorIconDrawable(
            if (isError) AppIcon.CLOSE else if (actionLabel != null) AppIcon.TRASH else AppIcon.CHECK,
            if (isError) UiKit.WHITE else palette.accent, 2.4f
        ))
        label.text = message

        if (actionLabel != null && onAction != null) {
            action.text = actionLabel.uppercase(java.util.Locale("az"))
            action.setTextColor(if (isError) UiKit.WHITE else UiKit.shade(palette.accent, 0.25f))
            action.visibility = VISIBLE
            action.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                removeCallbacks(hideRunnable)
                hide()
                onAction()
            }
        } else {
            action.visibility = GONE
            action.setOnClickListener(null)
        }

        visibility = VISIBLE
        translationY = -UiKit.dpF(context, 14f)
        animate().alpha(1f).translationY(0f).setInterpolator(DecelerateInterpolator()).setDuration(180).start()
        postDelayed(hideRunnable, if (actionLabel != null) maxOf(durationMs, 5000L) else durationMs)
    }
}

/**
 * Material 3 style on/off switch drawn on Canvas: outlined track with a small knob when off,
 * filled accent track with a larger white knob and check mark when on.
 * Not clickable by itself; the owning row toggles it via [setChecked].
 */
class ToggleSwitchView(ctx: Context, private val palette: ThemePalette, initial: Boolean) : View(ctx) {
    var isChecked: Boolean = initial
        private set
    private var progress = if (initial) 1f else 0f
    private var animator: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val checkPath = Path()
    private val outline = UiKit.dpF(ctx, 2f)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setChecked(value: Boolean, animate: Boolean) {
        if (value == isChecked) return
        isChecked = value
        animator?.cancel()
        val target = if (value) 1f else 0f
        if (!animate) {
            progress = target
            invalidate()
            return
        }
        animator = ValueAnimator.ofFloat(progress, target).apply {
            duration = 170L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun blend(a: Int, b: Int, t: Float): Int = Color.argb(
        (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * t).toInt(),
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt()
    )

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = h / 2f
        val t = progress

        // Track: outlined neutral -> filled accent
        paint.style = Paint.Style.FILL
        paint.color = blend(palette.cardElevated, palette.accent, t)
        canvas.drawRoundRect(0f, 0f, w, h, r, r, paint)
        if (t < 1f) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = outline
            paint.color = UiKit.withAlpha(palette.textMuted, ((1f - t) * 255).toInt())
            val o = outline / 2f
            canvas.drawRoundRect(o, o, w - o, h - o, r - o, r - o, paint)
        }

        // Knob: grows from 16dp to 24dp while sliding right
        val knobR = UiKit.dpF(context, 8f + 4f * t)
        val startX = r
        val endX = w - r
        val cx = startX + (endX - startX) * t
        val cy = h / 2f
        paint.style = Paint.Style.FILL
        paint.color = blend(palette.textMuted, UiKit.WHITE, t)
        canvas.drawCircle(cx, cy, knobR, paint)

        // Check mark fades in on the knob
        if (t > 0.5f) {
            val a = ((t - 0.5f) * 2f * 255).toInt()
            val s = knobR * 0.5f
            checkPath.reset()
            checkPath.moveTo(cx - s, cy + s * 0.05f)
            checkPath.lineTo(cx - s * 0.25f, cy + s * 0.75f)
            checkPath.lineTo(cx + s, cy - s * 0.6f)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = UiKit.dpF(context, 2f)
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            paint.color = UiKit.withAlpha(palette.accent, a)
            canvas.drawPath(checkPath, paint)
        }
    }
}

/**
 * Miniature of a route's shape for list tiles: the points are fitted into the bounds with
 * equal-ish x/y scale (longitude shrunk by cos(latitude)), drawn as a gradient polyline with a
 * start dot and an end ring. Long routes are thinned to at most ~120 vertices.
 */
class RouteThumbDrawable(
    points: List<RoutePoint>,
    private val lineStart: Int,
    private val lineEnd: Int,
    private val endColor: Int,
    private val density: Float
) : Drawable() {
    private val xs: FloatArray
    private val ys: FloatArray
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 2.2f * density
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
    }
    private val path = Path()

    init {
        val step = maxOf(1, points.size / 120)
        val sample = points.filterIndexed { i, _ -> i % step == 0 || i == points.lastIndex }
        val midLat = if (sample.isEmpty()) 0.0 else sample.sumOf { it.latitude } / sample.size
        val k = kotlin.math.cos(Math.toRadians(midLat))
        xs = FloatArray(sample.size) { (sample[it].longitude * k).toFloat() }
        ys = FloatArray(sample.size) { (-sample[it].latitude).toFloat() }
    }

    val isDrawable: Boolean get() = xs.size >= 2 && (xs.max() - xs.min() > 0f || ys.max() - ys.min() > 0f)

    override fun draw(canvas: Canvas) {
        if (!isDrawable) return
        val b = bounds
        val pad = 4.5f * density
        val minX = xs.min(); val maxX = xs.max(); val minY = ys.min(); val maxY = ys.max()
        val spanX = maxOf(maxX - minX, 1e-9f)
        val spanY = maxOf(maxY - minY, 1e-9f)
        val availW = b.width() - pad * 2
        val availH = b.height() - pad * 2
        val scale = minOf(availW / spanX, availH / spanY)
        val offX = b.left + pad + (availW - spanX * scale) / 2f
        val offY = b.top + pad + (availH - spanY * scale) / 2f
        fun px(i: Int) = offX + (xs[i] - minX) * scale
        fun py(i: Int) = offY + (ys[i] - minY) * scale

        path.reset()
        path.moveTo(px(0), py(0))
        for (i in 1 until xs.size) path.lineTo(px(i), py(i))
        linePaint.shader = LinearGradient(px(0), py(0), px(xs.lastIndex), py(xs.lastIndex), lineStart, lineEnd, Shader.TileMode.CLAMP)
        canvas.drawPath(path, linePaint)

        dotPaint.color = lineStart
        canvas.drawCircle(px(0), py(0), 2.6f * density, dotPaint)
        ringPaint.color = endColor
        canvas.drawCircle(px(xs.lastIndex), py(xs.lastIndex), 2.6f * density, ringPaint)
    }

    override fun setAlpha(alpha: Int) {
        linePaint.alpha = alpha; dotPaint.alpha = alpha; ringPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        linePaint.colorFilter = colorFilter; dotPaint.colorFilter = colorFilter; ringPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java", ReplaceWith("PixelFormat.TRANSLUCENT"))
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}


/**
 * TouchDelegate that serves several small children of one parent: a DOWN inside any child's
 * expanded rect is routed to that child, and the rest of the gesture follows it.
 * The parent only consults it for touches no child consumed, so real hits are unaffected.
 */
class MultiTouchDelegate(private val host: View) : android.view.TouchDelegate(Rect(), host) {
    private val targets = LinkedHashMap<View, android.view.TouchDelegate>()
    private var active: android.view.TouchDelegate? = null

    fun put(child: View, rect: Rect) {
        // Screens are rebuilt often; drop children that are no longer attached here.
        targets.keys.retainAll { it.parent === host }
        targets[child] = android.view.TouchDelegate(rect, child)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            active = null
            for ((child, d) in targets) {
                if (child.visibility != View.VISIBLE || child.parent !== host) continue
                if (d.onTouchEvent(event)) { active = d; return true }
            }
            return false
        }
        val d = active ?: return false
        val handled = d.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) active = null
        return handled
    }
}
