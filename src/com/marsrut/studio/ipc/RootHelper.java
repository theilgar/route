package com.marsrut.studio.ipc;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.util.Base64;
import com.marsrut.studio.model.SimState;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * Root (su) command helper for KernelSU / Magisk superuser elevation,
 * live SELinux Permissive + policy/restore lifecycle, and clean session reset.
 */
public final class RootHelper {
    public static volatile boolean sRootUidGranted = false;
    public static volatile boolean sNativeInjected = false;
    public static volatile boolean sSelinuxPermissive = false;
    public static volatile boolean sSelinuxSwitchedByApp = false;
    public static volatile String sSelinuxModeLabel = "";
    public static volatile String sLastError = "";

    private RootHelper() {}

    public static final class RootResult {
        public final boolean ok;
        public final int exitCode;
        public final String output;
        public final String error;

        public RootResult(boolean ok, int exitCode, String output, String error) {
            this.ok = ok;
            this.exitCode = exitCode;
            this.output = output != null ? output : "";
            this.error = error != null ? error : "";
        }
    }

    /**
     * Re-installs the native ART hooks inside running GMS processes. They restart
     * independently of the simulation service, which drops the ptrace hooks and
     * leaves FusedLocationProvider unspoofed. com.android.phone is never injected.
     * Already-injected PIDs are remembered so a process is never hooked twice.
     */
    public static synchronized RootResult reinjectHookedProcesses(Context ctx) {
        // Stable mode: no GMS ptrace injection and no background reinject monitor.
        // Device-isolation test proved our GMS hooks cause a crash loop on Android 16.
        return new RootResult(true, 0, "STABLE_MODE_NO_GMS_HOOKS", "");
        /*
        if (ctx == null) return new RootResult(false, -1, "", "Context null");
        ApplicationInfo ai = ctx.getApplicationInfo();
        String nativeDir = ai != null ? ai.nativeLibraryDir : null;
        String apkSrc = ai != null ? ai.sourceDir : null;
        if (nativeDir == null || apkSrc == null) {
            return new RootResult(false, -1, "", "nativeLibraryDir/sourceDir unavailable");
        }
        String injSrc = nativeDir + "/libmarsrut_inj.so";
        String artSrc = nativeDir + "/libmarsrut_art.so";
        StringBuilder sb = new StringBuilder();
        sb.append("exec >/data/local/tmp/marsrut_rt/reinject.log 2>&1\n");
        sb.append("UID_CHECK=\"$(id -u)\"\n");
        sb.append("if [ \"$UID_CHECK\" != \"0\" ]; then echo NO_ROOT_UID=$UID_CHECK; exit 20; fi\n");
        sb.append("RT=/data/local/tmp/marsrut_rt\n");
        sb.append("mkdir -p \"$RT\" && chmod 0755 /data/local/tmp \"$RT\"\n");
        sb.append("cp -f ").append(shQuote(injSrc)).append(" \"$RT/inj64\" && chmod 0755 \"$RT/inj64\"\n");
        sb.append("cp -f ").append(shQuote(artSrc)).append(" \"$RT/libmarsrut_art.so\" && chmod 0555 \"$RT/libmarsrut_art.so\"\n");
        sb.append("cp -f ").append(shQuote(apkSrc)).append(" \"$RT/mod.apk\" && chmod 0444 \"$RT/mod.apk\"\n");
        sb.append("chcon u:object_r:apk_data_file:s0 \"$RT/libmarsrut_art.so\" \"$RT/mod.apk\" 2>/dev/null || true\n");
        sb.append("STAT=\"$RT/gms_pids\"\n: > \"$STAT.new\"\n");
        sb.append("setenforce 0 2>/dev/null || printf '0' > /sys/fs/selinux/enforce 2>/dev/null || true\n");
        sb.append("for GPROC in com.google.android.gms.persistent com.google.android.gms; do\n");
        sb.append("  for GPID in $(pidof \"$GPROC\" 2>/dev/null || true); do\n");
        sb.append("    if grep -qw \"$GPID\" \"$STAT\" 2>/dev/null; then echo \"$GPID\" >> \"$STAT.new\"; continue; fi\n");
        sb.append("    OUT=\"$($RT/inj64 \"$GPID\" \"$RT/libmarsrut_art.so\" marsrut_inject_entry \"$GPROC|$RT/mod.apk\" 2>&1)\"\n");
        sb.append("    RC=$?\n");
        sb.append("    echo \"GMS[$GPROC#$GPID]=$RC:$OUT\"\n");
        sb.append("    if [ \"$RC\" -eq 0 ]; then echo \"$GPID\" >> \"$STAT.new\"; fi\n");
        sb.append("  done\n");
        sb.append("done\n");
        sb.append("setenforce 1 2>/dev/null || printf '1' > /sys/fs/selinux/enforce 2>/dev/null || true\n");
        sb.append("mv -f \"$STAT.new\" \"$STAT\"\n");
        // Long-lived root monitor: GMS and com.android.phone restart on their
        // own. Without this their native bridges are lost. The phone bridge only
        // registers a missing JNI method; it does not install Xposed hooks.
        sb.append("MON=\"$RT/mon.pid\"\n");
        sb.append("if [ -f \"$MON\" ] && kill -0 \"$(cat \"$MON\" 2>/dev/null)\" 2>/dev/null; then\n");
        sb.append("  echo MONITOR_ALREADY_RUNNING\n");
        sb.append("else\n");
        sb.append("  (\n");
        sb.append("    while true; do\n");
        // Rebuild the pid list from live processes on every pass. Dead pids are
        // dropped (pid reuse would otherwise suppress injection) and failed
        // attempts are retried on the next pass instead of being remembered.
        sb.append("      : > \"$STAT.new\"\n");
        sb.append("      for GPROC in com.google.android.gms.persistent com.google.android.gms; do\n");
        sb.append("        for GPID in $(pidof \"$GPROC\" 2>/dev/null || true); do\n");
        sb.append("          if grep -qw \"$GPID\" \"$STAT\" 2>/dev/null; then echo \"$GPID\" >> \"$STAT.new\"; continue; fi\n");
        sb.append("          setenforce 0 2>/dev/null || printf '0' > /sys/fs/selinux/enforce 2>/dev/null || true\n");
        sb.append("          OUT=\"$($RT/inj64 \"$GPID\" \"$RT/libmarsrut_art.so\" marsrut_inject_entry \"$GPROC|$RT/mod.apk\" 2>&1)\"\n");
        sb.append("          RC=$?\n");
        sb.append("          setenforce 1 2>/dev/null || printf '1' > /sys/fs/selinux/enforce 2>/dev/null || true\n");
        sb.append("          echo \"[$GPROC#$GPID] rc=$RC $OUT\"\n");
        sb.append("          if [ \"$RC\" -eq 0 ]; then echo \"$GPID\" >> \"$STAT.new\"; fi\n");
        sb.append("        done\n");
        sb.append("      done\n");
        sb.append("      mv -f \"$STAT.new\" \"$STAT\"\n");
        sb.append("      sleep 1\n");
        sb.append("    done\n");
        sb.append("  ) > \"$RT/monitor.log\" 2>&1 &\n");
        sb.append("  echo $! > \"$MON\"\n");
        sb.append("  echo MONITOR_STARTED=$!\n");
        sb.append("fi\n");
        sb.append("exit 0\n");
        return runSu(sb.toString(), 20L);
        */
    }

