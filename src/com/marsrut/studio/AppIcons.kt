package com.marsrut.studio

import android.graphics.*
import android.graphics.drawable.Drawable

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
