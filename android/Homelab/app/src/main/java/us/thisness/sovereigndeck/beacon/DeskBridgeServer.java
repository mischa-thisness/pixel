package us.thisness.sovereigndeck.beacon;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.PixelFormat;
import android.location.Location;
import android.location.LocationManager;
import android.media.AudioManager;
import android.speech.tts.TextToSpeech;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.TransportInfo;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import us.thisness.sovereigndeck.MainActivity;
import us.thisness.sovereigndeck.R;
import us.thisness.sovereigndeck.bus.SmsMmsSyncEngine;
import us.thisness.sovereigndeck.bus.SovereignNotificationListener;
import us.thisness.sovereigndeck.data.HomeAssistantClient;
import us.thisness.sovereigndeck.data.HomelabApiClient;
import us.thisness.sovereigndeck.data.MeshStateStore;
import us.thisness.sovereigndeck.data.SonosUpnpClient;
import us.thisness.sovereigndeck.shizuku.ShizukuManager;
import us.thisness.sovereigndeck.telemetry.TelemetryCollector;
import us.thisness.sovereigndeck.telemetry.TelemetryRingDb;

/**
 * Sovereign Tailscale-only HTTP bridge embedded inside SovereignDeck's DeskBeaconService (port 1822).
 *
 * Unifies DeskBeacon (:1822) and supersedes Termux's pixel-status-agent (:1821) with a zero-dependency,
 * constant-time Bearer-authenticated pure-Java daemon bound strictly to the Tailscale CGNAT IPv4
 * address (100.64.0.0/10) by default.
 *
 * Supported endpoints:
 *   GET  /ping | /health | /healthz
 *   GET  /status          (rich battery, wifi, model, wakefulness, BLE presence & ADB telemetry)
 *   POST /notify          {"title": "...", "body": "...", "tag": "mesh-monitor", "priority": "default|high"}
 *   GET  /clipboard/get   (alias: /clipboard)
 *   POST /clipboard/set   (alias: /clipboard) {"text": "..."}
 *   GET  /bt/devices
 *   POST /airpods/connect | /bt/connect       {"mac": "...", "name": "..."}
 *   POST /airpods/disconnect | /bt/disconnect {"mac": "...", "name": "..."}
 *   POST /sleep/toggle
 *   POST /sleep/set       {"active": true|false}
 *   POST /system/media    {"action": "play_pause|next|prev|play|pause"}
 *   POST /system/brightness {"value": 0..255}
 *   POST /system/dnd      {"mode": "off|priority|alarms|none"}
 *   GET  /adb/status
 *   POST /adb/enable      {"restart": false}
 */
public final class DeskBridgeServer {
    private static final String TAG = "DeskBridge";
    public static final String VERSION = "3.8.0";
    private static final java.util.Set<String> POLICY_SENSITIVE_PACKAGES = new java.util.HashSet<>(java.util.Arrays.asList(
            "com.onepassword.android",
            "com.robinhood.android",
            "com.robinhood.money",
            "com.google.android.apps.authenticator2",
            "com.google.android.apps.walletnfcrel",
            "com.chase.sig.android",
            "com.schwab.mobile",
            "com.coinbase.android"
    ));
    private static final String APP_NAME = "Homelab";
    private static final String SERVICE_NAME = "homelab-bridge";
    private String getPeerName() {
        return MeshStateStore.getSelfPeerName(ctx);
    }
    private static final String NOTIFY_CHANNEL_DEFAULT = "sovereign_mesh_alerts";
    private static final String NOTIFY_CHANNEL_HIGH = "sovereign_mesh_alerts_high";
    private static final String ADB_WIFI_ENABLED_KEY = "adb_wifi_enabled";
    private static final String ADB_TLS_SERVICE_TYPE = "_adb-tls-connect._tcp.";
    private static final int MAX_BODY_BYTES = 65_536;
    private static final int SOCKET_TIMEOUT_MS = 5_000;

    public interface ServiceCallbacks {
        JSONObject buildBridgeStatus();
        void setSleepModeFromBridge(boolean active, String reason);
        void toggleSleepModeFromBridge(String reason);
        void setSleepConfigFromBridge(Boolean syncBedtime, Boolean syncLights);
        boolean isSleepModeActive();
        boolean isSyncAndroidBedtimeEnabled();
        boolean isSleepSyncLightsEnabled();
        boolean hasWriteSecureSettings();
        String getConfiguredAirpodsMac();
        String getConfiguredAirpodsName();
        long getServiceStartElapsedMs();
        AgyRuntimeManager getAgyRuntimeManager();
        ShizukuManager getShizukuManager();
    }

    private final Context ctx;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ServiceCallbacks callbacks;
    private final BluetoothAdapter btAdapter;

    private volatile byte[] authTokenBytes = null;
    private volatile int port = 1822;
    private volatile boolean bindLanFallback = false;
    private volatile String boundIp = "";
    private volatile String lastError = "";
    private volatile boolean running = false;
    private volatile int cachedAdbTlsPort = -1;

    private ServerSocket serverSocket;
    private ServerSocket loopbackSocket;
    private Thread acceptThread;
    private Thread loopbackAcceptThread;
    private ExecutorService workerPool;
    private final ExecutorService lifecycleExec = Executors.newSingleThreadExecutor();
    private volatile TextToSpeech ttsEngine;
    private volatile boolean ttsReady = false;

    private volatile BluetoothProfile a2dpProxy;
    private volatile BluetoothProfile headsetProxy;
    private final BluetoothProfile.ServiceListener profileListener = new BluetoothProfile.ServiceListener() {
        @Override
        public void onServiceConnected(int profile, BluetoothProfile proxy) {
            if (profile == BluetoothProfile.A2DP) a2dpProxy = proxy;
            else if (profile == BluetoothProfile.HEADSET) headsetProxy = proxy;
        }

        @Override
        public void onServiceDisconnected(int profile) {
            if (profile == BluetoothProfile.A2DP) a2dpProxy = null;
            else if (profile == BluetoothProfile.HEADSET) headsetProxy = null;
        }
    };

    private ClipboardManager clipboardManager;
    private final AtomicReference<String> cachedClipboard = new AtomicReference<>("");
    private volatile long cachedClipboardMs = 0L;
    private final ClipboardManager.OnPrimaryClipChangedListener clipListener = () -> {
        try {
            String txt = readClipDirect();
            if (txt != null && !txt.isEmpty()) {
                cachedClipboard.set(txt);
                cachedClipboardMs = System.currentTimeMillis();
            }
        } catch (Exception ignored) {}
    };

    public DeskBridgeServer(Context ctx, BluetoothAdapter btAdapter, ServiceCallbacks callbacks) {
        this.ctx = ctx.getApplicationContext();
        this.btAdapter = btAdapter;
        this.callbacks = callbacks;
        initSystemHooks();
    }

    private void initSystemHooks() {
        mainHandler.post(() -> {
            try {
                clipboardManager = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                if (clipboardManager != null) {
                    clipboardManager.addPrimaryClipChangedListener(clipListener);
                }
            } catch (Exception e) {
                Log.w(TAG, "ClipboardManager init warning: " + e.getMessage());
            }
            if (btAdapter != null) {
                try {
                    btAdapter.getProfileProxy(ctx, profileListener, BluetoothProfile.A2DP);
                    btAdapter.getProfileProxy(ctx, profileListener, BluetoothProfile.HEADSET);
                } catch (Exception e) {
                    Log.w(TAG, "Bluetooth profile proxy init warning: " + e.getMessage());
                }
            }
            ensureNotifyChannels();
            try {
                ttsEngine = new TextToSpeech(ctx, status -> {
                    ttsReady = (status == TextToSpeech.SUCCESS);
                    if (ttsReady && ttsEngine != null) {
                        try { ttsEngine.setLanguage(Locale.US); } catch (Exception ignored) {}
                    }
                });
            } catch (Exception e) {
                Log.w(TAG, "TextToSpeech init warning: " + e.getMessage());
            }
        });
    }

