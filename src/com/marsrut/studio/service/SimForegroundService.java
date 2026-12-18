package com.marsrut.studio.service;

import android.animation.ValueAnimator;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationManager;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import com.marsrut.studio.AppIcon;
import com.marsrut.studio.JoystickUi;
import com.marsrut.studio.MainActivity;
import com.marsrut.studio.TextSize;
import com.marsrut.studio.ThemePalette;
import com.marsrut.studio.UiKit;
import com.marsrut.studio.engine.GeoMath;
import com.marsrut.studio.ipc.PrefsStore;
import com.marsrut.studio.ipc.RootHelper;
import com.marsrut.studio.ipc.SystemBridge;
import com.marsrut.studio.model.SimState;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Foreground location simulation engine, SELinux/Root ptrace & LSPosed hook bridge,
 * and floating Rocker Joystick overlay service for Marşrut Studiyası.
 */
public class SimForegroundService extends Service implements SensorEventListener {
    public static final String ACTION_START_POINT = "com.marsrut.studio.START_POINT";
    public static final String ACTION_START_ROUTE = "com.marsrut.studio.START_ROUTE";
    public static final String EXTRA_REPEAT_OVERRIDE = "repeatOverride";
    public static final String ACTION_STOP_SIM = "com.marsrut.studio.STOP_SIM";
    public static final String ACTION_PAUSE_RESUME = "com.marsrut.studio.PAUSE_RESUME";
    public static final String ACTION_SEEK_ROUTE = "com.marsrut.studio.SEEK_ROUTE";
    public static final String ACTION_REVERSE_ROUTE = "com.marsrut.studio.REVERSE_ROUTE";
    public static final String ACTION_SET_SPEED = "com.marsrut.studio.SET_SPEED";
    public static final String ACTION_PUSH_STATE = "com.marsrut.studio.PUSH_STATE";
    public static final String ACTION_TOGGLE_JOYSTICK = "com.marsrut.studio.TOGGLE_JOYSTICK";
    public static final String ACTION_HIDE_JOYSTICK = "com.marsrut.studio.HIDE_JOYSTICK";
    public static final String ACTION_STATE_BROADCAST = "com.marsrut.studio.STATE_UPDATE";

    private static final String CHANNEL_ID = "marsrut_sim_channel";
    public static final String CHANNEL_COMPLETE_ID = "marsrut_complete_v2";
    private static final int NOTIF_ID = 5101;
    private static final int NOTIF_COMPLETE_ID = 5102;
    private static final Object AUDIO_LOCK = new Object();
    private static final Handler AUDIO_HANDLER = new Handler(Looper.getMainLooper());
    private static MediaPlayer sActiveMediaPlayer = null;
    private static Ringtone sActiveRingtone = null;
    private static int sAudioGen = 0;
    private static final long TICK_MS = 100L;

    public static volatile SimState sLiveState = new SimState();
    public static volatile boolean sJoystickVisible = false;
    public static volatile boolean sRoutePlaying = false;
    public static volatile boolean sRoutePaused = false;
    public static volatile boolean sMockSecurityDenied = false;
    /** system_server still runs hooks loaded from a previous APK; a reboot is required. */
    private static volatile boolean sEngineUpgradeRequired = false;
    public static volatile int sHookMode = SystemBridge.HOOK_MODE_NONE;
    public static volatile String sLastInjectError = "";
    public static volatile String sActiveRouteId = "";
    public static volatile String sActiveRouteName = "";

    private static final List<SimState.GeoPoint> sActiveRoute = new ArrayList<>();
    private static double sTotalRouteMeters = 0.0;
    private static int sRouteSegIdx = 0;
    private static double sRouteSegProgressM = 0.0;
    private static double sRouteDoneMeters = 0.0;
    private static double sMilesMockedMeters = 0.0;
    private static int sRouteLoopDone = 0;
    private static int sRouteRepeatOverride = -2;
    private static long sRoutePauseUntilMs = 0L;

    private final ExecutorService rootExec = Executors.newSingleThreadExecutor();
    private PrefsStore prefs;
    private Handler handler;
    private HandlerThread pushThread;
    private Handler pushHandler;
    private PowerManager.WakeLock simWakeLock;
    private SensorManager sensorManager;
    private final float[] rotMat = new float[9];
    private final float[] orientVals = new float[3];
    private volatile float deviceAzimuthDeg = 0f;
    private long lastTickElapsedMs = 0L;
    private volatile long lastHookPingMs = 0L;
    private volatile boolean pendingSavePrefs = false;

    private final AtomicBoolean injectInFlight = new AtomicBoolean(false);

    // Floating Rocker Views
    private WindowManager wm;
    private View joystickRoot;
    private View joystickExpandedPanel;
    private View joystickBubbleView;
    private WindowManager.LayoutParams joystickLp;
    private RockerView stickView;
    private TextView joySpeedTopBadge;
    private LinearLayout joyLockBarBtn;
    private View joyGearBtn;
    private ValueAnimator stickReturnAnim;
    private boolean joyMinimized = false;

    // Settings panel lives INSIDE the joystick overlay (no second floating window).
    private LinearLayout joySettingsCard;
    private LinearLayout joyPopupSettingsPage;
    private LinearLayout joyPopupSwitchPage;
    private LinearLayout joySwitchListContainer;
    private TextView popDirVal, popSpeedVal;
    private SeekBar popSpeedSeek;
    private JoystickUi.JoyToggle popFixedSwitch, popStepSwitch, popGpsSigSwitch, popMockSwitch;
    private TextView popFreqVal;
    private ThemePalette joyPalette;

    private float joyNormX = 0f;
    private float joyNormY = 0f;
    private boolean joyDirLocked = false;
    private double stepAccumulator = 0.0;
    private float curRouteSpeedMs = 0f;
    private double speedWavePhase = 0.0;
    private double speedWaveDrift = 0.0;
    private long lastBroadcastMs = 0L;
    private long lastNotifMs = 0L;
    private long lastSaveMs = 0L;
    private long lastStationaryPushMs = 0L;
    private long lastWakeAcquireMs = 0L;

    public static void setActiveRoutePoints(String routeId, String routeName, List<SimState.GeoPoint> pts) {
        synchronized (sActiveRoute) {
            sActiveRouteId = routeId != null ? routeId : "";
            sActiveRouteName = routeName != null ? routeName : "Marşrut";
            sActiveRoute.clear();
            if (pts != null) sActiveRoute.addAll(pts);
            recomputeTotalMetersLocked();
            sRouteSegIdx = 0;
            sRouteSegProgressM = 0.0;
            sRouteDoneMeters = 0.0;
            sMilesMockedMeters = 0.0;
            sRouteLoopDone = 0;
            sRoutePauseUntilMs = 0L;
        }
    }

    public static List<SimState.GeoPoint> getActiveRouteCopy() {
        synchronized (sActiveRoute) {
            return new ArrayList<>(sActiveRoute);
        }
    }

    private static void recomputeTotalMetersLocked() {
        double total = 0.0;
        for (int i = 0; i < sActiveRoute.size() - 1; i++) {
            SimState.GeoPoint a = sActiveRoute.get(i);
            SimState.GeoPoint b = sActiveRoute.get(i + 1);
            total += GeoMath.distanceMeters(a.lat, a.lon, b.lat, b.lon);
        }
        sTotalRouteMeters = total;
    }

