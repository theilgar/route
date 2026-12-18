package com.marsrut.studio

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.Toast
import com.marsrut.studio.ipc.PrefsStore
import com.marsrut.studio.ipc.RootHelper
import java.io.File
import java.util.Locale

/**
 * Extra Ayarlar groups in the spirit of Fake Location's settings: joystick/GPS helpers,
 * runtime cleanup and cache maintenance. Kept out of [WorkspaceScreens.buildSettingsSegment]
 * so the engine-owned groups stay untouched.
 */
internal class SettingsExtras(
    private val ctx: Context,
    private val cb: WorkspaceCallbacks,
    private val kit: WorkspaceKit
) {
    private fun dp(v: Float): Int = UiKit.dp(ctx, v)

    fun render(
        body: LinearLayout,
        palette: ThemePalette,
        simStatus: SimUiStatus,
        onChanged: () -> Unit
    ) {
        val prefs = PrefsStore(ctx)
        val dirLabel = if (prefs.getRockerDirMode() == 0) "Cihaza görə" else "Şimala görə"
        val fixedLabel = if (prefs.isRockerFixed()) "Kilidli" else "Sərbəst"
        val gpsLabel = if (prefs.isMockGpsSignal()) "Açıq" else "Sönülü"
        val ivMs = prefs.getUpdateIntervalMs()

        body.addView(kit.makeGroupBox(palette, "FakeLocation Üslubunda Əlavə Nəzarət") { grp ->
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.GPS,
                "GPS Yenilənmə Tezliyi",
                "Fake Location kimi: hər $ivMs ms-də bir konum yenilənməsi (20 – 5000 ms)",
                "${ivMs}ms", palette.accent
            ) { showUpdateFrequencySheet(palette, prefs, onChanged) })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.GPS,
                "Joystick, İstiqamət & GPS Siqnalı",
                "%.1f m/s · %s · %s · GPS: %s".format(
                    Locale.US, prefs.getRockerSpeedMs(), dirLabel, fixedLabel, gpsLabel
                ),
                "Düzəlt", palette.accent
            ) { showJoystickSettings(palette, prefs, onChanged) })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.SHIELD,
                "Mühit Təmizlənməsi (Root)",
                "Müvəqqəti root fayllarını silir və SELinux Enforcing-ə qaytarır",
                "", palette.warning
            ) { confirmCleanup(palette, simStatus.active) })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.LAYERS,
                "Xəritə Keşini Təmizlə",
                "Yüklənmiş xəritə tile-larını cihaz yaddaşından silir",
                "", palette.info
            ) { confirmClearTileCache(palette) })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.SHIELD,
                "Runtime Image Keşini Təmizlə",
                "Telefon/GMS ART keşini köhnə hook izlərindən təmizlə (çökmə olubsa)",
                "", palette.warning
            ) { confirmClearRuntimeImages(palette) })
        })
    }

    /** Fake Location's "Location Update Frequency (ms/once)" as a native sheet. */
    private fun showUpdateFrequencySheet(palette: ThemePalette, prefs: PrefsStore, onChanged: () -> Unit) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(UiKit.makeModalHeader(
            ctx, palette,
            "GPS Yenilənmə Tezliyi",
            "Konumun neçə millisaniyədən bir sistemə bildiriləcəyi (ms/once)"
        ))

        box.addView(UiKit.makeFieldLabel(ctx, palette, "İnterval (ms)"))
        val et = UiKit.makeEditText(
            ctx, palette, "250",
            prefs.getUpdateIntervalMs().toString(),
            true, InputType.TYPE_CLASS_NUMBER
        )
        box.addView(et)

        val presets = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8f), 0, dp(4f))
        }
        listOf(20L, 50L, 100L, 250L, 500L).forEachIndexed { idx, ms ->
            presets.addView(
                UiKit.makeChipButton(ctx, palette, "${ms}ms", null, palette.cardElevated, palette.text, palette.border, 10f, 8f, 5f, 11f) {
                    et.setText(ms.toString())
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = dp(4f)
                }
            )
        }
        box.addView(presets)
        box.addView(UiKit.makeText(
            ctx,
            "Kiçik interval daha axıcı hərəkət, böyük interval daha az batareya sərfi deməkdir. Dəyişiklik növbəti yenilənmədən etibarən qüvvəyə minir.",
            TextSize.CAPTION, palette.textMuted
        ).apply { setPadding(0, dp(2f), 0, dp(6f)) })

        lateinit var dlg: android.app.Dialog
        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12f), 0, 0)
        }
        btnRow.addView(
            UiKit.makeChipButton(ctx, palette, "Ləğv et", null, palette.cardElevated, palette.textMuted) { dlg.dismiss() },
            LinearLayout.LayoutParams(0, dp(44f), 1f).apply { marginEnd = dp(8f) }
        )
        btnRow.addView(
            UiKit.makeChipButton(ctx, palette, "Saxla", AppIcon.CHECK, palette.accent, UiKit.WHITE, 0) {
                val v = (et.text.toString().toLongOrNull() ?: prefs.getUpdateIntervalMs()).coerceIn(20L, 5000L)
                prefs.setUpdateIntervalMs(v)
                dlg.dismiss()
                Toast.makeText(ctx, "GPS yenilənmə tezliyi: ${v}ms", Toast.LENGTH_SHORT).show()
                onChanged()
            },
            LinearLayout.LayoutParams(0, dp(44f), 1.3f)
        )
        box.addView(btnRow)
        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    private fun showJoystickSettings(palette: ThemePalette, prefs: PrefsStore, onChanged: () -> Unit) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(UiKit.makeModalHeader(
            ctx, palette,
            "Joystick Parametrləri",
            "Hərəkət sürəti, istiqamət rejimi, kilid və GPS siqnalı"
        ))

        box.addView(UiKit.makeFieldLabel(ctx, palette, "Hərəkət sürəti (m/s, 0.5 – 120)"))
        val etSpeed = UiKit.makeEditText(
            ctx, palette, "10.0",
            String.format(Locale.US, "%.1f", prefs.getRockerSpeedMs()),
            true, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        )
        box.addView(etSpeed)

        val presetRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6f), 0, dp(4f))
        }
        listOf(1.5f, 3f, 8f, 15f, 50f).forEachIndexed { idx, v ->
            presetRow.addView(
                UiKit.makeChipButton(ctx, palette, "${v.toInt()} m/s", null, palette.cardElevated, palette.text, palette.border, 10f, 6f, 5f, 11f) {
                    etSpeed.setText(if (v % 1f == 0f) v.toInt().toString() else v.toString())
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = dp(4f)
                }
            )
        }
        box.addView(presetRow)

        val swNorth = Switch(ctx).apply {
            text = "İstiqamət Şimala görə (sönülü: cihaza görə)"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.BODY.sp)
            isChecked = prefs.getRockerDirMode() != 0
            setPadding(0, dp(10f), 0, dp(4f))
        }
        box.addView(swNorth)

        val swFixed = Switch(ctx).apply {
            text = "İstiqaməti kilidlə (Fixed)"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.BODY.sp)
            isChecked = prefs.isRockerFixed()
            setPadding(0, dp(4f), 0, dp(4f))
        }
        box.addView(swFixed)

        val swGps = Switch(ctx).apply {
            text = "GPS siqnalını simulyasiya et (ROOT)"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.BODY.sp)
            isChecked = prefs.isMockGpsSignal()
            setPadding(0, dp(4f), 0, dp(6f))
        }
        box.addView(swGps)

        lateinit var dlg: android.app.Dialog
        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12f), 0, 0)
        }
        btnRow.addView(
            UiKit.makeChipButton(ctx, palette, "Ləğv et", null, palette.cardElevated, palette.textMuted) { dlg.dismiss() },
            LinearLayout.LayoutParams(0, dp(44f), 1f).apply { marginEnd = dp(8f) }
        )
        btnRow.addView(
            UiKit.makeChipButton(ctx, palette, "Saxla", AppIcon.CHECK, palette.accent, UiKit.WHITE, 0) {
                val speed = (etSpeed.text.toString().toFloatOrNull() ?: prefs.getRockerSpeedMs()).coerceIn(0.5f, 120f)
                prefs.setRockerSpeedMs(speed)
                prefs.setRockerDirMode(if (swNorth.isChecked) 1 else 0)
                prefs.setRockerFixed(swFixed.isChecked)
                prefs.setMockGpsSignal(swGps.isChecked)
                dlg.dismiss()
                Toast.makeText(ctx, "Joystick parametrləri saxlanıldı", Toast.LENGTH_SHORT).show()
                onChanged()
            },
            LinearLayout.LayoutParams(0, dp(44f), 1.3f)
        )
        box.addView(btnRow)
        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    private fun confirmCleanup(palette: ThemePalette, active: Boolean) {
        val msg = if (active) {
            "Simulyasiya dayandırılacaq, müvəqqəti root faylları silinəcək və SELinux Enforcing-ə qaytarılacaq."
        } else {
            "Müvəqqəti root faylları silinəcək və SELinux Enforcing-ə qaytarılacaq."
        }
        UiKit.showConfirmDialog(ctx, palette, "Mühiti təmizlə?", msg, "Təmizlə", danger = false) {
            if (active) {
                cb.onStopSimulation()
                Handler(Looper.getMainLooper()).postDelayed({ runCleanup() }, 700L)
            } else {
                runCleanup()
            }
        }
    }

    private fun runCleanup() {
        Toast.makeText(ctx, "Mühit təmizlənir...", Toast.LENGTH_SHORT).show()
        Thread {
            RootHelper.cleanupRootSession(ctx)
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(ctx, "Mühit təmizləndi", Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    private fun confirmClearRuntimeImages(palette: ThemePalette) {
        UiKit.showConfirmDialog(
            ctx, palette,
            "Runtime image keşi təmizlənsin?",
            "Telefon və GMS-in ART app image faylları köhnə hook izləri ilə qalıbsa, onlar kənara köçürülür və sistem təzəsini yaradır. Zəng/SMS xidməti çöküyorsa bunu istifadə edin.",
            "Təmizlə", danger = false
        ) {
            val result = RootHelper.clearStaleRuntimeImages(ctx)
            val moved = Regex("MOVED_RUNTIME_IMAGES=(\\d+)").find(result.output)?.groupValues?.get(1) ?: "0"
            Toast.makeText(
                ctx,
                if (result.ok) "Runtime image keşi təmizləndi: $moved fayl" else "Təmizləmə alınmadı: ${result.error.ifBlank { result.output }}",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun confirmClearTileCache(palette: ThemePalette) {
        UiKit.showConfirmDialog(
            ctx, palette,
            "Xəritə keşi silinsin?",
            "Yüklənmiş xəritə tile-ları cihaz yaddaşından silinəcək. Növbəti açılışda yenidən yüklənəcək.",
            "Təmizlə", danger = false
        ) {
            val cacheDir = File(ctx.cacheDir, "map_tiles")
            Thread {
                val removed = cacheDir.deleteRecursively()
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(
                        ctx,
                        if (removed) "Xəritə keşi təmizləndi" else "Silinəcək keş faylı yoxdur",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }.start()
        }
    }
}