    private void ensureNotifyChannels() {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationChannel defCh = new NotificationChannel(
                    NOTIFY_CHANNEL_DEFAULT,
                    "Sovereign Mesh Alerts",
                    NotificationManager.IMPORTANCE_DEFAULT);
            defCh.setDescription("Notifications pushed from Antigravity & Peer Mesh over Tailscale (:1822/notify)");
            nm.createNotificationChannel(defCh);

            NotificationChannel highCh = new NotificationChannel(
                    NOTIFY_CHANNEL_HIGH,
                    "Sovereign Mesh Urgent Alerts",
                    NotificationManager.IMPORTANCE_HIGH);
            highCh.setDescription("High-priority alerts pushed from Antigravity & Peer Mesh");
            nm.createNotificationChannel(highCh);
        } catch (Exception e) {
            Log.w(TAG, "Notify channel init warning: " + e.getMessage());
        }
    }

    public void configure(String token, int port, boolean bindLanFallback) {
        this.authTokenBytes = (token != null && !token.trim().isEmpty())
                ? token.trim().getBytes(StandardCharsets.UTF_8)
                : null;
        this.port = (port >= 1024 && port <= 65535) ? port : 1822;
        this.bindLanFallback = bindLanFallback;
    }

    public boolean isRunning() {
        return running && serverSocket != null && !serverSocket.isClosed();
    }

    public boolean isTokenLoaded() {
        return authTokenBytes != null && authTokenBytes.length >= 16;
    }

    public String getBoundIp() {
        return boundIp;
    }

    public int getPort() {
        return port;
    }

    public String getLastError() {
        return lastError;
    }

    public boolean hasOverlayPermission() {
        try {
            return Settings.canDrawOverlays(ctx);
        } catch (Exception e) {
            return false;
        }
    }

    public boolean hasNotificationPermission() {
        try {
            if (ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            return nm != null && nm.areNotificationsEnabled();
        } catch (Exception e) {
            return false;
        }
    }

    public void ensureRunningAsync(boolean enabled) {
        if (!lifecycleExec.isShutdown()) {
            lifecycleExec.execute(() -> ensureRunning(enabled));
        }
    }

    /**
     * Ensures the HTTP listener is bound to the current Tailscale IPv4 address (100.64.0.0/10).
     * Fail-closed: never starts without a provisioned bearer token (>= 16 chars).
     * Safe to invoke periodically (every 5s) to pick up late Tailscale interface bring-up.
     */
    public synchronized void ensureRunning(boolean enabled) {
        if (!enabled) {
            stop();
            lastError = "disabled";
            return;
        }
        if (!isTokenLoaded()) {
            stop();
            lastError = "missing_bridge_token";
            return;
        }

        InetAddress targetAddr = findBindAddress();
        if (targetAddr == null) {
            stop();
            lastError = "waiting_for_tailscale_ip";
            return;
        }
        String targetIp = targetAddr.getHostAddress();
        if (isRunning() && targetIp != null && targetIp.equals(boundIp)
                && serverSocket.getLocalPort() == port) {
            lastError = "";
            return;
        }

        stop();
        try {
            ServerSocket ss = new ServerSocket(port, 16, targetAddr);
            ss.setReuseAddress(true);
            serverSocket = ss;
            boundIp = targetIp != null ? targetIp : "";
            running = true;
            lastError = "";
            workerPool = Executors.newFixedThreadPool(6);
            acceptThread = new Thread(() -> acceptLoop(ss), "DeskBridgeAccept");
            acceptThread.setDaemon(true);
            acceptThread.start();
            // Also bind loopback 127.0.0.1:<port> so embedded libagy.so can always reach local hardware APIs
            try {
                ServerSocket lb = new ServerSocket(port, 16, InetAddress.getByName("127.0.0.1"));
                lb.setReuseAddress(true);
                loopbackSocket = lb;
                loopbackAcceptThread = new Thread(() -> acceptLoop(lb), "DeskBridgeLoopback");
                loopbackAcceptThread.setDaemon(true);
                loopbackAcceptThread.start();
            } catch (Exception lbEx) {
                Log.w(TAG, "Loopback bind warning: " + lbEx.getMessage());
            }
            Log.i(TAG, "SovereignDeck DeskBridge HTTP listening on http://" + boundIp + ":" + port + " (+ 127.0.0.1:" + port + ")");
            // Warm ADB TLS port cache asynchronously so even the first /status includes adb_tls_port
            if (isAdbWifiEnabled() && getQuickAdbTlsPort() <= 0 && workerPool != null && !workerPool.isShutdown()) {
                workerPool.execute(() -> discoverAdbTlsPort(1500));
            }
        } catch (Exception e) {
            running = false;
            boundIp = "";
            lastError = "bind_failed:" + e.getMessage();
            Log.w(TAG, "Bind failed on " + targetIp + ":" + port + ": " + e.getMessage());
        }
    }

    public synchronized void stop() {
        running = false;
        boundIp = "";
        if (serverSocket != null) {
            try { serverSocket.close(); } catch (Exception ignored) {}
            serverSocket = null;
        }
        if (loopbackSocket != null) {
            try { loopbackSocket.close(); } catch (Exception ignored) {}
            loopbackSocket = null;
        }
        if (workerPool != null) {
            workerPool.shutdownNow();
            workerPool = null;
        }
        acceptThread = null;
        loopbackAcceptThread = null;
    }

    public void destroy() {
        lifecycleExec.shutdownNow();
        stop();
        mainHandler.post(() -> {
            if (ttsEngine != null) {
                try { ttsEngine.shutdown(); } catch (Exception ignored) {}
                ttsEngine = null;
                ttsReady = false;
            }
            if (clipboardManager != null) {
                try { clipboardManager.removePrimaryClipChangedListener(clipListener); } catch (Exception ignored) {}
            }
            if (btAdapter != null) {
                try {
                    if (a2dpProxy != null) btAdapter.closeProfileProxy(BluetoothProfile.A2DP, a2dpProxy);
                    if (headsetProxy != null) btAdapter.closeProfileProxy(BluetoothProfile.HEADSET, headsetProxy);
                } catch (Exception ignored) {}
            }
        });
    }

    private InetAddress findBindAddress() {
        InetAddress lanCandidate = null;
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            if (ifaces == null) return null;
            while (ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) continue;
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (!(addr instanceof Inet4Address)) continue;
                    byte[] b = addr.getAddress();
                    int b0 = b[0] & 0xFF;
                    int b1 = b[1] & 0xFF;
                    // RFC 6598 Tailscale CGNAT 100.64.0.0/10
                    if (b0 == 100 && (b1 & 0xC0) == 64) {
                        return addr;
                    }
                    if (bindLanFallback && lanCandidate == null && addr.isSiteLocalAddress()) {
                        lanCandidate = addr;
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Interface scan error: " + e.getMessage());
        }
        return lanCandidate;
    }

    private void acceptLoop(ServerSocket ss) {
        while (running) {
            try {
                if (ss == null || ss.isClosed()) break;
                Socket sock = ss.accept();
                ExecutorService pool = workerPool;
                if (pool != null && !pool.isShutdown()) {
                    pool.execute(() -> handleClient(sock));
                } else {
                    sock.close();
                }
            } catch (IOException e) {
                if (running) {
                    Log.w(TAG, "Accept error: " + e.getMessage());
                }
            }
        }
    }

    private void handleClient(Socket sock) {
        try {
            sock.setSoTimeout(SOCKET_TIMEOUT_MS);
            InputStream in = new BufferedInputStream(sock.getInputStream());
            OutputStream out = sock.getOutputStream();

            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                writeJson(out, 400, errorJson("bad_request"));
                return;
            }
            String method = parts[0].trim().toUpperCase(Locale.US);
            String rawTarget = parts[1].trim();
            int qIdx = rawTarget.indexOf('?');
            String path = qIdx >= 0 ? rawTarget.substring(0, qIdx) : rawTarget;

            Map<String, String> headers = new HashMap<>();
            int contentLength = 0;
            String line;
            int headerCount = 0;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                if (++headerCount > 64) {
                    writeJson(out, 431, errorJson("too_many_headers"));
                    return;
                }
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String k = line.substring(0, colon).trim().toLowerCase(Locale.US);
                    String v = line.substring(colon + 1).trim();
                    headers.put(k, v);
                    if ("content-length".equals(k)) {
                        try { contentLength = Integer.parseInt(v); } catch (NumberFormatException ignored) {}
                    }
                }
            }

            if (contentLength < 0 || contentLength > MAX_BODY_BYTES) {
                writeJson(out, 413, errorJson("payload_too_large"));
                return;
            }

            // Constant-time authentication check (Authorization: Bearer <tok> OR X-Token / X-Mesh-Token)
            if (!isAuthorized(headers)) {
                writeJson(out, 401, errorJson("unauthorized"));
                return;
            }

            String bodyStr = "";
            if (contentLength > 0) {
                byte[] buf = new byte[contentLength];
                int read = 0;
                while (read < contentLength) {
                    int n = in.read(buf, read, contentLength - read);
                    if (n < 0) break;
                    read += n;
                }
                bodyStr = new String(buf, 0, read, StandardCharsets.UTF_8);
            }

            JSONObject bodyJson = new JSONObject();
            if (!bodyStr.trim().isEmpty() && bodyStr.trim().startsWith("{")) {
                try {
                    bodyJson = new JSONObject(bodyStr);
                } catch (Exception e) {
                    writeJson(out, 400, errorJson("invalid_json"));
                    return;
                }
            }

            if (path.startsWith("/agy/")) {
                sock.setSoTimeout(435_000);
            } else if (path.startsWith("/shizuku/") || "/mcp".equals(path)) {
                sock.setSoTimeout(100_000);
            }
            dispatch(method, path, bodyJson, bodyStr, out);
        } catch (Exception e) {
            Log.w(TAG, "Client handler error: " + e.getMessage());
        } finally {
            try { sock.close(); } catch (Exception ignored) {}
        }
    }

    private boolean isAuthorized(Map<String, String> headers) {
        byte[] expected = authTokenBytes;
        if (expected == null || expected.length < 16) return false;
        String[] candidates = new String[3];
        int count = 0;
        String auth = headers.get("authorization");
        if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            String tok = auth.substring(7).trim();
            if (!tok.isEmpty()) candidates[count++] = tok;
        }
        String xTok = headers.get("x-token");
        if (xTok != null && !xTok.isEmpty()) candidates[count++] = xTok.trim();
        String xMesh = headers.get("x-mesh-token");
        if (xMesh != null && !xMesh.isEmpty()) candidates[count++] = xMesh.trim();

        for (int i = 0; i < count; i++) {
            if (MessageDigest.isEqual(expected, candidates[i].getBytes(StandardCharsets.UTF_8))) {
                return true;
            }
        }
        return false;
    }

    private void dispatch(String method, String path, JSONObject body, String rawBody, OutputStream out) throws Exception {
        if ("GET".equals(method) && ("/ping".equals(path) || "/health".equals(path) || "/healthz".equals(path))) {
            JSONObject resp = new JSONObject();
            resp.put("ok", true);
            resp.put("app", APP_NAME);
            resp.put("service", SERVICE_NAME);
            resp.put("bridge", "deskbeacon");
            resp.put("peer", getPeerName());
            resp.put("version", VERSION);
            resp.put("bind_ip", boundIp);
            resp.put("port", port);
            resp.put("overlay_granted", hasOverlayPermission());
            resp.put("bluetooth_granted", btAdapter != null);
            resp.put("notifications_granted", hasNotificationPermission());
            resp.put("sleep_mode", callbacks.isSleepModeActive());
            writeJson(out, 200, resp);
            return;
        }

        if ("GET".equals(method) && "/status".equals(path)) {
            JSONObject resp = callbacks.buildBridgeStatus();
            long nowElapsed = SystemClock.elapsedRealtime();
            double serviceUptimeSec = Math.round(Math.max(0L, nowElapsed - callbacks.getServiceStartElapsedMs()) / 100.0) / 10.0;
            double deviceUptimeSec = Math.round(nowElapsed / 100.0) / 10.0;
            String lanIp = findSiteLocalIpv4();

            resp.put("ok", true);
            resp.put("app", APP_NAME);
            resp.put("service", SERVICE_NAME);
            resp.put("bridge", "deskbeacon");
            resp.put("peer", getPeerName());
            resp.put("version", VERSION);
            resp.put("model", Build.MODEL != null ? Build.MODEL : "Android");
            resp.put("device", Build.DEVICE != null ? Build.DEVICE : "");
            resp.put("manufacturer", Build.MANUFACTURER != null ? Build.MANUFACTURER : "");
            resp.put("android_version", "Android " + Build.VERSION.RELEASE + " SDK " + Build.VERSION.SDK_INT);
            resp.put("android_release", Build.VERSION.RELEASE);
            resp.put("sdk_int", Build.VERSION.SDK_INT);
            resp.put("bind_ip", boundIp);
            resp.put("tailscale_ip", boundIp);
            resp.put("lan_ip", lanIp);
            resp.put("port", port);
            resp.put("uptime_seconds", serviceUptimeSec);
            resp.put("device_uptime_seconds", deviceUptimeSec);
            resp.put("timestamp", Instant.now().toString());
            resp.put("overlay_granted", hasOverlayPermission());
            resp.put("notifications_granted", hasNotificationPermission());
            resp.put("a2dp_proxy_ready", a2dpProxy != null);
            resp.put("hfp_proxy_ready", headsetProxy != null);
            resp.put("adb_wifi_enabled", isAdbWifiEnabled());
            resp.put("adb_tls_port", getQuickAdbTlsPort());
            resp.put("wifi", collectWifiTelemetry(lanIp));
            AgyRuntimeManager agy = callbacks.getAgyRuntimeManager();
            if (agy != null) {
                resp.put("agy", agy.getSummaryJson());
            }
            ShizukuManager shiz = callbacks.getShizukuManager();
            if (shiz != null) {
                resp.put("shizuku", shiz.getSummaryJson());
            }
            writeJson(out, 200, resp);
            return;
        }

        if ("/mcp".equals(path)) {
            handleMcpRequest(method, body, out);
            return;
        }

        if ("GET".equals(method) && "/messages/recent".equals(path)) {
            writeJson(out, 200, SmsMmsSyncEngine.get(ctx).queryLocalRecent(30));
            return;
        }

        if ("GET".equals(method) && "/messages/status".equals(path)) {
            writeJson(out, 200, SmsMmsSyncEngine.get(ctx).getStatusJson());
            return;
        }

        if ("POST".equals(method) && "/messages/send".equals(path)) {
            JSONObject r = SmsMmsSyncEngine.get(ctx).sendMessageFallback(
                    body.optString("address", ""),
                    body.optString("title", ""),
                    body.optString("body", ""));
            writeJson(out, r.optBoolean("ok", false) ? 200 : 400, r);
            return;
        }

        if ("POST".equals(method) && "/messages/sync-now".equals(path)) {
            writeJson(out, 200, SmsMmsSyncEngine.get(ctx).syncNowSync());
            return;
        }

        if ("GET".equals(method) && "/telemetry/summary".equals(path)) {
            TelemetryCollector tc = TelemetryCollector.get(ctx);
            JSONObject sum = tc.getDb().querySummary();
            sum.put("sync", tc.getSyncStatusJson());
            writeJson(out, 200, sum);
            return;
        }

        if ("GET".equals(method) && path.startsWith("/telemetry/table/")) {
            String tbl = path.substring("/telemetry/table/".length()).trim();
            if (!TelemetryRingDb.ALLOWED_TABLES.contains(tbl)) {
                writeJson(out, 400, errorJson("invalid_telemetry_table"));
                return;
            }
            JSONObject resp = new JSONObject();
            resp.put("ok", true);
            resp.put("table", tbl);
            resp.put("rows", TelemetryRingDb.get(ctx).queryTableRows(tbl, 50));
            writeJson(out, 200, resp);
            return;
        }

        if ("POST".equals(method) && "/telemetry/sync".equals(path)) {
            JSONObject resp = TelemetryCollector.get(ctx).syncToZimaSync(true);
            writeJson(out, resp.optBoolean("ok") ? 200 : 500, resp);
            return;
        }

        if ("GET".equals(method) && "/calls/recent".equals(path)) {
            TelemetryCollector tc = TelemetryCollector.get(ctx);
            JSONObject resp = new JSONObject();
            resp.put("ok", true);
            resp.put("android_call_log", tc.readRecentAndroidCallLog(20));
            resp.put("tracked_events", tc.getDb().queryTableRows("call_events", 20));
            resp.put("screening_rules", tc.getDb().queryTableRows("screening_rules", 50));
            writeJson(out, 200, resp);
            return;
        }

        if ("POST".equals(method) && "/calls/screening-rule".equals(path)) {
            JSONObject resp = TelemetryRingDb.get(ctx).upsertScreeningRule(
                    body.optString("pattern", ""),
                    body.optString("action", "allow"),
                    body.optString("note", ""));
            writeJson(out, resp.optBoolean("ok") ? 200 : 400, resp);
            return;
        }

        if ("GET".equals(method) && "/shizuku/status".equals(path)) {
            ShizukuManager shiz = callbacks.getShizukuManager();
            writeJson(out, 200, shiz != null ? shiz.getStatusJson() : errorJson("shizuku_manager_unavailable"));
            return;
        }

        if ("POST".equals(method) && "/shizuku/action".equals(path)) {
            ShizukuManager shiz = callbacks.getShizukuManager();
            if (shiz == null) {
                writeJson(out, 500, errorJson("shizuku_manager_unavailable"));
                return;
            }
            JSONObject resp = shiz.dispatchAction(body);
            writeJson(out, resp.optBoolean("ok") ? 200 : 400, resp);
            return;
        }

        if ("GET".equals(method) && (path.startsWith("/shizuku/inspect/") || path.startsWith("/shizuku/inspect-raw/"))) {
            ShizukuManager shiz = callbacks.getShizukuManager();
            if (shiz == null) {
                writeJson(out, 500, errorJson("shizuku_manager_unavailable"));
                return;
            }
            boolean rawMode = path.startsWith("/shizuku/inspect-raw/");
            String prefix = rawMode ? "/shizuku/inspect-raw/" : "/shizuku/inspect/";
            String target = path.substring(prefix.length()).trim();
            if (!target.matches("^[a-z0-9_]{1,40}$")) {
                writeJson(out, 400, errorJson("invalid_inspect_target"));
                return;
            }
            JSONObject resp = shiz.runAllowlistedInspect(target);
            if (rawMode) {
                String txt = resp.optString("stdout", "");
                String err = resp.optString("stderr", "");
                if (!err.isEmpty()) {
                    txt = txt + (txt.isEmpty() ? "" : "\n---STDERR---\n") + err;
                }
                if (txt.isEmpty() && !resp.optBoolean("ok")) {
                    txt = "ERROR: " + resp.optString("error", "inspect_failed");
                }
                writeText(out, resp.optBoolean("ok") ? 200 : 500, txt);
            } else {
                writeJson(out, resp.optBoolean("ok") ? 200 : 400, resp);
            }
            return;
        }

        if ("GET".equals(method) && "/agy/status".equals(path)) {
            AgyRuntimeManager agy = callbacks.getAgyRuntimeManager();
            writeJson(out, 200, agy != null ? agy.getStatusJson() : errorJson("agy_manager_unavailable"));
            return;
        }

        if ("POST".equals(method) && "/agy/config".equals(path)) {
            AgyRuntimeManager agy = callbacks.getAgyRuntimeManager();
            if (agy == null) {
                writeJson(out, 500, errorJson("agy_manager_unavailable"));
                return;
            }
            String modelLabel = body.optString("model", "");
            boolean restartDaemon = body.optBoolean("restart_daemon", false);
            JSONObject resp = agy.setModelConfigSync(modelLabel, restartDaemon);
            writeJson(out, resp.optBoolean("ok") ? 200 : 400, resp);
            return;
        }

        if ("POST".equals(method) && "/agy/prompt".equals(path)) {
            AgyRuntimeManager agy = callbacks.getAgyRuntimeManager();
            if (agy == null) {
                writeJson(out, 500, errorJson("agy_manager_unavailable"));
                return;
            }
            String prompt = body.optString("prompt", "");
            String cwd = body.optString("cwd", "");
            int timeoutSec = body.optInt("timeout_s", 180);
            String model = body.optString("model", "");
            String effort = body.optString("effort", "");
            JSONObject resp = agy.runPromptSync(prompt, cwd, timeoutSec, model, effort);
            writeJson(out, resp.optBoolean("ok") ? 200 : 500, resp);
            return;
        }

        if ("POST".equals(method) && "/agy/remote-control".equals(path)) {
            AgyRuntimeManager agy = callbacks.getAgyRuntimeManager();
            if (agy == null) {
                writeJson(out, 500, errorJson("agy_manager_unavailable"));
                return;
            }
            String action = body.optString("action", "status").trim().toLowerCase(Locale.US);
            JSONObject resp;
            if ("start".equals(action)) resp = agy.startDaemonSync();
            else if ("stop".equals(action)) resp = agy.stopDaemonSync();
            else if ("restart".equals(action)) { agy.stopDaemonSync(); resp = agy.startDaemonSync(); }
            else resp = agy.getStatusJson();
            writeJson(out, resp.optBoolean("ok", true) ? 200 : 400, resp);
            return;
        }

        if ("POST".equals(method) && "/agy/auth/start".equals(path)) {
            AgyRuntimeManager agy = callbacks.getAgyRuntimeManager();
            writeJson(out, 200, agy != null ? agy.startAuthFlowSync() : errorJson("agy_manager_unavailable"));
            return;
        }

        if ("POST".equals(method) && "/agy/auth/code".equals(path)) {
            AgyRuntimeManager agy = callbacks.getAgyRuntimeManager();
            String code = body.optString("code", "");
            JSONObject resp = agy != null ? agy.submitAuthCodeSync(code) : errorJson("agy_manager_unavailable");
            writeJson(out, resp.optBoolean("ok") ? 200 : 400, resp);
            return;
        }

        if ("GET".equals(method) && "/agy/usage".equals(path)) {
            AgyRuntimeManager agy = callbacks.getAgyRuntimeManager();
            if (agy == null) {
                writeJson(out, 500, errorJson("agy_manager_unavailable"));
                return;
            }
            agy.checkAuthStatusSync();
            JSONObject u = agy.refreshUsageSync();
            u.put("status", agy.getStatusJson());
            writeJson(out, 200, u);
            return;
        }

        if ("POST".equals(method) && "/agy/logout".equals(path)) {
            AgyRuntimeManager agy = callbacks.getAgyRuntimeManager();
            JSONObject resp = agy != null ? agy.logoutSync() : errorJson("agy_manager_unavailable");
            writeJson(out, resp.optBoolean("ok") ? 200 : 400, resp);
            return;
        }

        if ("POST".equals(method) && "/agy/switch".equals(path)) {
            AgyRuntimeManager agy = callbacks.getAgyRuntimeManager();
            JSONObject resp = agy != null ? agy.switchAccountStartSync() : errorJson("agy_manager_unavailable");
            writeJson(out, resp.optBoolean("ok") ? 200 : 400, resp);
            return;
        }

        if ("GET".equals(method) && "/location".equals(path)) {
            JSONObject resp = handleLocationGet();
            writeJson(out, resp.optBoolean("ok") ? 200 : 403, resp);
            return;
        }

        if ("POST".equals(method) && "/tts/speak".equals(path)) {
            JSONObject resp = handleTtsSpeak(body);
            writeJson(out, resp.optBoolean("ok") ? 200 : 500, resp);
            return;
        }

        if ("POST".equals(method) && "/notify".equals(path)) {
            JSONObject resp = handleNotify(body);
            writeJson(out, resp.optBoolean("ok") ? 200 : resp.optInt("http_code", 500), resp);
            return;
        }

        if ("GET".equals(method) && "/adb/status".equals(path)) {
            writeJson(out, 200, handleAdbStatus());
            return;
        }

        if ("POST".equals(method) && "/adb/enable".equals(path)) {
            boolean restart = body.optBoolean("restart", false);
            JSONObject resp = handleAdbEnable(restart);
            writeJson(out, resp.optBoolean("ok") ? 200 : 400, resp);
            return;
        }

        if ("GET".equals(method) && ("/clipboard/get".equals(path) || "/clipboard".equals(path))) {
            JSONObject resp = handleClipboardGet();
            writeJson(out, 200, resp);
            return;
        }

        if ("POST".equals(method) && ("/clipboard/set".equals(path) || "/clipboard".equals(path))) {
            String text = body.has("text") ? body.optString("text", "")
                    : (body.has("clipboard") ? body.optString("clipboard", "") : rawBody);
            JSONObject resp = handleClipboardSet(text);
            writeJson(out, resp.optBoolean("ok") ? 200 : 500, resp);
            return;
        }

        if ("GET".equals(method) && "/bt/devices".equals(path)) {
            writeJson(out, 200, handleBtDevices());
            return;
        }

        if ("POST".equals(method) && ("/airpods/connect".equals(path) || "/bt/connect".equals(path))) {
            String mac = body.optString("mac", "").trim();
            String name = body.optString("name", "").trim();
            JSONObject resp = handleBtConnect(true, mac, name, "/airpods/connect".equals(path));
            writeJson(out, resp.optBoolean("ok") ? 200 : 400, resp);
            return;
        }

        if ("POST".equals(method) && ("/airpods/disconnect".equals(path) || "/bt/disconnect".equals(path))) {
            String mac = body.optString("mac", "").trim();
            String name = body.optString("name", "").trim();
            JSONObject resp = handleBtConnect(false, mac, name, "/airpods/disconnect".equals(path));
            writeJson(out, resp.optBoolean("ok") ? 200 : 400, resp);
            return;
        }

        if ("POST".equals(method) && "/sleep/toggle".equals(path)) {
            callbacks.toggleSleepModeFromBridge("bridge_api");
            JSONObject resp = new JSONObject();
            resp.put("ok", true);
            resp.put("sleep_mode", !callbacks.isSleepModeActive());
            writeJson(out, 200, resp);
            return;
        }

        if ("POST".equals(method) && "/sleep/set".equals(path)) {
            boolean active = body.optBoolean("active", false);
            callbacks.setSleepModeFromBridge(active, "bridge_api");
            JSONObject resp = new JSONObject();
            resp.put("ok", true);
            resp.put("sleep_mode", active);
            writeJson(out, 200, resp);
            return;
        }

        if ("POST".equals(method) && "/sleep/config".equals(path)) {
            Boolean syncBedtime = body.has("sync_android_bedtime") ? body.optBoolean("sync_android_bedtime") : null;
            Boolean syncLights = body.has("sleep_sync_lights") ? body.optBoolean("sleep_sync_lights") : null;
            callbacks.setSleepConfigFromBridge(syncBedtime, syncLights);
            JSONObject resp = new JSONObject();
            resp.put("ok", true);
            resp.put("android_bedtime_sync_enabled", syncBedtime != null ? syncBedtime : callbacks.isSyncAndroidBedtimeEnabled());
            resp.put("sleep_sync_lights_enabled", syncLights != null ? syncLights : callbacks.isSleepSyncLightsEnabled());
            writeJson(out, 200, resp);
            return;
        }

        if ("POST".equals(method) && "/system/media".equals(path)) {
            String act = body.optString("action", "play_pause").toLowerCase(Locale.US);
            JSONObject resp = handleMediaKey(act);
            writeJson(out, resp.optBoolean("ok") ? 200 : 400, resp);
            return;
        }

        if ("POST".equals(method) && "/system/brightness".equals(path)) {
            int val = body.optInt("value", -1);
            JSONObject resp = handleBrightness(val);
            writeJson(out, resp.optBoolean("ok") ? 200 : 400, resp);
            return;
        }

        if ("POST".equals(method) && "/system/dnd".equals(path)) {
            String mode = body.optString("mode", "off").toLowerCase(Locale.US);
            JSONObject resp = handleDnd(mode);
            writeJson(out, resp.optBoolean("ok") ? 200 : 400, resp);
            return;
        }

        if ("POST".equals(method) && "/provision".equals(path)) {
            JSONArray updated = new JSONArray();
            String haUrl = body.optString("ha_url", "").trim();
            String haToken = body.optString("ha_token", "").trim();
            String meshToken = body.optString("mesh_token", "").trim();
            String sonosIp = body.optString("sonos_ip", "").trim();
            String homelabUrl = body.optString("homelab_api_url", "").trim();
            String homelabToken = body.optString("homelab_api_token", "").trim();
            if (!haUrl.isEmpty() || !haToken.isEmpty()) {
                HomeAssistantClient.saveConfig(ctx, haUrl.isEmpty() ? null : haUrl, haToken.isEmpty() ? null : haToken);
                if (!haUrl.isEmpty()) updated.put("ha_url");
                if (!haToken.isEmpty()) updated.put("ha_token");
            }
            if (!meshToken.isEmpty()) {
                MeshStateStore.saveToken(ctx, meshToken);
                updated.put("mesh_token");
            }
            if (!sonosIp.isEmpty()) {
                SonosUpnpClient.saveConfiguredIp(ctx, sonosIp);
                updated.put("sonos_ip");
            }
            if (!homelabUrl.isEmpty() || !homelabToken.isEmpty()) {
                HomelabApiClient.saveConfig(ctx, homelabUrl.isEmpty() ? null : homelabUrl, homelabToken.isEmpty() ? null : homelabToken);
                if (!homelabUrl.isEmpty()) updated.put("homelab_api_url");
                if (!homelabToken.isEmpty()) updated.put("homelab_api_token");
            }
            String[] epKeys = new String[]{
                    "self_peer_name", "mac_peer_name", "win_peer_name", "server_peer_name", "owner_name",
                    "mac_mesh_url", "win_mesh_url", "server_mesh_url", "bookcast_url", "apollo_url",
                    "voice_bridge_url", "messages_mcp_url", "messages_ingest_urls"
            };
            String[] epVals = new String[epKeys.length];
            boolean anyEp = false;
            for (int i = 0; i < epKeys.length; i++) {
                String v = body.optString(epKeys[i], "").trim();
                epVals[i] = v.isEmpty() ? null : v;
                if (epVals[i] != null) {
                    updated.put(epKeys[i]);
                    anyEp = true;
                }
            }
            if (anyEp) {
                MeshStateStore.saveEndpoints(
                        ctx, epVals[0], epVals[1], epVals[2], epVals[3], epVals[4],
                        epVals[5], epVals[6], epVals[7], epVals[8], epVals[9],
                        epVals[10], epVals[11], epVals[12]
                );
            }
            JSONObject resp = new JSONObject();
            resp.put("ok", true);
            resp.put("updated", updated);
            writeJson(out, 200, resp);
            return;
        }

        writeJson(out, 404, errorJson("not_found:" + path));
    }

    // -------------------------------------------------------------------------
    // Native Notifications (Supersedes Termux :1821 POST /notify)
    // -------------------------------------------------------------------------

    private JSONObject handleNotify(JSONObject body) throws Exception {
        JSONObject resp = new JSONObject();
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            resp.put("ok", false);
            resp.put("http_code", 500);
            resp.put("error", "notification_manager_unavailable");
            return resp;
        }
        if (ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            resp.put("ok", false);
            resp.put("http_code", 403);
            resp.put("error", "missing_post_notifications_permission");
            return resp;
        }

        ensureNotifyChannels();

        String rawTitle = body.optString("title", "").trim();
        if (rawTitle.isEmpty()) rawTitle = "Peer Mesh";
        if (rawTitle.length() > 100) rawTitle = rawTitle.substring(0, 100);

        String rawText = body.optString("body", "");
        if (rawText.isEmpty()) rawText = body.optString("text", "");
        if (rawText.isEmpty()) rawText = body.optString("content", "");
        rawText = rawText.trim();
        if (rawText.isEmpty()) rawText = "Ping";
        if (rawText.length() > 1000) rawText = rawText.substring(0, 1000);

        String rawTag = body.optString("tag", "mesh-monitor").trim();
        if (rawTag.isEmpty()) rawTag = "mesh-monitor";
        String tag = rawTag.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (tag.length() > 48) tag = tag.substring(0, 48);

        String priority = body.optString("priority", "default").trim().toLowerCase(Locale.US);
        boolean ongoing = body.optBoolean("ongoing", false);
        String channelId = "high".equals(priority) ? NOTIFY_CHANNEL_HIGH : NOTIFY_CHANNEL_DEFAULT;

        int notifId = body.has("id")
                ? body.optInt("id", 5000)
                : (5000 + Math.abs(tag.hashCode() % 10_000));
        if (notifId == 4301) notifId = 5001; // never collide with DeskBeacon foreground notification

        try {
            Intent openIntent = new Intent(ctx, MainActivity.class);
            openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pi = PendingIntent.getActivity(
                    ctx,
                    notifId,
                    openIntent,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

            Notification notif = new Notification.Builder(ctx, channelId)
                    .setContentTitle(rawTitle)
                    .setContentText(rawText)
                    .setStyle(new Notification.BigTextStyle().bigText(rawText))
                    .setSmallIcon(R.drawable.ic_monitor)
                    .setAutoCancel(!ongoing)
                    .setOngoing(ongoing)
                    .setContentIntent(pi)
                    .build();

            nm.notify(tag, notifId, notif);

            resp.put("ok", true);
            resp.put("title", rawTitle);
            resp.put("body", rawText);
            resp.put("tag", tag);
            resp.put("id", notifId);
            resp.put("channel", channelId);
            return resp;
        } catch (Exception e) {
            resp.put("ok", false);
            resp.put("http_code", 500);
            resp.put("error", e.getMessage());
            return resp;
        }
    }

    // -------------------------------------------------------------------------
    // Native Wi-Fi Telemetry (Supersedes Termux :1821 termux-wifi-connectioninfo)
    // -------------------------------------------------------------------------

    @SuppressWarnings("deprecation")
    private JSONObject collectWifiTelemetry(String lanIp) {
        JSONObject wifi = new JSONObject();
        try {
            boolean connected = false;
            WifiInfo info = null;

            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                // When Tailscale VPN is active, getActiveNetwork() is TRANSPORT_VPN; scan all networks for TRANSPORT_WIFI
                Network[] nets = cm.getAllNetworks();
                for (Network net : nets) {
                    NetworkCapabilities caps = cm.getNetworkCapabilities(net);
                    if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                        connected = true;
                        TransportInfo ti = caps.getTransportInfo();
                        if (ti instanceof WifiInfo) {
                            info = (WifiInfo) ti;
                            break;
                        }
                    }
                }
            }

            if (info == null) {
                WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null && wm.isWifiEnabled()) {
                    try {
                        WifiInfo legacy = wm.getConnectionInfo();
                        if (legacy != null && (legacy.getRssi() > -127 || legacy.getLinkSpeed() > 0)) {
                            info = legacy;
                            connected = true;
                        }
                    } catch (SecurityException ignored) {}
                }
            }

            if (!connected && lanIp != null && !lanIp.isEmpty()) {
                connected = true;
            }

            wifi.put("connected", connected);
            if (lanIp != null && !lanIp.isEmpty()) {
                wifi.put("ip", lanIp);
            }

            if (info != null) {
                String rawSsid = info.getSSID();
                if (rawSsid != null) {
                    String clean = rawSsid.trim();
                    if (clean.startsWith("\"") && clean.endsWith("\"") && clean.length() >= 2) {
                        clean = clean.substring(1, clean.length() - 1);
                    }
                    if (!clean.isEmpty()
                            && !"<unknown ssid>".equalsIgnoreCase(clean)
                            && !"0x".equalsIgnoreCase(clean)) {
                        wifi.put("ssid", clean);
                    }
                }
                int rssi = info.getRssi();
                if (rssi > -127 && rssi < 0) {
                    wifi.put("rssi", rssi);
                }
                int linkSpeed = info.getLinkSpeed();
                if (linkSpeed > 0) {
                    wifi.put("link_speed_mbps", linkSpeed);
                }
                int freq = info.getFrequency();
                if (freq > 0) {
                    wifi.put("frequency_mhz", freq);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Wi-Fi telemetry read warning: " + e.getMessage());
        }
        return wifi;
    }

    // -------------------------------------------------------------------------
    // Clipboard (Android 10-17 background-safe: direct -> 1x1 overlay focus -> cache)
    // -------------------------------------------------------------------------

    private String readClipDirect() {
        ClipboardManager cm = clipboardManager;
        if (cm == null) {
            cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        }
        if (cm == null || !cm.hasPrimaryClip()) return null;
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return null;
        CharSequence cs = clip.getItemAt(0).coerceToText(ctx);
        return cs != null ? cs.toString() : null;
    }

    private JSONObject handleClipboardGet() throws Exception {
        JSONObject resp = new JSONObject();

        // 1. Try direct read on main looper first (works when foreground or already permitted)
        AtomicReference<String> directRef = new AtomicReference<>(null);
        CountDownLatch directLatch = new CountDownLatch(1);
        mainHandler.post(() -> {
            try {
                directRef.set(readClipDirect());
            } catch (Exception ignored) {
            } finally {
                directLatch.countDown();
            }
        });
        directLatch.await(1200, TimeUnit.MILLISECONDS);
        String direct = directRef.get();
        if (direct != null && !direct.isEmpty()) {
            cachedClipboard.set(direct);
            cachedClipboardMs = System.currentTimeMillis();
            resp.put("ok", true);
            resp.put("text", direct);
            resp.put("clipboard", direct);
            resp.put("method", "direct");
            return resp;
        }

        // 2. Invisible 1x1 TYPE_APPLICATION_OVERLAY focus pulse (zero visual flicker)
        if (hasOverlayPermission()) {
            String overlayText = readClipViaOverlayPulse();
            if (overlayText != null && !overlayText.isEmpty()) {
                cachedClipboard.set(overlayText);
                cachedClipboardMs = System.currentTimeMillis();
                resp.put("ok", true);
                resp.put("text", overlayText);
                resp.put("clipboard", overlayText);
                resp.put("method", "overlay");
                return resp;
            }
        }

        // 3. Cached fallback (when screen is completely asleep and Android blocks window focus)
        String cached = cachedClipboard.get();
        resp.put("ok", true);
        resp.put("text", cached != null ? cached : "");
        resp.put("clipboard", cached != null ? cached : "");
        resp.put("method", (cached != null && !cached.isEmpty()) ? "cached" : "empty");
        resp.put("overlay_granted", hasOverlayPermission());
        if (cachedClipboardMs > 0) {
            resp.put("cached_age_ms", System.currentTimeMillis() - cachedClipboardMs);
        }
        return resp;
    }

    private String readClipViaOverlayPulse() {
        AtomicReference<String> result = new AtomicReference<>(null);
        CountDownLatch latch = new CountDownLatch(1);

        mainHandler.post(() -> {
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) {
                latch.countDown();
                return;
            }
            AtomicBoolean done = new AtomicBoolean(false);
            View[] holder = new View[1];

            Runnable finish = () -> {
                if (done.compareAndSet(false, true)) {
                    try {
                        String txt = readClipDirect();
                        if (txt != null) result.set(txt);
                    } catch (Exception ignored) {}
                    try {
                        if (holder[0] != null) wm.removeViewImmediate(holder[0]);
                    } catch (Exception ignored) {}
                    latch.countDown();
                }
            };

            View v = new View(ctx) {
                @Override
                public void onWindowFocusChanged(boolean hasWindowFocus) {
                    super.onWindowFocusChanged(hasWindowFocus);
                    if (hasWindowFocus) {
                        mainHandler.post(finish);
                    }
                }
            };
            v.setAlpha(0f);
            v.setFocusable(true);
            v.setFocusableInTouchMode(true);
            holder[0] = v;

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    1, 1,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.x = 0;
            lp.y = 0;

            try {
                wm.addView(v, lp);
                v.requestFocus();
                // Safety timeout: guarantee view is always torn down even if screen is locked/off
                mainHandler.postDelayed(finish, 260);
            } catch (Exception e) {
                Log.w(TAG, "Overlay clipboard pulse failed: " + e.getMessage());
                finish.run();
            }
        });

        try {
            latch.await(600, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {}
        return result.get();
    }

    private JSONObject handleClipboardSet(String text) throws Exception {
        JSONObject resp = new JSONObject();
        AtomicReference<String> errRef = new AtomicReference<>(null);
        CountDownLatch latch = new CountDownLatch(1);
        mainHandler.post(() -> {
            try {
                ClipboardManager cm = clipboardManager != null
                        ? clipboardManager
                        : (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm == null) {
                    errRef.set("clipboard_service_unavailable");
                } else {
                    cm.setPrimaryClip(ClipData.newPlainText("SovereignDeck", text));
                    cachedClipboard.set(text);
                    cachedClipboardMs = System.currentTimeMillis();
                }
            } catch (Exception e) {
                errRef.set(e.getMessage());
            } finally {
                latch.countDown();
            }
        });
        latch.await(1500, TimeUnit.MILLISECONDS);
        String err = errRef.get();
        if (err != null) {
            resp.put("ok", false);
            resp.put("error", err);
        } else {
            resp.put("ok", true);
            resp.put("length", text.length());
            resp.put("bytes", text.getBytes(StandardCharsets.UTF_8).length);
        }
        return resp;
    }

    // -------------------------------------------------------------------------
    // Bluetooth / AirPods A2DP + HFP Native Control
    // -------------------------------------------------------------------------

    private JSONObject handleBtDevices() throws Exception {
        JSONObject resp = new JSONObject();
        JSONArray arr = new JSONArray();
        if (btAdapter == null) {
            resp.put("ok", false);
            resp.put("error", "bluetooth_adapter_unavailable");
            return resp;
        }
        List<BluetoothDevice> a2dpConn = null;
        List<BluetoothDevice> hfpConn = null;
        try {
            if (a2dpProxy != null) a2dpConn = a2dpProxy.getConnectedDevices();
            if (headsetProxy != null) hfpConn = headsetProxy.getConnectedDevices();
        } catch (Exception ignored) {}

        Set<BluetoothDevice> bonded = btAdapter.getBondedDevices();
        if (bonded != null) {
            for (BluetoothDevice d : bonded) {
                JSONObject item = new JSONObject();
                String name = d.getName();
                String addr = d.getAddress();
                item.put("name", name != null ? name : "");
                item.put("address", addr != null ? addr : "");
                item.put("a2dp_connected", a2dpConn != null && a2dpConn.contains(d));
                item.put("hfp_connected", hfpConn != null && hfpConn.contains(d));
                arr.put(item);
            }
        }
        resp.put("ok", true);
        resp.put("count", arr.length());
        resp.put("devices", arr);
        return resp;
    }

    private JSONObject handleBtConnect(boolean connect, String macReq, String nameReq, boolean isAirpodsAlias) throws Exception {
        JSONObject resp = new JSONObject();
        if (btAdapter == null || !btAdapter.isEnabled()) {
            resp.put("ok", false);
            resp.put("error", "bluetooth_disabled");
            return resp;
        }
        String targetMac = !macReq.isEmpty() ? macReq : (isAirpodsAlias ? callbacks.getConfiguredAirpodsMac() : "");
        String targetName = !nameReq.isEmpty() ? nameReq : (isAirpodsAlias ? callbacks.getConfiguredAirpodsName() : "");
        if (targetMac.isEmpty() && targetName.isEmpty()) {
            targetName = "AirPods";
        }

        BluetoothDevice target = null;
        Set<BluetoothDevice> bonded = btAdapter.getBondedDevices();
        if (bonded != null) {
            for (BluetoothDevice d : bonded) {
                if (!targetMac.isEmpty() && targetMac.equalsIgnoreCase(d.getAddress())) {
                    target = d;
                    break;
                }
            }
            if (target == null && !targetName.isEmpty()) {
                String needle = targetName.toLowerCase(Locale.US);
                for (BluetoothDevice d : bonded) {
                    String dn = d.getName();
                    if (dn != null && dn.toLowerCase(Locale.US).contains(needle)) {
                        target = d;
                        break;
                    }
                }
            }
        }

        if (target == null) {
            resp.put("ok", false);
            resp.put("error", "bonded_device_not_found");
            resp.put("searched_mac", targetMac);
            resp.put("searched_name", targetName);
            return resp;
        }

        String methodName = connect ? "connect" : "disconnect";
        JSONObject a2dpRes = invokeProfileMethod(a2dpProxy, methodName, target);
        JSONObject hfpRes = invokeProfileMethod(headsetProxy, methodName, target);
        boolean ok = a2dpRes.optBoolean("invoked_ok") || hfpRes.optBoolean("invoked_ok");

        resp.put("ok", ok);
        resp.put("action", methodName);
        resp.put("device_name", target.getName() != null ? target.getName() : "");
        resp.put("device_address", target.getAddress());
        resp.put("a2dp", a2dpRes);
        resp.put("hfp", hfpRes);
        return resp;
    }

    private JSONObject invokeProfileMethod(BluetoothProfile proxy, String methodName, BluetoothDevice device) throws Exception {
        JSONObject res = new JSONObject();
        if (proxy == null) {
            res.put("invoked_ok", false);
            res.put("error", "profile_proxy_not_ready");
            return res;
        }
        try {
            Method m = proxy.getClass().getMethod(methodName, BluetoothDevice.class);
            Object ret = m.invoke(proxy, device);
            boolean val = (ret instanceof Boolean) ? (Boolean) ret : true;
            res.put("invoked_ok", val);
            return res;
        } catch (Exception e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            res.put("invoked_ok", false);
            res.put("error", cause.getClass().getSimpleName() + ": " + cause.getMessage());
            return res;
        }
    }

    // -------------------------------------------------------------------------
    // Native System Toggles (Media, Brightness, DND)
    // -------------------------------------------------------------------------

    private JSONObject handleMediaKey(String action) throws Exception {
        JSONObject resp = new JSONObject();
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) {
            resp.put("ok", false);
            resp.put("error", "audio_manager_unavailable");
            return resp;
        }
        int keyCode;
        switch (action) {
            case "next": keyCode = KeyEvent.KEYCODE_MEDIA_NEXT; break;
            case "prev":
            case "previous": keyCode = KeyEvent.KEYCODE_MEDIA_PREVIOUS; break;
            case "play": keyCode = KeyEvent.KEYCODE_MEDIA_PLAY; break;
            case "pause": keyCode = KeyEvent.KEYCODE_MEDIA_PAUSE; break;
            default: keyCode = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE; break;
        }
        long now = SystemClock.uptimeMillis();
        am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
        am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
        resp.put("ok", true);
        resp.put("action", action);
        return resp;
    }

    private JSONObject handleBrightness(int value) throws Exception {
        JSONObject resp = new JSONObject();
        if (value < 0 || value > 255) {
            resp.put("ok", false);
            resp.put("error", "value_must_be_0_to_255");
            return resp;
        }
        try {
            Settings.System.putInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, value);
            resp.put("ok", true);
            resp.put("value", value);
        } catch (Exception e) {
            resp.put("ok", false);
            resp.put("error", e.getMessage());
        }
        return resp;
    }

    private JSONObject handleDnd(String mode) throws Exception {
        JSONObject resp = new JSONObject();
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            resp.put("ok", false);
            resp.put("error", "notification_manager_unavailable");
            return resp;
        }
        if (!nm.isNotificationPolicyAccessGranted()) {
            resp.put("ok", false);
            resp.put("error", "missing_notification_policy_access");
            return resp;
        }
        int filter;
        switch (mode) {
            case "priority": filter = NotificationManager.INTERRUPTION_FILTER_PRIORITY; break;
            case "alarms":
            case "on": filter = NotificationManager.INTERRUPTION_FILTER_ALARMS; break;
            case "none": filter = NotificationManager.INTERRUPTION_FILTER_NONE; break;
            default: filter = NotificationManager.INTERRUPTION_FILTER_ALL; break;
        }
        nm.setInterruptionFilter(filter);
        resp.put("ok", true);
        resp.put("mode", mode);
        return resp;
    }

    // -------------------------------------------------------------------------
    // Wireless ADB Self-Heal & Local NSD TLS Port Discovery
    // -------------------------------------------------------------------------

    public static String findSiteLocalIpv4() {
        String fallback = "";
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            if (ifaces == null) return "";
            while (ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) continue;
                String name = nif.getName() != null ? nif.getName().toLowerCase(Locale.US) : "";
                if (name.startsWith("tun") || name.startsWith("tailscale")
                        || name.startsWith("rmnet") || name.startsWith("ccmni")) {
                    continue;
                }
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (!(addr instanceof Inet4Address) || !addr.isSiteLocalAddress()) continue;
                    String ip = addr.getHostAddress();
                    if (ip == null || ip.isEmpty()) continue;
                    if (name.startsWith("wlan")) return ip;
                    if (fallback.isEmpty()) fallback = ip;
                }
            }
        } catch (Exception ignored) {}
        return fallback;
    }

    boolean isAdbWifiEnabled() {
        try {
            return Settings.Global.getInt(ctx.getContentResolver(), ADB_WIFI_ENABLED_KEY, 0) == 1;
        } catch (Exception e) {
            return false;
        }
    }

    private static int readSysPropInt(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method m = sp.getMethod("getInt", String.class, int.class);
            Object v = m.invoke(null, key, -1);
            if (v instanceof Integer) return (Integer) v;
        } catch (Exception ignored) {}
        return -1;
    }

    private static boolean isLocalTcpPortOpen(int checkPort, int timeoutMs) {
        if (checkPort <= 0 || checkPort > 65535) return false;
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", checkPort), timeoutMs);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public void refreshAdbPortAsync() {
        ExecutorService pool = workerPool;
        if (pool != null && !pool.isShutdown()) {
            pool.execute(() -> discoverAdbTlsPort(1800));
        }
    }

    public int getQuickAdbTlsPort() {
        // Avoid reading restricted adbd_prop (service.adb.tls.port) from untrusted_app_34,
        // which triggers SELinux auditd AVC denials every 5s. Rely on NsdManager-discovered cache.
        int cached = cachedAdbTlsPort;
        if (cached > 0 && isLocalTcpPortOpen(cached, 80)) {
            return cached;
        }
        return -1;
    }

    @SuppressWarnings("deprecation")
    public int discoverAdbTlsPort(int waitMs) {
        int quick = getQuickAdbTlsPort();
        if (quick > 0) return quick;

        NsdManager nsd = (NsdManager) ctx.getSystemService(Context.NSD_SERVICE);
        if (nsd == null) return -1;

        final AtomicReference<Integer> foundPort = new AtomicReference<>(-1);
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean resolving = new AtomicBoolean(false);

        NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
            @Override public void onStartDiscoveryFailed(String serviceType, int errorCode) { latch.countDown(); }
            @Override public void onStopDiscoveryFailed(String serviceType, int errorCode) {}
            @Override public void onDiscoveryStarted(String serviceType) {}
            @Override public void onDiscoveryStopped(String serviceType) {}
            @Override public void onServiceLost(NsdServiceInfo serviceInfo) {}

            @Override
            public void onServiceFound(NsdServiceInfo serviceInfo) {
                if (foundPort.get() > 0) return;
                if (!resolving.compareAndSet(false, true)) return;
                try {
                    nsd.resolveService(serviceInfo, new NsdManager.ResolveListener() {
                        @Override
                        public void onResolveFailed(NsdServiceInfo si, int errorCode) {
                            resolving.set(false);
                        }

                        @Override
                        public void onServiceResolved(NsdServiceInfo resolved) {
                            resolving.set(false);
                            int p = resolved != null ? resolved.getPort() : -1;
                            if (p > 0 && isLocalTcpPortOpen(p, 120)) {
                                cachedAdbTlsPort = p;
                                foundPort.set(p);
                                latch.countDown();
                            }
                        }
                    });
                } catch (Exception e) {
                    resolving.set(false);
                }
            }
        };

        try {
            nsd.discoverServices(ADB_TLS_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener);
            latch.await(Math.max(250, waitMs), TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
        } finally {
            try { nsd.stopServiceDiscovery(listener); } catch (Exception ignored) {}
        }

        int p = foundPort.get();
        return p > 0 ? p : getQuickAdbTlsPort();
    }

    private JSONObject handleAdbStatus() throws Exception {
        JSONObject resp = new JSONObject();
        boolean enabled = isAdbWifiEnabled();
        int tlsPort = enabled ? discoverAdbTlsPort(1200) : getQuickAdbTlsPort();
        resp.put("ok", true);
        resp.put("adb_wifi_enabled", enabled);
        resp.put("tls_port", tlsPort);
        resp.put("tcp_port", -1);
        resp.put("lan_ip", findSiteLocalIpv4());
        resp.put("tailscale_ip", boundIp);
        resp.put("has_write_secure_settings", callbacks.hasWriteSecureSettings());
        return resp;
    }

    private JSONObject handleAdbEnable(boolean forceRestart) throws Exception {
        JSONObject resp = new JSONObject();
        if (!callbacks.hasWriteSecureSettings()) {
            resp.put("ok", false);
            resp.put("error", "missing_write_secure_settings");
            return resp;
        }

        String lanIp = findSiteLocalIpv4();
        if (lanIp.isEmpty()) {
            resp.put("ok", false);
            resp.put("error", "wifi_not_connected");
            resp.put("tailscale_ip", boundIp);
            return resp;
        }

        try {
            boolean wasEnabled = isAdbWifiEnabled();
            int existingPort = wasEnabled ? getQuickAdbTlsPort() : -1;
            if (forceRestart || (wasEnabled && existingPort <= 0)) {
                Settings.Global.putInt(ctx.getContentResolver(), ADB_WIFI_ENABLED_KEY, 0);
                cachedAdbTlsPort = -1;
                try { Thread.sleep(250); } catch (InterruptedException ignored) {}
            }
            if (!isAdbWifiEnabled()) {
                Settings.Global.putInt(ctx.getContentResolver(), ADB_WIFI_ENABLED_KEY, 1);
            }
        } catch (Exception e) {
            resp.put("ok", false);
            resp.put("error", "settings_put_failed:" + e.getMessage());
            return resp;
        }

        int tlsPort = discoverAdbTlsPort(3800);
        if (tlsPort <= 0 && isAdbWifiEnabled()) {
            tlsPort = discoverAdbTlsPort(1500);
        }

        boolean enabledNow = isAdbWifiEnabled();
        resp.put("ok", tlsPort > 0 || enabledNow);
        resp.put("adb_wifi_enabled", enabledNow);
        resp.put("tls_port", tlsPort);
        resp.put("lan_ip", findSiteLocalIpv4());
        resp.put("tailscale_ip", boundIp);
        if (tlsPort <= 0 && !enabledNow) {
            resp.put("hint", "Android rejected adb_wifi_enabled on current SSID (mark network 'Always allow' once in Wireless Debugging or switch to trusted desk SSID).");
        }
        return resp;
    }

    // -------------------------------------------------------------------------
    // Native GPS Location & Text-to-Speech Speaker Bridge (for embedded agy)
    // -------------------------------------------------------------------------

    @SuppressWarnings("MissingPermission")
    private JSONObject handleLocationGet() {
        JSONObject resp = new JSONObject();
        try {
            boolean fine = ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                    == PackageManager.PERMISSION_GRANTED;
            boolean coarse = ctx.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION)
                    == PackageManager.PERMISSION_GRANTED;
            if (!fine && !coarse) {
                resp.put("ok", false);
                resp.put("error", "missing_location_permission");
                return resp;
            }
            LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) {
                resp.put("ok", false);
                resp.put("error", "location_manager_unavailable");
                return resp;
            }
            Location best = null;
            for (String provider : lm.getProviders(true)) {
                try {
                    Location loc = lm.getLastKnownLocation(provider);
                    if (loc == null) continue;
                    if (best == null || loc.getTime() > best.getTime()
                            || (Math.abs(loc.getTime() - best.getTime()) < 60_000L && loc.getAccuracy() < best.getAccuracy())) {
                        best = loc;
                    }
                } catch (Exception ignored) {}
            }
            if (best == null) {
                resp.put("ok", false);
                resp.put("error", "no_cached_location");
                return resp;
            }
            resp.put("ok", true);
            resp.put("latitude", best.getLatitude());
            resp.put("longitude", best.getLongitude());
            resp.put("accuracy_m", best.getAccuracy());
            resp.put("altitude_m", best.hasAltitude() ? best.getAltitude() : JSONObject.NULL);
            resp.put("provider", best.getProvider());
            resp.put("age_s", Math.max(0L, (System.currentTimeMillis() - best.getTime()) / 1000L));
        } catch (Exception e) {
            try {
                resp.put("ok", false);
                resp.put("error", e.getMessage());
            } catch (Exception ignored) {}
        }
        return resp;
    }

    private JSONObject handleTtsSpeak(JSONObject body) {
        JSONObject resp = new JSONObject();
        try {
            String text = body.optString("text", "").trim();
            if (text.isEmpty()) {
                resp.put("ok", false);
                resp.put("error", "text_required");
                return resp;
            }
            if (text.length() > 1000) text = text.substring(0, 1000);
            TextToSpeech tts = ttsEngine;
            if (tts == null || !ttsReady) {
                resp.put("ok", false);
                resp.put("error", "tts_not_ready");
                return resp;
            }
            float rate = (float) body.optDouble("rate", 1.0);
            float pitch = (float) body.optDouble("pitch", 1.0);
            boolean flush = body.optBoolean("flush", true);
            tts.setSpeechRate(Math.max(0.5f, Math.min(rate, 2.5f)));
            tts.setPitch(Math.max(0.5f, Math.min(pitch, 2.0f)));
            int queueMode = flush ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD;
            int status = tts.speak(text, queueMode, null, "sd-" + System.currentTimeMillis());
            resp.put("ok", status == TextToSpeech.SUCCESS);
            resp.put("chars", text.length());
        } catch (Exception e) {
            try {
                resp.put("ok", false);
                resp.put("error", e.getMessage());
            } catch (Exception ignored) {}
        }
        return resp;
    }

    // -------------------------------------------------------------------------
    // Minimal HTTP/1.1 Wire Helpers
    // -------------------------------------------------------------------------

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
        int prev = -1;
        int ch;
        while ((ch = in.read()) != -1) {
            if (ch == '\n') {
                byte[] b = baos.toByteArray();
                int len = (prev == '\r' && b.length > 0) ? b.length - 1 : b.length;
                return new String(b, 0, len, StandardCharsets.UTF_8);
            }
            baos.write(ch);
            if (baos.size() > 8192) throw new IOException("header_line_too_long");
            prev = ch;
        }
        if (baos.size() == 0) return null;
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static JSONObject errorJson(String msg) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", false);
            o.put("error", msg);
        } catch (Exception ignored) {}
        return o;
    }

    private static void writeJson(OutputStream out, int code, JSONObject body) throws IOException {
        String reason;
        switch (code) {
            case 200: reason = "OK"; break;
            case 400: reason = "Bad Request"; break;
            case 401: reason = "Unauthorized"; break;
            case 403: reason = "Forbidden"; break;
            case 404: reason = "Not Found"; break;
            case 413: reason = "Payload Too Large"; break;
            case 431: reason = "Request Header Fields Too Large"; break;
            default: reason = "Internal Server Error"; break;
        }
        byte[] payload = (body.toString() + "\n").getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 " + code + " " + reason + "\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n"
                + "Content-Length: " + payload.length + "\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.write(payload);
        out.flush();
    }

    private void handleMcpRequest(String method, JSONObject req, OutputStream out) throws IOException {
        if ("GET".equals(method)) {
            writeStatusOnly(out, 405, "Method Not Allowed");
            return;
        }
        if ("DELETE".equals(method)) {
            writeStatusOnly(out, 200, "OK");
            return;
        }
        if (!"POST".equals(method)) {
            writeStatusOnly(out, 405, "Method Not Allowed");
            return;
        }
        String rpcMethod = req.optString("method", "");
        boolean hasId = req.has("id") && !req.isNull("id");
        Object idObj = hasId ? req.opt("id") : null;
        if (rpcMethod.startsWith("notifications/") || !hasId) {
            writeStatusOnly(out, 202, "Accepted");
            return;
        }
        JSONObject resp = new JSONObject();
        try {
            resp.put("jsonrpc", "2.0");
            resp.put("id", idObj);
            if ("initialize".equals(rpcMethod)) {
                JSONObject params = req.optJSONObject("params");
                String pv = (params != null && !params.optString("protocolVersion", "").isEmpty())
                        ? params.optString("protocolVersion")
                        : "2025-03-26";
                JSONObject result = new JSONObject();
                result.put("protocolVersion", pv);
                JSONObject caps = new JSONObject();
                caps.put("tools", new JSONObject());
                result.put("capabilities", caps);
                JSONObject info = new JSONObject();
                info.put("name", "sovereigndeck");
                info.put("version", VERSION);
                result.put("serverInfo", info);
                resp.put("result", result);
            } else if ("ping".equals(rpcMethod)) {
                resp.put("result", new JSONObject());
            } else if ("tools/list".equals(rpcMethod)) {
                JSONArray tools = new JSONArray();
                // Tier 0: Read-Only Telemetry & State
                tools.put(mcpToolDef("pixel_inspect",
                        "[Tier 0] Run a live UID 2000 read-only telemetry/log inspection on Pixel via Shizuku.",
                        "target", "system_perf, security_posture, reliability_logs, live_logs, tmobile_cellular, bluetooth_full, wifi_network, calls_comms_sensors, telemetry_catalog, storage, battery, top, drivesync, linux_vm", true));
                tools.put(mcpToolDefNoArgs("pixel_status", "[Tier 0] Get live Homelab bridge status: battery, Wi-Fi, BLE DeskBeacon proximity, Wireless ADB, agy, telemetry sync, and Shizuku summary."));
                tools.put(mcpToolDefNoArgs("pixel_shizuku_status", "[Tier 0] Get Shizuku UID 2000 status, system tunables, frozen bloat list, and Download APKs."));
                tools.put(mcpToolDefNoArgs("pixel_bt_devices", "[Tier 0] List Bluetooth adapter state and bonded/connected A2DP & HFP devices."));
                tools.put(mcpToolDefNoArgs("pixel_location", "[Tier 0] Get last-known Pixel GPS/network location coordinates."));
                tools.put(mcpToolDefMulti("pixel_telemetry_query",
                        "[Tier 0] Query local TelemetryRingDb SQLite WAL ring buffer (summary or table rows).",
                        new String[][]{
                                {"table", "string", "summary (default) or rf_samples, bt_presence, net_wifi_lan, health_thermal, anomalies, call_events, screening_rules, mcp_audit"},
                                {"limit", "integer", "Max rows to return (default 20, max 200)"}
                        }, new String[]{}));
                tools.put(mcpToolDefMulti("pixel_call_log",
                        "[Tier 0] Read recent Android CallLog (masked ***-XXXX) + tracked CallTracker events & screening rules.",
                        new String[][]{{"limit", "integer", "Max rows (default 15, max 50)"}}, new String[]{}));
                tools.put(mcpToolDefNoArgs("pixel_notifications_list", "[Tier 0] List active non-sensitive notification metadata (1Password/banking/OTPs auto-redacted)."));
                tools.put(mcpToolDefMulti("pixel_messages_list",
                        "[Tier 0] Read recent local Android SMS directly from Pixel Telephony provider (works completely offline when Tailscale/homelab host is unreachable).",
                        new String[][]{{"limit", "integer", "Max SMS messages to return (default 25, max 100)"}}, new String[]{}));
                tools.put(mcpToolDefMulti("pixel_messages_send",
                        "[Tier 1] Send a text directly from Pixel via Google Messages RemoteInput (RCS) or native Android SmsManager (carrier SMS fallback).",
                        new String[][]{
                                {"address", "string", "Recipient phone number (E.164)"},
                                {"title", "string", "Optional thread/contact title for RemoteInput RCS reply"},
                                {"body", "string", "Message text to send"}
                        }, new String[]{"body"}));
                tools.put(mcpToolDefNoArgs("pixel_messages_sync_now", "[Tier 1] Immediately scan new SMS/MMS and flush durable outbox to messages-mesh."));
                tools.put(mcpToolDefNoArgs("pixel_ui_tree", "[Tier 0] Capture live foreground package & structured UI tree via Shizuku (blocked on sensitive password/banking apps)."));
                // Tier 1: Reversible Control (PolicyGate Audited)
                tools.put(mcpToolDefMulti("pixel_notify",
                        "[Tier 1] Post a native Android notification on Pixel.",
                        new String[][]{
                                {"title", "string", "Notification title"},
                                {"body", "string", "Notification body"},
                                {"priority", "string", "default or high"}
                        }, new String[]{"title", "body"}));
                tools.put(mcpToolDef("pixel_tts_speak", "[Tier 1] Speak text aloud on Pixel using Android TTS.", "text", "Text to speak aloud", true));
                tools.put(mcpToolDefNoArgs("pixel_clipboard_get", "[Tier 1] Read current Pixel clipboard text."));
                tools.put(mcpToolDef("pixel_clipboard_set", "[Tier 1] Set Pixel clipboard text.", "text", "Clipboard text", true));
                tools.put(mcpToolDef("pixel_dnd_set", "[Tier 1] Set Do Not Disturb mode on Pixel.", "mode", "off, priority, alarms, or none", true));
                tools.put(mcpToolDefMulti("pixel_brightness_set", "[Tier 1] Set display brightness (0..255).", new String[][]{{"value", "integer", "Brightness 0-255"}}, new String[]{"value"}));
                tools.put(mcpToolDef("pixel_media_control", "[Tier 1] Control media playback on Pixel.", "action", "play_pause, next, prev, play, or pause", true));
                tools.put(mcpToolDefMulti("pixel_bt_connect",
                        "[Tier 1] Connect or disconnect a bonded Bluetooth A2DP/HFP device.",
                        new String[][]{
                                {"action", "string", "connect or disconnect"},
                                {"name", "string", "Device name substring (e.g. AirPods, WH-1000XM4)"},
                                {"mac", "string", "Optional exact MAC address"}
                        }, new String[]{"action"}));
                tools.put(mcpToolDef("pixel_launch_app", "[Tier 1] Launch an Android app package via Shizuku (blocked on sensitive security packages).", "package", "Android package name", true));
                tools.put(mcpToolDefMulti("pixel_bg_restrict",
                        "[Tier 1] Restrict (freeze out of background) or restore background execution for a 3rd-party Android package.",
                        new String[][]{
                                {"package", "string", "Target 3rd-party package name"},
                                {"restricted", "boolean", "true to restrict & force-stop, false to restore"}
                        }, new String[]{"package"}));
                tools.put(mcpToolDefMulti("pixel_screening_rule_set",
                        "[Tier 1] Upsert or delete a pre-ring CallScreeningService rule in TelemetryRingDb.",
                        new String[][]{
                                {"pattern", "string", "Phone suffix/prefix pattern (e.g. +1800* or 5551234)"},
                                {"action", "string", "allow, silence, reject, or delete"},
                                {"note", "string", "Optional rule note"}
                        }, new String[]{"pattern", "action"}));
                tools.put(mcpToolDefNoArgs("pixel_telemetry_sync_now", "[Tier 1] Trigger immediate gzipped Tailscale sync of TelemetryRingDb -> homelab host."));

                JSONObject result = new JSONObject();
                result.put("tools", tools);
                resp.put("result", result);
            } else if ("tools/call".equals(rpcMethod)) {
                long callT0 = System.currentTimeMillis();
                JSONObject params = req.optJSONObject("params");
                String toolName = params != null ? params.optString("name", "") : "";
                JSONObject args = (params != null && params.optJSONObject("arguments") != null)
                        ? params.optJSONObject("arguments")
                        : new JSONObject();
                int tier = mcpToolTier(toolName);
                String textOut;
                boolean isErr = false;
                boolean policyAllowed = true;
                String policyReason = "ok";

                if ("pixel_inspect".equals(toolName)) {
                    ShizukuManager shiz = callbacks.getShizukuManager();
                    if (shiz == null) { textOut = "shizuku_manager_unavailable"; isErr = true; }
                    else {
                        String tgt = args.optString("target", "system_perf").trim();
                        JSONObject r = shiz.runAllowlistedInspect(tgt);
                        String so = r.optString("stdout", "");
                        String se = r.optString("stderr", "");
                        textOut = so + (se.isEmpty() ? "" : ("\n---STDERR---\n" + se));
                        if (textOut.isEmpty()) textOut = r.toString();
                        isErr = !r.optBoolean("ok", false);
                    }
                } else if ("pixel_status".equals(toolName)) {
                    JSONObject st = callbacks.buildBridgeStatus();
                    if (st == null) st = new JSONObject();
                    st.put("version", VERSION);
                    AgyRuntimeManager agy = callbacks.getAgyRuntimeManager();
                    if (agy != null) st.put("agy", agy.getSummaryJson());
                    ShizukuManager shiz = callbacks.getShizukuManager();
                    if (shiz != null) st.put("shizuku", shiz.getSummaryJson());
                    st.put("telemetry_sync", TelemetryCollector.get(ctx).getSyncStatusJson());
                    textOut = st.toString(2);
                } else if ("pixel_shizuku_status".equals(toolName)) {
                    ShizukuManager shiz = callbacks.getShizukuManager();
                    textOut = shiz != null ? shiz.getStatusJson().toString(2) : "shizuku_manager_unavailable";
                    isErr = shiz == null;
                } else if ("pixel_bt_devices".equals(toolName)) {
                    textOut = handleBtDevices().toString(2);
                } else if ("pixel_location".equals(toolName)) {
                    textOut = handleLocationGet().toString(2);
                } else if ("pixel_telemetry_query".equals(toolName)) {
                    String tbl = args.optString("table", "summary").trim();
                    int lim = args.optInt("limit", 20);
                    TelemetryCollector tc = TelemetryCollector.get(ctx);
                    if ("summary".equals(tbl) || tbl.isEmpty()) {
                        JSONObject sum = tc.getDb().querySummary();
                        sum.put("sync", tc.getSyncStatusJson());
                        textOut = sum.toString(2);
                    } else if (TelemetryRingDb.ALLOWED_TABLES.contains(tbl)) {
                        JSONObject o = new JSONObject();
                        o.put("ok", true);
                        o.put("table", tbl);
                        o.put("rows", tc.getDb().queryTableRows(tbl, lim));
                        textOut = o.toString(2);
                    } else {
                        textOut = "invalid_table:" + tbl;
                        isErr = true;
                    }
                } else if ("pixel_call_log".equals(toolName)) {
                    int lim = args.optInt("limit", 15);
                    TelemetryCollector tc = TelemetryCollector.get(ctx);
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    o.put("android_call_log", tc.readRecentAndroidCallLog(lim));
                    o.put("tracked_events", tc.getDb().queryTableRows("call_events", lim));
                    o.put("screening_rules", tc.getDb().queryTableRows("screening_rules", 50));
                    textOut = o.toString(2);
                } else if ("pixel_notifications_list".equals(toolName)) {
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    o.put("notifications", SovereignNotificationListener.getActiveNotificationsSnapshot());
                    textOut = o.toString(2);
                } else if ("pixel_messages_list".equals(toolName)) {
                    JSONObject r = SmsMmsSyncEngine.get(ctx).queryLocalRecent(args.optInt("limit", 25));
                    textOut = r.toString(2);
                    isErr = !r.optBoolean("ok", false);
                } else if ("pixel_messages_send".equals(toolName)) {
                    JSONObject r = SmsMmsSyncEngine.get(ctx).sendMessageFallback(
                            args.optString("address", ""),
                            args.optString("title", ""),
                            args.optString("body", ""));
                    textOut = r.toString(2);
                    isErr = !r.optBoolean("ok", false);
                } else if ("pixel_messages_sync_now".equals(toolName)) {
                    JSONObject r = SmsMmsSyncEngine.get(ctx).syncNowSync();
                    textOut = r.toString(2);
                    isErr = !r.optBoolean("ok", false);
                } else if ("pixel_ui_tree".equals(toolName)) {
                    ShizukuManager shiz = callbacks.getShizukuManager();
                    if (shiz == null) { textOut = "shizuku_manager_unavailable"; isErr = true; }
                    else {
                        JSONObject snap = shiz.captureScreenSnapshot();
                        String fg = snap.optString("foreground_package", "");
                        if (POLICY_SENSITIVE_PACKAGES.contains(fg)) {
                            policyAllowed = false;
                            policyReason = "policy_gate_blocked_sensitive_app:" + fg;
                            textOut = "{\"ok\":false,\"error\":\"" + policyReason + "\"}";
                            isErr = true;
                        } else {
                            textOut = snap.toString(2);
                            isErr = !snap.optBoolean("ok", false);
                        }
                    }
                } else if ("pixel_notify".equals(toolName)) {
                    JSONObject r = handleNotify(args);
                    textOut = r.toString(2);
                    isErr = !r.optBoolean("ok", false);
                } else if ("pixel_tts_speak".equals(toolName)) {
                    JSONObject r = handleTtsSpeak(args);
                    textOut = r.toString(2);
                    isErr = !r.optBoolean("ok", false);
                } else if ("pixel_clipboard_get".equals(toolName)) {
                    textOut = handleClipboardGet().toString(2);
                } else if ("pixel_clipboard_set".equals(toolName)) {
                    JSONObject r = handleClipboardSet(args.optString("text", ""));
                    textOut = r.toString(2);
                    isErr = !r.optBoolean("ok", false);
                } else if ("pixel_dnd_set".equals(toolName)) {
                    JSONObject r = handleDnd(args.optString("mode", "off"));
                    textOut = r.toString(2);
                    isErr = !r.optBoolean("ok", false);
                } else if ("pixel_brightness_set".equals(toolName)) {
                    JSONObject r = handleBrightness(args.optInt("value", 128));
                    textOut = r.toString(2);
                    isErr = !r.optBoolean("ok", false);
                } else if ("pixel_media_control".equals(toolName)) {
                    JSONObject r = handleMediaKey(args.optString("action", "play_pause"));
                    textOut = r.toString(2);
                    isErr = !r.optBoolean("ok", false);
                } else if ("pixel_bt_connect".equals(toolName)) {
                    boolean conn = !"disconnect".equalsIgnoreCase(args.optString("action", "connect"));
                    JSONObject r = handleBtConnect(conn, args.optString("mac", ""), args.optString("name", ""), false);
                    textOut = r.toString(2);
                    isErr = !r.optBoolean("ok", false);
                } else if ("pixel_launch_app".equals(toolName)) {
                    String pkg = args.optString("package", "").trim();
                    if (POLICY_SENSITIVE_PACKAGES.contains(pkg)) {
                        policyAllowed = false;
                        policyReason = "policy_gate_blocked_sensitive_pkg:" + pkg;
                        textOut = "{\"ok\":false,\"error\":\"" + policyReason + "\"}";
                        isErr = true;
                    } else {
                        ShizukuManager shiz = callbacks.getShizukuManager();
                        JSONObject r = shiz != null ? shiz.launchPackage(pkg) : errorJson("shizuku_manager_unavailable");
                        textOut = r.toString(2);
                        isErr = !r.optBoolean("ok", false);
                    }
                } else if ("pixel_bg_restrict".equals(toolName)) {
                    ShizukuManager shiz = callbacks.getShizukuManager();
                    JSONObject r = shiz != null
                            ? shiz.restrictBackground(args.optString("package", ""), args.optBoolean("restricted", true))
                            : errorJson("shizuku_manager_unavailable");
                    textOut = r.toString(2);
                    isErr = !r.optBoolean("ok", false);
                } else if ("pixel_screening_rule_set".equals(toolName)) {
                    JSONObject r = TelemetryRingDb.get(ctx).upsertScreeningRule(
                            args.optString("pattern", ""),
                            args.optString("action", "allow"),
                            args.optString("note", ""));
                    textOut = r.toString(2);
                    isErr = !r.optBoolean("ok", false);
                } else if ("pixel_telemetry_sync_now".equals(toolName)) {
                    JSONObject r = TelemetryCollector.get(ctx).syncToZimaSync(true);
                    textOut = r.toString(2);
                    isErr = !r.optBoolean("ok", false);
                } else {
                    policyAllowed = false;
                    policyReason = "unknown_tool:" + toolName;
                    textOut = policyReason;
                    isErr = true;
                }

                long dur = System.currentTimeMillis() - callT0;
                TelemetryRingDb.get(ctx).logMcpAudit(tier, toolName, args.toString(), policyAllowed, policyReason, dur);

                JSONObject item = new JSONObject();
                item.put("type", "text");
                item.put("text", textOut);
                JSONArray content = new JSONArray();
                content.put(item);
                JSONObject result = new JSONObject();
                result.put("content", content);
                if (isErr) result.put("isError", true);
                resp.put("result", result);
            } else {
                JSONObject err = new JSONObject();
                err.put("code", -32601);
                err.put("message", "Method not found: " + rpcMethod);
                resp.put("error", err);
            }
        } catch (Exception e) {
            try {
                JSONObject err = new JSONObject();
                err.put("code", -32603);
                err.put("message", e.getMessage());
                resp.put("error", err);
            } catch (Exception ignored) {}
        }
        writeJson(out, 200, resp);
    }

    private static int mcpToolTier(String toolName) {
        if (toolName == null) return 3;
        switch (toolName) {
            case "pixel_inspect":
            case "pixel_status":
            case "pixel_shizuku_status":
            case "pixel_bt_devices":
            case "pixel_location":
            case "pixel_telemetry_query":
            case "pixel_call_log":
            case "pixel_notifications_list":
            case "pixel_messages_list":
            case "pixel_ui_tree":
                return 0;
            default:
                return 1;
        }
    }

    private static JSONObject mcpToolDefMulti(String name, String desc, String[][] fields, String[] reqFields) throws Exception {
        JSONObject t = new JSONObject();
        t.put("name", name);
        t.put("description", desc);
        JSONObject props = new JSONObject();
        for (String[] f : fields) {
            JSONObject prop = new JSONObject();
            prop.put("type", f[1]);
            prop.put("description", f[2]);
            props.put(f[0], prop);
        }
        JSONObject schema = new JSONObject();
        schema.put("type", "object");
        schema.put("properties", props);
        if (reqFields != null && reqFields.length > 0) {
            JSONArray reqArr = new JSONArray();
            for (String rf : reqFields) reqArr.put(rf);
            schema.put("required", reqArr);
        }
        t.put("inputSchema", schema);
        return t;
    }

    private static JSONObject mcpToolDefNoArgs(String name, String desc) throws Exception {
        JSONObject t = new JSONObject();
        t.put("name", name);
        t.put("description", desc);
        JSONObject schema = new JSONObject();
        schema.put("type", "object");
        schema.put("properties", new JSONObject());
        t.put("inputSchema", schema);
        return t;
    }

    private static JSONObject mcpToolDef(String name, String desc, String argName, String argDesc, boolean required) throws Exception {
        JSONObject t = new JSONObject();
        t.put("name", name);
        t.put("description", desc);
        JSONObject props = new JSONObject();
        JSONObject prop = new JSONObject();
        prop.put("type", "string");
        prop.put("description", argDesc);
        props.put(argName, prop);
        JSONObject schema = new JSONObject();
        schema.put("type", "object");
        schema.put("properties", props);
        if (required) {
            JSONArray reqArr = new JSONArray();
            reqArr.put(argName);
            schema.put("required", reqArr);
        }
        t.put("inputSchema", schema);
        return t;
    }

    private static void writeStatusOnly(OutputStream out, int code, String reason) throws IOException {
        String hdr = "HTTP/1.1 " + code + " " + reason + "\r\n"
                + "Content-Length: 0\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private static void writeText(OutputStream out, int code, String text) throws IOException {
        String reason = (code == 200) ? "OK" : ((code == 400) ? "Bad Request" : "Internal Server Error");
        byte[] payload = ((text != null ? text : "") + "\n").getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 " + code + " " + reason + "\r\n"
                + "Content-Type: text/plain; charset=utf-8\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n"
                + "Content-Length: " + payload.length + "\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.write(payload);
        out.flush();
    }
}
