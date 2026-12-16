package com.marsrut.studio.ipc;

import android.os.IBinder;
import android.os.Parcel;
import com.marsrut.studio.model.SimState;
import java.lang.reflect.Method;

/**
 * Binder IPC channel piggybacking on LocationManagerService ("location") inside system_server.
 * Avoids custom default_android_service SELinux denials while enabling sub-millisecond updates.
 */
public final class SystemBridge {
    public static final int TX_PING = 0x4D525350;        // 'MRSP'
    public static final int TX_PUSH_STATE = 0x4D525342;  // 'MRSB'
    public static final int TX_QUERY_STATE = 0x4D525343; // 'MRSC'
    public static final int PING_OK = 0x4D52534B;        // 'MRSK'
    public static final String MAGIC_TOKEN = "MARSRUT_IPC_V1";
    public static final int HOOK_MODE_NONE = 0;
    public static final int HOOK_MODE_XPOSED = 1;
    public static final int HOOK_MODE_NATIVE = 2;
    public static final int NATIVE_ENGINE_VERSION = 2;

    private static volatile IBinder sCachedBinder;
    private static volatile Method sGetServiceMethod;

    private SystemBridge() {}

    public static IBinder getSystemServiceBinder(String name) {
        try {
            if (sGetServiceMethod == null) {
                Class<?> sm = Class.forName("android.os.ServiceManager");
                sGetServiceMethod = sm.getDeclaredMethod("getService", String.class);
            }
            return (IBinder) sGetServiceMethod.invoke(null, name);
        } catch (Throwable t) {
            return null;
        }
    }

    public static IBinder getLocationBinder() {
        if (sCachedBinder != null && sCachedBinder.isBinderAlive()) {
            return sCachedBinder;
        }
        IBinder b = getSystemServiceBinder("location");
        sCachedBinder = b;
        return b;
    }

    public static boolean isSystemHookActive() {
        return getHookBackendMode() != HOOK_MODE_NONE;
    }

    public static int getHookBackendMode() {
        return queryPingInfo()[0];
    }

    public static int getNativeEngineVersion() {
        return queryPingInfo()[1];
    }

    private static int[] queryPingInfo() {
        IBinder b = getLocationBinder();
        if (b == null) return new int[]{HOOK_MODE_NONE, 0};
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeString(MAGIC_TOKEN);
            boolean ok = b.transact(TX_PING, data, reply, 0);
            if (!ok) return new int[]{HOOK_MODE_NONE, 0};
            if (reply.readInt() != PING_OK) return new int[]{HOOK_MODE_NONE, 0};
            int mode = HOOK_MODE_XPOSED;
            int ver = 1;
            if (reply.dataAvail() >= 4) {
                int m = reply.readInt();
                if (m == HOOK_MODE_NATIVE || m == HOOK_MODE_XPOSED) {
                    mode = m;
                }
            }
            if (reply.dataAvail() >= 4) {
                ver = reply.readInt();
            }
            return new int[]{mode, ver};
        } catch (Throwable t) {
            return new int[]{HOOK_MODE_NONE, 0};
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public static boolean pushState(SimState state) {
        IBinder b = getLocationBinder();
        if (b == null || state == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeString(MAGIC_TOKEN);
            state.writeToParcel(data);
            boolean ok = b.transact(TX_PUSH_STATE, data, reply, 0);
            return ok && reply.readInt() == 1;
        } catch (Throwable t) {
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public static SimState queryStateForPackage(String targetPkg) {
        IBinder b = getLocationBinder();
        if (b == null) return null;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeString(MAGIC_TOKEN);
            data.writeString(targetPkg != null ? targetPkg : "");
            boolean ok = b.transact(TX_QUERY_STATE, data, reply, 0);
            if (!ok) return null;
            if (reply.readInt() != 1) return null;
            return SimState.readFromParcel(reply);
        } catch (Throwable t) {
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }
}
