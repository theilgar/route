package com.marsrut.studio

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.*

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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.SMALL.sp)
            typeface = UiKit.font(Typeface.NORMAL)
            setTextColor(UiKit.WHITE)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        pill.addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            weight = 1f
        })
        action.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.SMALL.sp)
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