    /**
     * Moves aside ART runtime app images of processes we hook, so Android regenerates them
     * from clean DEX instead of keeping ACC_NATIVE flags written during a previous hook
     * session. A stale TeleService.art crash-loops com.android.phone with
     * UnsatisfiedLinkError even after app removal / reboot (see the 17.12.2026 report).
     * Only stale images (APK path mismatch) are moved, and a backup is kept under
     * /data/local/tmp/marsrut_rt/oat_backup/ instead of deleting them.
     */
    public static RootResult clearStaleRuntimeImages(Context ctx) {
        ApplicationInfo ai = ctx != null ? ctx.getApplicationInfo() : null;
        String apkSrc = ai != null ? ai.sourceDir : null;
        if (apkSrc == null || apkSrc.isEmpty()) {
            return new RootResult(false, -1, "", "APK path unavailable");
        }
        String script =
                "APK=" + shQuote(apkSrc) + "\n" +
                "STAMP=$(cat /data/local/tmp/marsrut_rt/engine_stamp.txt 2>/dev/null || true)\n" +
                "case \"$STAMP\" in\n" +
                "  *\"$APK\"*) echo 'ENGINE_CURRENT: runtime images left untouched'; exit 0 ;;\n" +
                "esac\n" +
                "BK=/data/local/tmp/marsrut_rt/oat_backup/$(date +%Y%m%d-%H%M%S)\n" +
                "mkdir -p \"$BK\" 2>/dev/null || exit 3\n" +
                "N=0\n" +
                "for D in /data/user_de/0/com.android.phone/cache/oat_primary \\\n" +
                "         /data/user_de/0/com.google.android.gms/cache/oat_primary; do\n" +
                "  [ -d \"$D\" ] || continue\n" +
                "  for F in $(find \"$D\" -name '*.art' 2>/dev/null); do\n" +
                "    case \"$F\" in\n" +
                "      *marsrut*) continue ;;\n" +
                "    esac\n" +
                "    mv -f \"$F\" \"$BK/$(echo \"$F\" | tr '/' '_')\" 2>/dev/null && N=$((N+1))\n" +
                "  done\n" +
                "done\n" +
                "echo \"MOVED_RUNTIME_IMAGES=$N\"\n" +
                "exit 0\n";
        return runSu(script, 12L);
    }