    private final Runnable simTick = new Runnable() {
        @Override
        public void run() {
            try {
                stepSimulation();
            } catch (Throwable ignored) {}
            if (sLiveState.active || sJoystickVisible) {
                // Follow the user's GPS update frequency (down to 20ms) while spoofing.
                // With only the joystick shown, idle ticks stay relaxed until the stick moves.
                long interval = Math.max(20L, Math.min(5000L, prefs != null ? prefs.getUpdateIntervalMs() : 250L));
                long delay = sLiveState.active ? interval : Math.max(100L, interval);
                handler.postDelayed(this, delay);
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = new PrefsStore(this);
        handler = new Handler(Looper.getMainLooper());
        pushThread = new HandlerThread("MarsrutPushThread");
        pushThread.start();
        pushHandler = new Handler(pushThread.getLooper());
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            simWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MarsrutStudio::SimLock");
            simWakeLock.setReferenceCounted(false);
        }
        sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        if (sLiveState.seq == 0L) {
            sLiveState = prefs.loadState();
        }
        if (sActiveRoute.isEmpty()) {
            SimState.RouteItem saved = prefs.loadActiveRoute();
            if (saved != null && !saved.points.isEmpty()) {
                setActiveRoutePoints(saved.id, saved.name, saved.points);
            }
        }
        joyDirLocked = prefs.isRockerFixed();
        createNotificationChannel();
    }

    private void startAsForeground() {
        Notification notif = buildNotification();
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            } else {
                startForeground(NOTIF_ID, notif);
            }
        } catch (SecurityException se) {
            sMockSecurityDenied = true;
            try {
                startForeground(NOTIF_ID, notif);
            } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startAsForeground();
        String action = intent != null ? intent.getAction() : ACTION_PUSH_STATE;

        if (ACTION_START_POINT.equals(action)) {
            if (intent != null && intent.hasExtra("lat") && intent.hasExtra("lon")) {
                sLiveState.lat = intent.getDoubleExtra("lat", sLiveState.lat);
                sLiveState.lon = intent.getDoubleExtra("lon", sLiveState.lon);
            }
            if (intent != null && intent.hasExtra("alt")) {
                sLiveState.alt = intent.getDoubleExtra("alt", sLiveState.alt);
            }
            if (intent != null && intent.hasExtra("accuracy")) {
                sLiveState.accuracy = intent.getFloatExtra("accuracy", sLiveState.accuracy);
            }
            sRoutePlaying = false;
            sRoutePaused = false;
            sActiveRouteId = "";
            sActiveRouteName = intent != null && intent.hasExtra("label") ? intent.getStringExtra("label") : "";
            sLiveState.speed = (intent != null && intent.hasExtra("speed"))
                    ? Math.max(0f, intent.getFloatExtra("speed", 0f))
                    : 0f;
            if (intent != null && intent.hasExtra("bearing")) {
                sLiveState.bearing = intent.getFloatExtra("bearing", sLiveState.bearing);
            }
            sLiveState.active = true;
            sMockSecurityDenied = false;
            sLastInjectError = "";
            if (prefs != null) prefs.saveState(sLiveState);
            ensureFallbackReadyIfNeeded();
            pushNow(true);
            reinjectHookedProcessesIfNeeded();
            restartTicker();
        } else if (ACTION_START_ROUTE.equals(action)) {
            sRouteRepeatOverride = (intent != null && intent.hasExtra(EXTRA_REPEAT_OVERRIDE))
                    ? intent.getIntExtra(EXTRA_REPEAT_OVERRIDE, -2)
                    : -2;
            synchronized (sActiveRoute) {
                if (!sActiveRoute.isEmpty()) {
                    recomputeTotalMetersLocked();
                    sRouteSegIdx = 0;
                    sRouteSegProgressM = 0.0;
                    sRouteDoneMeters = 0.0;
                    sMilesMockedMeters = 0.0;
                    sRouteLoopDone = 0;
                    SimState.GeoPoint first = sActiveRoute.get(0);
                    sLiveState.lat = first.lat;
                    sLiveState.lon = first.lon;
                    if (sActiveRoute.size() >= 2) {
                        SimState.GeoPoint sec = sActiveRoute.get(1);
                        sLiveState.bearing = GeoMath.bearingDegrees(first.lat, first.lon, sec.lat, sec.lon);
                    }
                    sRoutePauseUntilMs = first.stickTimeSec > 0
                            ? System.currentTimeMillis() + first.stickTimeSec * 1000L
                            : 0L;
                    prefs.saveActiveRoute(sActiveRouteId, sActiveRouteName, sActiveRoute);
                }
            }
            cancelCompletionNotification();
            sRoutePlaying = sActiveRoute.size() >= 2;
            sRoutePaused = false;
            curRouteSpeedMs = 0f;
            sLiveState.speed = 0f;
            sLiveState.active = true;
            sMockSecurityDenied = false;
            sLastInjectError = "";
            if (prefs != null) prefs.saveState(sLiveState);
            ensureFallbackReadyIfNeeded();
            pushNow(true);
            reinjectHookedProcessesIfNeeded();
            restartTicker();
        } else if (ACTION_PAUSE_RESUME.equals(action)) {
            if (sRoutePlaying) {
                sRoutePaused = !sRoutePaused;
                curRouteSpeedMs = 0f;
                if (sRoutePaused) sLiveState.speed = 0f;
            } else {
                sLiveState.active = !sLiveState.active;
                curRouteSpeedMs = 0f;
                if (!sLiveState.active) sLiveState.speed = 0f;
            }
            syncPopupControls();
            pushNow(true);
        } else if (ACTION_SEEK_ROUTE.equals(action) && intent != null) {
            int permille = Math.max(0, Math.min(1000, intent.getIntExtra("permille", 0)));
            seekRouteToPermille(permille);
            pushNow(false);
        } else if (ACTION_REVERSE_ROUTE.equals(action)) {
            synchronized (sActiveRoute) {
                if (sActiveRoute.size() >= 2) {
                    Collections.reverse(sActiveRoute);
                    sRouteSegIdx = 0;
                    sRouteSegProgressM = 0.0;
                    sRouteDoneMeters = 0.0;
                    curRouteSpeedMs = 0f;
                    sLiveState.speed = 0f;
                    SimState.GeoPoint first = sActiveRoute.get(0);
                    sLiveState.lat = first.lat;
                    sLiveState.lon = first.lon;
                    prefs.saveActiveRoute(sActiveRouteId, sActiveRouteName, sActiveRoute);
                }
            }
            pushNow(true);
        } else if (ACTION_SET_SPEED.equals(action) && intent != null) {
            float kmh = intent.getFloatExtra("speed_kmh", prefs.getWorkingSpeedKmh());
            prefs.setWorkingSpeedKmh(Math.max(1f, kmh));
            pushNow(false);
        } else if (ACTION_STOP_SIM.equals(action)) {
            sRoutePlaying = false;
            sRoutePaused = false;
            curRouteSpeedMs = 0f;
            sLiveState.active = false;
            sLiveState.speed = 0f;
            sActiveRouteId = "";
            joyNormX = 0f;
            joyNormY = 0f;
            syncPopupControls();
            pushNow(true);
            // stopSelf() below may destroy the service and drop the queued async
            // push before it runs. Deliver the inactive state synchronously so the
            // hook backend always switches off spoofing on stop.
            if (SystemBridge.getHookBackendMode() != SystemBridge.HOOK_MODE_NONE) {
                SystemBridge.pushState(sLiveState.copy());
            }
            if (!sJoystickVisible) releaseWakeLock();
            if ((rootWasUsedForMock && RootHelper.sRootUidGranted)
                    || RootHelper.sSelinuxSwitchedByApp
                    || prefs.wasSelinuxEnforcing()) {
                rootWasUsedForMock = false;
                final Context appCtx = SimForegroundService.this.getApplicationContext();
                rootExec.execute(() -> {
                    RootHelper.cleanupRootSession(appCtx);
                    handler.post(this::broadcastState);
                });
            }
            if (!sJoystickVisible) {
                stopForeground(true);
                stopSelf();
                return START_NOT_STICKY;
            }
        } else if (ACTION_PUSH_STATE.equals(action)) {
            if (sLiveState.active) {
                ensureFallbackReadyIfNeeded();
            }
            pushNow(true);
            if (sLiveState.active || sJoystickVisible) restartTicker();
        } else if (ACTION_TOGGLE_JOYSTICK.equals(action)) {
            if (sJoystickVisible) {
                hideJoystickOverlay();
                if (!sLiveState.active) {
                    stopForeground(true);
                    stopSelf();
                    return START_NOT_STICKY;
                }
            } else {
                showJoystickOverlay();
                // Showing the joystick must not start spoofing. Seed the start point from the
                // real fix; the simulation starts only when the stick is actually moved (or
                // the user toggles "Simulyasiya" in the settings panel).
                if (!sLiveState.active) seedJoystickStartFromRealLocation();
                restartTicker();
            }
        } else if (ACTION_HIDE_JOYSTICK.equals(action)) {
            hideJoystickOverlay();
            if (!sLiveState.active) {
                stopForeground(true);
                stopSelf();
                return START_NOT_STICKY;
            }
        }

        updateNotification();
        return START_STICKY;
    }

    private volatile boolean rootWasUsedForMock = false;

    /** GMS may have restarted since injection; restore its native hooks for FusedLocationProvider. */
    private void reinjectHookedProcessesIfNeeded() {
        // Do not gate on getHookBackendMode(): the first native injection is
        // still in flight when this runs, so the mode can still be NONE here.
        final Context appCtx = getApplicationContext();
        new Thread(() -> {
            try {
                RootHelper.reinjectHookedProcesses(appCtx);
                // Permissive SELinux is readable by every app and is a strong
                // spoofing signal. Injection is complete, so restore enforcing.
                RootHelper.restoreSelinuxIfNeeded(appCtx);
                handler.post(this::broadcastState);
            } catch (Throwable ignored) {}
        }, "MarsrutGmsReinject").start();
    }

    private void ensureFallbackReadyIfNeeded() {
        int curMode = SystemBridge.getHookBackendMode();
        sHookMode = curMode;
        lastHookPingMs = System.currentTimeMillis();
        if (curMode != SystemBridge.HOOK_MODE_NONE) {
            sMockSecurityDenied = false;
            sLastInjectError = "";
            if (curMode == SystemBridge.HOOK_MODE_NATIVE) {
                rootWasUsedForMock = true;
                sEngineUpgradeRequired = RootHelper.isSystemServerEngineStale(this);
                if (!RootHelper.sSelinuxSwitchedByApp && !RootHelper.sSelinuxPermissive) {
                    final Context appCtx = SimForegroundService.this.getApplicationContext();
                    rootExec.execute(() -> {
                        RootHelper.ensureSelinuxPermissiveForSim(appCtx);
                        handler.post(this::broadcastState);
                    });
                }
            }
            return;
        }
        if (!injectInFlight.compareAndSet(false, true)) {
            return;
        }
        rootExec.execute(() -> {
            try {
                RootHelper.RootResult injRes = RootHelper.injectNativeEngine(SimForegroundService.this, sLiveState);
                if (injRes.ok) {
                    int mode = SystemBridge.getHookBackendMode();
                    sHookMode = mode != SystemBridge.HOOK_MODE_NONE ? mode : SystemBridge.HOOK_MODE_NATIVE;
                    sMockSecurityDenied = false;
                    sLastInjectError = "";
                    rootWasUsedForMock = true;
                    SystemBridge.pushState(sLiveState);
                    handler.post(() -> {
                        broadcastState();
                        updateNotification();
                    });
                } else {
                    onNativeInjectFailed(injRes.error != null && !injRes.error.isEmpty()
                            ? injRes.error
                            : "Native ptrace injeksiya uğursuz oldu");
                }
            } catch (Throwable t) {
                onNativeInjectFailed(t.getMessage() != null ? t.getMessage() : "Injeksiya xətası");
            } finally {
                injectInFlight.set(false);
            }
        });
    }

    private void acquireWakeLock() {
        try {
            long now = SystemClock.elapsedRealtime();
            if (simWakeLock != null && (!simWakeLock.isHeld() || (now - lastWakeAcquireMs) > 3600_000L)) {
                simWakeLock.acquire(4L * 60L * 60L * 1000L);
                lastWakeAcquireMs = now;
            }
        } catch (Throwable ignored) {}
    }

    private void releaseWakeLock() {
        try {
            if (simWakeLock != null && simWakeLock.isHeld()) {
                simWakeLock.release();
            }
        } catch (Throwable ignored) {}
    }

    private void onNativeInjectFailed(String errorMsg) {
        sHookMode = SystemBridge.HOOK_MODE_NONE;
        sMockSecurityDenied = true;
        sLastInjectError = errorMsg;
        handler.post(() -> {
            sRoutePlaying = false;
            sRoutePaused = false;
            curRouteSpeedMs = 0f;
            sLiveState.active = false;
            sLiveState.speed = 0f;
            syncPopupControls();
            broadcastState();
            updateNotification();
            if (!sJoystickVisible) {
                handler.removeCallbacks(simTick);
                stopForeground(true);
                stopSelf();
            }
        });
    }

    private void seekRouteToPermille(int permille) {
        synchronized (sActiveRoute) {
            if (sActiveRoute.size() < 2 || sTotalRouteMeters <= 0.5) return;
            double targetM = sTotalRouteMeters * (permille / 1000.0);
            double acc = 0.0;
            for (int i = 0; i < sActiveRoute.size() - 1; i++) {
                SimState.GeoPoint a = sActiveRoute.get(i);
                SimState.GeoPoint b = sActiveRoute.get(i + 1);
                double seg = GeoMath.distanceMeters(a.lat, a.lon, b.lat, b.lon);
                if (acc + seg >= targetM || i == sActiveRoute.size() - 2) {
                    sRouteSegIdx = i;
                    sRouteSegProgressM = Math.max(0.0, Math.min(seg, targetM - acc));
                    sRouteDoneMeters = targetM;
                    double frac = seg > 0.1 ? (sRouteSegProgressM / seg) : 0.0;
                    sLiveState.lat = a.lat + (b.lat - a.lat) * frac;
                    sLiveState.lon = a.lon + (b.lon - a.lon) * frac;
                    sLiveState.bearing = GeoMath.bearingDegrees(a.lat, a.lon, b.lat, b.lon);
                    break;
                }
                acc += seg;
            }
        }
    }

