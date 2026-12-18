package com.marsrut.studio.model;

import android.os.Parcel;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Shared simulation state transferred between Marşrut Studiyası UI/Service,
 * system_server, GMS, and target apps over Binder IPC.
 */
public final class SimState {
    public boolean active = false;
    public double lat = 40.409264;
    public double lon = 49.867092;
    public double alt = 28.0;
    public float speed = 0.0f;
    public float bearing = 0.0f;
    public float accuracy = 4.5f;

    public boolean jitterEnabled = true;
    public float jitterRadiusMeters = 1.2f;

    /** Default ON per Marşrut Studiyası Engine specification; users can switch to Per-App. */
    public boolean globalMode = true;
    public final Set<String> targetPackages = new HashSet<>();

    public boolean wifiEnabled = false;
    public String wifiSsid = "CityFree_WiFi";
    public String wifiBssid = "a4:2b:8c:19:4e:10";
    public int wifiRssi = -54;
    public int wifiFreq = 5180;

    public boolean cellEnabled = false;
    public int cellMcc = 400;
    public int cellMnc = 1;
    public int cellLac = 10421;
    public int cellCi = 28491021;
    public int cellPci = 142;
    public int cellDbm = -87;

    public boolean stepEnabled = true;
    public long stepTotal = 0L;
    public float stepStrideHz = 2.5f;

    public boolean mockSimEnabled = false;

    /** Location push/update period in ms; mirrored from PrefsStore so system_server/GMS tickers match. */
    public long updateIntervalMs = 250L;

    public long seq = 0L;

    public SimState() {}

    public SimState copy() {
        SimState s = new SimState();
        s.active = active;
        s.lat = lat;
        s.lon = lon;
        s.alt = alt;
        s.speed = speed;
        s.bearing = bearing;
        s.accuracy = accuracy;
        s.jitterEnabled = jitterEnabled;
        s.jitterRadiusMeters = jitterRadiusMeters;
        s.globalMode = globalMode;
        s.targetPackages.addAll(targetPackages);
        s.wifiEnabled = wifiEnabled;
        s.wifiSsid = wifiSsid;
        s.wifiBssid = wifiBssid;
        s.wifiRssi = wifiRssi;
        s.wifiFreq = wifiFreq;
        s.cellEnabled = cellEnabled;
        s.cellMcc = cellMcc;
        s.cellMnc = cellMnc;
        s.cellLac = cellLac;
        s.cellCi = cellCi;
        s.cellPci = cellPci;
        s.cellDbm = cellDbm;
        s.stepEnabled = stepEnabled;
        s.stepTotal = stepTotal;
        s.stepStrideHz = stepStrideHz;
        s.mockSimEnabled = mockSimEnabled;
        s.updateIntervalMs = updateIntervalMs;
        s.seq = seq;
        return s;
    }

    public boolean isPackageTargeted(String pkg) {
        if (!active || pkg == null || pkg.isEmpty()) return false;
        if ("com.marsrut.studio".equals(pkg)) return false;
        if (globalMode) return true;
        return targetPackages.contains(pkg);
    }

    public void writeToParcel(Parcel p) {
        p.writeInt(active ? 1 : 0);
        p.writeDouble(lat);
        p.writeDouble(lon);
        p.writeDouble(alt);
        p.writeFloat(speed);
        p.writeFloat(bearing);
        p.writeFloat(accuracy);
        p.writeInt(jitterEnabled ? 1 : 0);
        p.writeFloat(jitterRadiusMeters);
        p.writeInt(globalMode ? 1 : 0);
        p.writeInt(targetPackages.size());
        for (String pkg : targetPackages) {
            p.writeString(pkg);
        }
        p.writeInt(wifiEnabled ? 1 : 0);
        p.writeString(wifiSsid != null ? wifiSsid : "");
        p.writeString(wifiBssid != null ? wifiBssid : "02:00:00:00:00:00");
        p.writeInt(wifiRssi);
        p.writeInt(wifiFreq);
        p.writeInt(cellEnabled ? 1 : 0);
        p.writeInt(cellMcc);
        p.writeInt(cellMnc);
        p.writeInt(cellLac);
        p.writeInt(cellCi);
        p.writeInt(cellPci);
        p.writeInt(cellDbm);
        p.writeInt(stepEnabled ? 1 : 0);
        p.writeLong(stepTotal);
        p.writeFloat(stepStrideHz);
        p.writeLong(seq);
        p.writeInt(mockSimEnabled ? 1 : 0);
        p.writeLong(updateIntervalMs);
    }

