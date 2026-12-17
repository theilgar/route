package com.marsrut.studio

import android.content.Context
import android.view.Gravity
import android.widget.*

/** Fayl tab: the current profile and the .bak save actions ("Fayl Aç" sits in the top bar). */
internal class FileTab(
    private val ctx: Context,
    private val cb: WorkspaceCallbacks,
    private val kit: WorkspaceKit,
    private val tabHost: WorkspaceTabHost
) {
    val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    private fun dp(v: Float): Int = UiKit.dp(ctx, v)

    fun render(palette: ThemePalette, prof: ProfileWorkspace) {
        body.removeAllViews()
        body.setPadding(
            dp(16f),
            dp(14f),
            dp(16f),
            dp(32f) + tabHost.bottomInsetPx
        )

        body.addView(kit.makeGroupBox(palette, "Cari İş Sahəsi (Profil)") { grp ->
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.USER, prof.name,
                "${prof.lastBakName} · ${prof.routes.size} marşrut",
                "Dəyiş", palette.accent
            ) { cb.onOpenProfileManager() })
        })

        body.addView(kit.makeGroupBox(palette, "Saxlama (.bak)") { grp ->
            // "Fayl Aç" lives in the top bar of this tab; only save actions are listed here.
            if (prof.lastBakUri.isNotBlank()) {
                grp.addView(UiKit.makeSettingsRow(ctx, palette, AppIcon.SAVE, "Mövcud Faylın Üstünə Yaz", prof.lastBakName, "Saxla", palette.accent) {
                    cb.onOverwriteBakFile()
                })
                grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            }
            grp.addView(UiKit.makeSettingsRow(ctx, palette, AppIcon.FOLDER, "Fərqli .bak Kimi Saxla", "Yeni marşrut ehtiyat faylı yarat (.bak)", "", palette.info) {
                cb.onSaveAsBakFile()
            })
        })

        body.addView(kit.makeGroupBox(palette, "İxrac (GPX / GeoJSON)") { grp ->
            val n = prof.routes.size
            val sub = if (n == 0) "Əvvəlcə marşrut yaradın" else "Profildəki $n marşrutu ixrac et"
            grp.addView(UiKit.makeSettingsRow(ctx, palette, AppIcon.SAVE, "GPX kimi saxla (.gpx)", sub, "", palette.accent) {
                if (n > 0) cb.onExportGpx()
            })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(ctx, palette, AppIcon.SAVE, "GeoJSON kimi saxla (.geojson)", sub, "", palette.info) {
                if (n > 0) cb.onExportGeoJson()
            })
        })

        body.addView(kit.makeGroupBox(palette, "Məlumat Ehtiyat Nüsxəsi") { grp ->
            grp.addView(UiKit.makeSettingsRow(ctx, palette, AppIcon.SAVE, "Bütün məlumatları ixrac et (.json)", "Profillər, marşrutlar, ayarlar və açarlar", "", palette.warning) {
                cb.onExportWorkspaceBackup()
            })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(ctx, palette, AppIcon.OPEN_FILE, "Ehtiyat nüsxəsini bərpa et (.json)", "Mövcud iş sahəsini fayldakı ilə əvəzləyir", "", palette.info) {
                cb.onImportWorkspaceBackup()
            })
        })

        body.addView(UiKit.makeText(ctx, TextSize.CAPTION, palette.textMuted).apply {
            // Version comes from the installed package, so it never goes stale.
            val ver = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (_: Exception) { null }
            text = "Marşrut Studiyası" + (if (ver.isNullOrBlank()) "" else " v$ver") + " · .bak ehtiyat nüsxəsi tam dəstəklənir"
            gravity = Gravity.CENTER
            setPadding(0, dp(10f), 0, 0)
        })
    }
}