    /** Remembers the real fix so joystick movement starts from the device's actual position. */
    private void seedJoystickStartFromRealLocation() {
        if (sLiveState.active) return;
        try {
            LocationManager lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return;
            Location best = null;
            for (String prov : new String[]{"gps", "network", "fused", "passive"}) {
                try {
                    Location l = lm.getLastKnownLocation(prov);
                    if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
                } catch (Throwable ignored) {}
            }
            if (best != null) {
                sLiveState.lat = best.getLatitude();
                sLiveState.lon = best.getLongitude();
                if (best.hasAltitude()) sLiveState.alt = best.getAltitude();
                if (best.hasAccuracy()) sLiveState.accuracy = best.getAccuracy();
                sLiveState.speed = 0f;
                prefs.saveState(sLiveState.copy());
            }
        } catch (Throwable ignored) {}
    }

    private void restartTicker() {
        if (sLiveState.active || sJoystickVisible) acquireWakeLock();
        lastTickElapsedMs = SystemClock.elapsedRealtime();
        handler.removeCallbacks(simTick);
        handler.post(simTick);
    }

    private void stepSimulation() {
        float stickMag = (float) Math.hypot(joyNormX, joyNormY);
        boolean joystickDriving = sJoystickVisible && stickMag > 0.08f;
        if (!sLiveState.active && !joystickDriving) {
            if (joySpeedTopBadge != null) joySpeedTopBadge.setText("0 m/s");
            return;
        }

        long nowEl = SystemClock.elapsedRealtime();
        double dtSec = (lastTickElapsedMs > 0L)
                ? Math.max(0.01, Math.min(0.6, (nowEl - lastTickElapsedMs) / 1000.0))
                : (TICK_MS / 1000.0);
        lastTickElapsedMs = nowEl;
        boolean moved = false;

        float mag = stickMag;
        if (joystickDriving) {
            // Joystick does not start the simulation on its own when it is shown. The first
            // real stick movement turns it on, starting from the real (or last simulated) fix.
            if (!sLiveState.active) {
                seedJoystickStartFromRealLocation();
                sLiveState.active = true;
                ensureFallbackReadyIfNeeded();
                pushNow(true);
            }
            float rockerMaxMs = prefs.getRockerSpeedMs();
            float speedMs = rockerMaxMs * Math.min(1.0f, mag);
            double distM = speedMs * dtSec;

            double stickAngleDeg = Math.toDegrees(Math.atan2(joyNormX, -joyNormY));
            double headingDeg = stickAngleDeg;
            if (prefs.getRockerDirMode() == 0) {
                headingDeg = (stickAngleDeg + deviceAzimuthDeg + 360.0) % 360.0;
            }
            double rad = Math.toRadians(headingDeg);
            double dxEast = distM * Math.sin(rad);
            double dyNorth = distM * Math.cos(rad);

            double[] next = GeoMath.moveByMeters(sLiveState.lat, sLiveState.lon, dxEast, dyNorth);
            sLiveState.lat = next[0];
            sLiveState.lon = next[1];
            sLiveState.speed = speedMs;
            float targetHeading = (float) ((headingDeg + 360.0) % 360.0);
            sLiveState.bearing = smoothBearingDeg(sLiveState.bearing, targetHeading, dtSec);
            sMilesMockedMeters += distM;
            advanceSteps(distM, dtSec);
            moved = true;
            if (joySpeedTopBadge != null) {
                joySpeedTopBadge.setText(String.format(Locale.US, "%.1f m/s", speedMs));
            }
        } else if (sRoutePlaying && !sRoutePaused) {
            moved = advanceRoute(dtSec);
            if (joySpeedTopBadge != null) {
                joySpeedTopBadge.setText(String.format(Locale.US, "%.1f m/s", sLiveState.speed));
            }
        } else {
            sLiveState.speed = 0.0f;
            if (joySpeedTopBadge != null) joySpeedTopBadge.setText("0 m/s");
        }

        long now = System.currentTimeMillis();
        acquireWakeLock();
        long stationaryInterval = prefs.getUpdateIntervalMs();
        if (moved || (now - lastStationaryPushMs) >= stationaryInterval) {
            lastStationaryPushMs = now;
            sLiveState.seq++;
            dispatchStateToBackendAsync(false);
        }

        if (now - lastSaveMs > 2000L) {
            lastSaveMs = now;
            final SimState saveSnap = sLiveState.copy();
            if (pushHandler != null) {
                pushHandler.post(() -> prefs.saveState(saveSnap));
            } else {
                prefs.saveState(saveSnap);
            }
        }

        long bcPeriod = moved ? 100L : 250L;
        if (now - lastBroadcastMs >= bcPeriod) {
            lastBroadcastMs = now;
            broadcastState();
        }
        if (now - lastNotifMs >= 450L) {
            lastNotifMs = now;
            updateNotification();
        }
    }

    private boolean advanceRoute(double dtSec) {
        long now = System.currentTimeMillis();
        if (sRoutePauseUntilMs > now) {
            curRouteSpeedMs = 0f;
            sLiveState.speed = 0f;
            return false;
        }
        synchronized (sActiveRoute) {
            if (sActiveRoute.size() < 2) {
                sLiveState.speed = 0f;
                return false;
            }
            float baseMs = Math.max(0.5f, prefs.getWorkingSpeedKmh() / 3.6f);
            float actualMs = computeRealisticRouteSpeedMs(baseMs, dtSec);
            double remainingMove = actualMs * dtSec;
            double totalMoved = 0.0;

            while (remainingMove > 0.0) {
                if (sRouteSegIdx >= sActiveRoute.size() - 1) {
                    int maxRepeat = (sRouteRepeatOverride != -2) ? sRouteRepeatOverride : prefs.getRepeatCount();
                    sRouteLoopDone++;
                    if (maxRepeat >= 0 && sRouteLoopDone >= Math.max(1, maxRepeat)) {
                        // Hold cleanly at final endpoint B with active = true until stopped
                        SimState.GeoPoint last = sActiveRoute.get(sActiveRoute.size() - 1);
                        sLiveState.lat = last.lat;
                        sLiveState.lon = last.lon;
                        curRouteSpeedMs = 0f;
                        sLiveState.speed = 0f;
                        sRoutePlaying = false;
                        sRoutePaused = false;
                        sRouteDoneMeters = sTotalRouteMeters;
                        final String doneName = sActiveRouteName;
                        final double doneTotal = sTotalRouteMeters;
                        final double doneLat = last.lat;
                        final double doneLon = last.lon;
                        if ("__nav_ab__".equals(sActiveRouteId) && prefs != null) {
                            String bName = (last.name != null && !last.name.isEmpty()) ? last.name : "Hədəf B";
                            sActiveRouteId = "";
                            sActiveRouteName = bName;
                            prefs.setNavPointA(last.lat, last.lon, bName);
                            prefs.addOrPromoteFavorite(new SimState.GeoPoint(last.lat, last.lon, last.alt, 0, bName, ""));
                        }
                        handler.post(() -> notifyRouteCompleted(doneName, doneTotal, doneLat, doneLon));
                        broadcastState();
                        updateNotification();
                        return true;
                    }
                    sRouteSegIdx = 0;
                    sRouteSegProgressM = 0.0;
                    sRouteDoneMeters = 0.0;
                    SimState.GeoPoint first = sActiveRoute.get(0);
                    sLiveState.lat = first.lat;
                    sLiveState.lon = first.lon;
                    int pauseSec = Math.max(prefs.getRepeatIntervalSec(), first.stickTimeSec);
                    if (pauseSec > 0) {
                        sRoutePauseUntilMs = now + pauseSec * 1000L;
                        curRouteSpeedMs = 0f;
                        sLiveState.speed = 0f;
                        return true;
                    }
                }
                SimState.GeoPoint a = sActiveRoute.get(sRouteSegIdx);
                SimState.GeoPoint b = sActiveRoute.get(sRouteSegIdx + 1);
                double segLen = GeoMath.distanceMeters(a.lat, a.lon, b.lat, b.lon);
                if (segLen < 0.2) {
                    sRouteSegIdx++;
                    sRouteSegProgressM = 0.0;
                    continue;
                }
                double leftInSeg = segLen - sRouteSegProgressM;
                if (remainingMove >= leftInSeg) {
                    remainingMove -= leftInSeg;
                    totalMoved += leftInSeg;
                    sRouteDoneMeters += leftInSeg;
                    sMilesMockedMeters += leftInSeg;
                    sRouteSegIdx++;
                    sRouteSegProgressM = 0.0;
                    sLiveState.lat = b.lat;
                    sLiveState.lon = b.lon;
                    float segBear = GeoMath.bearingDegrees(a.lat, a.lon, b.lat, b.lon);
                    sLiveState.bearing = smoothBearingDeg(sLiveState.bearing, segBear, dtSec);
                    if (b.stickTimeSec > 0) {
                        sRoutePauseUntilMs = now + b.stickTimeSec * 1000L;
                        remainingMove = 0.0;
                        curRouteSpeedMs = 0f;
                        sLiveState.speed = 0f;
                        advanceSteps(totalMoved, dtSec);
                        return true;
                    }
                } else {
                    sRouteSegProgressM += remainingMove;
                    sRouteDoneMeters += remainingMove;
                    sMilesMockedMeters += remainingMove;
                    totalMoved += remainingMove;
                    double frac = sRouteSegProgressM / segLen;
                    sLiveState.lat = a.lat + (b.lat - a.lat) * frac;
                    sLiveState.lon = a.lon + (b.lon - a.lon) * frac;
                    float targetBearing = GeoMath.bearingDegrees(a.lat, a.lon, b.lat, b.lon);
                    double remToCorner = segLen - sRouteSegProgressM;
                    if (remToCorner < 6.0 && sRouteSegIdx + 2 < sActiveRoute.size()) {
                        SimState.GeoPoint c = sActiveRoute.get(sRouteSegIdx + 2);
                        if (GeoMath.distanceMeters(b.lat, b.lon, c.lat, c.lon) >= 0.5) {
                            float nextBearing = GeoMath.bearingDegrees(b.lat, b.lon, c.lat, c.lon);
                            double dAng = (((nextBearing - targetBearing) + 540.0) % 360.0) - 180.0;
                            double blend = Math.max(0.0, Math.min(0.45, (1.0 - remToCorner / 6.0) * 0.45));
                            targetBearing = (float) ((targetBearing + dAng * blend + 360.0) % 360.0);
                        }
                    }
                    sLiveState.bearing = smoothBearingDeg(sLiveState.bearing, targetBearing, dtSec);
                    remainingMove = 0.0;
                }
            }
            sLiveState.speed = actualMs;
            advanceSteps(totalMoved, dtSec);
            return totalMoved > 0.0;
        }
    }

