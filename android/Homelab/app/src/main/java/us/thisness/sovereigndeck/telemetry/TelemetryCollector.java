package us.thisness.sovereigndeck.telemetry;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.TransportInfo;
import android.net.wifi.WifiInfo;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.CallLog;
import android.telephony.CellIdentityLte;
import android.telephony.CellIdentityNr;
import android.telephony.CellInfo;
import android.telephony.CellInfoLte;
import android.telephony.CellInfoNr;
import android.telephony.CellSignalStrengthLte;
import android.telephony.CellSignalStrengthNr;
import android.telephony.ServiceState;
import android.telephony.SignalStrength;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyManager;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;

import us.thisness.sovereigndeck.data.MeshStateStore;
import us.thisness.sovereigndeck.data.SovereignClient;
import us.thisness.sovereigndeck.shizuku.ShizukuManager;

/**
 * SovereignDeck v3.7.0 Always-On Event-Driven Telemetry Collector & SovereignCallTracker.
 *
 * Battery-safe (<0.85%/day on battery, zero persistent wakelocks):
 *  - Event-driven TelephonyCallback (unmasked Band/EARFCN/PCI/CI/RSRP/RSRQ/SINR/TA + CallState)
 *  - Event-driven ConnectivityManager.NetworkCallback (Wi-Fi 7 MLO + Tailscale VPN state)
 *  - Event-driven Bluetooth ACL + DeskBeacon BLE radar with 90s flap debounce
 *  - Event-driven PowerManager.OnThermalStatusChangedListener
 *  - In-process CallLog ContentObserver + OFFHOOK live status notification
 *  - Adaptive docked (60s) vs active-screen (5m) vs Doze (passive only) thermal/LAN sweep
 *  - Gzipped NDJSON/JSON batch Tailscale shipper -> provisioned homelab host (:8443/v1/mobile/telemetry-ingest)
 */
public final class TelemetryCollector {
    private static final String TAG = "TelemetryCollector";
    private static final String CALL_CHANNEL_ID = "sovereign_call_tracker";
    private static final int CALL_NOTIF_ID = 4399;
    private static final long RF_MIN_WRITE_MS = 15_000L;
    private static final long BT_DEBOUNCE_MS = 90_000L;
    private static final long SYNC_INTERVAL_MS = 15L * 60L * 1000L;
    private static final long DOCKED_HEALTH_MS = 60_000L;
    private static final long ACTIVE_HEALTH_MS = 5L * 60L * 1000L;
    private static final long LAN_SWEEP_MS = 10L * 60L * 1000L;

    private static volatile TelemetryCollector INSTANCE;

    public static TelemetryCollector get(Context ctx) {
        if (INSTANCE == null) {
            synchronized (TelemetryCollector.class) {
                if (INSTANCE == null) {
                    INSTANCE = new TelemetryCollector(ctx.getApplicationContext());
                }
            }
        }
        return INSTANCE;
    }

    private final Context appCtx;
    private final TelemetryRingDb db;
    private final ExecutorService ioExec = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Map<String, Long> btLastEventMs = new ConcurrentHashMap<>();

    private volatile boolean started = false;
    private volatile long lastRfWriteMs = 0L;
    private volatile String lastRfRat = "";
    private volatile int lastRfRsrp = Integer.MIN_VALUE;
    private volatile long lowRsrpSinceMs = 0L;
    private volatile long lastHealthSweepMs = 0L;
    private volatile long lastLanSweepMs = 0L;
    private volatile long lastSyncMs = 0L;
    private volatile long lastPruneMs = 0L;
    private volatile long lastCallLogDateMs = 0L;
    private volatile int lastCallState = TelephonyManager.CALL_STATE_IDLE;
    private volatile String activeCallUuid = "";
    private volatile boolean lastTailscaleUp = false;
    private volatile ShizukuManager shizukuRef = null;
    private volatile long totalSyncedRows = 0L;
    private volatile long lastSyncOkMs = 0L;
    private volatile String lastSyncError = "";

    private TelephonyManager telephonyMgr;
    private ConnectivityManager connMgr;
    private PowerManager powerMgr;
    private MyTelephonyCallback telephonyCallback;
    private ConnectivityManager.NetworkCallback networkCallback;
    private PowerManager.OnThermalStatusChangedListener thermalListener;
    private ContentObserver callLogObserver;
    private BroadcastReceiver btAclReceiver;

