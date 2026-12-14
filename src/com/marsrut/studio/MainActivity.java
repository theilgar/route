package com.marsrut.studio;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Insets;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.util.Log;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

public class MainActivity extends Activity {
    private static final int REQ_OPEN_FILE = 1001;
    private static final int REQ_SAVE_FILE = 1002;
    private static final int REQ_LOCATION = 1003;

    private static final String APP_HOST = "app.local";

    private WebView webView;
    private final ExecutorService executor = Executors.newCachedThreadPool();

    private String pendingOpenMode = "bak";
    private byte[] pendingSaveBytes = null;
    private String pendingSaveName = "data.bak";
    private CancellationSignal locationCancel = null;
    private int safeTopDp = 0;
    private int safeBottomDp = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        installCrashRecorder();
        super.onCreate(savedInstanceState);

        String previousCrash = readPreviousCrash();
        if (previousCrash != null) {
            showErrorScreen("Əvvəlki açılışda xəta baş verdi:\n\n" + previousCrash, true);
            return;
        }

        initWebViewSafe();
    }

    private void installCrashRecorder() {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            try {
                File f = new File(getFilesDir(), "last_crash.txt");
                String msg = "Thread: " + thread.getName() + "\n" + Log.getStackTraceString(throwable);
                try (FileOutputStream fos = new FileOutputStream(f)) {
                    fos.write(msg.getBytes(StandardCharsets.UTF_8));
                }
            } catch (Throwable ignored) {
            }
            if (prev != null) {
                prev.uncaughtException(thread, throwable);
            }
        });
    }

    private String readPreviousCrash() {
        try {
            File f = new File(getFilesDir(), "last_crash.txt");
            if (!f.exists()) return null;
            byte[] b;
            try (FileInputStream fis = new FileInputStream(f)) {
                b = readAllBytes(fis, 128 * 1024);
            }
            return new String(b, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }

    private void clearPreviousCrash() {
        try {
            File f = new File(getFilesDir(), "last_crash.txt");
            if (f.exists()) f.delete();
        } catch (Throwable ignored) {
        }
    }

    private void initWebViewSafe() {
        try {
            webView = new WebView(this);
            webView.setBackgroundColor(Color.parseColor("#0B1120"));
            setContentView(webView);
            webView.post(() -> applySystemBars(true));

            webView.setOnApplyWindowInsetsListener((v, insets) -> {
                try {
                    float density = getResources().getDisplayMetrics().density;
                    if (density <= 0f) density = 1f;
                    int topPx = 0;
                    int botPx = 0;
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        Insets sys = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                        topPx = sys.top;
                        botPx = sys.bottom;
                    } else {
                        topPx = insets.getSystemWindowInsetTop();
                        botPx = insets.getSystemWindowInsetBottom();
                    }
                    safeTopDp = Math.round(topPx / density);
                    safeBottomDp = Math.round(botPx / density);
                    dispatchJs("window.__setSafeInsets && window.__setSafeInsets(" + safeTopDp + "," + safeBottomDp + ")");
                } catch (Throwable ignored) {
                }
                return insets;
            });

            WebSettings settings = webView.getSettings();
            settings.setJavaScriptEnabled(true);
            settings.setDomStorageEnabled(true);
            settings.setDatabaseEnabled(true);
            settings.setAllowFileAccess(false);
            settings.setBuiltInZoomControls(false);
            settings.setDisplayZoomControls(false);
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
            String ua = settings.getUserAgentString();
            if (ua != null) {
                settings.setUserAgentString(ua + " MarsrutStudiyasi/1.0");
            }

            webView.addJavascriptInterface(new AndroidBridge(), "AndroidBridge");

            webView.setWebChromeClient(new WebChromeClient());
            webView.setWebViewClient(new WebViewClient() {
                @Override
                public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                    Uri uri = request.getUrl();
                    if (uri != null && APP_HOST.equalsIgnoreCase(uri.getHost())) {
                        return serveAsset(uri.getPath());
                    }
                    return super.shouldInterceptRequest(view, request);
                }

                @Override
                public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    Uri uri = request.getUrl();
                    if (uri != null && APP_HOST.equalsIgnoreCase(uri.getHost())) {
                        return false;
                    }
                    if (uri != null && ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))) {
                        try {
                            startActivity(new Intent(Intent.ACTION_VIEW, uri));
                        } catch (Exception ignored) {
                        }
                        return true;
                    }
                    return true;
                }

                @Override
                public void onPageFinished(WebView view, String url) {
                    super.onPageFinished(view, url);
                    dispatchJs("window.__setSafeInsets && window.__setSafeInsets(" + safeTopDp + "," + safeBottomDp + ")");
                }

                @Override
                public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                    if (request != null && request.isForMainFrame()) {
                        String desc = (error != null && error.getDescription() != null)
                                ? error.getDescription().toString() : "WebView yükləmə xətası";
                        int code = (error != null) ? error.getErrorCode() : -1;
                        runOnUiThread(() -> showErrorScreen("Səhifə yüklənmədi (kod " + code + "):\n" + desc, false));
                    }
                }

                @Override
                public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                    runOnUiThread(() -> showErrorScreen("WebView render prosesi dayandı. Yenidən cəhd edin.", false));
                    return true;
                }
            });

            webView.loadUrl("https://" + APP_HOST + "/index.html");
        } catch (Throwable t) {
            showErrorScreen("Tətbiq başlanğıc xətası:\n\n" + Log.getStackTraceString(t), false);
        }
    }

    private void showErrorScreen(final String text, final boolean fromPreviousCrash) {
        try {
            LinearLayout root = new LinearLayout(this);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackgroundColor(Color.parseColor("#0B1120"));
            int pad = (int) (16 * getResources().getDisplayMetrics().density);
            root.setPadding(pad, pad * 2, pad, pad);

            TextView title = new TextView(this);
            title.setText("Marşrut Studiyası — Diaqnostika");
            title.setTextColor(Color.parseColor("#F8FAFC"));
            title.setTextSize(18f);
            title.setPadding(0, 0, 0, pad / 2);
            root.addView(title);

            LinearLayout btnRow = new LinearLayout(this);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);

            Button copyBtn = new Button(this);
            copyBtn.setText("Xətanı kopyala");
            copyBtn.setOnClickListener(v -> {
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("error", text));
                        Toast.makeText(MainActivity.this, "Kopyalandı", Toast.LENGTH_SHORT).show();
                    }
                } catch (Throwable ignored) {
                }
            });
            btnRow.addView(copyBtn);

            Button retryBtn = new Button(this);
            retryBtn.setText("Yenidən aç");
            retryBtn.setOnClickListener(v -> {
                if (fromPreviousCrash) clearPreviousCrash();
                initWebViewSafe();
            });
            btnRow.addView(retryBtn);
            root.addView(btnRow);

            ScrollView sv = new ScrollView(this);
            TextView tv = new TextView(this);
            tv.setText(text);
            tv.setTextColor(Color.parseColor("#FCA5A5"));
            tv.setTextSize(12f);
            tv.setTextIsSelectable(true);
            tv.setPadding(0, pad, 0, pad);
            sv.addView(tv);
            root.addView(sv, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f));

            setContentView(root);
        } catch (Throwable ignored) {
        }
    }

    private WebResourceResponse serveAsset(String rawPath) {
        String path = (rawPath == null || rawPath.isEmpty() || "/".equals(rawPath)) ? "index.html" : rawPath;
        if (path.startsWith("/")) {
            path = path.substring(1);
        }
        if (path.contains("..")) {
            return new WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden",
                    new HashMap<>(), new ByteArrayInputStream(new byte[0]));
        }
        try {
            InputStream is = getAssets().open(path);
            String mime = guessMimeType(path);
            String encoding = (mime.startsWith("text/") || mime.contains("javascript") || mime.contains("json") || mime.contains("svg"))
                    ? "UTF-8" : null;
            Map<String, String> headers = new HashMap<>();
            headers.put("Cache-Control", "no-store");
            return new WebResourceResponse(mime, encoding, 200, "OK", headers, is);
        } catch (IOException e) {
            return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
                    new HashMap<>(), new ByteArrayInputStream(new byte[0]));
        }
    }

    private String guessMimeType(String path) {
        String lower = path.toLowerCase();
        if (lower.endsWith(".html")) return "text/html";
        if (lower.endsWith(".js")) return "application/javascript";
        if (lower.endsWith(".css")) return "text/css";
        if (lower.endsWith(".json")) return "application/json";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (lower.endsWith(".ico")) return "image/x-icon";
        return "application/octet-stream";
    }

    private void applySystemBars(boolean dark) {
        try {
            Window window = getWindow();
            if (window == null) return;
            int bg = Color.parseColor(dark ? "#0B1120" : "#F8FAFC");
            window.setStatusBarColor(bg);
            window.setNavigationBarColor(bg);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowInsetsController controller = window.getInsetsController();
                if (controller != null) {
                    int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    controller.setSystemBarsAppearance(dark ? 0 : mask, mask);
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                View decor = window.getDecorView();
                int flags = decor.getSystemUiVisibility();
                if (dark) {
                    flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                } else {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                }
                decor.setSystemUiVisibility(flags);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null) {
            webView.evaluateJavascript(
                    "(function(){ return window.__onAndroidBack ? window.__onAndroidBack() : 'exit'; })()",
                    value -> {
                        if (value == null || !value.contains("handled")) {
                            finish();
                        }
                    });
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_OPEN_FILE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                final Uri uri = data.getData();
                final String mode = pendingOpenMode;
                executor.execute(() -> handleFileOpened(mode, uri, data.getFlags()));
            } else {
                dispatchJs("window.__onFileOpenCancelled && window.__onFileOpenCancelled()");
            }
        } else if (requestCode == REQ_SAVE_FILE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null && pendingSaveBytes != null) {
                final Uri uri = data.getData();
                final byte[] bytes = pendingSaveBytes;
                final String fallbackName = pendingSaveName;
                pendingSaveBytes = null;
                executor.execute(() -> handleFileSaveToUri(uri, bytes, fallbackName));
            } else {
                pendingSaveBytes = null;
                dispatchJs("window.__onFileSaved && window.__onFileSaved(false, '', '', 'cancelled')");
            }
        }
    }

    private void handleFileOpened(String mode, Uri uri, int flags) {
        try {
            int takeFlags = flags & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            if ((takeFlags & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0) {
                try {
                    getContentResolver().takePersistableUriPermission(uri, takeFlags);
                } catch (Exception ignored) {
                }
            }
            String fileName = queryDisplayName(uri, "data.bak");
            byte[] bytes;
            try (InputStream is = getContentResolver().openInputStream(uri)) {
                if (is == null) {
                    throw new IOException("Fayl oxunmadı");
                }
                bytes = readAllBytes(is, 25 * 1024 * 1024);
            }
            String b64 = Base64.encodeToString(bytes, Base64.NO_WRAP);
            String js = "window.__onFileOpened && window.__onFileOpened("
                    + jsQuote(mode) + ","
                    + jsQuote(fileName) + ","
                    + jsQuote(uri.toString()) + ","
                    + jsQuote(b64) + ")";
            dispatchJs(js);
        } catch (Exception e) {
            String err = e.getMessage() != null ? e.getMessage() : "Fayl oxuma xətası";
            dispatchJs("window.__onFileOpenError && window.__onFileOpenError(" + jsQuote(err) + ")");
        }
    }

    private void handleFileSaveToUri(Uri uri, byte[] bytes, String fallbackName) {
        try {
            try {
                getContentResolver().takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (Exception ignored) {
            }
            writeBytesToUri(uri, bytes);
            String fileName = queryDisplayName(uri, fallbackName);
            dispatchJs("window.__onFileSaved && window.__onFileSaved(true,"
                    + jsQuote(fileName) + ","
                    + jsQuote(uri.toString()) + ",'')");
        } catch (Exception e) {
            String err = e.getMessage() != null ? e.getMessage() : "Fayl yazma xətası";
            dispatchJs("window.__onFileSaved && window.__onFileSaved(false,'',"
                    + jsQuote(uri.toString()) + ","
                    + jsQuote(err) + ")");
        }
    }

    private void writeBytesToUri(Uri uri, byte[] bytes) throws IOException {
        OutputStream os = null;
        try {
            os = getContentResolver().openOutputStream(uri, "wt");
        } catch (Exception ignored) {
        }
        if (os == null) {
            os = getContentResolver().openOutputStream(uri);
        }
        if (os == null) {
            throw new IOException("Fayla yazmaq üçün icazə yoxdur");
        }
        try (OutputStream out = os) {
            out.write(bytes);
            out.flush();
        }
    }

    private String queryDisplayName(Uri uri, String fallback) {
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String name = c.getString(idx);
                    if (name != null && !name.trim().isEmpty()) {
                        return name;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    private byte[] readAllBytes(InputStream is, int maxBytes) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int total = 0;
        int n;
        while ((n = is.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) {
                throw new IOException("Fayl ölçüsü limitdən böyükdür");
            }
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_LOCATION) {
            boolean granted = false;
            for (int res : grantResults) {
                if (res == PackageManager.PERMISSION_GRANTED) {
                    granted = true;
                    break;
                }
            }
            if (granted) {
                fetchLocationNow();
            } else {
                dispatchJs("window.__onNativeLocation && window.__onNativeLocation(null, null, 'Məkan icazəsi verilmədi')");
            }
        }
    }

    @SuppressWarnings("MissingPermission")
    private void fetchLocationNow() {
        try {
            LocationManager lm = (LocationManager) getSystemService(LOCATION_SERVICE);
            if (lm == null) {
                dispatchJs("window.__onNativeLocation && window.__onNativeLocation(null, null, 'LocationManager əlçatan deyil')");
                return;
            }
            Location best = null;
            for (String provider : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
                try {
                    if (lm.isProviderEnabled(provider)) {
                        Location l = lm.getLastKnownLocation(provider);
                        if (l != null && (best == null || l.getTime() > best.getTime())) {
                            best = l;
                        }
                    }
                } catch (Exception ignored) {
                }
            }
            if (best != null && (System.currentTimeMillis() - best.getTime()) < 120000L) {
                dispatchJs("window.__onNativeLocation && window.__onNativeLocation("
                        + best.getLatitude() + "," + best.getLongitude() + ", '')");
                return;
            }

            String activeProvider = lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
                    ? LocationManager.GPS_PROVIDER
                    : (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) ? LocationManager.NETWORK_PROVIDER : null);

            if (activeProvider == null) {
                if (best != null) {
                    dispatchJs("window.__onNativeLocation && window.__onNativeLocation("
                            + best.getLatitude() + "," + best.getLongitude() + ", '')");
                } else {
                    dispatchJs("window.__onNativeLocation && window.__onNativeLocation(null, null, 'GPS / Məkan xidməti aktiv deyil')");
                }
                return;
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                if (locationCancel != null) {
                    locationCancel.cancel();
                }
                locationCancel = new CancellationSignal();
                lm.getCurrentLocation(activeProvider, locationCancel, getMainExecutor(), loc -> {
                    if (loc != null) {
                        dispatchJs("window.__onNativeLocation && window.__onNativeLocation("
                                + loc.getLatitude() + "," + loc.getLongitude() + ", '')");
                    } else {
                        dispatchJs("window.__onNativeLocation && window.__onNativeLocation(null, null, 'Məkan təyin edilə bilmədi')");
                    }
                });
            } else {
                lm.requestSingleUpdate(activeProvider, new LocationListener() {
                    @Override
                    public void onLocationChanged(Location loc) {
                        dispatchJs("window.__onNativeLocation && window.__onNativeLocation("
                                + loc.getLatitude() + "," + loc.getLongitude() + ", '')");
                    }

                    @Override
                    public void onStatusChanged(String p, int s, Bundle b) {}

                    @Override
                    public void onProviderEnabled(String p) {}

                    @Override
                    public void onProviderDisabled(String p) {}
                }, Looper.getMainLooper());
            }
        } catch (Exception e) {
            dispatchJs("window.__onNativeLocation && window.__onNativeLocation(null, null, "
                    + jsQuote(e.getMessage() != null ? e.getMessage() : "Məkan xətası") + ")");
        }
    }

    private void dispatchJs(String script) {
        runOnUiThread(() -> {
            if (webView != null) {
                webView.evaluateJavascript(script, null);
            }
        });
    }

    private static String jsQuote(String s) {
        if (s == null) return "''";
        StringBuilder sb = new StringBuilder(s.length() + 4);
        sb.append('\'');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\': sb.append("\\\\"); break;
                case '\'': sb.append("\\'"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\u2028': sb.append("\\u2028"); break;
                case '\u2029': sb.append("\\u2029"); break;
                default: sb.append(c);
            }
        }
        sb.append('\'');
        return sb.toString();
    }

    @Override
    protected void onDestroy() {
        if (locationCancel != null) {
            locationCancel.cancel();
        }
        executor.shutdownNow();
        super.onDestroy();
    }

    public class AndroidBridge {
        @JavascriptInterface
        public void pickImportFile(String mode) {
            runOnUiThread(() -> {
                pendingOpenMode = (mode != null && !mode.isEmpty()) ? mode : "bak";
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                try {
                    startActivityForResult(intent, REQ_OPEN_FILE);
                } catch (Exception e) {
                    dispatchJs("window.__onFileOpenError && window.__onFileOpenError('Fayl seçici açıla bilmədi')");
                }
            });
        }

        @JavascriptInterface
        public void saveAsFile(String suggestedName, String base64Content) {
            runOnUiThread(() -> {
                try {
                    pendingSaveBytes = Base64.decode(base64Content, Base64.DEFAULT);
                    pendingSaveName = (suggestedName != null && !suggestedName.isEmpty()) ? suggestedName : "data.bak";
                    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType("application/octet-stream");
                    intent.putExtra(Intent.EXTRA_TITLE, pendingSaveName);
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                    startActivityForResult(intent, REQ_SAVE_FILE);
                } catch (Exception e) {
                    pendingSaveBytes = null;
                    dispatchJs("window.__onFileSaved && window.__onFileSaved(false, '', '', 'Fayl yaratma pəncərəsi açıla bilmədi')");
                }
            });
        }

        @JavascriptInterface
        public void overwriteUri(String uriStr, String base64Content) {
            executor.execute(() -> {
                try {
                    Uri uri = Uri.parse(uriStr);
                    byte[] bytes = Base64.decode(base64Content, Base64.DEFAULT);
                    writeBytesToUri(uri, bytes);
                    String name = queryDisplayName(uri, "data.bak");
                    dispatchJs("window.__onFileSaved && window.__onFileSaved(true,"
                            + jsQuote(name) + "," + jsQuote(uriStr) + ",'')");
                } catch (Exception e) {
                    String err = e.getMessage() != null ? e.getMessage() : "Overwrite failed";
                    dispatchJs("window.__onFileSaved && window.__onFileSaved(false,'',"
                            + jsQuote(uriStr) + "," + jsQuote(err) + ")");
                }
            });
        }

        @JavascriptInterface
        public String loadWorkspace() {
            File file = new File(getFilesDir(), "workspace.json");
            if (!file.exists()) {
                return "";
            }
            try (InputStream is = new FileInputStream(file)) {
                byte[] bytes = readAllBytes(is, 25 * 1024 * 1024);
                return Base64.encodeToString(bytes, Base64.NO_WRAP);
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface
        public boolean saveWorkspace(String base64Json) {
            try {
                byte[] bytes = Base64.decode(base64Json, Base64.DEFAULT);
                File tmp = new File(getFilesDir(), "workspace.json.tmp");
                File target = new File(getFilesDir(), "workspace.json");
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    fos.write(bytes);
                    fos.flush();
                }
                return tmp.renameTo(target);
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public void nativeHttpGet(String reqId, String urlStr) {
            executeNativeHttp(reqId, "GET", urlStr, null, null);
        }

        @JavascriptInterface
        public void nativeHttpPost(String reqId, String urlStr, String headersJson, String bodyBase64) {
            executeNativeHttp(reqId, "POST", urlStr, headersJson, bodyBase64);
        }

        private void executeNativeHttp(String reqId, String method, String urlStr, String headersJson, String bodyBase64) {
            executor.execute(() -> {
                HttpURLConnection conn = null;
                try {
                    URL url = new URL(urlStr);
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setRequestMethod(method);
                    conn.setConnectTimeout(15000);
                    conn.setReadTimeout(55000);
                    conn.setInstanceFollowRedirects(true);
                    conn.setRequestProperty("User-Agent", "MarsrutStudiyasi/1.6 (Android Route Editor)");
                    conn.setRequestProperty("Accept", "application/json, */*");

                    if (headersJson != null && !headersJson.isEmpty()) {
                        JSONObject hdrs = new JSONObject(headersJson);
                        Iterator<String> keys = hdrs.keys();
                        while (keys.hasNext()) {
                            String k = keys.next();
                            String v = hdrs.optString(k, "").replaceAll("[\\r\\n]", "").trim();
                            if (!k.isEmpty() && !v.isEmpty()) {
                                conn.setRequestProperty(k, v);
                            }
                        }
                    }

                    if ("POST".equals(method) && bodyBase64 != null) {
                        byte[] payload = Base64.decode(bodyBase64, Base64.DEFAULT);
                        conn.setDoOutput(true);
                        conn.setFixedLengthStreamingMode(payload.length);
                        try (OutputStream os = conn.getOutputStream()) {
                            os.write(payload);
                            os.flush();
                        }
                    }

                    int code = conn.getResponseCode();
                    InputStream is = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
                    byte[] body = is != null ? readAllBytes(is, 10 * 1024 * 1024) : new byte[0];
                    String b64 = Base64.encodeToString(body, Base64.NO_WRAP);
                    dispatchJs("window.__onNativeHttp && window.__onNativeHttp("
                            + jsQuote(reqId) + "," + code + "," + jsQuote(b64) + ",'')");
                } catch (Exception e) {
                    String err = e.getMessage() != null ? e.getMessage() : "Şəbəkə xətası";
                    dispatchJs("window.__onNativeHttp && window.__onNativeHttp("
                            + jsQuote(reqId) + ",0,''," + jsQuote(err) + ")");
                } finally {
                    if (conn != null) {
                        conn.disconnect();
                    }
                }
            });
        }

        @JavascriptInterface
        public void requestCurrentLocation() {
            runOnUiThread(() -> {
                boolean hasFine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                        == PackageManager.PERMISSION_GRANTED;
                boolean hasCoarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                        == PackageManager.PERMISSION_GRANTED;
                if (hasFine || hasCoarse) {
                    fetchLocationNow();
                } else {
                    requestPermissions(
                            new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION},
                            REQ_LOCATION);
                }
            });
        }

        @JavascriptInterface
        public void setThemeMode(boolean dark) {
            runOnUiThread(() -> applySystemBars(dark));
        }

        @JavascriptInterface
        public void openExternalUrl(String urlStr) {
            runOnUiThread(() -> {
                if (urlStr == null || urlStr.trim().isEmpty()) return;
                try {
                    Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(urlStr.trim()));
                    startActivity(intent);
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "Xarici tətbiq tapılmadı", Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public void showToast(String msg) {
            runOnUiThread(() -> Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show());
        }
    }
}
