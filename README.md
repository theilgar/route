# Marşrut Studiyası (v2.1.0 · 100% Pure Kotlin Native)

Android üçün tam yerli (**100% Pure Kotlin + Native Android UI**, WebView-siz) **marşrut çəkmə və redaktə** tətbiqi (`com.marsrut.studio`).  
**Fake Location** (`com.lerist.fakelocation`) tətbiqinin `.bak` ehtiyat nüsxə fayllarını oxumaq, üzərinə yeni marşrutlar əlavə etmək, nöqtə-nöqtə redaktə etmək və yenidən `.bak` (həmçinin GPX / GeoJSON) formatında ixrac etmək üçün hazırlanıb.

> **Konum mühərriki:** tətbiq marşrutu və ya sabit nöqtəni sistemə də ötürə bilir. Bunun üçün root və LSPosed lazımdır: Marşrut modulunu LSPosed-də **System Framework** (`android`) üçün aktiv edib cihazı yenidən başladın. Modul `system_server` daxilində `LocationManagerService` və `LocationProviderManager` (Android 12+) axınına qoşulur və seçilmiş tətbiqlərə saxta konumu Mock Location bayrağı olmadan çatdırır. Fake Location kimi başqa konum modulları eyni anda aktiv olmamalıdır.

## Xüsusiyyətlər

- **Çoxlu Profillər (Ayrı `.bak` iş sahələri):** Hər profilin öz `.bak` faylı (`data.bak`, `Kuryer.bak` və s.), sürət parametrləri və marşrut siyahısı var; yeni profil yaratmaq, mövcud `.bak` faylını birbaşa **yeni profil kimi açmaq**, profil adını dəyişmək və dublikat etmək.
- **Sürətli Marşrut Mərkəzi (2 Tab + Tam Ekran Xəritə):** Tətbiq birbaşa `Marşrutlar` ekranında açılır; xəritə yalnız yeni (AI / əl ilə) marşrut yaradıldıqda və ya siyahıdan marşrut seçildikdə tam ekran (yuxarı solda `Geri` düyməsi ilə) açılır.
- **`.bak` Fayl İdarəetməsi:** `Fayl və Ayarlar` bölməsində ayrılmış `Fayl` | `Ayarlar` keçidi; Fake Location `.bak` faylını açmaq, birləşdirmək/əvəz etmək, açılmış faylın üzərinə yazmaq, **yeni boş `.bak` yaratmaq**, **bütün marşrutları silmək** və ya GPX/GeoJSON ixrac etmək (`header`, `current_route`, `history_route`, `working_speed` və s. qorunur).
- **Gemini AI Marşrut Köməkçisi:** Şəxsi Google Gemini API açarı (**Avtomatik aktiv model seçimi** + `Açarı Yoxla` testi, `gemini-3.8-flash` / `gemini-3.5-flash-lite` / `gemini-2.5-*` dəstəyi) ilə sərbəst mətndən bir və ya bir neçə fərqli B nöqtəsinə gediş/dönüş marşrutlarını avtomatik planlaşdırmaq, Nominatim və OSRM küçə yolları ilə xəritədə yaratmaq.
- **Native 2D Xəritə Mühərriki (`MapCanvasView`):** WebView olmadan birbaşa hardware-accelerated Android `Canvas` üzərində sıçrayışsız pan, pinch zoom, Google Maps üslubunda tək barmaqla 2x-toxun+sürüşdür zoom, LIFO görünüş-prioritetli yaddaş + disk tile keşi və ikitərəfli (parent + child) tile ehtiyat göstərməsi; Ayarlardan seçilən provayderlər (**Google Maps HD**, **CARTO Voyager HD**, **OpenStreetMap + Esri Peyk**) və **Küçə**, **Peyk**, **Qaranlıq** qatları.
- **Optimal Yol Mühərriki (OSRM / Valhalla / Google Routes API) və Xarici Keçidlər:** `Alət -> Optimal / Alternativ Yol Seç` ilə eyni anda xəritədə 2–3 alternativ yolu müqayisə etmək, **Ən sürətli**, **Ən qısa**, **Magistralsız** və **Dayancaqları optimal sırala** rejimlərini seçmək; Ayarlardan istəyə bağlı **Google Routes API** açarı qoşmaq və marşrutu **Google Maps** / **Waze**-də birbaşa açmaq.
- **Marşrut Önizləmə Simulyasiyası (`Oynat`):** Seçilmiş marşrut boyunca `1x / 3x / 10x / 25x` sürət tənzimləməsi və slayder ilə hərəkət önizləməsi.
- **Toplu Seçim Rejimi:** Marşrutlar siyahısında birdən çox marşrutu seçərək tək toxunuşla silmək, birləşdirmək və ya ayrıca `.bak` faylı kimi ixrac etmək.
- **Hibrid Çəkmə və Redaktə:**
  - **Yol çək:** Maşın, Piyada, Velosiped (OSRM küçə marşrutlaması) və internet olmadıqda Düz xətt rejimi; dayancaq nöqtələrini sürükləyərək yolu yenidən hesablama.
  - **Nöqtələr:** GPU üzərində fərdi nöqtələri seçib sürükləmə, koordinat (`latitude` / `longitude`), gözləmə müddəti (`stickTime`) və ad redaktəsi, araya nöqtə əlavə etmə, əvvəldən/sondan kəsmə, 15m sıxlaşdırma, **Realistik GPS titrəmə (±2.5m)** və Douglas-Peucker sadələşdirmə.
  - **Qısalt / Alt:** Marşrut üzərində `1–2` pinləri, xəttə toxunma və ya **ikiqat sürgü** ilə narıncı hissəni seçib, həmin hissəni **Özüm çəkim** (`Maşın`, `Piyada`, `Velosiped`, `Düz xətt`) və ya **Alternativ tap** (`OSRM + Valhalla` müqayisəsi: xəritədə mavi yola/km nişanına toxunaraq seçmə + `+` nöqtəsini başqa küçəyə dartaraq yönləndirmə) ilə əvəz edib **Tətbiq et** ilə yadda saxlamaq (həm redaktorda ara nöqtələr üzrə addım-addım, həm də normal xəritə kartında **Geri al** dəstəyi ilə).