    private static float smoothBearingDeg(float curDeg, float targetDeg, double dtSec) {
        double delta = (((targetDeg - curDeg) + 540.0) % 360.0) - 180.0;
        if (Math.abs(delta) < 0.25) return ((targetDeg % 360f) + 360f) % 360f;
        double maxStep = Math.max(8.0, 180.0 * dtSec); // smooth ~180 deg/sec car steering wheel rate
        double step = Math.abs(delta) > maxStep ? Math.copySign(maxStep, delta) : delta;
        return (float) (((curDeg + step) + 360.0) % 360.0);
    }

    private static double bearingDiffDeg(float a, float b) {
        double d = Math.abs(a - b) % 360.0;
        return d > 180.0 ? (360.0 - d) : d;
    }

    /** Computes progressive stepped velocity transitions (soft/normal/sport/off). */
    public static float stepSmoothVelocity(float curMs, float targetMs, double dtSec, String rampMode) {
        String mode = (rampMode != null) ? rampMode : "normal";
        if ("off".equals(mode)) {
            return Math.max(0.4f, targetMs);
        }
        double clampedDt = Math.max(0.02, Math.min(0.5, dtSec));
        double tgt = Math.max(0.4, targetMs);
        double cur = Math.max(0.0, curMs);
        double sqrtTgt = Math.sqrt(Math.max(1.0, tgt));
        double rampSec;
        if ("soft".equals(mode)) {
            rampSec = 2.2 + 1.45 * sqrtTgt;
        } else if ("sport".equals(mode)) {
            rampSec = 0.9 + 0.62 * sqrtTgt;
        } else {
            rampSec = 1.5 + 1.05 * sqrtTgt;
        }

        double diff = tgt - cur;
        if (Math.abs(diff) < 0.03) {
            return (float) tgt;
        }
        if (diff > 0.0) {
            double u = Math.max(0.0, Math.min(1.0, cur / tgt));
            double avgAccel = tgt / rampSec;
            double gearEnv = 0.45 + 1.10 * Math.sin(Math.PI * Math.min(0.96, Math.max(0.04, u)));
            double step = Math.min(diff, avgAccel * gearEnv * clampedDt);
            double next = cur + step;
            if (cur <= 0.01 && next < 0.22) {
                next = Math.min(tgt, 0.22);
            }
            return (float) Math.max(0.2, Math.min(tgt, next));
        } else {
            double decelAvg = Math.max(tgt, cur) / (rampSec * 0.60);
            double uDecel = Math.max(0.15, Math.min(1.0, (cur - tgt) / Math.max(1.0, tgt) + 0.35));
            double step = Math.min(-diff, decelAvg * uDecel * clampedDt);
            return (float) Math.max(0.4, cur - step);
        }
    }

    /** Computes realistic velocity with stepped startup, corner braking, straightaway acceleration, endpoint deceleration, and organic drift. */
    private float computeRealisticRouteSpeedMs(float baseMs, double dtSec) {
        String prof = prefs.getSpeedProfile();
        String rampMode = prefs.getLaunchRamp();
        boolean isFixed = "fixed".equals(prof);
        boolean cornerOn = !isFixed && prefs.isCornerSlowdown();
        boolean boostOn = !isFixed && prefs.isStraightBoost();
        int cornerPct = prefs.getCornerSlowdownPct();
        int boostPct = prefs.getStraightBoostPct();
        int wavePct = isFixed ? 0 : prefs.getNaturalWavePct();

        if (!cornerOn && !boostOn && wavePct <= 0) {
            curRouteSpeedMs = stepSmoothVelocity(curRouteSpeedMs, baseMs, dtSec, rampMode);
            return curRouteSpeedMs;
        }

        double lookHorizonM = Math.max(20.0, baseMs * 3.8);
        double distCursor = 0.0;
        double cornerPenalty = 0.0;
        double maxTurnInHorizon = 0.0;
        double distToStop = Double.MAX_VALUE;
        int maxRepeat = prefs.getRepeatCount();
        boolean onLastLoop = (maxRepeat >= 0) && (sRouteLoopDone + 1 >= Math.max(1, maxRepeat));

        if (cornerOn && sRouteSegIdx > 0 && sRouteSegProgressM < 18.0 && sRouteSegIdx + 1 < sActiveRoute.size()) {
            SimState.GeoPoint prev = sActiveRoute.get(sRouteSegIdx - 1);
            SimState.GeoPoint curA = sActiveRoute.get(sRouteSegIdx);
            SimState.GeoPoint curB = sActiveRoute.get(sRouteSegIdx + 1);
            if (GeoMath.distanceMeters(prev.lat, prev.lon, curA.lat, curA.lon) >= 0.5
                    && GeoMath.distanceMeters(curA.lat, curA.lon, curB.lat, curB.lon) >= 0.5) {
                double entryTurn = bearingDiffDeg(
                        GeoMath.bearingDegrees(prev.lat, prev.lon, curA.lat, curA.lon),
                        GeoMath.bearingDegrees(curA.lat, curA.lon, curB.lat, curB.lon));
                if (entryTurn > 12.0) {
                    double sev = Math.min(1.0, (entryTurn - 12.0) / 78.0);
                    double exitFade = 1.0 - (sRouteSegProgressM / 18.0);
                    cornerPenalty = Math.max(cornerPenalty, sev * exitFade);
                }
            }
        }

        for (int idx = sRouteSegIdx; idx < sActiveRoute.size() - 1; idx++) {
            SimState.GeoPoint p0 = sActiveRoute.get(idx);
            SimState.GeoPoint p1 = sActiveRoute.get(idx + 1);
            double len = GeoMath.distanceMeters(p0.lat, p0.lon, p1.lat, p1.lon);
            if (len < 0.2) continue;

            double rem = (idx == sRouteSegIdx) ? Math.max(0.0, len - sRouteSegProgressM) : len;
            distCursor += rem;

            boolean isStopPt = p1.stickTimeSec > 0 || (onLastLoop && idx == sActiveRoute.size() - 2);
            if (isStopPt) {
                distToStop = Math.min(distToStop, distCursor);
            }

            for (int nextIdx = idx + 2; nextIdx < sActiveRoute.size(); nextIdx++) {
                SimState.GeoPoint p2 = sActiveRoute.get(nextIdx);
                if (GeoMath.distanceMeters(p1.lat, p1.lon, p2.lat, p2.lon) >= 0.5) {
                    float b1 = GeoMath.bearingDegrees(p0.lat, p0.lon, p1.lat, p1.lon);
                    float b2 = GeoMath.bearingDegrees(p1.lat, p1.lon, p2.lat, p2.lon);
                    double turnDeg = bearingDiffDeg(b1, b2);
                    if (turnDeg > maxTurnInHorizon) maxTurnInHorizon = turnDeg;
                    if (cornerOn && turnDeg > 12.0) {
                        double sev = Math.min(1.0, (turnDeg - 12.0) / 78.0);
                        double prox = Math.max(0.0, 1.0 - (distCursor / lookHorizonM));
                        cornerPenalty = Math.max(cornerPenalty, sev * prox);
                    }
                    break;
                }
            }
            if (distCursor > lookHorizonM * 1.35) break;
        }

        double cornerFactor = cornerOn ? Math.max(0.25, 1.0 - cornerPenalty * (cornerPct / 100.0)) : 1.0;
        double straightFactor = 1.0;
        if (boostOn && cornerPenalty < 0.08 && maxTurnInHorizon < 14.0 && distToStop > 18.0) {
            double conf = 1.0 - (maxTurnInHorizon / 14.0);
            straightFactor = 1.0 + (boostPct / 100.0) * conf;
        }

        double endFactor = 1.0;
        double brakeSpan = Math.max(12.0, baseMs * 2.2);
        if (distToStop < brakeSpan) {
            endFactor = Math.max(0.30, distToStop / brakeSpan);
        }

        double waveFactor = 1.0;
        if (wavePct > 0) {
            speedWavePhase += dtSec * (0.45 + 0.14 * Math.min(2.5, baseMs / 10.0));
            speedWaveDrift = speedWaveDrift * Math.exp(-dtSec * 0.45)
                    + ThreadLocalRandom.current().nextDouble(-1.0, 1.0) * dtSec * 0.25;
            speedWaveDrift = Math.max(-0.35, Math.min(0.35, speedWaveDrift));
            double wave = 0.65 * Math.sin(speedWavePhase)
                    + 0.35 * Math.sin(speedWavePhase * 0.37 + 1.3)
                    + speedWaveDrift;
            wave = Math.max(-1.0, Math.min(1.0, wave));
            waveFactor = 1.0 + wave * (wavePct / 100.0);
        }

        float targetMs = (float) Math.max(0.4, baseMs * cornerFactor * straightFactor * endFactor * waveFactor);
        curRouteSpeedMs = stepSmoothVelocity(curRouteSpeedMs, targetMs, dtSec, rampMode);
        return curRouteSpeedMs;
    }

    private void advanceSteps(double distMeters, double dtSec) {
        if (!sLiveState.stepEnabled || distMeters <= 0.0) return;
        double inc = (sLiveState.stepStrideHz > 0.1f)
                ? (sLiveState.stepStrideHz * dtSec)
                : (distMeters / 0.72);
        stepAccumulator += inc;
        long whole = (long) Math.floor(stepAccumulator);
        if (whole > 0) {
            sLiveState.stepTotal += whole;
            stepAccumulator -= whole;
        }
    }