    public static SimState readFromParcel(Parcel p) {
        SimState s = new SimState();
        s.active = p.readInt() != 0;
        s.lat = p.readDouble();
        s.lon = p.readDouble();
        s.alt = p.readDouble();
        s.speed = p.readFloat();
        s.bearing = p.readFloat();
        s.accuracy = p.readFloat();
        s.jitterEnabled = p.readInt() != 0;
        s.jitterRadiusMeters = p.readFloat();
        s.globalMode = p.readInt() != 0;
        int n = p.readInt();
        if (n > 0 && n < 5000) {
            for (int i = 0; i < n; i++) {
                String pkg = p.readString();
                if (pkg != null && !pkg.isEmpty()) {
                    s.targetPackages.add(pkg);
                }
            }
        }
        s.wifiEnabled = p.readInt() != 0;
        s.wifiSsid = p.readString();
        s.wifiBssid = p.readString();
        s.wifiRssi = p.readInt();
        s.wifiFreq = p.readInt();
        s.cellEnabled = p.readInt() != 0;
        s.cellMcc = p.readInt();
        s.cellMnc = p.readInt();
        s.cellLac = p.readInt();
        s.cellCi = p.readInt();
        s.cellPci = p.readInt();
        s.cellDbm = p.readInt();
        s.stepEnabled = p.readInt() != 0;
        s.stepTotal = p.readLong();
        s.stepStrideHz = p.readFloat();
        s.seq = p.readLong();
        if (p.dataAvail() >= 4) {
            s.mockSimEnabled = p.readInt() != 0;
        }
        if (p.dataAvail() >= 8) {
            s.updateIntervalMs = p.readLong();
        }
        return s;
    }

    public static final class GeoPoint {
        public String id = "";
        public String name = "";
        public String address = "";
        public double lat;
        public double lon;
        public double alt;
        public int stickTimeSec = 0;

        public GeoPoint() {}

        public GeoPoint(double lat, double lon, String name) {
            this.lat = lat;
            this.lon = lon;
            this.name = name != null ? name : "";
        }

        public GeoPoint(double lat, double lon, double alt, String name, String address) {
            this.lat = lat;
            this.lon = lon;
            this.alt = alt;
            this.name = name != null ? name : "";
            this.address = address != null ? address : "";
        }

        public GeoPoint(double lat, double lon, double alt, int stickTimeSec, String name, String address) {
            this(lat, lon, alt, name, address);
            this.stickTimeSec = Math.max(0, stickTimeSec);
        }
    }

    public static final class RouteItem {
        public String id = "";
        public String name = "";
        public String mode = "driving";
        public int stickTimeSec = 0;
        public GeoPoint startPoint;
        public GeoPoint endPoint;
        public final List<GeoPoint> points = new ArrayList<>();
    }

    public static final class WifiItem {
        public String id = "";
        public String ssid = "";
        public String bssid = "";
        public int rssi = -55;
        public int freq = 5180;

        public WifiItem() {}

        public WifiItem(String ssid, String bssid, int rssi, int freq) {
            this.id = String.valueOf(System.currentTimeMillis());
            this.ssid = ssid != null ? ssid : "";
            this.bssid = bssid != null ? bssid : "";
            this.rssi = rssi;
            this.freq = freq;
        }
    }
}