    private TelemetryCollector(Context ctx) {
        this.appCtx = ctx;
        this.db = TelemetryRingDb.get(ctx);
    }

    public TelemetryRingDb getDb() {
        return db;
    }

    public void setShizukuManager(ShizukuManager mgr) {
        this.shizukuRef = mgr;
    }

    @SuppressLint("MissingPermission")
    public synchronized void start() {
        if (started) return;
        started = true;
        ensureCallChannel();
        telephonyMgr = (TelephonyManager) appCtx.getSystemService(Context.TELEPHONY_SERVICE);
        connMgr = (ConnectivityManager) appCtx.getSystemService(Context.CONNECTIVITY_SERVICE);
        powerMgr = (PowerManager) appCtx.getSystemService(Context.POWER_SERVICE);

        // 1. TelephonyCallback (RF + CallState)
        if (telephonyMgr != null) {
            try {
                telephonyCallback = new MyTelephonyCallback();
                telephonyMgr.registerTelephonyCallback(ioExec, telephonyCallback);
                Log.i(TAG, "Registered TelephonyCallback");
            } catch (Throwable t) {
                Log.w(TAG, "TelephonyCallback registration warning: " + t.getMessage());
            }
        }

        // 2. ConnectivityManager NetworkCallback (Wi-Fi + Tailscale)
        if (connMgr != null) {
            try {
                networkCallback = new ConnectivityManager.NetworkCallback() {
                    @Override
                    public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                        if (caps == null) return;
                        ioExec.execute(() -> handleNetworkCaps(caps));
                    }

                    @Override
                    public void onLost(Network network) {
                        ioExec.execute(() -> refreshTailscaleAndWifiSnapshot(false));
                    }
                };
                NetworkRequest req = new NetworkRequest.Builder()
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .build();
                connMgr.registerNetworkCallback(req, networkCallback);
                // Also track VPN networks separately
                NetworkRequest vpnReq = new NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                        .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                        .build();
                connMgr.registerNetworkCallback(vpnReq, new ConnectivityManager.NetworkCallback() {
                    @Override public void onAvailable(Network n) { lastTailscaleUp = true; }
                    @Override public void onLost(Network n) { lastTailscaleUp = false; }
                });
            } catch (Throwable t) {
                Log.w(TAG, "NetworkCallback warning: " + t.getMessage());
            }
        }