    private void dispatchStateToBackendAsync(final boolean savePrefs) {
        if (savePrefs) pendingSavePrefs = true;
        // Always carry the current GPS update interval (down to 20ms) into the hook backend,
        // whichever settings sheet changed it.
        if (prefs != null) {
            sLiveState.updateIntervalMs = prefs.getUpdateIntervalMs();
        }
        final SimState snap = sLiveState.copy();
        if (pushHandler == null) return;
        pushHandler.removeCallbacksAndMessages(null);
        pushHandler.post(() -> {
            boolean doSave = pendingSavePrefs;
            pendingSavePrefs = false;
            long now = System.currentTimeMillis();
            int mode = sHookMode;
            if (mode == SystemBridge.HOOK_MODE_NONE || (now - lastHookPingMs) >= 1500L) {
                mode = SystemBridge.getHookBackendMode();
                sHookMode = mode;
                lastHookPingMs = now;
            }
            if (mode != SystemBridge.HOOK_MODE_NONE) {
                boolean ok = SystemBridge.pushState(snap);
                if (!ok) {
                    sHookMode = SystemBridge.getHookBackendMode();
                    lastHookPingMs = now;
                }
            }
            if (doSave) {
                prefs.saveState(snap);
            }
        });
    }

    private void pushNow(boolean save) {
        sLiveState.seq++;
        dispatchStateToBackendAsync(save);
        broadcastState();
        updateNotification();
    }

    private void broadcastState() {
        Intent i = new Intent(ACTION_STATE_BROADCAST);
        i.setPackage(getPackageName());
        i.putExtra("active", sLiveState.active);
        i.putExtra("lat", sLiveState.lat);
        i.putExtra("lon", sLiveState.lon);
        i.putExtra("speed", sLiveState.speed);
        i.putExtra("bearing", sLiveState.bearing);
        i.putExtra("accuracy", sLiveState.accuracy);
        i.putExtra("routePlaying", sRoutePlaying);
        i.putExtra("routePaused", sRoutePaused);
        i.putExtra("activeRouteId", sActiveRouteId);
        i.putExtra("activeRouteName", sActiveRouteName);
        i.putExtra("routeDoneM", sRouteDoneMeters);
        i.putExtra("routeTotalM", sTotalRouteMeters);
        int permille = sTotalRouteMeters > 0.5
                ? (int) Math.min(1000, Math.round((sRouteDoneMeters / sTotalRouteMeters) * 1000.0))
                : 0;
        i.putExtra("routePermille", permille);
        i.putExtra("joystick", sJoystickVisible);
        i.putExtra("rootUidGranted", RootHelper.sRootUidGranted);
        i.putExtra("mockDenied", sMockSecurityDenied);
        i.putExtra("engineUpgradeRequired", sEngineUpgradeRequired);
        i.putExtra("injectError", sLastInjectError);
        i.putExtra("selinuxPermissive", RootHelper.sSelinuxPermissive);
        i.putExtra("selinuxLabel", RootHelper.sSelinuxModeLabel);
        int hookMode = sHookMode;
        i.putExtra("hookMode", hookMode);
        i.putExtra("hookActive", hookMode != SystemBridge.HOOK_MODE_NONE);
        sendBroadcast(i);
    }

