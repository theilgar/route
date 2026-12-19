package com.marsrut.studio

import android.content.Context
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.marsrut.studio.ipc.RootHelper
import java.util.concurrent.Executors

/**
 * Monitor tab: on-device diagnostics for the native engine. Everything runs through
 * [RootHelper.runSu], so the same output the maintainer sees from a root shell is
 * available inside the app: hook PIDs, engine stamp, GMS monitor, location provider
 * caches, dropbox crashes and filtered logcat.
 */
internal class MonitorTab(
    private val ctx: Context,
    private val cb: WorkspaceCallbacks
) {
    val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "monitor-diag").apply { isDaemon = true } }
    private val refreshRunnable = Runnable { refresh() }
    private var visible = false
    private var rendered = false

    private lateinit var statusView: TextView
    private lateinit var logView: TextView
    private var palette: ThemePalette = ThemePalette.of("dark")
    private var filter = FILTER_MARSRUT

    private fun dp(v: Float): Int = UiKit.dp(ctx, v)

    fun setVisible(on: Boolean) {
        if (visible == on) return
        visible = on
        if (on) {
            if (!rendered) render(palette)
            refresh()
            main.postDelayed(refreshRunnable, 3000L)
        } else {
            main.removeCallbacks(refreshRunnable)
        }
    }

    fun render(p: ThemePalette) {
        palette = p
        rendered = true
        body.removeAllViews()
        body.setPadding(dp(16f), dp(14f), dp(16f), dp(96f))

        body.addView(makeHeader(p))
        body.addView(makeStatusCard(p), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12f) })
        body.addView(makeLogCard(p), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12f) })
        body.addView(makeActions(p))
        refresh()
    }

    private fun makeHeader(p: ThemePalette): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(2f), 0, dp(2f), dp(12f))
        addView(UiKit.makeText(ctx, "MONITOR", TextSize.MICRO, p.textMuted, bold = true).apply {
            letterSpacing = 0.09f
        })
        addView(UiKit.makeText(ctx, "Mühərrik, logcat və xəta jurnalları", TextSize.CAPTION, p.textMuted).apply {
            setPadding(0, dp(2f), 0, 0)
        })
    }

    private fun makeStatusCard(p: ThemePalette): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = UiKit.roundBox(ctx, p.card, 14f, p.border, 1f)
        setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        addView(UiKit.makeText(ctx, "CANLI VƏZİYYƏT", TextSize.CAPTION, p.accent, bold = true))
        statusView = UiKit.makeText(ctx, "Yoxlanılır...", TextSize.MICRO, p.textMuted).apply {
            typeface = Typeface.MONOSPACE
            setLineSpacing(0f, 1.35f)
            setPadding(0, dp(8f), 0, 0)
        }
        addView(statusView)
    }

    private fun makeLogCard(p: ThemePalette): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = UiKit.roundBox(ctx, p.card, 14f, p.border, 1f)
        setPadding(dp(12f), dp(10f), dp(12f), dp(10f))

        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(UiKit.makeText(ctx, "LOGCAT", TextSize.CAPTION, p.accent, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        head.addView(UiKit.makeChipButton(ctx, p, "Hamısı", null, p.cardElevated, p.textMuted, p.border, 8f, 9f, 4f, 11f) {
            filter = FILTER_ALL; refresh()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(5f) })
        head.addView(UiKit.makeChipButton(ctx, p, "Xəta", null, p.cardElevated, p.warning, p.border, 8f, 9f, 4f, 11f) {
            filter = FILTER_ERROR; refresh()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(5f) })
        head.addView(UiKit.makeChipButton(ctx, p, "Marsrut", null, p.accentSoft, p.accent, p.accent, 8f, 9f, 4f, 11f) {
            filter = FILTER_MARSRUT; refresh()
        })
        addView(head)

        val sc = ScrollView(ctx).apply {
            setBackgroundColor(p.surface)
            isFillViewport = false
        }
        logView = UiKit.makeText(ctx, "...", TextSize.MICRO, p.text).apply {
            typeface = Typeface.MONOSPACE
            setLineSpacing(0f, 1.25f)
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
        }
        sc.addView(logView, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(sc, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300f)).apply { topMargin = dp(8f) })
    }

    private fun makeActions(p: ThemePalette): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        val row1 = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(UiKit.makeChipButton(ctx, p, "Yenilə", AppIcon.ROUTES, p.accent, UiKit.WHITE, 0, 10f, 8f, 6f, 11.8f) { refresh() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6f) })
        row1.addView(UiKit.makeChipButton(ctx, p, "Monitoru başlat", AppIcon.PLAY, p.cardElevated, p.text, p.border, 10f, 8f, 6f, 11.8f) { startMonitor() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(row1)

        val row2 = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6f), 0, 0) }
        row2.addView(UiKit.makeChipButton(ctx, p, "GMS reinject", AppIcon.BOLT, p.cardElevated, p.text, p.border, 10f, 8f, 6f, 11.8f) { reinjectGms() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6f) })
        row2.addView(UiKit.makeChipButton(ctx, p, "Xidmətə push", AppIcon.SHIELD, p.cardElevated, p.text, p.border, 10f, 8f, 6f, 11.8f) { cb.onMonitorStartService() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(row2)

        addView(UiKit.makeChipButton(ctx, p, "Runtime keşi təmizlə", AppIcon.TOOLS, p.warningSoft, p.warning, p.warning, 10f, 8f, 6f, 11.8f) {
            clearRuntimeImages()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) })
    }

    private fun refresh() {
        if (!rendered) return
        worker.execute {
            val status = runShell(STATUS_CMD)
            val logs = runShell(LOG_CMD.replace("__FILTER__", when (filter) {
                FILTER_ALL -> ".*"
                FILTER_ERROR -> "error|fatal|crash|denied|exception|segv"
                else -> "marsrut|gms|telephony|location|mock|inject"
            }))
            main.post {
                if (!rendered) return@post
                statusView.text = status.ifBlank { "Status alına bilmədi" }
                logView.text = logs.ifBlank { "Logcat boşdur və ya icazə yoxdur" }
                if (visible) main.postDelayed(refreshRunnable, 3000L)
            }
        }
    }

    private fun runShell(script: String): String = try {
        val r = RootHelper.runSu(script, 12L)
        if (r.ok) r.output.take(6000) else "Xəta: ${r.error.ifBlank { r.output }}".take(6000)
    } catch (t: Throwable) {
        "Xəta: ${t.message ?: t.javaClass.simpleName}"
    }

    private fun startMonitor() {
        worker.execute {
            val script = """
                RT=/data/local/tmp/marsrut_rt
                APK=${'$'}(pm path com.marsrut.studio | sed 's/package://')
                cp -f "${'$'}APK" "${'$'}RT/mod.apk" 2>/dev/null || true
                P=${'$'}(cat "${'$'}RT/mon.pid" 2>/dev/null)
                if [ -n "${'$'}P" ] && kill -0 "${'$'}P" 2>/dev/null; then
                  echo MONITOR_ALREADY_ALIVE
                else
                  cd "${'$'}RT" && nohup /system/bin/sh ./monitor.sh > monitor.log 2>&1 &
                  echo ${'$'}! > "${'$'}RT/mon.pid"; echo MONITOR_STARTED=${'$'}!
                fi
            """.trimIndent()
            val r = RootHelper.runSu(script, 15L)
            main.post { cb.showToast(r.output.ifBlank { r.error }, isError = !r.ok); refresh() }
        }
    }

    /** Manual recovery, so forced (see [RootHelper.clearStaleRuntimeImages]); a root shell, so on the worker. */
    private fun clearRuntimeImages() {
        worker.execute {
            val r = RootHelper.clearStaleRuntimeImages(ctx, true)
            main.post { cb.showToast(r.output.ifBlank { r.error.ifBlank { "Təmizləndi" } }, isError = !r.ok); refresh() }
        }
    }

    private fun reinjectGms() {
        worker.execute {
            RootHelper.reinjectHookedProcesses(ctx)
            main.post { cb.showToast("GMS reinject tamamlandı"); refresh() }
        }
    }

    companion object {
        private const val FILTER_MARSRUT = 0
        private const val FILTER_ERROR = 1
        private const val FILTER_ALL = 2

        private val STATUS_CMD = """
            echo "[PID] sys=${'$'}(pidof system_server) gms=${'$'}(pidof com.google.android.gms) phone=${'$'}(pidof com.android.phone) app=${'$'}(pidof com.marsrut.studio)"
            echo "[STAMP] ${'$'}(cat /data/local/tmp/marsrut_rt/engine_stamp.txt 2>/dev/null)"
            echo "[SELINUX] ${'$'}(getenforce 2>/dev/null)"
            echo "[MONITOR] pid=${'$'}(cat /data/local/tmp/marsrut_rt/mon.pid 2>/dev/null) alive=${'$'}(kill -0 ${'$'}(cat /data/local/tmp/marsrut_rt/mon.pid 2>/dev/null) 2>/dev/null && echo yes || echo NO)"
            echo "[GMS_PIDS] ${'$'}(cat /data/local/tmp/marsrut_rt/gms_pids 2>/dev/null)"
            echo "[PROVIDERS]"
            dumpsys location 2>/dev/null | grep 'last location=' | head -6
            echo "[CRASHES]"
            logcat -d -b all -t 400 2>/dev/null | grep -aE 'am_crash|Fatal signal|No implementation found' | tail -4
        """.trimIndent()

        private val LOG_CMD = """
            logcat -d -b all -v time -t 220 2>/dev/null | grep -aiE '__FILTER__' | tail -n 90
        """.trimIndent()
    }
}