        // 3. Bluetooth ACL BroadcastReceiver (90s debounce)
        try {
            btAclReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent == null || intent.getAction() == null) return;
                    BluetoothDevice dev = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                    if (dev == null) return;
                    String action = intent.getAction();
                    String ev = BluetoothDevice.ACTION_ACL_CONNECTED.equals(action) ? "ACL_CONNECTED" : "ACL_DISCONNECTED";
                    ioExec.execute(() -> recordBtDeviceEvent(dev, ev, Double.NaN));
                }
            };
            IntentFilter f = new IntentFilter();
            f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
            f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
            appCtx.registerReceiver(btAclReceiver, f);
        } catch (Throwable t) {
            Log.w(TAG, "BT ACL receiver warning: " + t.getMessage());
        }

        // 4. ThermalStatusListener
        if (powerMgr != null) {
            try {
                thermalListener = status -> {
                    if (status >= PowerManager.THERMAL_STATUS_SEVERE) {
                        ioExec.execute(() -> {
                            db.insertAnomaly("WARN", "thermal", "",
                                    "Android Thermal Status " + status,
                                    "{\"thermal_status\":" + status + "}");
                            syncToZimaAsync(true);
                        });
                    }
                };
                powerMgr.addThermalStatusListener(ioExec, thermalListener);
            } catch (Throwable t) {
                Log.w(TAG, "ThermalStatusListener warning: " + t.getMessage());
            }
        }

        // 5. CallLog ContentObserver (in-process real-time call tracking)
        try {
            if (hasPerm(Manifest.permission.READ_CALL_LOG)) {
                lastCallLogDateMs = queryLatestCallDateMs();
                callLogObserver = new ContentObserver(mainHandler) {
                    @Override
                    public void onChange(boolean selfChange) {
                        ioExec.execute(TelemetryCollector.this::ingestNewCallLogRows);
                    }
                };
                appCtx.getContentResolver().registerContentObserver(CallLog.Calls.CONTENT_URI, true, callLogObserver);
                Log.i(TAG, "Registered CallLog ContentObserver (watermark=" + lastCallLogDateMs + ")");
            }
        } catch (Throwable t) {
            Log.w(TAG, "CallLog observer warning: " + t.getMessage());
        }

        // Take an initial snapshot immediately on startup
        ioExec.execute(() -> {
            sampleCellInfoNow();
            refreshTailscaleAndWifiSnapshot(true);
            sampleHealthThermalNow(false, 0, 0, 0);
        });
    }

    public synchronized void stop() {
        if (!started) return;
        started = false;
        try {
            if (telephonyMgr != null && telephonyCallback != null) {
                telephonyMgr.unregisterTelephonyCallback(telephonyCallback);
            }
        } catch (Throwable ignored) {}
        try {
            if (connMgr != null && networkCallback != null) {
                connMgr.unregisterNetworkCallback(networkCallback);
            }
        } catch (Throwable ignored) {}
        try {
            if (btAclReceiver != null) appCtx.unregisterReceiver(btAclReceiver);
        } catch (Throwable ignored) {}
        try {
            if (powerMgr != null && thermalListener != null) {
                powerMgr.removeThermalStatusListener(thermalListener);
            }
        } catch (Throwable ignored) {}
        try {
            if (callLogObserver != null) {
                appCtx.getContentResolver().unregisterContentObserver(callLogObserver);
            }
        } catch (Throwable ignored) {}
    }

    /**
     * Called from DeskBeaconService's existing 5s tick — zero new timers or wakelocks.
     */
    public void onServiceTick(boolean wirelessDocked, boolean screenOn, int batteryLevel, int batteryVoltageMv, int batteryTempTenths) {
        if (!started) return;
        long now = System.currentTimeMillis();
        long healthInterval = wirelessDocked ? DOCKED_HEALTH_MS : (screenOn ? ACTIVE_HEALTH_MS : Long.MAX_VALUE);
        if (now - lastHealthSweepMs >= healthInterval) {
            lastHealthSweepMs = now;
            ioExec.execute(() -> sampleHealthThermalNow(wirelessDocked, batteryLevel, batteryVoltageMv, batteryTempTenths));
        }
        if (wirelessDocked && now - lastLanSweepMs >= LAN_SWEEP_MS) {
            lastLanSweepMs = now;
            ioExec.execute(() -> refreshTailscaleAndWifiSnapshot(true));
        }
        if ((wirelessDocked || screenOn) && now - lastSyncMs >= SYNC_INTERVAL_MS) {
            lastSyncMs = now;
            syncToZimaAsync(false);
        }
        if (now - lastPruneMs >= 12L * 60L * 60L * 1000L) {
            lastPruneMs = now;
            ioExec.execute(db::pruneOld);
        }
    }

    /** Called by DeskBeaconService when a proximal workstation BLE packet is verified. */
    public void recordDeskBeaconPeer(String peerName, double rssiEma) {
        if (!started || peerName == null) return;
        String key = "beacon:" + peerName;
        long now = System.currentTimeMillis();
        Long prev = btLastEventMs.get(key);
        if (prev != null && (now - prev) < BT_DEBOUNCE_MS) return;
        btLastEventMs.put(key, now);
        ioExec.execute(() -> db.insertBtPresence(sha256Short(key), peerName, "BLE_BEACON", "PROXIMAL", rssiEma));
    }

    /** Called by SovereignNotificationListener or ShareIngestActivity for VoIP calls & Call Notes. */
    public void recordExternalCallOrNote(String channel, String direction, String displayName,
                                         String transcriptStatus, String notes) {
        ioExec.execute(() -> {
            String uuid = UUID.randomUUID().toString();
            db.insertCallEvent(uuid, direction, channel, "", "", displayName,
                    0, lastRfRat, lastRfRsrp != Integer.MIN_VALUE ? lastRfRsrp : 0,
                    "EXTERNAL", transcriptStatus, notes);
            syncToZimaAsync(true);
        });
    }

    @SuppressLint("MissingPermission")
    private void recordBtDeviceEvent(BluetoothDevice dev, String event, double rssi) {
        try {
            String addr = dev.getAddress() != null ? dev.getAddress() : "";
            String name = hasPerm(Manifest.permission.BLUETOOTH_CONNECT) ? dev.getName() : "";
            if (name == null || name.isEmpty()) name = "BT-" + (addr.length() >= 5 ? addr.substring(addr.length() - 5) : "unknown");
            String key = addr + ":" + event;
            long now = System.currentTimeMillis();
            Long prev = btLastEventMs.get(key);
            if (prev != null && (now - prev) < BT_DEBOUNCE_MS) return; // 90s flap debounce (e.g. Tesla key)
            btLastEventMs.put(key, now);
            int typeInt = hasPerm(Manifest.permission.BLUETOOTH_CONNECT) ? dev.getType() : 0;
            String transport = typeInt == 2 ? "LE" : (typeInt == 3 ? "DUAL" : "BR_EDR");
            db.insertBtPresence(sha256Short(addr), name, transport, event, Double.isNaN(rssi) ? 0.0 : rssi);
        } catch (Throwable t) {
            Log.w(TAG, "recordBtDeviceEvent error: " + t.getMessage());
        }
    }

    private class MyTelephonyCallback extends TelephonyCallback
            implements TelephonyCallback.SignalStrengthsListener,
            TelephonyCallback.ServiceStateListener,
            TelephonyCallback.CallStateListener {

        @Override
        public void onSignalStrengthsChanged(SignalStrength ss) {
            long now = System.currentTimeMillis();
            if (now - lastRfWriteMs >= RF_MIN_WRITE_MS) {
                sampleCellInfoNow();
            }
        }

        @Override
        public void onServiceStateChanged(ServiceState serviceState) {
            sampleCellInfoNow();
        }

        @Override
        public void onCallStateChanged(int state) {
            int prev = lastCallState;
            lastCallState = state;
            if (state == TelephonyManager.CALL_STATE_OFFHOOK && prev != TelephonyManager.CALL_STATE_OFFHOOK) {
                activeCallUuid = UUID.randomUUID().toString();
                postOffhookNotification();
            } else if (state == TelephonyManager.CALL_STATE_IDLE && prev != TelephonyManager.CALL_STATE_IDLE) {
                clearOffhookNotification();
                mainHandler.postDelayed(() -> ioExec.execute(TelemetryCollector.this::ingestNewCallLogRows), 1500L);
            }
        }
    }

    @SuppressLint("MissingPermission")
    public void sampleCellInfoNow() {
        if (telephonyMgr == null) return;
        try {
            if (!hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)) return;
            List<CellInfo> list = telephonyMgr.getAllCellInfo();
            if (list == null || list.isEmpty()) return;
            boolean iwlan = false;
            ServiceState ss = telephonyMgr.getServiceState();
            if (ss != null) {
                iwlan = ss.toString().contains("IWLAN");
            }
            for (CellInfo ci : list) {
                if (!ci.isRegistered()) continue;
                if (ci instanceof CellInfoNr) {
                    CellInfoNr nr = (CellInfoNr) ci;
                    CellIdentityNr id = (CellIdentityNr) nr.getCellIdentity();
                    CellSignalStrengthNr sig = (CellSignalStrengthNr) nr.getCellSignalStrength();
                    int[] bands = id.getBands();
                    String bandStr = (bands != null && bands.length > 0) ? ("n" + bands[0]) : "NR";
                    int rsrp = sig.getSsRsrp();
                    writeRfChecked("NR", bandStr, id.getNrarfcn(), id.getPci(), id.getNci(),
                            rsrp, sig.getSsRsrq(), sig.getSsSinr(), sig.getCsiCqiTableIndex(),
                            sig.getTimingAdvanceMicros(), iwlan, true, "CONNECTED");
                    return;
                } else if (ci instanceof CellInfoLte) {
                    CellInfoLte lte = (CellInfoLte) ci;
                    CellIdentityLte id = lte.getCellIdentity();
                    CellSignalStrengthLte sig = lte.getCellSignalStrength();
                    int[] bands = id.getBands();
                    String bandStr = (bands != null && bands.length > 0) ? ("B" + bands[0]) : "LTE";
                    int rsrp = sig.getRsrp();
                    writeRfChecked("LTE", bandStr, id.getEarfcn(), id.getPci(), id.getCi(),
                            rsrp, sig.getRsrq(), sig.getRssnr(), sig.getCqi(),
                            sig.getTimingAdvance(), iwlan, false, "CONNECTED");
                    return;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "sampleCellInfoNow warning: " + t.getMessage());
        }
    }

    private void writeRfChecked(String rat, String band, int earfcn, int pci, long ci,
                                int rsrp, int rsrq, int rssnr, int cqi, int ta,
                                boolean iwlan, boolean vonr, String dataState) {
        long now = System.currentTimeMillis();
        boolean ratChanged = !rat.equals(lastRfRat);
        if (!ratChanged && (now - lastRfWriteMs) < RF_MIN_WRITE_MS) return;
        lastRfWriteMs = now;
        lastRfRat = rat;
        if (rsrp < 0 && rsrp > -150) {
            lastRfRsrp = rsrp;
            if (rsrp <= -118) {
                if (lowRsrpSinceMs == 0L) lowRsrpSinceMs = now;
                else if (now - lowRsrpSinceMs >= 60_000L) {
                    db.insertAnomaly("WARN", "rf", "", "Marginal T-Mobile RF (" + band + " " + rsrp + " dBm)",
                            "{\"rat\":\"" + rat + "\",\"band\":\"" + band + "\",\"rsrp\":" + rsrp + ",\"rsrq\":" + rsrq + "}");
                    lowRsrpSinceMs = now; // rate-limit to 1/min
                }
            } else {
                lowRsrpSinceMs = 0L;
            }
        }
        db.insertRfSample(rat, band, earfcn, pci, ci, rsrp, rsrq, rssnr, cqi, ta, iwlan, vonr, dataState);
    }

    private void handleNetworkCaps(NetworkCapabilities caps) {
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
            lastTailscaleUp = true;
            return;
        }
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            TransportInfo ti = caps.getTransportInfo();
            if (ti instanceof WifiInfo) {
                WifiInfo wi = (WifiInfo) ti;
                String ssid = wi.getSSID() != null ? wi.getSSID().replace("\"", "") : "";
                String bssid = wi.getBSSID() != null ? wi.getBSSID() : "";
                db.insertNetWifiLan(ssid, bssid, wi.getFrequency(), wi.getRssi(),
                        wi.getTxLinkSpeedMbps(), wi.getRxLinkSpeedMbps(), lastTailscaleUp, "[]");
            }
        }
    }

    private void refreshTailscaleAndWifiSnapshot(boolean includeLanNeigh) {
        if (connMgr == null) return;
        try {
            boolean vpnUp = false;
            WifiInfo activeWi = null;
            for (Network n : connMgr.getAllNetworks()) {
                NetworkCapabilities nc = connMgr.getNetworkCapabilities(n);
                if (nc == null) continue;
                if (nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) vpnUp = true;
                if (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && nc.getTransportInfo() instanceof WifiInfo) {
                    activeWi = (WifiInfo) nc.getTransportInfo();
                }
            }
            lastTailscaleUp = vpnUp;
            String lanJson = "[]";
            if (includeLanNeigh && shizukuRef != null && shizukuRef.isServiceBound()) {
                JSONObject r = shizukuRef.runAllowlistedInspect("lan_quick");
                if (r.optBoolean("ok")) {
                    JSONArray peers = new JSONArray();
                    for (String line : r.optString("stdout", "").split("\n")) {
                        String t = line.trim();
                        if (!t.isEmpty()) peers.put(t);
                    }
                    lanJson = peers.toString();
                }
            }
            if (activeWi != null) {
                String ssid = activeWi.getSSID() != null ? activeWi.getSSID().replace("\"", "") : "";
                String bssid = activeWi.getBSSID() != null ? activeWi.getBSSID() : "";
                db.insertNetWifiLan(ssid, bssid, activeWi.getFrequency(), activeWi.getRssi(),
                        activeWi.getTxLinkSpeedMbps(), activeWi.getRxLinkSpeedMbps(), vpnUp, lanJson);
            }
        } catch (Throwable t) {
            Log.w(TAG, "refreshTailscaleAndWifiSnapshot warning: " + t.getMessage());
        }
    }

    private void sampleHealthThermalNow(boolean plugged, int battPct, int voltageMv, int battTempTenths) {
        try {
            double battF = battTempTenths > 0 ? cToF(battTempTenths / 10.0) : 0.0;
            double skinF = 0.0, socF = 0.0, rfpaF = 0.0;
            int memAvailMb = readMemAvailableMb();
            double load1 = readLoadAvg1();

            // Pull exact Tensor G5 thermal zones when Shizuku UID 2000 is bound
            if (shizukuRef != null && shizukuRef.isServiceBound()) {
                JSONObject r = shizukuRef.runAllowlistedInspect("thermal_quick");
                if (r.optBoolean("ok")) {
                    String out = r.optString("stdout", "");
                    skinF = extractTempF(out, "VIRTUAL-SKIN", skinF);
                    socF = extractTempF(out, "soc_therm", socF);
                    rfpaF = extractTempF(out, "rfpa_therm", rfpaF);
                    double bHal = extractTempF(out, "battery", 0.0);
                    if (bHal > 0.0) battF = bHal;
                }
            }
            if (battPct <= 0) {
                BatteryManager bm = (BatteryManager) appCtx.getSystemService(Context.BATTERY_SERVICE);
                if (bm != null) battPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            }

            db.insertHealthThermal(round2(skinF), round2(socF), round2(rfpaF), round2(battF),
                    battPct, voltageMv, plugged, memAvailMb, round2(load1));

            // Thermal watchdog thresholds (Fahrenheit)
            if (skinF >= 107.6 || battF >= 104.0) {
                db.insertAnomaly("WARN", "thermal", "",
                        String.format(Locale.US, "Thermal alert: skin=%.1f°F batt=%.1f°F", skinF, battF),
                        String.format(Locale.US, "{\"skin_f\":%.2f,\"soc_f\":%.2f,\"batt_f\":%.2f}", skinF, socF, battF));
                syncToZimaAsync(true);
            }
        } catch (Throwable t) {
            Log.w(TAG, "sampleHealthThermalNow warning: " + t.getMessage());
        }
    }

    /** In-process CallLog reader (masked to ***-XXXX) for MCP & SovereignCallTracker. */
    @SuppressLint("MissingPermission")
    public JSONArray readRecentAndroidCallLog(int limit) {
        JSONArray arr = new JSONArray();
        if (!hasPerm(Manifest.permission.READ_CALL_LOG)) return arr;
        int lim = Math.max(1, Math.min(limit, 50));
        String[] proj = new String[]{
                CallLog.Calls.NUMBER,
                CallLog.Calls.CACHED_NAME,
                CallLog.Calls.TYPE,
                CallLog.Calls.DURATION,
                CallLog.Calls.DATE
        };
        try (Cursor c = appCtx.getContentResolver().query(
                CallLog.Calls.CONTENT_URI, proj, null, null, CallLog.Calls.DATE + " DESC")) {
            int count = 0;
            while (c != null && c.moveToNext() && count < lim) {
                String num = c.getString(0);
                String name = c.getString(1);
                int type = c.getInt(2);
                int dur = c.getInt(3);
                long date = c.getLong(4);
                JSONObject o = new JSONObject();
                o.put("number_masked", maskPhone(num));
                o.put("display_name", name != null ? name : "");
                o.put("direction", callTypeLabel(type));
                o.put("duration_s", dur);
                o.put("ts_ms", date);
                arr.put(o);
                count++;
            }
        } catch (Throwable t) {
            Log.w(TAG, "readRecentAndroidCallLog warning: " + t.getMessage());
        }
        return arr;
    }

    @SuppressLint("MissingPermission")
    private long queryLatestCallDateMs() {
        try (Cursor c = appCtx.getContentResolver().query(
                CallLog.Calls.CONTENT_URI,
                new String[]{CallLog.Calls.DATE},
                null, null, CallLog.Calls.DATE + " DESC")) {
            if (c != null && c.moveToFirst()) return c.getLong(0);
        } catch (Throwable ignored) {}
        return System.currentTimeMillis();
    }

    @SuppressLint("MissingPermission")
    private void ingestNewCallLogRows() {
        if (!hasPerm(Manifest.permission.READ_CALL_LOG)) return;
        String[] proj = new String[]{
                CallLog.Calls.NUMBER,
                CallLog.Calls.CACHED_NAME,
                CallLog.Calls.TYPE,
                CallLog.Calls.DURATION,
                CallLog.Calls.DATE
        };
        boolean insertedAny = false;
        try (Cursor c = appCtx.getContentResolver().query(
                CallLog.Calls.CONTENT_URI, proj,
                CallLog.Calls.DATE + " > ?",
                new String[]{String.valueOf(lastCallLogDateMs)},
                CallLog.Calls.DATE + " ASC")) {
            while (c != null && c.moveToNext()) {
                String num = c.getString(0);
                String name = c.getString(1);
                int type = c.getInt(2);
                int dur = c.getInt(3);
                long date = c.getLong(4);
                if (date > lastCallLogDateMs) lastCallLogDateMs = date;
                String uuid = !activeCallUuid.isEmpty() ? activeCallUuid : UUID.randomUUID().toString();
                activeCallUuid = "";
                db.insertCallEvent(
                        uuid,
                        callTypeLabel(type),
                        "CARRIER_IMS",
                        maskPhone(num),
                        sha256Short(num != null ? num : ""),
                        name != null ? name : "",
                        dur,
                        lastRfRat,
                        lastRfRsrp != Integer.MIN_VALUE ? lastRfRsrp : 0,
                        "NONE",
                        "PENDING",
                        "Captured via SovereignCallTracker"
                );
                insertedAny = true;
            }
        } catch (Throwable t) {
            Log.w(TAG, "ingestNewCallLogRows error: " + t.getMessage());
        }
        if (insertedAny) {
            syncToZimaAsync(true);
        }
    }

    public void syncToZimaAsync(boolean urgent) {
        ioExec.execute(() -> syncToZimaSync(urgent));
    }

    public JSONObject syncToZimaSync(boolean urgent) {
        JSONObject res = new JSONObject();
        try {
            String token = MeshStateStore.INSTANCE.getToken(appCtx);
            if (token == null || token.trim().isEmpty()) {
                res.put("ok", false);
                res.put("error", "mesh_token_not_configured");
                return res;
            }
            JSONObject batchWrap = db.fetchUnsyncedBatch(150);
            int total = batchWrap.optInt("total_rows", 0);
            if (total == 0) {
                res.put("ok", true);
                res.put("synced_rows", 0);
                res.put("detail", "nothing_to_sync");
                return res;
            }
            String selfPeer = MeshStateStore.getSelfPeerName(appCtx);
            String serverMeshUrl = MeshStateStore.getServerMeshUrl(appCtx);
            if (serverMeshUrl == null || serverMeshUrl.isEmpty()) {
                res.put("ok", false);
                res.put("error", "server_mesh_url_not_configured");
                return res;
            }
            JSONObject payload = new JSONObject();
            payload.put("peer", selfPeer);
            payload.put("sent_ms", System.currentTimeMillis());
            payload.put("urgent", urgent);
            payload.put("tables", batchWrap.optJSONObject("tables"));

            byte[] rawBytes = payload.toString().getBytes(StandardCharsets.UTF_8);
            ByteArrayOutputStream gzOut = new ByteArrayOutputStream();
            try (GZIPOutputStream gz = new GZIPOutputStream(gzOut)) {
                gz.write(rawBytes);
            }
            byte[] gzBytes = gzOut.toByteArray();

            HttpURLConnection conn = (HttpURLConnection) new URL(serverMeshUrl + "/v1/mobile/telemetry-ingest").openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(15000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Authorization", "Bearer " + token.trim());
            conn.setRequestProperty("X-Mesh-Token", token.trim());
            conn.setRequestProperty("X-Mesh-From", selfPeer);
            conn.setRequestProperty("X-Mesh-Client", "homelab-telemetry");
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("Content-Encoding", "gzip");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(gzBytes);
            }
            int code = conn.getResponseCode();
            InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            String respText = readSmall(is);
            conn.disconnect();

            if (code >= 200 && code < 300) {
                db.markSynced(batchWrap.optJSONObject("max_ids"));
                totalSyncedRows += total;
                lastSyncOkMs = System.currentTimeMillis();
                lastSyncError = "";
                res.put("ok", true);
                res.put("synced_rows", total);
                res.put("gzip_bytes", gzBytes.length);
                res.put("zima_response", respText);
            } else {
                lastSyncError = "http_" + code + ":" + respText;
                res.put("ok", false);
                res.put("status", code);
                res.put("error", lastSyncError);
            }
        } catch (Throwable t) {
            lastSyncError = t.getClass().getSimpleName() + ": " + t.getMessage();
            try { res.put("ok", false); res.put("error", lastSyncError); } catch (Exception ignored) {}
        }
        return res;
    }

    public JSONObject getSyncStatusJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("started", started);
            o.put("total_synced_rows", totalSyncedRows);
            o.put("last_sync_ok_ms", lastSyncOkMs);
            o.put("last_sync_error", lastSyncError);
            o.put("last_rf_rat", lastRfRat);
            o.put("last_rf_rsrp", lastRfRsrp != Integer.MIN_VALUE ? lastRfRsrp : JSONObject.NULL);
            o.put("tailscale_up", lastTailscaleUp);
        } catch (Exception ignored) {}
        return o;
    }

    private void ensureCallChannel() {
        try {
            NotificationManager nm = (NotificationManager) appCtx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationChannel ch = new NotificationChannel(
                    CALL_CHANNEL_ID, "Sovereign Call Tracker", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Active call telemetry and Share-to-Cortex tracking");
            nm.createNotificationChannel(ch);
        } catch (Exception ignored) {}
    }

    private void postOffhookNotification() {
        try {
            NotificationManager nm = (NotificationManager) appCtx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Notification n = new Notification.Builder(appCtx, CALL_CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_sys_phone_call)
                    .setContentTitle("Sovereign Call Tracker Active")
                    .setContentText("Tracking call RF/duration · Share Pixel Call Note after hangup to archive in Cortex")
                    .setOngoing(true)
                    .build();
            nm.notify(CALL_NOTIF_ID, n);
        } catch (Exception ignored) {}
    }

    private void clearOffhookNotification() {
        try {
            NotificationManager nm = (NotificationManager) appCtx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(CALL_NOTIF_ID);
        } catch (Exception ignored) {}
    }

    private boolean hasPerm(String perm) {
        return appCtx.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    private static double cToF(double c) {
        return c * 9.0 / 5.0 + 32.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static double extractTempF(String dump, String sensorName, double fallback) {
        Pattern p = Pattern.compile("mValue=([-0-9.]+),\\s*mType=[-0-9]+,\\s*mName=" + Pattern.quote(sensorName) + ",");
        Matcher m = p.matcher(dump);
        if (m.find()) {
            try {
                double c = Double.parseDouble(m.group(1));
                if (c > -50.0 && c < 150.0) return cToF(c);
            } catch (Exception ignored) {}
        }
        return fallback;
    }

    private static int readMemAvailableMb() {
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/meminfo"))) {
            String ln;
            while ((ln = br.readLine()) != null) {
                if (ln.startsWith("MemAvailable:")) {
                    String[] parts = ln.trim().split("\\s+");
                    if (parts.length >= 2) return (int) (Long.parseLong(parts[1]) / 1024L);
                }
            }
        } catch (Exception ignored) {}
        return 0;
    }

    private static double readLoadAvg1() {
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/loadavg"))) {
            String ln = br.readLine();
            if (ln != null) {
                String[] parts = ln.trim().split("\\s+");
                if (parts.length >= 1) return Double.parseDouble(parts[0]);
            }
        } catch (Exception ignored) {}
        return 0.0;
    }

    public static String maskPhone(String raw) {
        if (raw == null) return "";
        String d = raw.replaceAll("[^0-9]", "");
        if (d.length() < 4) return "***";
        return "***-" + d.substring(d.length() - 4);
    }

    public static String sha256Short(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] h = md.digest((s != null ? s : "").getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) sb.append(String.format(Locale.US, "%02x", h[i]));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String callTypeLabel(int type) {
        switch (type) {
            case CallLog.Calls.INCOMING_TYPE: return "INCOMING";
            case CallLog.Calls.OUTGOING_TYPE: return "OUTGOING";
            case CallLog.Calls.MISSED_TYPE: return "MISSED";
            case CallLog.Calls.REJECTED_TYPE: return "REJECTED";
            case CallLog.Calls.BLOCKED_TYPE: return "BLOCKED";
            case CallLog.Calls.VOICEMAIL_TYPE: return "VOICEMAIL";
            default: return "OTHER_" + type;
        }
    }

    private static String readSmall(InputStream is) {
        if (is == null) return "";
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = is.read(buf)) >= 0 && baos.size() < 4096) {
                baos.write(buf, 0, n);
            }
            return baos.toString(StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            return "";
        }
    }
}