    // =========================================================================
    // SENSOR LISTENER FOR DEVICE-RELATIVE ROCKER HEADING
    // =========================================================================
    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event.sensor.getType() == Sensor.TYPE_ROTATION_VECTOR) {
            SensorManager.getRotationMatrixFromVector(rotMat, event.values);
            SensorManager.getOrientation(rotMat, orientVals);
            deviceAzimuthDeg = (float) ((Math.toDegrees(orientVals[0]) + 360.0) % 360.0);
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    private void registerOrientationIfNeeded() {
        if (sensorManager == null) return;
        try {
            Sensor s = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
            if (s != null) sensorManager.registerListener(this, s, SensorManager.SENSOR_DELAY_UI);
        } catch (Throwable ignored) {}
    }

    private void unregisterOrientation() {
        if (sensorManager == null) return;
        try {
            sensorManager.unregisterListener(this);
        } catch (Throwable ignored) {}
    }

    // =========================================================================
    // FLOATING ROCKER JOYSTICK OVERLAY
    // =========================================================================
    private void showJoystickOverlay() {
        if (sJoystickVisible) return;
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) return;
        joyMinimized = false;
        registerOrientationIfNeeded();
        joyPalette = JoystickUi.INSTANCE.palette(prefs != null && !prefs.isThemeDark() ? "light" : "dark");
        final ThemePalette p = joyPalette;

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setGravity(Gravity.CENTER_HORIZONTAL);

        LinearLayout expanded = new LinearLayout(this);
        expanded.setOrientation(LinearLayout.VERTICAL);
        expanded.setGravity(Gravity.CENTER_HORIZONTAL);

        joySpeedTopBadge = JoystickUi.INSTANCE.badge(this, "0 m/s", p.getAccentSoft(), p.getAccent());
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        spLp.bottomMargin = dp(4);
        expanded.addView(joySpeedTopBadge, spLp);

        stickView = new RockerView(this, p);
        expanded.addView(stickView, new LinearLayout.LayoutParams(dp(146), dp(146)));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER);
        bar.setPadding(dp(6), dp(5), dp(6), dp(5));
        bar.setBackground(JoystickUi.INSTANCE.roundBox(this, p.getCardElevated(), 16f, p.getBorder(), 1f));

        View dragHandle = JoystickUi.INSTANCE.iconButton(this, p, AppIcon.MENU, 30f,
                p.getSurface(), p.getAccent(), p.getBorder(), () -> {});
        attachDragTouch(dragHandle);
        bar.addView(dragHandle);

        joyLockBarBtn = JoystickUi.INSTANCE.chip(this, p, "Sərbəst", null,
                p.getSurface(), p.getText(), p.getBorder(), () -> {
                    joyLockBarBtn.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    setJoystickLocked(!joyDirLocked);
                });
        updateJoystickLockUi();
        LinearLayout.LayoutParams lockLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lockLp.leftMargin = dp(4);
        lockLp.rightMargin = dp(4);
        bar.addView(joyLockBarBtn, lockLp);

        joyGearBtn = JoystickUi.INSTANCE.iconButton(this, p, AppIcon.TOOLS, 30f,
                p.getAccentSoft(), p.getAccent(), p.getAccent(), this::toggleJoySettings);
        bar.addView(joyGearBtn);

        bar.addView(JoystickUi.INSTANCE.iconButton(this, p, AppIcon.CHEVRON_DOWN, 30f,
                p.getSurface(), p.getTextMuted(), p.getBorder(), () -> setJoystickMinimized(true)));

        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.topMargin = dp(4);
        expanded.addView(bar, barLp);

        // The parameters/settings card is part of this same overlay window.
        joySettingsCard = buildJoySettingsCard();
        joySettingsCard.setVisibility(View.GONE);
        expanded.addView(joySettingsCard);

        joystickExpandedPanel = expanded;
        container.addView(expanded);

        FrameLayout bubble = new FrameLayout(this);
        bubble.setBackground(JoystickUi.INSTANCE.roundBox(this, p.getAccent(), 23f, p.getBorder(), 1f));
        android.widget.ImageView bubbleIcon = new android.widget.ImageView(this);
        bubbleIcon.setImageDrawable(JoystickUi.INSTANCE.icon(AppIcon.PLUS, UiKit.WHITE, 2.4f));
        bubble.addView(bubbleIcon, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        bubble.setVisibility(View.GONE);
        attachBubbleDragAndTap(bubble);
        joystickBubbleView = bubble;
        container.addView(joystickBubbleView, new LinearLayout.LayoutParams(dp(46), dp(46)));

        int type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        joystickLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        joystickLp.gravity = Gravity.TOP | Gravity.START;
        joystickLp.x = dp(18);
        joystickLp.y = dp(190);

        joystickRoot = container;
        wm.addView(joystickRoot, joystickLp);
        sJoystickVisible = true;
        broadcastState();
    }

    private void setJoystickMinimized(boolean min) {
        joyMinimized = min;
        if (joystickExpandedPanel != null) joystickExpandedPanel.setVisibility(min ? View.GONE : View.VISIBLE);
        if (joystickBubbleView != null) joystickBubbleView.setVisibility(min ? View.VISIBLE : View.GONE);
        if (min) dismissPopupCard();
    }

    private void hideJoystickOverlay() {
        dismissPopupCard();
        unregisterOrientation();
        if (joystickRoot != null && wm != null) {
            try {
                wm.removeView(joystickRoot);
            } catch (Throwable ignored) {}
            joystickRoot = null;
        }
        joyNormX = 0f;
        joyNormY = 0f;
        sJoystickVisible = false;
        joySettingsCard = null;
        joyPopupSettingsPage = null;
        joyPopupSwitchPage = null;
        joySwitchListContainer = null;
        popDirVal = null;
        popSpeedVal = null;
        popSpeedSeek = null;
        popFixedSwitch = null;
        popStepSwitch = null;
        popGpsSigSwitch = null;
        popMockSwitch = null;
        popFreqVal = null;
        joyLockBarBtn = null;
        joyGearBtn = null;
        joystickExpandedPanel = null;
        joystickBubbleView = null;
        broadcastState();
    }

    /** Gear button: expands/collapses the settings panel INSIDE the joystick window. */
    private void toggleJoySettings() {
        if (joySettingsCard == null) return;
        if (joySettingsCard.getVisibility() == View.VISIBLE) {
            dismissPopupCard();
            return;
        }
        joyPopupSettingsPage.setVisibility(View.VISIBLE);
        joyPopupSwitchPage.setVisibility(View.GONE);
        joySettingsCard.setVisibility(View.VISIBLE);
        if (joystickRoot != null && joystickLp != null && wm != null) {
            try { wm.updateViewLayout(joystickRoot, joystickLp); } catch (Throwable ignored) {}
        }
        syncPopupControls();
    }

    private LinearLayout buildJoySettingsCard() {
        final ThemePalette p = joyPalette;
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(JoystickUi.INSTANCE.roundBox(this, p.getCard(), 14f, p.getBorder(), 1.2f));
        card.setPadding(dp(10), dp(10), dp(10), dp(10));

        TextView title = JoystickUi.INSTANCE.text(this, "Joystick Parametrləri", TextSize.TITLE, p.getText(), true);
        title.setPadding(dp(2), 0, 0, dp(6));
        card.addView(title);

        joyPopupSettingsPage = new LinearLayout(this);
        joyPopupSettingsPage.setOrientation(LinearLayout.VERTICAL);

        LinearLayout dirRow = new LinearLayout(this);
        dirRow.setOrientation(LinearLayout.HORIZONTAL);
        dirRow.setGravity(Gravity.CENTER_VERTICAL);
        dirRow.setPadding(0, dp(4), 0, dp(6));
        dirRow.addView(makePopLabel("İstiqamət"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        popDirVal = JoystickUi.INSTANCE.text(this, "", TextSize.SMALL, p.getAccent(), true);
        dirRow.addView(popDirVal);
        dirRow.setOnClickListener(v -> {
            prefs.setRockerDirMode(prefs.getRockerDirMode() == 0 ? 1 : 0);
            syncPopupControls();
        });
        joyPopupSettingsPage.addView(dirRow);
        addDivider(joyPopupSettingsPage);

        LinearLayout spRow = new LinearLayout(this);
        spRow.setOrientation(LinearLayout.HORIZONTAL);
        spRow.setGravity(Gravity.CENTER_VERTICAL);
        spRow.setPadding(0, dp(6), 0, dp(2));
        spRow.addView(makePopLabel("Sürət"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout spMinus = JoystickUi.INSTANCE.chip(this, p, "−", null, p.getCardElevated(), p.getAccent(), p.getBorder(),
                () -> setRockerSpeedMs(Math.max(0.5f, prefs.getRockerSpeedMs() - 1f)));
        LinearLayout spPlus = JoystickUi.INSTANCE.chip(this, p, "+", null, p.getCardElevated(), p.getAccent(), p.getBorder(),
                () -> setRockerSpeedMs(Math.min(120f, prefs.getRockerSpeedMs() + 1f)));
        popSpeedVal = JoystickUi.INSTANCE.text(this, "", TextSize.SMALL, p.getAccent(), true);
        popSpeedVal.setPadding(dp(6), 0, dp(6), 0);
        spRow.addView(spMinus);
        spRow.addView(popSpeedVal);
        spRow.addView(spPlus);
        joyPopupSettingsPage.addView(spRow);

        popSpeedSeek = JoystickUi.INSTANCE.slider(this, p, 1, 100,
                Math.round(prefs.getRockerSpeedMs()), v -> setRockerSpeedMs(v));
        joyPopupSettingsPage.addView(popSpeedSeek);

        LinearLayout presetsRow = new LinearLayout(this);
        presetsRow.setOrientation(LinearLayout.HORIZONTAL);
        presetsRow.setPadding(0, dp(4), 0, dp(4));
        float[] presetVals = {1.5f, 3.0f, 8.0f, 15.0f, 50.0f};
        String[] presetLabels = {"1.5", "3", "8", "15", "50"};
        for (int idx = 0; idx < presetVals.length; idx++) {
            final float pv = presetVals[idx];
            LinearLayout pBtn = JoystickUi.INSTANCE.chip(this, p, presetLabels[idx], null,
                    p.getCardElevated(), p.getText(), p.getBorder(), () -> setRockerSpeedMs(pv));
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (idx > 0) plp.leftMargin = dp(4);
            presetsRow.addView(pBtn, plp);
        }
        joyPopupSettingsPage.addView(presetsRow);
        addDivider(joyPopupSettingsPage);

        popFixedSwitch = addPopToggleRow(joyPopupSettingsPage, AppIcon.SHIELD,
                "İstiqaməti kilidlə", "Sabit Joystick", joyDirLocked,
                this::setJoystickLocked);
        addDivider(joyPopupSettingsPage);

        popStepSwitch = addPopToggleRow(joyPopupSettingsPage, AppIcon.FOOT,
                "Addım simulyasiyası", "", sLiveState.stepEnabled, c -> {
                    sLiveState.stepEnabled = c;
                    prefs.saveState(sLiveState);
                    SystemBridge.pushState(sLiveState);
                });
        popFreqVal = JoystickUi.INSTANCE.text(this, "", TextSize.CAPTION, p.getAccent(), true);
        popFreqVal.setPadding(dp(12), 0, dp(2), dp(4));
        popFreqVal.setOnClickListener(v -> {
            sLiveState.stepStrideHz = sLiveState.stepStrideHz >= 4.0f ? 1.5f : sLiveState.stepStrideHz + 0.5f;
            prefs.saveState(sLiveState);
            syncPopupControls();
        });
        joyPopupSettingsPage.addView(popFreqVal);
        addDivider(joyPopupSettingsPage);

        popGpsSigSwitch = addPopToggleRow(joyPopupSettingsPage, AppIcon.GPS,
                "GPS siqnalı (ROOT)", "", prefs.isMockGpsSignal(), c -> prefs.setMockGpsSignal(c));
        addDivider(joyPopupSettingsPage);

        LinearLayout swLocRow = new LinearLayout(this);
        swLocRow.setOrientation(LinearLayout.HORIZONTAL);
        swLocRow.setGravity(Gravity.CENTER_VERTICAL);
        swLocRow.setPadding(0, dp(8), 0, dp(8));
        swLocRow.addView(makePopLabel("Saxlanan Məkanlar"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        swLocRow.addView(JoystickUi.INSTANCE.iconButton(this, p, AppIcon.CHEVRON_RIGHT, 26f,
                p.getAccentSoft(), p.getAccent(), 0, this::openPopupSwitchList));
        swLocRow.setOnClickListener(v -> openPopupSwitchList());
        joyPopupSettingsPage.addView(swLocRow);
        addDivider(joyPopupSettingsPage);

        TextView saveLocRow = makePopLabel("İndiki Məkanı Saxla");
        saveLocRow.setPadding(0, dp(8), 0, dp(8));
        saveLocRow.setOnClickListener(v -> {
            SimState.GeoPoint gp = new SimState.GeoPoint(
                    sLiveState.lat, sLiveState.lon, sLiveState.alt,
                    String.format(Locale.US, "Rocker (%.4f, %.4f)", sLiveState.lat, sLiveState.lon),
                    "Üzən Joystick-dən saxlandı");
            prefs.addOrPromoteFavorite(gp);
            Toast.makeText(this, "Tarixçəyə saxlandı", Toast.LENGTH_SHORT).show();
        });
        joyPopupSettingsPage.addView(saveLocRow);
        addDivider(joyPopupSettingsPage);

        popMockSwitch = addPopToggleRow(joyPopupSettingsPage, AppIcon.PLAY,
                "Simulyasiya", "Saxta konumu aç / bağla", sLiveState.active, c -> {
                    if (sLiveState.active != c) {
                        sLiveState.active = c;
                        if (!c) {
                            sRoutePlaying = false;
                            curRouteSpeedMs = 0f;
                            sLiveState.speed = 0f;
                        } else {
                            ensureFallbackReadyIfNeeded();
                        }
                        pushNow(true);
                    }
                });
        LinearLayout botRow = new LinearLayout(this);
        botRow.setOrientation(LinearLayout.HORIZONTAL);
        botRow.setGravity(Gravity.CENTER_VERTICAL);
        botRow.setPadding(0, dp(8), 0, dp(2));
        botRow.addView(JoystickUi.INSTANCE.chip(this, p, "Çıxış", AppIcon.CLOSE,
                p.getDangerSoft(), p.getDanger(), p.getDanger(), () -> {
                    hideJoystickOverlay();
                    if (!sLiveState.active) {
                        stopForeground(true);
                        stopSelf();
                    }
                }));
        joyPopupSettingsPage.addView(botRow);

        card.addView(joyPopupSettingsPage);

        joyPopupSwitchPage = new LinearLayout(this);
        joyPopupSwitchPage.setOrientation(LinearLayout.VERTICAL);
        joyPopupSwitchPage.setVisibility(View.GONE);

        LinearLayout swHdr = new LinearLayout(this);
        swHdr.setOrientation(LinearLayout.HORIZONTAL);
        swHdr.setGravity(Gravity.CENTER_VERTICAL);
        swHdr.setPadding(0, dp(2), 0, dp(6));
        swHdr.addView(JoystickUi.INSTANCE.chip(this, p, "Geri", AppIcon.BACK,
                p.getCardElevated(), p.getAccent(), p.getBorder(), () -> {
                    joyPopupSwitchPage.setVisibility(View.GONE);
                    joyPopupSettingsPage.setVisibility(View.VISIBLE);
                }));
        TextView swTitle = JoystickUi.INSTANCE.text(this, "Saxlanan Məkanlar", TextSize.BODY, p.getText(), true);
        swHdr.addView(swTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        swHdr.addView(JoystickUi.INSTANCE.iconButton(this, p, AppIcon.CLOSE, 28f,
                p.getCardElevated(), p.getTextMuted(), p.getBorder(), this::dismissPopupCard));
        joyPopupSwitchPage.addView(swHdr);

        ScrollView swScroll = new ScrollView(this);
        joySwitchListContainer = new LinearLayout(this);
        joySwitchListContainer.setOrientation(LinearLayout.VERTICAL);
        swScroll.addView(joySwitchListContainer);
        joyPopupSwitchPage.addView(swScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(240)));

        card.addView(joyPopupSwitchPage);
        card.setLayoutParams(new LinearLayout.LayoutParams(dp(264), ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    private void openPopupSwitchList() {
        if (joySwitchListContainer == null) return;
        joySwitchListContainer.removeAllViews();
        final ThemePalette p = joyPalette;

        List<SimState.GeoPoint> favs = prefs.loadFavorites();
        if (favs.isEmpty()) {
            TextView empty = JoystickUi.INSTANCE.text(this, "Tarixçədə məkan yoxdur", TextSize.SMALL, p.getTextMuted());
            empty.setPadding(dp(8), dp(16), dp(8), dp(16));
            joySwitchListContainer.addView(empty);
        } else {
            for (SimState.GeoPoint gp : favs) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(dp(8), dp(8), dp(8), dp(8));
                row.setBackground(JoystickUi.INSTANCE.rippleBox(this, p.getCardElevated(), p.getRipple(), 10f, p.getBorder(), 1f));
                row.addView(JoystickUi.INSTANCE.text(this, gp.name.isEmpty() ? "Məkan" : gp.name,
                        TextSize.BODY, p.getText(), true));
                row.addView(JoystickUi.INSTANCE.text(this, String.format(Locale.US, "%.5f, %.5f", gp.lat, gp.lon),
                        TextSize.CAPTION, p.getTextMuted()));
                row.setOnClickListener(v -> {
                    sRoutePlaying = false;
                    curRouteSpeedMs = 0f;
                    sActiveRouteId = "";
                    sLiveState.lat = gp.lat;
                    sLiveState.lon = gp.lon;
                    sLiveState.active = true;
                    sLiveState.speed = 0f;
                    ensureFallbackReadyIfNeeded();
                    pushNow(true);
                    Toast.makeText(this, "Keçildi: " + (gp.name.isEmpty() ? "Nöqtə" : gp.name), Toast.LENGTH_SHORT).show();
                    dismissPopupCard();
                });
                joySwitchListContainer.addView(row, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                addDivider(joySwitchListContainer);
            }
        }
        joyPopupSettingsPage.setVisibility(View.GONE);
        joyPopupSwitchPage.setVisibility(View.VISIBLE);
    }

    private void dismissPopupCard() {
        if (joySettingsCard == null) return;
        joyPopupSettingsPage.setVisibility(View.VISIBLE);
        joyPopupSwitchPage.setVisibility(View.GONE);
        joySettingsCard.setVisibility(View.GONE);
        if (joystickRoot != null && joystickLp != null && wm != null) {
            try { wm.updateViewLayout(joystickRoot, joystickLp); } catch (Throwable ignored) {}
        }
    }

    private void setRockerSpeedMs(float ms) {
        prefs.setRockerSpeedMs(ms);
        syncPopupControls();
    }

    private void syncPopupControls() {
        if (joySettingsCard == null) return;
        float sp = prefs.getRockerSpeedMs();
        if (popDirVal != null) {
            popDirVal.setText(prefs.getRockerDirMode() == 0 ? "Cihaza görə" : "Şimala görə");
        }
        if (popSpeedVal != null) {
            popSpeedVal.setText(String.format(Locale.US, "%.1f m/s (%.0f km/s)", sp, sp * 3.6f));
        }
        if (popSpeedSeek != null) {
            int pr = Math.max(0, Math.min(99, Math.round(sp) - 1));
            if (popSpeedSeek.getProgress() != pr) popSpeedSeek.setProgress(pr);
        }
        if (popFixedSwitch != null && popFixedSwitch.isChecked() != joyDirLocked) {
            popFixedSwitch.setChecked(joyDirLocked);
        }
        if (popStepSwitch != null && popStepSwitch.isChecked() != sLiveState.stepEnabled) {
            popStepSwitch.setChecked(sLiveState.stepEnabled);
        }
        if (popFreqVal != null) {
            popFreqVal.setText(String.format(Locale.US, "Addım tezliyi: %.1f Hz (dəyiş)", sLiveState.stepStrideHz));
        }
        if (popGpsSigSwitch != null && popGpsSigSwitch.isChecked() != prefs.isMockGpsSignal()) {
            popGpsSigSwitch.setChecked(prefs.isMockGpsSignal());
        }
        if (popMockSwitch != null && popMockSwitch.isChecked() != sLiveState.active) {
            popMockSwitch.setChecked(sLiveState.active);
        }
    }

    private JoystickUi.JoyToggle addPopToggleRow(LinearLayout parent, AppIcon icon, String title,
                                                  String subtitle, boolean checked,
                                                  JoystickUi.BoolAction listener) {
        JoystickUi.JoyToggle toggle = JoystickUi.INSTANCE.toggleRow(this, joyPalette, icon, title, subtitle, checked, listener);
        parent.addView(toggle.getRow(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return toggle;
    }

    private TextView makePopLabel(String txt) {
        return JoystickUi.INSTANCE.text(this, txt, TextSize.BODY, joyPalette.getText());
    }

    private void addDivider(LinearLayout parent) {
        View v = JoystickUi.INSTANCE.divider(this, joyPalette);
        parent.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
    }

    private void attachDragTouch(View v) {
        v.setOnTouchListener(new View.OnTouchListener() {
            int startX, startY;
            float touchX, touchY;
            @Override
            public boolean onTouch(View view, MotionEvent ev) {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = joystickLp.x;
                        startY = joystickLp.y;
                        touchX = ev.getRawX();
                        touchY = ev.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        joystickLp.x = startX + (int) (ev.getRawX() - touchX);
                        joystickLp.y = startY + (int) (ev.getRawY() - touchY);
                        wm.updateViewLayout(joystickRoot, joystickLp);
                        return true;
                }
                return false;
            }
        });
    }

    private void attachBubbleDragAndTap(View v) {
        v.setOnTouchListener(new View.OnTouchListener() {
            int startX, startY;
            float touchX, touchY;
            boolean moved;
            @Override
            public boolean onTouch(View view, MotionEvent ev) {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = joystickLp.x;
                        startY = joystickLp.y;
                        touchX = ev.getRawX();
                        touchY = ev.getRawY();
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = ev.getRawX() - touchX;
                        float dy = ev.getRawY() - touchY;
                        if (Math.hypot(dx, dy) > dp(6)) moved = true;
                        joystickLp.x = startX + (int) dx;
                        joystickLp.y = startY + (int) dy;
                        wm.updateViewLayout(joystickRoot, joystickLp);
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!moved) setJoystickMinimized(false);
                        return true;
                }
                return false;
            }
        });
    }

    private void setJoystickLocked(boolean locked) {
        joyDirLocked = locked;
        prefs.setRockerFixed(locked);
        updateJoystickLockUi();
        if (popFixedSwitch != null && popFixedSwitch.isChecked() != locked) {
            popFixedSwitch.setChecked(locked);
        }
        if (!locked) {
            springReturnStickToCenter();
        } else if (stickView != null) {
            stickView.invalidate();
        }
    }

    private void updateJoystickLockUi() {
        if (joyLockBarBtn == null || joyPalette == null) return;
        TextView label = (TextView) joyLockBarBtn.getChildAt(0);
        if (label != null) {
            label.setText(joyDirLocked ? "KİLİD" : "Sərbəst");
            label.setTextColor(joyDirLocked ? joyPalette.getInfo() : joyPalette.getText());
        }
        joyLockBarBtn.setBackground(JoystickUi.INSTANCE.roundBox(this,
                joyDirLocked ? joyPalette.getInfoSoft() : joyPalette.getCardElevated(),
                10f, joyDirLocked ? joyPalette.getInfo() : joyPalette.getBorder(), 1f));
    }

    private void springReturnStickToCenter() {
        if (stickReturnAnim != null) {
            stickReturnAnim.cancel();
            stickReturnAnim = null;
        }
        final float startX = joyNormX;
        final float startY = joyNormY;
        if (Math.hypot(startX, startY) < 0.01f) {
            joyNormX = 0f;
            joyNormY = 0f;
            if (stickView != null) stickView.invalidate();
            return;
        }
        stickReturnAnim = ValueAnimator.ofFloat(1f, 0f);
        stickReturnAnim.setDuration(170L);
        stickReturnAnim.setInterpolator(new DecelerateInterpolator());
        stickReturnAnim.addUpdateListener(anim -> {
            float f = (float) anim.getAnimatedValue();
            joyNormX = startX * f;
            joyNormY = startY * f;
            if (stickView != null) stickView.invalidate();
        });
        stickReturnAnim.start();
    }

    private final class RockerView extends View {
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final ThemePalette p;

        RockerView(Context ctx, ThemePalette palette) {
            super(ctx);
            p = palette;
            fillPaint.setColor(p.getCardElevated());
            fillPaint.setStyle(Paint.Style.FILL);
            ringPaint.setColor(p.getAccent());
            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setStrokeWidth(dp(2));
            knobPaint.setStyle(Paint.Style.FILL);
            hintPaint.setStyle(Paint.Style.STROKE);
            hintPaint.setStrokeWidth(dp(2));
            hintPaint.setStrokeCap(Paint.Cap.ROUND);
            hintPaint.setColor(p.getTextMuted());
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float outerR = Math.min(cx, cy) - dp(5);
            float knobR = outerR * 0.34f;
            float travelR = outerR - knobR;

            canvas.drawCircle(cx, cy, outerR, fillPaint);
            ringPaint.setColor(joyDirLocked ? p.getInfo() : p.getAccent());
            canvas.drawCircle(cx, cy, outerR, ringPaint);

            // Direction hints as crisp chevrons, matching the app's vector icon style.
            float h = dp(5);
            float gap = dp(12);
            canvas.drawLine(cx - h, cy - outerR + gap + h, cx, cy - outerR + gap, hintPaint);
            canvas.drawLine(cx, cy - outerR + gap, cx + h, cy - outerR + gap + h, hintPaint);
            canvas.drawLine(cx - h, cy + outerR - gap - h, cx, cy + outerR - gap, hintPaint);
            canvas.drawLine(cx, cy + outerR - gap, cx + h, cy + outerR - gap - h, hintPaint);
            canvas.drawLine(cx - outerR + gap + h, cy - h, cx - outerR + gap, cy, hintPaint);
            canvas.drawLine(cx - outerR + gap, cy, cx - outerR + gap + h, cy + h, hintPaint);
            canvas.drawLine(cx + outerR - gap - h, cy - h, cx + outerR - gap, cy, hintPaint);
            canvas.drawLine(cx + outerR - gap, cy, cx + outerR - gap - h, cy + h, hintPaint);

            float kx = cx + joyNormX * travelR;
            float ky = cy + joyNormY * travelR;
            knobPaint.setColor(joyDirLocked ? p.getInfo() : p.getAccent());
            canvas.drawCircle(kx, ky, knobR, knobPaint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float travelR = Math.max(1f, Math.min(cx, cy) - dp(5) - (Math.min(cx, cy) - dp(5)) * 0.34f);

            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (stickReturnAnim != null) {
                        stickReturnAnim.cancel();
                        stickReturnAnim = null;
                    }
                    updateStick(ev.getX() - cx, ev.getY() - cy, travelR);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    updateStick(ev.getX() - cx, ev.getY() - cy, travelR);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (!joyDirLocked) {
                        springReturnStickToCenter();
                    }
                    return true;
            }
            return false;
        }

        private void updateStick(float dx, float dy, float maxR) {
            boolean wasIdle = Math.hypot(joyNormX, joyNormY) <= 0.08f;
            float dist = (float) Math.hypot(dx, dy);
            if (dist > maxR) {
                dx = dx * (maxR / dist);
                dy = dy * (maxR / dist);
            }
            joyNormX = dx / maxR;
            joyNormY = dy / maxR;
            invalidate();
            if (wasIdle && Math.hypot(joyNormX, joyNormY) > 0.08f
                    && (SystemClock.elapsedRealtime() - lastTickElapsedMs) >= 80L) {
                restartTicker();
            }
        }
    }

    // =========================================================================
    // FOREGROUND NOTIFICATION & COMPLETION AUDIO
    // =========================================================================
    private void createNotificationChannel() {
        ensureNotificationChannels(this);
    }

    public static void ensureNotificationChannels(Context ctx) {
        if (ctx != null && Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            try { nm.deleteNotificationChannel("marsrut_complete_v1"); } catch (Throwable ignored) {}
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "Marşrut Məkan Mühərriki", NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);

            NotificationChannel doneCh = new NotificationChannel(
                    CHANNEL_COMPLETE_ID, "Marşrut Tamamlanma Bildirişi", NotificationManager.IMPORTANCE_HIGH);
            // Audio and vibration are dispatched dynamically via PrefsStore sound URI & volume%
            // so changing ringtone settings takes effect immediately without Android channel caching.
            doneCh.setSound(null, null);
            doneCh.enableVibration(false);
            nm.createNotificationChannel(doneCh);
        }
    }

    public static void stopCompletionAudio() {
        synchronized (AUDIO_LOCK) {
            sAudioGen++;
            AUDIO_HANDLER.removeCallbacksAndMessages(null);
            if (sActiveMediaPlayer != null) {
                try {
                    if (sActiveMediaPlayer.isPlaying()) sActiveMediaPlayer.stop();
                } catch (Throwable ignored) {}
                try { sActiveMediaPlayer.release(); } catch (Throwable ignored) {}
                sActiveMediaPlayer = null;
            }
            if (sActiveRingtone != null) {
                try {
                    if (sActiveRingtone.isPlaying()) sActiveRingtone.stop();
                } catch (Throwable ignored) {}
                sActiveRingtone = null;
            }
        }
    }

    @SuppressWarnings("deprecation")
    public static void playCompletionAudioPreview(Context ctx, String soundUriStr, int volPct, boolean vibrateEnabled) {
        if (ctx == null) return;
        final Context appCtx = ctx.getApplicationContext();
        stopCompletionAudio();

        AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
        int ringerMode = am != null ? am.getRingerMode() : AudioManager.RINGER_MODE_NORMAL;
        NotificationManager nm = (NotificationManager) appCtx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 23 && nm != null) {
            try {
                if (nm.getCurrentInterruptionFilter() == NotificationManager.INTERRUPTION_FILTER_NONE) {
                    return;
                }
            } catch (Throwable ignored) {}
        }

        if (vibrateEnabled && ringerMode != AudioManager.RINGER_MODE_SILENT) {
            try {
                Vibrator vib = (Vibrator) appCtx.getSystemService(Context.VIBRATOR_SERVICE);
                if (vib != null && vib.hasVibrator()) {
                    long[] pattern = new long[]{0L, 220L, 120L, 220L};
                    if (Build.VERSION.SDK_INT >= 26) {
                        vib.vibrate(VibrationEffect.createWaveform(pattern, -1));
                    } else {
                        vib.vibrate(pattern, -1);
                    }
                }
            } catch (Throwable ignored) {}
        }

        if ("silent".equals(soundUriStr) || ringerMode != AudioManager.RINGER_MODE_NORMAL) {
            return;
        }

        Uri chosenUri = null;
        if (soundUriStr != null && !soundUriStr.isEmpty()) {
            try { chosenUri = Uri.parse(soundUriStr); } catch (Throwable ignored) {}
        }
        if (chosenUri == null) {
            chosenUri = Settings.System.DEFAULT_NOTIFICATION_URI;
        }
        if (chosenUri == null) {
            chosenUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
        }
        if (chosenUri == null) return;

        final Uri targetUri = chosenUri;
        final float vol = Math.max(0.10f, Math.min(1.0f, volPct / 100.0f));
        final int gen;
        synchronized (AUDIO_LOCK) {
            gen = ++sAudioGen;
        }

        MediaPlayer mp = new MediaPlayer();
        try {
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build());
            mp.setDataSource(appCtx, targetUri);
            mp.setLooping(false);
            mp.setVolume(vol, vol);
            mp.setOnPreparedListener(player -> {
                synchronized (AUDIO_LOCK) {
                    if (gen != sAudioGen) {
                        try { player.release(); } catch (Throwable ignored) {}
                        return;
                    }
                    sActiveMediaPlayer = player;
                    try {
                        player.start();
                        AUDIO_HANDLER.postDelayed(() -> {
                            synchronized (AUDIO_LOCK) {
                                if (gen == sAudioGen) stopCompletionAudio();
                            }
                        }, 4500L);
                    } catch (Throwable e) {
                        stopCompletionAudio();
                    }
                }
            });
            mp.setOnCompletionListener(player -> {
                synchronized (AUDIO_LOCK) {
                    if (gen == sAudioGen) stopCompletionAudio();
                }
            });
            mp.setOnErrorListener((player, what, extra) -> {
                try { player.release(); } catch (Throwable ignored) {}
                synchronized (AUDIO_LOCK) {
                    if (sActiveMediaPlayer == player) sActiveMediaPlayer = null;
                    if (gen == sAudioGen) {
                        playRingtoneFallbackLocked(appCtx, targetUri, vol, gen);
                    }
                }
                return true;
            });
            mp.prepareAsync();
        } catch (Throwable e) {
            try { mp.release(); } catch (Throwable ignored) {}
            synchronized (AUDIO_LOCK) {
                if (gen == sAudioGen) {
                    playRingtoneFallbackLocked(appCtx, targetUri, vol, gen);
                }
            }
        }
    }

    @SuppressWarnings("deprecation")
    private static void playRingtoneFallbackLocked(Context appCtx, Uri uri, float vol, int gen) {
        try {
            Ringtone r = RingtoneManager.getRingtone(appCtx, uri);
            if (r == null) {
                Uri def = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
                if (def != null) r = RingtoneManager.getRingtone(appCtx, def);
            }
            if (r == null) return;
            if (Build.VERSION.SDK_INT >= 21) {
                r.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build());
            } else {
                r.setStreamType(AudioManager.STREAM_NOTIFICATION);
            }
            if (Build.VERSION.SDK_INT >= 28) {
                try { r.setVolume(vol); } catch (Throwable ignored) {}
            }
            sActiveRingtone = r;
            r.play();
            AUDIO_HANDLER.postDelayed(() -> {
                synchronized (AUDIO_LOCK) {
                    if (gen == sAudioGen) stopCompletionAudio();
                }
            }, 4500L);
        } catch (Throwable ignored) {}
    }

    private void cancelCompletionNotification() {
        stopCompletionAudio();
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(NOTIF_COMPLETE_ID);
    }

    @SuppressWarnings("deprecation")
    private void notifyRouteCompleted(String routeName, double totalMeters, double lat, double lon) {
        if (prefs == null || !prefs.isRouteCompleteAlertEnabled()) return;
        ensureNotificationChannels(this);
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        openIntent.putExtra("open_live_route", true);
        int piFlags = Build.VERSION.SDK_INT >= 23
                ? (PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)
                : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent pi = PendingIntent.getActivity(this, 3, openIntent, piFlags);

        String rn = (routeName == null || routeName.isEmpty()) ? "Marşrut" : routeName;
        String title = "Marşrut tamamlandı: " + rn;
        String text = String.format(Locale.US,
                "Son nöqtəyə (B) çatdı · %.2f km · %.5f, %.5f",
                totalMeters / 1000.0, lat, lon);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_COMPLETE_ID)
                : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(pi)
                .setAutoCancel(true);
        if (Build.VERSION.SDK_INT < 26) {
            b.setDefaults(0);
            b.setPriority(Notification.PRIORITY_HIGH);
        }
        nm.notify(NOTIF_COMPLETE_ID, b.build());

        playCompletionAudioPreview(
                this,
                prefs.getRouteCompleteSoundUri(),
                prefs.getRouteCompleteVolumePct(),
                prefs.isRouteCompleteVibrateEnabled()
        );
    }

    @SuppressWarnings("deprecation")
    private Notification buildNotification() {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        openIntent.putExtra("open_live_route", true);
        int piFlags = Build.VERSION.SDK_INT >= 23
                ? (PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)
                : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent pi = PendingIntent.getActivity(this, 0, openIntent, piFlags);

        Intent stopIntent = new Intent(this, SimForegroundService.class);
        stopIntent.setAction(ACTION_STOP_SIM);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stopIntent, piFlags);

        String title;
        if (sRoutePlaying) {
            String rn = (sActiveRouteName == null || sActiveRouteName.isEmpty()) ? "Marşrut" : sActiveRouteName;
            title = sRoutePaused ? rn + " (Fasilədə)" : "Canlı Marşrut: " + rn;
        } else if (sLiveState.active) {
            int hookMode = SystemBridge.getHookBackendMode();
            if (hookMode == SystemBridge.HOOK_MODE_NATIVE) {
                title = "Native Root Konum İşləyir";
            } else if (hookMode == SystemBridge.HOOK_MODE_XPOSED) {
                title = "LSPosed Konum İşləyir";
            } else {
                title = "Konum Hazırlanır";
            }
        } else {
            title = "Üzən Joystick Açıqdır";
        }

        String text = sRoutePlaying
                ? String.format(Locale.US, "%.5f, %.5f · %.2f / %.2f km · %.0f km/s",
                        sLiveState.lat, sLiveState.lon, sRouteDoneMeters / 1000.0, sTotalRouteMeters / 1000.0, sLiveState.speed * 3.6f)
                : String.format(Locale.US, "%.6f, %.6f · %.0f km/s",
                        sLiveState.lat, sLiveState.lon, sLiveState.speed * 3.6f);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(true)
                .addAction(android.R.drawable.ic_media_pause, "Dayandır", stopPi);

        if (sRoutePlaying) {
            Intent prIntent = new Intent(this, SimForegroundService.class);
            prIntent.setAction(ACTION_PAUSE_RESUME);
            PendingIntent prPi = PendingIntent.getService(this, 2, prIntent, piFlags);
            b.addAction(
                    sRoutePaused ? android.R.drawable.ic_media_play : android.R.drawable.ic_media_pause,
                    sRoutePaused ? "Davam et" : "Fasilə",
                    prPi);
        }
        return b.build();
    }

    private void updateNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(NOTIF_ID, buildNotification());
    }

    private GradientDrawable pillBox(int bg, int radDp, int stroke) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(bg);
        gd.setCornerRadius(dp(radDp));
        if (stroke != 0) gd.setStroke(dp(1), stroke);
        return gd;
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (sLiveState.active || sJoystickVisible) {
            if (prefs != null) {
                prefs.saveState(sLiveState);
            }
            try {
                Intent restartIntent = new Intent(getApplicationContext(), SimForegroundService.class);
                restartIntent.setAction(ACTION_PUSH_STATE);
                int flags = PendingIntent.FLAG_ONE_SHOT
                        | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
                PendingIntent pi = Build.VERSION.SDK_INT >= 26
                        ? PendingIntent.getForegroundService(getApplicationContext(), 9001, restartIntent, flags)
                        : PendingIntent.getService(getApplicationContext(), 9001, restartIntent, flags);
                AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
                if (am != null && pi != null) {
                    am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 300L, pi);
                }
                if (Build.VERSION.SDK_INT >= 26) {
                    startForegroundService(restartIntent);
                } else {
                    startService(restartIntent);
                }
            } catch (Throwable ignored) {}
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        hideJoystickOverlay();
        releaseWakeLock();
        if (handler != null) handler.removeCallbacksAndMessages(null);
        if (pushHandler != null) pushHandler.removeCallbacksAndMessages(null);
        if (pushThread != null) pushThread.quitSafely();
        rootExec.shutdownNow();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
