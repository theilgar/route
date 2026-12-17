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
        fun of(themeName: String): ThemePalette {
            return if (themeName == "light") {
                ThemePalette(
                    isDark = false,
                    bg = 0xFFF4F6FA.toInt(),
                    surface = 0xFFFFFFFF.toInt(),
                    card = 0xFFFFFFFF.toInt(),
                    cardElevated = 0xFFEEF2F7.toInt(),
                    border = 0xFFE2E8F0.toInt(),
                    text = 0xFF0F172A.toInt(),
                    textMuted = 0xFF64748B.toInt(),
                    accent = 0xFF059669.toInt(),
                    accentDark = 0xFF047857.toInt(),
                    accentSoft = 0xFFD1FAE5.toInt(),
                    danger = 0xFFDC2626.toInt(),
                    dangerSoft = 0xFFFEE2E2.toInt(),
                    warning = 0xFFD97706.toInt(),
                    warningSoft = 0xFFFEF3C7.toInt(),
                    info = 0xFF0284C7.toInt(),
                    infoSoft = 0xFFE0F2FE.toInt(),
                    purple = 0xFF7C3AED.toInt(),
                    purpleSoft = 0xFFEDE9FE.toInt(),
                    ripple = 0x1A0F172A,
                    overlayScrim = 0xAA0F172A.toInt()
                )
            } else {
                ThemePalette(
                    isDark = true,
                    bg = 0xFF090E1A.toInt(),
                    surface = 0xFF11192B.toInt(),
                    card = 0xFF151F34.toInt(),
                    cardElevated = 0xFF1D2944.toInt(),
                    border = 0xFF24324E.toInt(),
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
    MINUS,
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
    MENU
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
            AppIcon.MINUS -> {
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
        }
        canvas.restore()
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
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = rippleBox(ctx, fillColor, palette.ripple, radiusDp, strokeColor, 1f)
            setPadding(dp(ctx, padHDp), dp(ctx, padVDp), dp(ctx, padHDp), dp(ctx, padVDp))
            isClickable = true
            isFocusable = true

            if (icon != null) {
                val iv = ImageView(ctx).apply {
                    setImageDrawable(VectorIconDrawable(icon, textColor, 2.0f))
                }
                val s = dp(ctx, 17f)
                val lp = LinearLayout.LayoutParams(s, s).apply {
                    if (label.isNotEmpty()) marginEnd = dp(ctx, 6f)
                }
                addView(iv, lp)
            }

            if (label.isNotEmpty()) {
                val tv = TextView(ctx).apply {
                    text = label
                    setTextColor(textColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                addView(tv)
            }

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
        return FrameLayout(ctx).apply {
            layoutParams = ViewGroup.LayoutParams(sz, sz)
            background = rippleBox(ctx, fillColor, palette.ripple, radiusDp, strokeColor, 1f)
            isClickable = true
            isFocusable = true
            val iconSz = dp(ctx, sizeDp * 0.48f)
            val iv = ImageView(ctx).apply {
                setImageDrawable(VectorIconDrawable(icon, iconColor, 2.0f))
            }
            addView(iv, FrameLayout.LayoutParams(iconSz, iconSz, Gravity.CENTER))
            setOnClickListener { onClick() }
            attachPressSpring(this, 0.92f)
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
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = roundBox(ctx, bgColor, radiusDp)
            setPadding(dp(ctx, 7f), dp(ctx, 3f), dp(ctx, 7f), dp(ctx, 3f))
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
            background = roundBox(ctx, palette.bg, 12f, palette.border, 1f)
            setPadding(dp(ctx, 13f), dp(ctx, 11f), dp(ctx, 13f), dp(ctx, 11f))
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
            background = RippleDrawable(ColorStateList.valueOf(palette.ripple), null, roundBox(ctx, 0xFFFFFFFF.toInt(), 12f))
            setPadding(dp(ctx, 14f), dp(ctx, 11f), dp(ctx, 14f), dp(ctx, 11f))
            isClickable = true
            isFocusable = true

            val iconBg = (iconTint and 0x00FFFFFF) or 0x22000000
            val badge = FrameLayout(ctx).apply {
                background = roundBox(ctx, iconBg, 11f)
                addView(ImageView(ctx).apply {
                    setImageDrawable(VectorIconDrawable(icon, iconTint, 2.0f))
                }, FrameLayout.LayoutParams(dp(ctx, 18f), dp(ctx, 18f), Gravity.CENTER))
            }
            addView(badge, LinearLayout.LayoutParams(dp(ctx, 36f), dp(ctx, 36f)).apply { marginEnd = dp(ctx, 12f) })

            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(ctx).apply {
                    text = title
                    setTextColor(palette.text)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                if (subtitle.isNotBlank()) {
                    addView(TextView(ctx).apply {
                        text = subtitle
                        setTextColor(palette.textMuted)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                }
            }
            addView(col)

            if (trailingValue.isNotBlank()) {
                addView(TextView(ctx).apply {
                    text = trailingValue
                    setTextColor(palette.accent)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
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

    /** Creates an edge-to-edge bottom sheet Dialog styled cleanly with the current theme. */
    fun createBottomSheet(ctx: Context, palette: ThemePalette, contentView: View): Dialog {
        val dlg = Dialog(ctx)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = sheetBox(ctx, palette.surface, 22f, palette.border)
            setPadding(dp(ctx, 16f), dp(ctx, 10f), dp(ctx, 16f), dp(ctx, 18f))

            // Drag handle bar
            val handle = View(ctx).apply {
                background = roundBox(ctx, palette.border, 99f)
            }
            val hLp = LinearLayout.LayoutParams(dp(ctx, 40f), dp(ctx, 4f)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(ctx, 12f)
            }
            addView(handle, hLp)
            addView(contentView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            translationY = dpF(ctx, 24f)
            alpha = 0f
            animate().translationY(0f).alpha(1f).setDuration(200L).setInterpolator(DecelerateInterpolator()).start()
        }

        val scroll = ScrollView(ctx).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(root)
        }

        dlg.setContentView(scroll)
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
        val tvTitle = TextView(ctx).apply {
            text = title
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        box.addView(tvTitle)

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
            fillColor = palette.accent, textColor = 0xFFFFFFFF.toInt(), strokeColor = 0
        ) {
            val v = et.text.toString().trim()
            dlg.dismiss()
            onConfirm(v)
        }
        row.addView(btnCancel, LinearLayout.LayoutParams(0, dp(ctx, 44f), 1f).apply { marginEnd = dp(ctx, 8f) })
        row.addView(btnOk, LinearLayout.LayoutParams(0, dp(ctx, 44f), 1.3f))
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
        box.addView(TextView(ctx).apply {
            text = title
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        })
        box.addView(TextView(ctx).apply {
            text = message
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(ctx, 8f), 0, dp(ctx, 16f))
        })

        lateinit var dlg: Dialog
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val btnCancel = makeChipButton(ctx, palette, "Ləğv et") { dlg.dismiss() }
        val okFill = if (danger) palette.danger else palette.accent
        val btnOk = makeChipButton(
            ctx, palette, confirmLabel, AppIcon.CHECK,
            fillColor = okFill, textColor = 0xFFFFFFFF.toInt(), strokeColor = 0
        ) {
            dlg.dismiss()
            onConfirm()
        }
        row.addView(btnCancel, LinearLayout.LayoutParams(0, dp(ctx, 44f), 1f).apply { marginEnd = dp(ctx, 8f) })
        row.addView(btnOk, LinearLayout.LayoutParams(0, dp(ctx, 44f), 1.2f))
        box.addView(row)

        dlg = createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    /** Shared bottom-sheet modal header with title and optional muted subtitle. */
    fun makeModalHeader(ctx: Context, palette: ThemePalette, title: String, subtitle: String? = null): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(ctx).apply {
                text = title
                setTextColor(palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            })
            if (!subtitle.isNullOrBlank()) {
                addView(TextView(ctx).apply {
                    text = subtitle
                    setTextColor(palette.textMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setPadding(0, dp(ctx, 3f), 0, 0)
                })
            }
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

/** Floating animated non-blocking banner toast displayed cleanly above content. */
class ToastOverlay(ctx: Context) : FrameLayout(ctx) {
    private val label = TextView(ctx)
    private val hideRunnable = Runnable {
        animate().alpha(0f).translationY(-UiKit.dpF(ctx, 12f)).setDuration(200).withEndAction {
            visibility = GONE
        }.start()
    }

    init {
        visibility = GONE
        alpha = 0f
        elevation = UiKit.dpF(ctx, 10f)
        label.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
            setPadding(UiKit.dp(ctx, 16f), UiKit.dp(ctx, 9f), UiKit.dp(ctx, 16f), UiKit.dp(ctx, 9f))
        }
        addView(label, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    fun show(message: String, palette: ThemePalette, isError: Boolean = false, durationMs: Long = 2600L) {
        removeCallbacks(hideRunnable)
        // Theme-aware inverse surface so the banner stays clearly visible in BOTH
        // light and dark mode (previously a near-black fill vanished against the dark bg).
        val fill = when {
            isError -> palette.danger
            palette.isDark -> 0xFF1F2A44.toInt()
            else -> 0xFF1E293B.toInt()
        }
        val stroke = if (isError) palette.danger else 0x33FFFFFF
        label.text = message
        label.background = UiKit.roundBox(context, fill, 999f, stroke, 1f)
        visibility = VISIBLE
        translationY = -UiKit.dpF(context, 14f)
        animate().alpha(1f).translationY(0f).setInterpolator(DecelerateInterpolator()).setDuration(180).start()
        postDelayed(hideRunnable, durationMs)
    }
}