    /**
     * True when the native engine loaded inside system_server came from an older APK than the
     * installed one. system_server cannot reload our Java hooks without a restart, so after an
     * app update the app keeps talking to stale hooks until the device is rebooted.
     */
    public static boolean isSystemServerEngineStale(Context ctx) {
        ApplicationInfo ai = ctx != null ? ctx.getApplicationInfo() : null;
        String apkSrc = ai != null ? ai.sourceDir : null;
        if (apkSrc == null || apkSrc.isEmpty()) return false;
        RootResult r = runSu("cat /data/local/tmp/marsrut_rt/engine_stamp.txt 2>/dev/null || true", 6L);
        String stamp = r.output != null ? r.output.trim() : "";
        if (stamp.isEmpty()) return false;
        return !stamp.endsWith(apkSrc);
    }

    public static RootResult runSu(String script, long timeoutSec) {
        Process proc = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("su", "-c", script);
            proc = pb.start();
            final StringBuilder errBuf = new StringBuilder();
            final Process pRef = proc;
            Thread errThread = new Thread(() -> {
                try (BufferedReader er = new BufferedReader(
                        new InputStreamReader(pRef.getErrorStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = er.readLine()) != null) {
                        if (errBuf.length() < 4096) {
                            errBuf.append(line).append('\n');
                        }
                    }
                } catch (Throwable ignored) {}
            }, "MarsrutSuErr");
            errThread.start();

            StringBuilder outBuf = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    outBuf.append(line).append('\n');
                }
            }
            boolean finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS);
            if (!finished) {
                proc.destroyForcibly();
                sLastError = "Root komandası vaxt limitini aşdı";
                return new RootResult(false, -1, outBuf.toString(), sLastError);
            }
            try {
                errThread.join(500L);
            } catch (InterruptedException ignored) {}
            int rc = proc.exitValue();
            String errStr = errBuf.toString().trim();
            if (rc != 0 && !errStr.isEmpty()) {
                sLastError = errStr;
            }
            return new RootResult(rc == 0, rc, outBuf.toString(), errStr);
        } catch (Throwable t) {
            if (proc != null) {
                try { proc.destroyForcibly(); } catch (Throwable ignored) {}
            }
            sLastError = t.getMessage() != null ? t.getMessage() : "su tapılmadı";
            return new RootResult(false, -1, "", sLastError);
        }
    }

    /** Shared root shell snippet that grants runtime permissions and protects background execution. */
    private static String buildBackgroundAndPermShell(String pkgRef) {
        return "appops set " + pkgRef + " SYSTEM_ALERT_WINDOW allow 2>/dev/null || true\n"
                + "appops set " + pkgRef + " RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true\n"
                + "appops set " + pkgRef + " RUN_IN_BACKGROUND allow 2>/dev/null || true\n"
                + "cmd deviceidle whitelist +" + pkgRef + " 2>/dev/null || true\n"
                + "am set-standby-bucket " + pkgRef + " active 2>/dev/null || true\n"
                + "pm grant " + pkgRef + " android.permission.ACCESS_FINE_LOCATION 2>/dev/null || true\n"
                + "pm grant " + pkgRef + " android.permission.ACCESS_COARSE_LOCATION 2>/dev/null || true\n"
                + "pm grant " + pkgRef + " android.permission.ACCESS_BACKGROUND_LOCATION 2>/dev/null || true\n"
                + "pm grant " + pkgRef + " android.permission.POST_NOTIFICATIONS 2>/dev/null || true\n";
    }

    /**
     * Triggers superuser prompt if needed and grants overlay, background,
     * location, notification, and Doze-whitelist permissions atomically.
     */
    public static synchronized boolean requestRootAndGrantPermissions(Context ctx) {
        if (ctx == null) return false;
        String pkg = shQuote(ctx.getPackageName());
        String cmd = "UID_CHECK=\"$(id -u)\"\n"
                + "if [ \"$UID_CHECK\" != \"0\" ]; then exit 20; fi\n"
                + buildBackgroundAndPermShell(pkg)
                + "echo __ROOT_OK__\n";
        RootResult res = runSu(cmd, 15L);
        String out = res.output.trim();
        boolean isZeroUid = out.startsWith("0\n") || out.equals("0") || out.contains("\n0\n");
        boolean okMarker = out.contains("__ROOT_OK__");
        if (res.ok && (isZeroUid || okMarker)) {
            sRootUidGranted = true;
            sLastError = "";
            return true;
        }
        if (res.ok) {
            // Check UID separately in case appops output format differs on ROM
            RootResult idRes = runSu("id -u", 5L);
            if (idRes.ok && idRes.output.trim().startsWith("0")) {
                sRootUidGranted = true;
                sLastError = "";
                return true;
            }
        }
        sRootUidGranted = false;
        return false;
    }

    public static synchronized void ensureSelinuxPermissiveForSim(Context ctx) {
        if (ctx == null) return;
        String script = selinuxSwitchSnippet() + "exit 0\n";
        RootResult res = runSu(script, 10L);
        if (res.ok) {
            sRootUidGranted = true;
            updateSelinuxStateFromOutput(ctx, res.output);
        }
    }

    public static synchronized void restoreSelinuxIfNeeded(Context ctx) {
        Context appCtx = ctx != null ? ctx.getApplicationContext() : null;
        PrefsStore prefs = appCtx != null ? new PrefsStore(appCtx) : null;
        boolean wasEnf = sSelinuxSwitchedByApp || (prefs != null && prefs.wasSelinuxEnforcing());
        if (!wasEnf) return;

        RootResult res = runSu(
                "setenforce 1 2>/dev/null || printf '1' > /sys/fs/selinux/enforce 2>/dev/null || true\n"
                        + "NOW_SE=\"$(getenforce 2>/dev/null || cat /sys/fs/selinux/enforce 2>/dev/null || echo Enforcing)\"\n"
                        + "echo \"SE_NOW=$NOW_SE\"\n",
                8L);
        sSelinuxSwitchedByApp = false;
        if (prefs != null) prefs.setSelinuxWasEnforcing(false);

        String now = parseTaggedLine(res.output, "SE_NOW=");
        boolean perm = isPermissiveValue(now);
        sSelinuxPermissive = perm;
        sSelinuxModeLabel = perm ? "Permissive" : "Enforcing (bərpa)";
    }

    private static String selinuxSwitchSnippet() {
        return "PREV_SE=\"$(getenforce 2>/dev/null || cat /sys/fs/selinux/enforce 2>/dev/null || echo unknown)\"\n"
                + "setenforce 0 2>/dev/null || printf '0' > /sys/fs/selinux/enforce 2>/dev/null || true\n"
                + "NOW_SE=\"$(getenforce 2>/dev/null || cat /sys/fs/selinux/enforce 2>/dev/null || echo unknown)\"\n"
                + "echo \"SE_PREV=$PREV_SE\"\n"
                + "echo \"SE_NOW=$NOW_SE\"\n";
    }

    private static String liveSepolicyFallbackSnippet() {
        return "if [ \"$NOW_SE\" != \"Permissive\" ] && [ \"$NOW_SE\" != \"0\" ]; then\n"
                + "  for KBIN in \"$(command -v ksud 2>/dev/null || true)\" /data/adb/ksu/bin/ksud /data/adb/ksud; do\n"
                + "    if [ -n \"$KBIN\" ] && [ -x \"$KBIN\" ]; then\n"
                + "      \"$KBIN\" sepolicy patch "
                + "\"allow system_server shell_data_file file { read open getattr execute map }\" "
                + "\"allow system_server apk_data_file file { read open getattr execute map }\" "
                + "\"allow gmscore_app shell_data_file file { read open getattr execute map }\" "
                + "\"allow gmscore_app apk_data_file file { read open getattr execute map }\" 2>/dev/null || true\n"
                + "    fi\n"
                + "  done\n"
                + "  for MBIN in \"$(command -v magiskpolicy 2>/dev/null || true)\" /sbin/magiskpolicy /debug_ramdisk/magiskpolicy /data/adb/magisk/magiskpolicy \"$(command -v supolicy 2>/dev/null || true)\"; do\n"
                + "    if [ -n \"$MBIN\" ] && [ -x \"$MBIN\" ]; then\n"
                + "      \"$MBIN\" --live "
                + "\"allow system_server shell_data_file file { read open getattr execute map }\" "
                + "\"allow system_server apk_data_file file { read open getattr execute map }\" "
                + "\"allow gmscore_app shell_data_file file { read open getattr execute map }\" "
                + "\"allow gmscore_app apk_data_file file { read open getattr execute map }\" 2>/dev/null || true\n"
                + "    fi\n"
                + "  done\n"
                + "fi\n";
    }

    private static void updateSelinuxStateFromOutput(Context ctx, String output) {
        String prev = parseTaggedLine(output, "SE_PREV=");
        String now = parseTaggedLine(output, "SE_NOW=");
        boolean nowPerm = isPermissiveValue(now);
        boolean wasEnf = isEnforcingValue(prev);
        Context appCtx = ctx != null ? ctx.getApplicationContext() : null;
        PrefsStore prefs = appCtx != null ? new PrefsStore(appCtx) : null;

        sSelinuxPermissive = nowPerm;
        if (wasEnf && nowPerm) {
            sSelinuxSwitchedByApp = true;
            if (prefs != null) prefs.setSelinuxWasEnforcing(true);
            sSelinuxModeLabel = "Permissive (müvəqqəti)";
        } else if (nowPerm) {
            sSelinuxModeLabel = (prefs != null && prefs.wasSelinuxEnforcing())
                    ? "Permissive (müvəqqəti)"
                    : "Permissive";
        } else if (isEnforcingValue(now)) {
            sSelinuxSwitchedByApp = false;
            if (prefs != null) prefs.setSelinuxWasEnforcing(false);
            sSelinuxModeLabel = "Enforcing (ksud/chcon)";
        }
    }

    private static String parseTaggedLine(String out, String prefix) {
        if (out == null) return "";
        for (String line : out.split("\n")) {
            String t = line.trim();
            if (t.startsWith(prefix)) {
                return t.substring(prefix.length()).trim();
            }
        }
        return "";
    }

    private static boolean isPermissiveValue(String s) {
        return "Permissive".equalsIgnoreCase(s) || "0".equals(s);
    }

    private static boolean isEnforcingValue(String s) {
        return "Enforcing".equalsIgnoreCase(s) || "1".equals(s);
    }

    public static void cleanupRootSession(Context ctx) {
        if (ctx == null) return;
        Context appCtx = ctx.getApplicationContext();
        PrefsStore prefs = appCtx != null ? new PrefsStore(appCtx) : null;
        boolean needRestoreSe = sSelinuxSwitchedByApp || (prefs != null && prefs.wasSelinuxEnforcing());
        if (!sRootUidGranted && !needRestoreSe) return;
        runSu(
                "rm -f /data/local/tmp/marsrut_rt/marsrut_state.json /data/local/tmp/marsrut_state.json 2>/dev/null || true",
                5L);
        clearStaleRuntimeImages(appCtx != null ? appCtx : ctx);
        restoreSelinuxIfNeeded(appCtx != null ? appCtx : ctx);
    }

    /**
     * Switches SELinux to Permissive for the simulation session (with ksud/magiskpolicy + chcon
     * fallback when blocked by GKI kernel), stages inj64 + libmarsrut_art.so, and performs live
     * ptrace + ART Method hooking inside system_server and running GMS processes.
     */
    public static synchronized RootResult injectNativeEngine(Context ctx, SimState state) {
        if (ctx == null) {
            sLastError = "Context null-dur";
            return new RootResult(false, -1, "", sLastError);
        }
        int existingMode = SystemBridge.getHookBackendMode();
        ApplicationInfo ai = ctx.getApplicationInfo();
        String nativeDir = ai != null ? ai.nativeLibraryDir : null;
        String apkSrc = ai != null ? ai.sourceDir : null;

        if (existingMode != SystemBridge.HOOK_MODE_NONE) {
            if (existingMode == SystemBridge.HOOK_MODE_NATIVE) {
                if (!sNativeInjected) {
                    String verifyScript =
                            "SYS_PID=\"$(pidof system_server 2>/dev/null | awk '{print $1}')\"\n"
                            + "STAMP=\"$(cat /data/local/tmp/marsrut_rt/engine_stamp.txt 2>/dev/null || true)\"\n"
                            + "EXP_PREFIX=\"v2|${SYS_PID}|\"\n"
                            + "case \"$STAMP\" in\n"
                            + "  \"${EXP_PREFIX}\"*) ;;\n"
                            + "  *) echo \"STALE_NATIVE_ENGINE:$STAMP\" >&2; exit 41 ;;\n"
                            + "esac\n"
                            + "if [ \"$STAMP\" != \"${EXP_PREFIX}\"" + shQuote(apkSrc) + " ]; then\n"
                            + "  echo \"UPGRADED_APK_NEEDS_REBOOT:$STAMP\" >&2; exit 42;\n"
                            + "fi\n";
                    RootResult ver = runSu(verifyScript, 8L);
                    if (!ver.ok && (ver.exitCode == 41 || ver.exitCode == 42)) {
                        sNativeInjected = false;
                        String msg = (ver.exitCode == 41)
                                ? "system_server yaddaşında köhnə native mühərrik (v1) aktivdir. Yeni stabil mühərrikin yüklənməsi üçün cihazı yenidən başladın."
                                : "Yenilənmiş APK quraşdırılıb, lakin əvvəlki modul hələ system_server yaddaşındadır. Tam yenilənmə üçün cihazı yenidən başladın.";
                        sLastError = msg;
                        return new RootResult(false, ver.exitCode, ver.output, msg);
                    }
                }
                ensureSelinuxPermissiveForSim(ctx);
            }
            if (state != null) SystemBridge.pushState(state);
            sNativeInjected = (existingMode == SystemBridge.HOOK_MODE_NATIVE);
            sLastError = "";
            return new RootResult(true, 0, "ALREADY_ACTIVE", "");
        }

        if (nativeDir == null || apkSrc == null) {
            sLastError = "Tətbiqin nativeLibraryDir / sourceDir yolu tapılmadı";
            return new RootResult(false, -1, "", sLastError);
        }

        String injSrc = nativeDir + "/libmarsrut_inj.so";
        String artSrc = nativeDir + "/libmarsrut_art.so";
        if (!new File(injSrc).exists() || !new File(artSrc).exists()) {
            sLastError = "ARM64 native injeksiya faylları tapılmadı (" + nativeDir + ")";
            return new RootResult(false, -1, "", sLastError);
        }

        // Fresh injection (or an APK upgrade): drop ART images written while older
        // hooks were installed, otherwise com.android.phone / GMS can inherit stale
        // ACC_NATIVE flags and crash-loop long after this app is updated or removed.
        clearStaleRuntimeImages(ctx);

        SimState st = state != null ? state : new SimState();
        String stateB64 = Base64.encodeToString(
                PrefsStore.toJsonString(st).getBytes(StandardCharsets.UTF_8),
                Base64.NO_WRAP);

        String pkg = ctx.getPackageName();
        StringBuilder sb = new StringBuilder();
        sb.append("UID_CHECK=\"$(id -u)\"\n");
        sb.append("if [ \"$UID_CHECK\" != \"0\" ]; then echo \"Root UID 0 icazəsi verilmədi (uid=$UID_CHECK)\" >&2; exit 20; fi\n");
        sb.append("PKG=").append(shQuote(pkg)).append("\n");
        sb.append(buildBackgroundAndPermShell("\"$PKG\""));
        sb.append(selinuxSwitchSnippet());
        sb.append(liveSepolicyFallbackSnippet());
        sb.append("RT=/data/local/tmp/marsrut_rt\n");
        sb.append("mkdir -p \"$RT\" && chmod 0755 /data/local/tmp \"$RT\"\n");
        sb.append("printf '%s' ").append(shQuote(stateB64)).append(" | base64 -d > \"$RT/marsrut_state.json\"\n");
        sb.append("chmod 0644 \"$RT/marsrut_state.json\"\n");
        sb.append("cp -f ").append(shQuote(injSrc)).append(" \"$RT/inj64\" && chmod 0755 \"$RT/inj64\"\n");
        sb.append("ART_SO=").append(shQuote(artSrc)).append("\n");
        sb.append("MOD_APK=").append(shQuote(apkSrc)).append("\n");
        sb.append("SYS_OUT=\"$($RT/inj64 system_server \"$ART_SO\" marsrut_inject_entry \"android|$MOD_APK\" 2>&1)\"\n");
        sb.append("SYS_RC=$?\n");
        sb.append("if [ \"$SYS_RC\" -eq 11 ]; then\n");
        sb.append("  cp -f ").append(shQuote(artSrc)).append(" \"$RT/libmarsrut_art.so\"\n");
        sb.append("  cp -f ").append(shQuote(apkSrc)).append(" \"$RT/mod.apk\"\n");
        sb.append("  chmod 0555 \"$RT/libmarsrut_art.so\"\n");
        sb.append("  chmod 0444 \"$RT/mod.apk\"\n");
        sb.append("  chcon u:object_r:apk_data_file:s0 \"$RT/libmarsrut_art.so\" \"$RT/mod.apk\" 2>/dev/null || true\n");
        sb.append("  ART_SO=\"$RT/libmarsrut_art.so\"\n");
        sb.append("  MOD_APK=\"$RT/mod.apk\"\n");
        sb.append("  SYS_OUT=\"$($RT/inj64 system_server \"$ART_SO\" marsrut_inject_entry \"android|$MOD_APK\" 2>&1)\"\n");
        sb.append("  SYS_RC=$?\n");
        sb.append("fi\n");
        sb.append("if [ \"$SYS_RC\" -ne 0 ]; then\n");
        sb.append("  echo \"system_server injeksiya xətası ($SYS_RC): $SYS_OUT\" >&2\n");
        sb.append("  exit \"$SYS_RC\"\n");
        sb.append("fi\n");
        sb.append("SYS_PID=\"$(pidof system_server 2>/dev/null | awk '{print $1}')\"\n");
        sb.append("printf '%s' \"v2|${SYS_PID}|\" > \"$RT/engine_stamp.txt\"\n");
        sb.append("printf '%s' ").append(shQuote(apkSrc)).append(" >> \"$RT/engine_stamp.txt\"\n");
        sb.append("chmod 0644 \"$RT/engine_stamp.txt\"\n");
        sb.append("echo \"SYS=$SYS_OUT\"\n");
        sb.append("for GPROC in com.google.android.gms.persistent com.google.android.gms; do\n");
        sb.append("  GPIDS=\"$(pidof \"$GPROC\" 2>/dev/null || true)\"\n");
        sb.append("  for GPID in $GPIDS; do\n");
        sb.append("    GOUT=\"$($RT/inj64 \"$GPID\" \"$ART_SO\" marsrut_inject_entry \"$GPROC|$MOD_APK\" 2>&1)\"\n");
        sb.append("    GRC=$?\n");
        sb.append("    if [ \"$GRC\" -ne 0 ]; then\n");
        sb.append("      echo \"PROC[$GPROC#$GPID]=$GRC:$GOUT\"\n");
        sb.append("    else\n");
        sb.append("      echo \"PROC[$GPROC#$GPID]=$GOUT\"\n");
        sb.append("    fi\n");
        sb.append("  done\n");
        sb.append("done\n");
        sb.append("exit 0\n");

        RootResult res = runSu(sb.toString(), 25L);
        updateSelinuxStateFromOutput(ctx, res.output);
        if (!res.ok) {
            if (res.exitCode != 20 && res.exitCode > 0) {
                sRootUidGranted = true;
            } else if (res.exitCode == 20) {
                sRootUidGranted = false;
            }
            sNativeInjected = false;
            restoreSelinuxIfNeeded(ctx);
            String err = res.error.trim();
            if (err.isEmpty()) err = res.output.trim();
            if (err.isEmpty()) err = "Root/inj64 xətası (kod: " + res.exitCode + ")";
            sLastError = err;
            return new RootResult(false, res.exitCode, res.output, err);
        }

        sRootUidGranted = true;
        for (int i = 0; i < 15; i++) {
            int mode = SystemBridge.getHookBackendMode();
            if (mode != SystemBridge.HOOK_MODE_NONE) {
                if (state != null) SystemBridge.pushState(state);
                sNativeInjected = (mode == SystemBridge.HOOK_MODE_NATIVE);
                sLastError = "";
                return new RootResult(true, 0, res.output, "");
            }
            try {
                Thread.sleep(100L);
            } catch (InterruptedException ignored) {
                break;
            }
        }

        sNativeInjected = false;
        restoreSelinuxIfNeeded(ctx);
        sLastError = "inj64 system_server-ə qoşuldu (" + res.output.trim()
                + "), amma Binder IPC aktivləşmədi (logcat MarsrutArt / SELinux yoxlayın)";
        return new RootResult(false, 30, res.output, sLastError);
    }

    private static String shQuote(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\"'\"'") + "'";
    }
}
