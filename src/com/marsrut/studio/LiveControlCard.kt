package com.marsrut.studio

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*

/**
 * The live control card at the top of the Konum and Marşrutlar tabs: status, progress, repeat and
 * speed chips, speed slider, start/stop buttons. Keeps the views that change on every status tick
 * so [updateTelemetry] can refresh them without rebuilding the card.
 */
internal class LiveControlCard(
    private val ctx: Context,
    private val cb: WorkspaceCallbacks,
    private val currentTab: () -> Int
) {
    private var liveInfoTextView: TextView? = null
    private var liveProgressFill: View? = null
    private var liveProgressTrackWidth = 0
    private var liveSpeedChipTv: TextView? = null
    private var liveSpeedSeekBar: SeekBar? = null
    private var isDraggingSpeedSlider = false

    /** True while the user drags the speed slider; tick updates then leave the speed views alone. */
    val isDraggingSpeed: Boolean get() = isDraggingSpeedSlider

    private fun dp(v: Float): Int = UiKit.dp(ctx, v)

    fun build(
        palette: ThemePalette,
        prof: ProfileWorkspace,
        simStatus: SimUiStatus,
        curLat: Double,
        curLon: Double,
        curLabel: String,
        isKonumSection: Boolean
    ): LinearLayout {
        liveInfoTextView = null
        liveProgressFill = null
        liveSpeedChipTv = null
        liveSpeedSeekBar = null
        val isErrorBanner = simStatus.mockDenied && simStatus.injectError.isNotBlank() && !simStatus.active
        val cardBg = when {
            isErrorBanner -> palette.dangerSoft
            simStatus.active || simStatus.joystickVisible -> palette.accentSoft
            else -> palette.card
        }
        val cardStroke = when {
            isErrorBanner -> palette.danger
            simStatus.active || simStatus.joystickVisible -> palette.accent
            else -> palette.border
        }
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.roundBox(ctx, cardBg, 18f, cardStroke, if (simStatus.active || isErrorBanner) 1.2f else 0.8f)
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
        }

        val statusBadge = when {
            simStatus.active && simStatus.routePlaying && simStatus.routePaused -> "FASİLƏ"
            simStatus.active && simStatus.routePlaying -> "İŞLƏYİR"
            simStatus.active -> "İŞLƏYİR · SABİT"
            simStatus.joystickVisible -> "JOYSTICK"
            else -> "HAZIR"
        }
        val titleText = when {
            simStatus.active && simStatus.routePlaying && simStatus.activeRouteName.isNotBlank() -> simStatus.activeRouteName
            simStatus.active -> simStatus.fixedALabel.ifBlank { "Sabit Konum" }
            isKonumSection -> curLabel
            else -> prof.routes.firstOrNull { it.id == prof.activeRouteId }?.name
                ?: prof.routes.firstOrNull()?.name
                ?: "Konum Hazırdır"
        }

        val canOpenLiveMap = simStatus.active
        val topTapZone = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = canOpenLiveMap
            isFocusable = canOpenLiveMap
            setOnClickListener {
                if (canOpenLiveMap) cb.onOpenActiveLiveTarget()
            }
        }
        if (canOpenLiveMap) UiKit.attachPressSpring(topTapZone, 0.985f)

        val hdrRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val dotColor = when {
            isErrorBanner -> palette.danger
            simStatus.active || simStatus.joystickVisible -> palette.accent
            simStatus.hookActive || simStatus.rootUidGranted -> palette.accent
            else -> palette.textMuted
        }
        val statusDot = View(ctx).apply {
            background = UiKit.roundBox(ctx, dotColor, 99f)
        }
        if (simStatus.active || simStatus.joystickVisible) UiKit.startPulseLoop(statusDot)
        hdrRow.addView(statusDot, LinearLayout.LayoutParams(dp(8f), dp(8f)).apply {
            marginEnd = dp(7f)
        })
        hdrRow.addView(UiKit.makeText(ctx, titleText, TextSize.LARGE, if (isErrorBanner) palette.danger else palette.text, bold = true, maxLines = 1).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6f)
            }
        })
        hdrRow.addView(UiKit.makeBadge(
            ctx, statusBadge,
            if (simStatus.active) palette.accent else palette.cardElevated,
            if (simStatus.active) UiKit.WHITE else palette.textMuted,
            99f
        ), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(6f)
        })
        if (canOpenLiveMap) {
            hdrRow.addView(UiKit.makeText(ctx, "Xəritə", TextSize.CAPTION, palette.accent, bold = true).apply {
                setPadding(0, 0, dp(2f), 0)
            })
            hdrRow.addView(ImageView(ctx).apply {
                setImageDrawable(VectorIconDrawable(AppIcon.CHEVRON_RIGHT, palette.accent, 2.2f))
            }, LinearLayout.LayoutParams(dp(13f), dp(13f)))
        }
        topTapZone.addView(hdrRow)

        val infoTv = UiKit.makeText(ctx, buildCommandCenterDesc(prof, simStatus), TextSize.CAPTION, if (isErrorBanner) palette.danger else palette.textMuted, maxLines = 2).apply {
            setPadding(0, dp(4f), 0, dp(6f))
        }
        liveInfoTextView = infoTv
        topTapZone.addView(infoTv)
        card.addView(topTapZone)

        appendLiveProgressTrack(card, palette, simStatus)

        // A fixed (static) location has no route, so speed, wave, repeat and progress
        // controls are meaningless there: the speed sheet lives on the routes tab.
        val showMotionControls = if (isKonumSection) simStatus.routePlaying else true
        if (showMotionControls) {
            // Quick Utility Pill Row: 1-tap Loop Toggle | Speed Profile & Settings Sheet
            val quickPillsRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, 0, dp(4f))
            }
            val loopOff = prof.settings.mockRepeatCount == 1
            val loopPillText = when {
                loopOff -> "Təkrar: Sönülü"
                prof.settings.mockRepeatCount < 0 -> "Təkrar: Sonsuz"
                else -> "Təkrar: ${prof.settings.mockRepeatCount}x"
            }
            quickPillsRow.addView(
                UiKit.makeChipButton(
                    ctx, palette, loopPillText, AppIcon.REVERSE,
                    if (loopOff) palette.surface else palette.accentSoft,
                    if (loopOff) palette.textMuted else palette.accent,
                    if (loopOff) palette.border else palette.accent,
                    99f, 10f, 4.5f, 11.2f
                ) { cb.onToggleRepeatLoop() },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6f) }
            )
            val spdChip = UiKit.makeChipButton(
                ctx, palette, formatSpeedBadgeText(prof.settings), AppIcon.CAR,
                palette.surface, palette.accent, palette.border, 99f, 10f, 4.5f, 11.2f
            ) { cb.onOpenSpeedRepeatConfig() }
            liveSpeedChipTv = (spdChip.getChildAt(1) as? TextView)
            quickPillsRow.addView(spdChip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            card.addView(quickPillsRow)

            appendInlineSpeedSlider(card, palette, prof)
        }

        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val bLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6f) }
        val bLast = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

        if (!simStatus.active) {
            btnRow.addView(UiKit.makeChipButton(
                ctx, palette, "Başlat", AppIcon.PLAY,
                palette.accent, UiKit.WHITE, 0, 11f, 8f, 7.5f, 12f
            ) {
                if (isKonumSection) cb.onStartPointA(curLat, curLon, curLabel)
                else cb.onStartDefaultSimulation()
            }, bLp)
            btnRow.addView(UiKit.makeChipButton(
                ctx, palette, "Joystick", AppIcon.GPS,
                if (simStatus.joystickVisible) palette.accent else palette.surface,
                if (simStatus.joystickVisible) UiKit.WHITE else palette.text,
                if (simStatus.joystickVisible) 0 else palette.border,
                11f, 8f, 7.5f, 12f
            ) { cb.onToggleJoystick() }, bLp)
            btnRow.addView(UiKit.makeChipButton(
                ctx, palette, "Teleport", AppIcon.SHIELD,
                palette.surface, palette.text, palette.border, 11f, 8f, 7.5f, 12f
            ) { cb.onQuickTeleport() }, bLast)
        } else {
            if (simStatus.routePlaying) {
                btnRow.addView(UiKit.makeChipButton(
                    ctx, palette,
                    if (simStatus.routePaused) "Davam" else "Pauza",
                    if (simStatus.routePaused) AppIcon.PLAY else AppIcon.PAUSE,
                    palette.warningSoft, palette.warning, palette.warning, 11f, 6f, 7.5f, 11.5f
                ) { cb.onPauseResumeSimulation() }, bLp)
            }
            btnRow.addView(UiKit.makeChipButton(
                ctx, palette, "Dayandır", AppIcon.STOP,
                palette.danger, UiKit.WHITE, 0, 11f, 6f, 7.5f, 11.5f
            ) { cb.onStopSimulation() }, bLp)
            btnRow.addView(UiKit.makeChipButton(
                ctx, palette, "Joystick", AppIcon.GPS,
                if (simStatus.joystickVisible) palette.accent else palette.surface,
                if (simStatus.joystickVisible) UiKit.WHITE else palette.text,
                if (simStatus.joystickVisible) 0 else palette.border,
                11f, 6f, 7.5f, 11.5f
            ) { cb.onToggleJoystick() }, bLp)
            btnRow.addView(UiKit.makeChipButton(
                ctx, palette, "Teleport", AppIcon.SHIELD,
                palette.surface, palette.text, palette.border, 11f, 6f, 7.5f, 11.5f
            ) { cb.onQuickTeleport() }, bLast)
        }
        card.addView(btnRow)

        card.addView(
            UiKit.makeChipButton(
                ctx, palette, "Sabit A → B Ünvana Get", AppIcon.BRANCH,
                palette.surface, palette.accent, palette.accent,
                11f, 12f, 7.5f, 12.2f
            ) {
                if (isKonumSection) cb.onOpenGoToBFromPointA(curLat, curLon, curLabel)
                else cb.onOpenNavPlanner()
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(7f)
            }
        )
        return card
    }

    private fun appendLiveProgressTrack(card: LinearLayout, palette: ThemePalette, simStatus: SimUiStatus) {
        if (simStatus.active && simStatus.routePlaying && simStatus.routeTotalM > 0.5) {
            val track = FrameLayout(ctx).apply {
                background = UiKit.roundBox(ctx, palette.surface, 99f)
            }
            val frac = (simStatus.routeDoneM / simStatus.routeTotalM).coerceIn(0.0, 1.0).toFloat()
            val fill = View(ctx).apply {
                background = UiKit.roundBox(ctx, palette.accent, 99f)
            }
            val initW = maxOf(dp(4f), (dp(280f) * frac).toInt())
            track.addView(fill, FrameLayout.LayoutParams(initW, FrameLayout.LayoutParams.MATCH_PARENT))
            track.post {
                if (track.width > 0) {
                    liveProgressTrackWidth = track.width
                    val lp = fill.layoutParams
                    lp.width = maxOf(dp(4f), (track.width * frac).toInt())
                    fill.layoutParams = lp
                }
            }
            liveProgressFill = fill
            card.addView(track, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4f)).apply {
                bottomMargin = dp(7f)
            })
        }
    }

    private fun appendInlineSpeedSlider(card: LinearLayout, palette: ThemePalette, prof: ProfileWorkspace) {
        val sliderRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(1f), 0, dp(8f))
        }
        sliderRow.addView(UiKit.makeText(ctx, "1", TextSize.MICRO, palette.textMuted))
        val curSpdInt = prof.settings.workingSpeed.toInt().coerceIn(1, 160)
        val spdSeek = UiKit.makeStyledSlider(
            ctx, palette, 1, 160, curSpdInt,
            palette.accent,
            onChanged = { newKmh ->
                isDraggingSpeedSlider = true
                liveSpeedChipTv?.text = formatSpeedBadgeText(prof.settings, newKmh.toDouble())
                cb.onInstantSpeedChanged(newKmh.toDouble(), false)
            },
            onStopTracking = { newKmh ->
                isDraggingSpeedSlider = false
                liveSpeedChipTv?.text = formatSpeedBadgeText(prof.settings, newKmh.toDouble())
                cb.onInstantSpeedChanged(newKmh.toDouble(), true)
            }
        )
        liveSpeedSeekBar = spdSeek
        sliderRow.addView(spdSeek, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(4f)
            marginEnd = dp(4f)
        })
        sliderRow.addView(UiKit.makeText(ctx, "160", TextSize.MICRO, palette.textMuted))
        card.addView(sliderRow)
    }

    fun updateTelemetry(prof: ProfileWorkspace, simStatus: SimUiStatus) {
        liveInfoTextView?.text = buildCommandCenterDesc(prof, simStatus)
        if (!isDraggingSpeedSlider) {
            val spd = prof.settings.workingSpeed.toInt().coerceIn(1, 160)
            liveSpeedChipTv?.text = formatSpeedBadgeText(prof.settings)
            val sb = liveSpeedSeekBar
            if (sb != null && sb.progress != spd - 1) {
                sb.progress = spd - 1
            }
        }
        val fill = liveProgressFill
        if (fill != null && simStatus.routePlaying && simStatus.routeTotalM > 0.5) {
            val frac = (simStatus.routeDoneM / simStatus.routeTotalM).coerceIn(0.0, 1.0).toFloat()
            val parentW = (fill.parent as? View)?.width ?: liveProgressTrackWidth
            if (parentW > 0) {
                liveProgressTrackWidth = parentW
                val lp = fill.layoutParams
                lp.width = maxOf(dp(4f), (parentW * frac).toInt())
                fill.layoutParams = lp
            }
        }
    }

    private fun formatSpeedBadgeText(settings: SimProfileSettings, speedKmh: Double = settings.workingSpeed): String {
        val m = speedProfileShortName(settings.speedProfile)
        return "$m · ${"%.0f".format(java.util.Locale.US, speedKmh)} km/s"
    }

    private fun buildEngineTag(simStatus: SimUiStatus): String {
        val isErr = simStatus.mockDenied && simStatus.injectError.isNotBlank() && !simStatus.active
        return when {
            isErr -> "İnjeksiya Xətası"
            simStatus.hookMode == 2 && simStatus.selinuxLabel.isNotBlank() -> "Native Root · ${simStatus.selinuxLabel}"
            simStatus.hookMode == 2 -> "Native Root"
            simStatus.hookActive -> "LSPosed"
            simStatus.rootUidGranted -> "Root UID 0"
            else -> "GPS Mühərriki"
        }
    }

    private fun buildCommandCenterDesc(prof: ProfileWorkspace, simStatus: SimUiStatus): String {
        val prefix = buildEngineTag(simStatus)
        val detail = when {
            simStatus.mockDenied && simStatus.injectError.isNotBlank() -> simStatus.injectError
            simStatus.routePlaying && simStatus.activeRouteName.isNotBlank() ->
                "${RouteFormat.formatDistance(simStatus.routeDoneM)} / ${RouteFormat.formatDistance(simStatus.routeTotalM)} · ${"%.0f".format(java.util.Locale.US, simStatus.speedMs * 3.6)} km/s"
            simStatus.active ->
                "%.6f, %.6f · Sabit nöqtə işləyir".format(java.util.Locale.US, simStatus.lat, simStatus.lon)
            simStatus.joystickVisible -> "Üzən Joystick açıqdır"
            currentTab() == 0 ->
                "%.6f, %.6f · Sabit başlamağa hazırdır".format(java.util.Locale.US, simStatus.fixedALat, simStatus.fixedALon)
            else -> {
                val selRoute = prof.routes.firstOrNull { it.id == prof.activeRouteId } ?: prof.routes.firstOrNull()
                if (selRoute != null) "Seçilmiş: ${selRoute.name}"
                else "%.5f, %.5f · Başlamağa hazırdır".format(java.util.Locale.US, simStatus.lat, simStatus.lon)
            }
        }
        return if (simStatus.mockDenied && simStatus.injectError.isNotBlank() && !simStatus.active) detail else "$prefix · $detail"
    }

    companion object {
        fun speedProfileShortName(profCode: String): String = when (profCode) {
            "dynamic" -> "Dinamik"
            "walk" -> "Piyada"
            "fixed" -> "Sabit"
            else -> "Şəhər"
        }
    }
}