- **Marşrut Alətləri və Hamar İnterfeys:** GPU açılıb-bağlanan tab və modal animasiyaları, ad dəyişmə, dublikat, istiqaməti tərsinə çevirmə, 2+ marşrutu birləşdirmə (OSRM boşluq bağlama ilə), ünvan/koordinat/Google Maps linki axtarışı, GPX və GeoJSON idxal/ixracı (son seçilmiş marşrut avtomatik `.bak` `current_route` kimi saxlanılır).

## Hazır APK

Repozitoriyadakı [MarsrutStudiyasi.apk](MarsrutStudiyasi.apk) faylını birbaşa Android cihazınıza quraşdıra bilərsiniz (`Android 7.0+` / API `24+`).

## Mənbədən Yığma (Termux / Linux)

APK yalnız telefonda (Termux) yığılır: native kitabxanalar Android sistem kitabxanalarına qarşı linklənir.

Tələblər: `kotlin` (`kotlinc`), `openjdk-21` (və ya JDK 11+), `aapt2`, `d8`, `apksigner`, `clang`, `lld`, `python3`, `curl`.

```bash
sudo bash build.sh
```

Xposed API (`stubs/`) yalnız komplyasiya üçündür: LSPosed APK-sında `de.robv.android.xposed` sinifləri olan modulu yükləmir, ona görə skript belə sinif dex-ə düşərsə dayanır.

Skript `sdk/android.jar` mövcud deyilsə avtomatik olaraq Android 34 SDK platformasını endirir, saf Kotlin mənbələrini `kotlinc` + `d8` (və `kotlin-stdlib`) ilə komplyasiya edir, multi-dex daxil bütün saxlanan hissələri 4-bayt düzür və `MarsrutStudiyasi.apk` faylını imzalayır.
