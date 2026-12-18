package us.thisness.sovereigndeck.beacon;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.admin.DevicePolicyManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertisingSet;
import android.bluetooth.le.AdvertisingSetCallback;
import android.bluetooth.le.AdvertisingSetParameters;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.database.ContentObserver;
import android.graphics.drawable.Icon;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.hardware.TriggerEvent;
import android.hardware.TriggerEventListener;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import us.thisness.sovereigndeck.MainActivity;
import us.thisness.sovereigndeck.R;
import us.thisness.sovereigndeck.data.SovereignClient;
import us.thisness.sovereigndeck.shizuku.ShizukuManager;
import us.thisness.sovereigndeck.telemetry.TelemetryCollector;
import us.thisness.sovereigndeck.voice.SovereignVoiceConnectionService;

public class DeskBeaconService extends Service {
    private static final String TAG = "DeskBeacon";
    private static final String CHANNEL_ID = "deskbeacon_status";
    private static final int NOTIF_ID = 4301;

    private static final String PREFS_NAME = "deskbeacon_prefs";
    private static final String KEY_SLEEP_MODE = "sleep_mode";
    private static final String KEY_SLEEP_MODE_CHANGED_MS = "sleep_mode_changed_ms";
    private static final String KEY_SLEEP_MODE_SOURCE = "sleep_mode_source";
    private static final String KEY_SYNC_ANDROID_BEDTIME = "sync_android_bedtime";
    private static final String KEY_SLEEP_SYNC_LIGHTS = "sleep_sync_lights";
    private static final String KEY_PROXIMAL_PEERS = "proximal_peers";
    private static final String KEY_HMAC_SECRET_HEX = "hmac_secret_hex";
    private static final String KEY_BRIDGE_TOKEN = "bridge_token";

    public static final String ACTION_TOGGLE_PAUSE = "us.thisness.sovereigndeck.TOGGLE_PAUSE";
    public static final String ACTION_RELOAD_CONFIG = "us.thisness.sovereigndeck.RELOAD_CONFIG";
    public static final String ACTION_PROVISION = "us.thisness.sovereigndeck.ACTION_PROVISION";
    public static final String ACTION_TOGGLE_SLEEP_MODE = "us.thisness.sovereigndeck.TOGGLE_SLEEP_MODE";
    public static final String ACTION_SET_SLEEP_MODE = "us.thisness.sovereigndeck.SET_SLEEP_MODE";
    public static final String ACTION_SET_SLEEP_CONFIG = "us.thisness.sovereigndeck.SET_SLEEP_CONFIG";
    public static final String ACTION_CHECK_BEDTIME = "us.thisness.sovereigndeck.CHECK_BEDTIME";
    public static final String ACTION_HEAL_ADB = "us.thisness.sovereigndeck.HEAL_ADB";
    public static final String ACTION_STATUS_UPDATED = "us.thisness.sovereigndeck.BEACON_STATUS_UPDATED";

    // Legacy DeskBeacon intent action aliases for seamless backwards compatibility
    public static final String LEGACY_TOGGLE_PAUSE = "us.thisness.deskbeacon.TOGGLE_PAUSE";
    public static final String LEGACY_RELOAD_CONFIG = "us.thisness.deskbeacon.RELOAD_CONFIG";
    public static final String LEGACY_PROVISION = "us.thisness.deskbeacon.ACTION_PROVISION";
    public static final String LEGACY_TOGGLE_SLEEP_MODE = "us.thisness.deskbeacon.TOGGLE_SLEEP_MODE";
    public static final String LEGACY_SET_SLEEP_MODE = "us.thisness.deskbeacon.SET_SLEEP_MODE";

    public static final String EXTRA_SLEEP_MODE = "sleep_mode";
    public static final String EXTRA_SKIP_SIDE_EFFECTS = "skip_side_effects";
    public static final String EXTRA_SYNC_ANDROID_BEDTIME = "sync_android_bedtime";
    public static final String EXTRA_SLEEP_SYNC_LIGHTS = "sleep_sync_lights";
    public static final String EXTRA_SECRET_HEX = "secret_hex";
    public static final String EXTRA_BRIDGE_TOKEN = "bridge_token";

    public static void start(Context ctx) {
        Intent i = new Intent(ctx, DeskBeaconService.class);
        try {
            ctx.startForegroundService(i);
        } catch (Exception e) {
            Log.e(TAG, "Failed to start foreground service", e);
        }
    }

    public static void toggleSleepMode(Context ctx) {
        Intent i = new Intent(ctx, DeskBeaconService.class);
        i.setAction(ACTION_TOGGLE_SLEEP_MODE);
        try {
            ctx.startForegroundService(i);
        } catch (Exception e) {
            Log.e(TAG, "Failed to send toggle sleep mode", e);
        }
    }

    public static void setSleepMode(Context ctx, boolean active) {
        setSleepMode(ctx, active, false);
    }

    public static void setSleepMode(Context ctx, boolean active, boolean skipSideEffects) {
        Intent i = new Intent(ctx, DeskBeaconService.class);
        i.setAction(ACTION_SET_SLEEP_MODE);
        i.putExtra(EXTRA_SLEEP_MODE, active);
        i.putExtra(EXTRA_SKIP_SIDE_EFFECTS, skipSideEffects);
        try {
            ctx.startForegroundService(i);
        } catch (Exception e) {
            Log.e(TAG, "Failed to send set sleep mode", e);
        }
    }

    public static void setSyncAndroidBedtime(Context ctx, boolean enabled) {
        dpPrefs(ctx).edit().putBoolean(KEY_SYNC_ANDROID_BEDTIME, enabled).apply();
        Intent i = new Intent(ctx, DeskBeaconService.class);
        i.setAction(ACTION_SET_SLEEP_CONFIG);
        i.putExtra(EXTRA_SYNC_ANDROID_BEDTIME, enabled);
        try {
            ctx.startForegroundService(i);
        } catch (Exception e) {
            Log.e(TAG, "Failed to update syncAndroidBedtime", e);
        }
    }

    public static void setSleepSyncLights(Context ctx, boolean enabled) {
        dpPrefs(ctx).edit().putBoolean(KEY_SLEEP_SYNC_LIGHTS, enabled).apply();
        Intent i = new Intent(ctx, DeskBeaconService.class);
        i.setAction(ACTION_SET_SLEEP_CONFIG);
        i.putExtra(EXTRA_SLEEP_SYNC_LIGHTS, enabled);
        try {
            ctx.startForegroundService(i);
        } catch (Exception e) {
            Log.e(TAG, "Failed to update sleepSyncLights", e);
        }
    }

    public static void requestBedtimeCheck(Context ctx) {
        Intent i = new Intent(ctx, DeskBeaconService.class);
        i.setAction(ACTION_CHECK_BEDTIME);
        try {
            ctx.startForegroundService(i);
        } catch (Exception ignored) {}
    }

    public static void togglePause(Context ctx) {
        Intent i = new Intent(ctx, DeskBeaconService.class);
        i.setAction(ACTION_TOGGLE_PAUSE);
        try {
            ctx.startForegroundService(i);
        } catch (Exception e) {
            Log.e(TAG, "Failed to send toggle pause", e);
        }
    }

    public static void reloadConfig(Context ctx) {
        Intent i = new Intent(ctx, DeskBeaconService.class);
        i.setAction(ACTION_RELOAD_CONFIG);
        try {
            ctx.startForegroundService(i);
        } catch (Exception e) {
            Log.e(TAG, "Failed to send reload config", e);
        }
    }

    public static void healWirelessAdb(Context ctx) {
        Intent i = new Intent(ctx, DeskBeaconService.class);
        i.setAction(ACTION_HEAL_ADB);
        try {
            ctx.startForegroundService(i);
        } catch (Exception e) {
            Log.e(TAG, "Failed to send heal adb", e);
        }
    }

    private static SharedPreferences dpPrefs(Context ctx) {
        return ctx.createDeviceProtectedStorageContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static File privateSecretFile(Context ctx) {
        Context dpCtx = ctx.createDeviceProtectedStorageContext();
        return new File(dpCtx.getFilesDir(), "secret.hex");
    }

    private static File privateBridgeTokenFile(Context ctx) {
        Context dpCtx = ctx.createDeviceProtectedStorageContext();
        return new File(dpCtx.getFilesDir(), "bridge_token");
    }

    public static boolean provisionSecret(Context ctx, String hex) {
        if (hex == null) return false;
        String clean = hex.trim();
        byte[] parsed = Protocol.hexToBytes(clean);
        if (parsed == null) return false;
        try {
            dpPrefs(ctx).edit().putString(KEY_HMAC_SECRET_HEX, clean).apply();
            File dest = privateSecretFile(ctx);
            try (FileOutputStream fos = new FileOutputStream(dest)) {
                fos.write((clean + "\n").getBytes(StandardCharsets.UTF_8));
            }
            dest.setReadable(false, false);
            dest.setReadable(true, true);
            dest.setWritable(false, false);
            dest.setWritable(true, true);
            Log.i(TAG, "Provisioned HMAC secret into device-protected storage");
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Failed provisioning HMAC secret", e);
            return false;
        }
    }

    public static boolean provisionBridgeToken(Context ctx, String token) {
        if (token == null) return false;
        String clean = token.trim();
        if (clean.length() < 16) return false;
        try {
            dpPrefs(ctx).edit().putString(KEY_BRIDGE_TOKEN, clean).apply();
            File dest = privateBridgeTokenFile(ctx);
            try (FileOutputStream fos = new FileOutputStream(dest)) {
                fos.write((clean + "\n").getBytes(StandardCharsets.UTF_8));
            }
            dest.setReadable(false, false);
            dest.setReadable(true, true);
            dest.setWritable(false, false);
            dest.setWritable(true, true);
            Log.i(TAG, "Provisioned bridge token into device-protected storage");
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Failed provisioning bridge token", e);
            return false;
        }
    }

    public static boolean isSleepModeActive(Context ctx) {
        return dpPrefs(ctx).getBoolean(KEY_SLEEP_MODE, false);
    }

    public static boolean isSyncAndroidBedtimeEnabled(Context ctx) {
        return dpPrefs(ctx).getBoolean(KEY_SYNC_ANDROID_BEDTIME, true);
    }

    public static boolean isSleepSyncLightsEnabled(Context ctx) {
        return dpPrefs(ctx).getBoolean(KEY_SLEEP_SYNC_LIGHTS, true);
    }

    public static String getSleepModeSource(Context ctx) {
        return dpPrefs(ctx).getString(KEY_SLEEP_MODE_SOURCE, "none");
    }

    public static int getProximalPeerCount(Context ctx) {
        return dpPrefs(ctx).getInt(KEY_PROXIMAL_PEERS, 0);
    }

    public static JSONObject readStatusJson(Context ctx) {
        try {
            File extDir = ctx.getExternalFilesDir(null);
            if (extDir != null) {
                File f = new File(extDir, "status.json");
                if (f.exists()) {
                    return new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static final class PeerState {
        long lastSeenElapsedMs = 0L;
        int lastRssi = -127;
        double emaRssi = -127.0;
        boolean hasRssi = false;
        int flags = 0;
        long verifiedPackets = 0L;

        void record(int rssi, int pktFlags, long nowElapsed) {
            boolean stale = lastSeenElapsedMs == 0L || (nowElapsed - lastSeenElapsedMs) >= 8_000L;
            lastSeenElapsedMs = nowElapsed;
            lastRssi = rssi;
            if (!hasRssi || stale) {
                emaRssi = rssi;
                hasRssi = true;
            } else {
                emaRssi = 0.45 * rssi + 0.55 * emaRssi;
            }
            flags = pktFlags;
            verifiedPackets++;
        }

        boolean isProximal(long nowElapsed, long staleMs, int thresholdDbm) {
            return hasRssi
                    && lastSeenElapsedMs > 0
                    && (nowElapsed - lastSeenElapsedMs) <= staleMs
                    && emaRssi >= thresholdDbm;
        }
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final long serviceStartElapsedMs = SystemClock.elapsedRealtime();
    private byte[] secretKey;

    // Config (overridable via external config.json)
    private boolean enabled = true;
    private int dockUnlockRssiDbm = -78;
    private long peerStaleMs = 20_000L;
    private int extendedTimeoutMs = 86_400_000; // 24 hours
    private int normalTimeoutMs = 5_000;        // 5 seconds
    private long trickleHysteresisMs = 300_000L; // 5 min when >= 98% & stationary
    private boolean keepScreenAwakeFallback = false;
    private boolean forceLockOnUndock = false;   // Opt-in only: dpm.lockNow() enforces PIN & disables biometrics/Extend Unlock
    private String macNodeName = "mac-workstation";
    private String windowsNodeName = "win-workstation";
    private boolean bridgeEnabled = true;
    private int bridgePort = 1822;
    private boolean bridgeBindLan = false;
    private boolean autoHealWirelessAdb = true;
    private String deskSubnetPrefix = "";
    private long lastAdbAutoHealElapsedMs = 0L;
    private String airpodsMac = "";
    private String airpodsName = "AirPods";
    private String bridgeToken = null;
    private DeskBridgeServer bridgeServer;
    private AgyRuntimeManager agyManager;
    private ShizukuManager shizukuManager;
    private TelemetryCollector telemetryCollector;
    private static volatile AgyRuntimeManager activeAgyManager = null;
    private static volatile ShizukuManager activeShizukuManager = null;

    public static AgyRuntimeManager getAgyManager() {
        return activeAgyManager;
    }

    public static ShizukuManager getShizukuManager() {
        return activeShizukuManager;
    }

    // Live device state
    private boolean sleepMode = false;
    private long sleepModeChangedMs = 0L;
    private String sleepModeSource = "none";
    private boolean syncAndroidBedtime = true;
    private boolean sleepSyncLights = true;
    private boolean androidBedtimeActive = false;
    private String androidBedtimeRule = "";
    private boolean bedtimeManualOverride = false;
    private int lastZenMode = 0;
    private String lastZenEtag = "";
    private long lastBedtimePollElapsedMs = 0L;
    private final ExecutorService bedtimeExec = Executors.newSingleThreadExecutor();
    private final AtomicBoolean bedtimeCheckInFlight = new AtomicBoolean(false);
    private ContentObserver zenSettingsObserver;
    private int lastWidgetPeerCount = -1;
    private boolean rawWirelessNow = false;
    private boolean wirelessDocked = false;
    private long trickleHoldUntilElapsedMs = 0L;
    private int batteryLevel = -1;
    private int batteryStatusInt = BatteryManager.BATTERY_STATUS_UNKNOWN;
    private int batteryPluggedInt = 0;
    private int batteryTempTenths = 0;
    private int batteryVoltageMv = 0;
    private int batteryHealthInt = BatteryManager.BATTERY_HEALTH_UNKNOWN;
    private boolean deviceUnlocked = false;
    private boolean screenOn = false;
    private boolean dockUnlockActive = false;
    private boolean advertisingActive = false;
    private boolean advertisingStarting = false;
    private boolean scanningActive = false;
    private int currentScanMode = -1;
    private int lastFlagsSent = -1;
    private long lastBucketSent = -1L;
    private String lastError = "";

    private final PeerState peerMac = new PeerState();
    private final PeerState peerWin = new PeerState();

    private BluetoothManager btManager;
    private BluetoothAdapter btAdapter;
    private BluetoothLeAdvertiser advertiser;
    private BluetoothLeScanner scanner;
    private AdvertisingSet currentAdvSet;
    private KeyguardManager keyguardManager;
    private PowerManager powerManager;
    private DevicePolicyManager dpm;
    private ComponentName adminComponent;
    private SensorManager sensorManager;
    private Sensor sigMotionSensor;

    private final TriggerEventListener sigMotionListener = new TriggerEventListener() {
        @Override
        public void onTrigger(TriggerEvent event) {
            Log.i(TAG, "Significant motion detected during trickle-full hold -> undocking");
            handler.post(() -> {
                if (!rawWirelessNow && wirelessDocked) {
                    trickleHoldUntilElapsedMs = 0L;
                    wirelessDocked = false;
                    evaluateState("motion_undock");
                }
            });
        }
    };

    private final AdvertisingSetCallback advSetCallback = new AdvertisingSetCallback() {
        @Override
        public void onAdvertisingSetStarted(AdvertisingSet advertisingSet, int txPower, int status) {
            advertisingStarting = false;
            if (status == ADVERTISE_SUCCESS) {
                currentAdvSet = advertisingSet;
                advertisingActive = true;
                lastError = "";
                Log.i(TAG, "BLE advertising started (txPower=" + txPower + ")");
                refreshAdvertisement(false);
            } else {
                advertisingActive = false;
                lastError = "adv_start_failed:" + status;
                Log.e(TAG, "BLE advertising start failed: " + status);
            }
            writeStatusJson();
            updateNotification();
        }

        @Override
        public void onAdvertisingSetStopped(AdvertisingSet advertisingSet) {
            advertisingStarting = false;
            advertisingActive = false;
            currentAdvSet = null;
            writeStatusJson();
        }
    };

    private final ScanCallback scanCallback = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, ScanResult result) {
            handleScanResult(result);
        }

        @Override
        public void onBatchScanResults(java.util.List<ScanResult> results) {
            for (ScanResult r : results) handleScanResult(r);
        }

        @Override
        public void onScanFailed(int errorCode) {
            scanningActive = false;
            lastError = "scan_failed:" + errorCode;
            Log.e(TAG, "BLE scan failed: " + errorCode);
            writeStatusJson();
        }
    };

    private final BroadcastReceiver systemReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String action = intent.getAction();
            switch (action) {
                case Intent.ACTION_BATTERY_CHANGED:
                    updateBatteryFromIntent(intent);
                    break;
                case Intent.ACTION_POWER_CONNECTED:
                case Intent.ACTION_POWER_DISCONNECTED:
                    pollBatterySticky();
                    break;
                case Intent.ACTION_USER_PRESENT:
                case Intent.ACTION_USER_UNLOCKED:
                    updateScreenAndLockState();
                    evaluateState("screen_or_lock");
                    if (agyManager != null) {
                        agyManager.onServiceUnlockedOrTick();
                    }
                    break;
                case Intent.ACTION_SCREEN_ON:
                case Intent.ACTION_SCREEN_OFF:
                    updateScreenAndLockState();
                    evaluateState("screen_or_lock");
                    if (Intent.ACTION_SCREEN_ON.equals(action)) {
                        refreshAdvertisement(true);
                    }
                    break;
                case BluetoothAdapter.ACTION_STATE_CHANGED:
                    int st = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR);
                    if (st == BluetoothAdapter.STATE_ON) {
                        handler.postDelayed(() -> {
                            startAdvertising();
                            ensureScanning(true);
                        }, 800);
                    } else if (st == BluetoothAdapter.STATE_OFF || st == BluetoothAdapter.STATE_TURNING_OFF) {
                        stopAdvertising();
                        stopScanning();
                    }
                    break;
                case NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED:
                case NotificationManager.ACTION_NOTIFICATION_POLICY_CHANGED:
                case "android.app.action.AUTOMATIC_ZEN_RULE_STATUS_CHANGED":
                    checkAndroidBedtimeAsync("broadcast_" + action, true);
                    break;
            }
        }
    };

    private final Runnable periodicTick = new Runnable() {
        @Override
        public void run() {
            try {
                ingestSeedSecretIfPresent();
                ingestSeedBridgeTokenIfPresent();
                loadConfig();
                ensureBridgeRunning();
                if (agyManager != null) {
                    agyManager.setBridgeCredentials(bridgeToken, bridgePort);
                    agyManager.onServiceUnlockedOrTick();
                }
                pollBatterySticky();
                updateScreenAndLockState();
                maybePollAndroidBedtimeOnTick();
                evaluateState("tick");
                refreshAdvertisement(false);
                if (telemetryCollector != null) {
                    telemetryCollector.onServiceTick(wirelessDocked, screenOn, batteryLevel, batteryVoltageMv, batteryTempTenths);
                }
                writeStatusJson();
            } catch (Exception e) {
                Log.e(TAG, "Tick error", e);
            }
            handler.postDelayed(this, 5_000L);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        btManager = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
        btAdapter = btManager != null ? btManager.getAdapter() : null;
        keyguardManager = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        powerManager = (PowerManager) getSystemService(POWER_SERVICE);
        dpm = (DevicePolicyManager) getSystemService(DEVICE_POLICY_SERVICE);
        adminComponent = new ComponentName(this, DeskAdminReceiver.class);
        sensorManager = (SensorManager) getSystemService(SENSOR_SERVICE);
        if (sensorManager != null) {
            sigMotionSensor = sensorManager.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION);
        }

        SharedPreferences prefs = dpPrefs(this);
        sleepMode = prefs.getBoolean(KEY_SLEEP_MODE, false);
        sleepModeChangedMs = prefs.getLong(KEY_SLEEP_MODE_CHANGED_MS, 0L);
        sleepModeSource = prefs.getString(KEY_SLEEP_MODE_SOURCE, sleepMode ? "manual" : "none");
        syncAndroidBedtime = prefs.getBoolean(KEY_SYNC_ANDROID_BEDTIME, true);
        sleepSyncLights = prefs.getBoolean(KEY_SLEEP_SYNC_LIGHTS, true);

        createNotificationChannel();
        try {
            startForeground(NOTIF_ID, buildNotification("Starting Homelab Beacon & Bridge..."),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } catch (SecurityException se) {
            lastError = "missing_bt_fgs_perm";
            Log.e(TAG, "Cannot start connectedDevice foreground service without Bluetooth runtime permission", se);
            writeStatusJson();
            stopSelf();
            return;
        }

        ingestSeedSecretIfPresent();
        ingestSeedBridgeTokenIfPresent();
        loadSecret();
        loadBridgeToken();
        loadConfig();
        agyManager = new AgyRuntimeManager(this);
        agyManager.setBridgeCredentials(bridgeToken, bridgePort);
        activeAgyManager = agyManager;
        shizukuManager = ShizukuManager.get(this);
        activeShizukuManager = shizukuManager;
        if (shizukuManager.hasPermission()) {
            shizukuManager.ensureBoundAsync();
        }
        telemetryCollector = TelemetryCollector.get(this);
        telemetryCollector.setShizukuManager(shizukuManager);
        telemetryCollector.start();
        us.thisness.sovereigndeck.bus.SmsMmsSyncEngine.get(this).start();
        SovereignVoiceConnectionService.ensurePhoneAccountRegistered(this);
        initBridgeServer();
        ensureBridgeRunning();
        agyManager.onServiceUnlockedOrTick();
        registerReceivers();
        registerZenSettingsObserver();
        pollBatterySticky();
        updateScreenAndLockState();
        startAdvertising();
        ensureScanning(true);
        evaluateState("startup");
        checkAndroidBedtimeAsync("startup", true);
        writeStatusJson();
        updateNotification();
        SleepToggleWidgetProvider.updateAllWidgets(this);
        SleepModeTileService.requestSync(this);

        handler.postDelayed(periodicTick, 5_000L);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getAction() != null) {
            String action = intent.getAction();
            if (ACTION_TOGGLE_PAUSE.equals(action) || LEGACY_TOGGLE_PAUSE.equals(action)) {
                enabled = !enabled;
                saveConfigOverride("enabled", enabled);
                evaluateState("toggle_pause");
                writeStatusJson();
                updateNotification();
            } else if (ACTION_TOGGLE_SLEEP_MODE.equals(action) || LEGACY_TOGGLE_SLEEP_MODE.equals(action)) {
                applySleepModeChange(!sleepMode, "toggle", true);
            } else if (ACTION_SET_SLEEP_MODE.equals(action) || LEGACY_SET_SLEEP_MODE.equals(action)) {
                boolean target = intent.getBooleanExtra(EXTRA_SLEEP_MODE, false);
                boolean skipEffects = intent.getBooleanExtra(EXTRA_SKIP_SIDE_EFFECTS, false);
                applySleepModeChange(target, "set", !skipEffects);
            } else if (ACTION_SET_SLEEP_CONFIG.equals(action)) {
                if (intent.hasExtra(EXTRA_SYNC_ANDROID_BEDTIME)) {
                    syncAndroidBedtime = intent.getBooleanExtra(EXTRA_SYNC_ANDROID_BEDTIME, true);
                    dpPrefs(this).edit().putBoolean(KEY_SYNC_ANDROID_BEDTIME, syncAndroidBedtime).apply();
                    saveConfigOverride("syncAndroidBedtime", syncAndroidBedtime);
                    if (syncAndroidBedtime) {
                        bedtimeManualOverride = false;
                        checkAndroidBedtimeAsync("config_enabled", true);
                    }
                }
                if (intent.hasExtra(EXTRA_SLEEP_SYNC_LIGHTS)) {
                    sleepSyncLights = intent.getBooleanExtra(EXTRA_SLEEP_SYNC_LIGHTS, true);
                    dpPrefs(this).edit().putBoolean(KEY_SLEEP_SYNC_LIGHTS, sleepSyncLights).apply();
                    saveConfigOverride("sleepSyncLights", sleepSyncLights);
                }
                writeStatusJson();
                updateNotification();
                SleepToggleWidgetProvider.updateAllWidgets(this);
                SleepModeTileService.requestSync(this);
            } else if (ACTION_CHECK_BEDTIME.equals(action)) {
                checkAndroidBedtimeAsync("notif_listener", true);
            } else if (ACTION_HEAL_ADB.equals(action)) {
                if (hasWriteSecureSettings()) {
                    try {
                        Settings.Global.putInt(getContentResolver(), "adb_wifi_enabled", 1);
                        lastAdbAutoHealElapsedMs = SystemClock.elapsedRealtime();
                    } catch (Exception e) {
                        Log.w(TAG, "Manual ADB heal failed: " + e.getMessage());
                    }
                }
                if (bridgeServer != null) {
                    bridgeServer.refreshAdbPortAsync();
                }
                writeStatusJson();
            } else if (ACTION_PROVISION.equals(action) || LEGACY_PROVISION.equals(action)
                    || ACTION_RELOAD_CONFIG.equals(action) || LEGACY_RELOAD_CONFIG.equals(action)) {
                String extraSecret = intent.getStringExtra(EXTRA_SECRET_HEX);
                if (extraSecret != null && !extraSecret.trim().isEmpty()) {
                    provisionSecret(this, extraSecret);
                }
                String extraToken = intent.getStringExtra(EXTRA_BRIDGE_TOKEN);
                if (extraToken != null && !extraToken.trim().isEmpty()) {
                    provisionBridgeToken(this, extraToken);
                }
                ingestSeedSecretIfPresent();
                ingestSeedBridgeTokenIfPresent();
                loadSecret();
                loadBridgeToken();
                loadConfig();
                ensureBridgeRunning();
                if (!advertisingActive) startAdvertising();
                if (!scanningActive) ensureScanning(true);
                refreshAdvertisement(true);
                evaluateState("reload");
                writeStatusJson();
                updateNotification();
                SleepToggleWidgetProvider.updateAllWidgets(this);
                SleepModeTileService.requestSync(this);
            }
        }
        return START_STICKY;
    }

    private void applySleepModeChange(boolean active, String reason) {
        applySleepModeChange(active, reason, true);
    }

    private void applySleepModeChange(boolean active, String reason, boolean runSideEffects) {
        boolean wasActive = sleepMode;
        sleepMode = active;
        sleepModeChangedMs = System.currentTimeMillis();
        boolean fromBedtime = reason != null && reason.startsWith("android_bedtime");
        if (!active && androidBedtimeActive && !fromBedtime) {
            bedtimeManualOverride = true;
        } else if (active) {
            bedtimeManualOverride = false;
        }
        sleepModeSource = active ? (fromBedtime ? "android_bedtime" : (reason != null ? reason : "manual")) : "none";
        dpPrefs(this).edit()
                .putBoolean(KEY_SLEEP_MODE, sleepMode)
                .putLong(KEY_SLEEP_MODE_CHANGED_MS, sleepModeChangedMs)
                .putString(KEY_SLEEP_MODE_SOURCE, sleepModeSource)
                .apply();
        saveConfigOverride("sleepMode", sleepMode);
        Log.i(TAG, "Sleep Mode -> " + sleepMode + " (reason=" + reason
                + ", source=" + sleepModeSource + ", lightsSync=" + sleepSyncLights + ")");

        // Push updated FLAG_SLEEP_MODE over BLE immediately (0 restart gap on AdvertisingSet)
        refreshAdvertisement(true);
        writeStatusJson();
        updateNotification();
        SleepToggleWidgetProvider.updateAllWidgets(this);
        SleepModeTileService.requestSync(this);

        if (runSideEffects && (wasActive != active || "bridge_api".equals(reason))) {
            try {
                SovereignClient.dispatchSleepSideEffectsAsync(
                        getApplicationContext(),
                        active,
                        sleepSyncLights,
                        true,
                        reason != null ? reason : "sleep_mode");
            } catch (Throwable t) {
                Log.w(TAG, "Sleep side-effects dispatch failed: " + t.getMessage());
            }
        }
    }

    private void registerZenSettingsObserver() {
        if (zenSettingsObserver != null) return;
        zenSettingsObserver = new ContentObserver(handler) {
            @Override
            public void onChange(boolean selfChange, Uri uri) {
                checkAndroidBedtimeAsync("settings_observer", true);
            }
        };
        try {
            getContentResolver().registerContentObserver(
                    Settings.Global.getUriFor("zen_mode"), false, zenSettingsObserver);
            getContentResolver().registerContentObserver(
                    Settings.Global.getUriFor("zen_mode_config_etag"), false, zenSettingsObserver);
        } catch (Exception e) {
            Log.w(TAG, "Failed registering Zen ContentObserver: " + e.getMessage());
        }
    }

    private void maybePollAndroidBedtimeOnTick() {
        long nowElapsed = SystemClock.elapsedRealtime();
        String curEtag = "";
        int curZen = lastZenMode;
        try {
            String et = Settings.Global.getString(getContentResolver(), "zen_mode_config_etag");
            if (et != null) curEtag = et;
            curZen = Settings.Global.getInt(getContentResolver(), "zen_mode", 0);
        } catch (Exception ignored) {}
        boolean changed = !curEtag.equals(lastZenEtag) || curZen != lastZenMode;
        boolean periodicDue = lastBedtimePollElapsedMs == 0L || (nowElapsed - lastBedtimePollElapsedMs) >= 30_000L;
        if (changed || periodicDue) {
            checkAndroidBedtimeAsync(changed ? "etag_change" : "periodic_30s", changed);
        }
    }

    private void checkAndroidBedtimeAsync(String trigger, boolean force) {
        if (shizukuManager == null || !shizukuManager.isBinderAlive() || !shizukuManager.hasPermission()) {
            return;
        }
        long nowElapsed = SystemClock.elapsedRealtime();
        if (!force && lastBedtimePollElapsedMs > 0L && (nowElapsed - lastBedtimePollElapsedMs) < 3_000L) {
            return;
        }
        if (!bedtimeCheckInFlight.compareAndSet(false, true)) {
            return;
        }
        bedtimeExec.execute(() -> {
            try {
                JSONObject res = shizukuManager.queryAndroidBedtimeState();
                lastBedtimePollElapsedMs = SystemClock.elapsedRealtime();
                if (res != null && res.optBoolean("ok", false)) {
                    boolean active = res.optBoolean("bedtime_active", false);
                    String rule = res.optString("matched_rule", "");
                    int zenMode = res.optInt("zen_mode", 0);
                    String etag = res.optString("zen_etag", "");
                    handler.post(() -> reconcileAndroidBedtimeState(active, rule, zenMode, etag, trigger));
                }
            } catch (Throwable t) {
                Log.w(TAG, "Android Bedtime check failed (" + trigger + "): " + t.getMessage());
            } finally {
                bedtimeCheckInFlight.set(false);
            }
        });
    }

    private void reconcileAndroidBedtimeState(
            boolean newBedtimeActive,
            String matchedRule,
            int zenMode,
            String etag,
            String trigger
    ) {
        boolean prevBedtime = androidBedtimeActive;
        boolean changed = (prevBedtime != newBedtimeActive)
                || !matchedRule.equals(androidBedtimeRule)
                || (zenMode != lastZenMode);
        androidBedtimeActive = newBedtimeActive;
        androidBedtimeRule = matchedRule != null ? matchedRule : "";
        lastZenMode = zenMode;
        if (etag != null && !etag.isEmpty()) {
            lastZenEtag = etag;
        }

        if (!syncAndroidBedtime) {
            if (changed) writeStatusJson();
            return;
        }

        if (newBedtimeActive) {
            if (!prevBedtime) {
                // Fresh Bedtime activation always clears any prior manual override
                bedtimeManualOverride = false;
            }
            if (!bedtimeManualOverride) {
                if (!sleepMode) {
                    Log.i(TAG, "Android Bedtime Mode active (" + androidBedtimeRule
                            + ", trigger=" + trigger + ") -> enabling Sleep Mode + Lights Off");
                    applySleepModeChange(true, "android_bedtime", true);
                    return;
                } else if (!prevBedtime && !"android_bedtime".equals(sleepModeSource)) {
                    sleepModeSource = "android_bedtime";
                    dpPrefs(this).edit().putString(KEY_SLEEP_MODE_SOURCE, sleepModeSource).apply();
                    changed = true;
                }
            }
        } else {
            bedtimeManualOverride = false;
            if (prevBedtime && sleepMode) {
                Log.i(TAG, "Android Bedtime Mode ended (trigger=" + trigger + ") -> waking & unmuting desk");
                applySleepModeChange(false, "android_bedtime_ended", true);
                return;
            } else if (sleepMode && "android_bedtime".equals(sleepModeSource) && !"startup".equals(trigger)) {
                Log.i(TAG, "Android Bedtime Mode inactive while synced -> clearing Sleep Mode");
                applySleepModeChange(false, "android_bedtime_clear", true);
                return;
            }
        }

        if (changed) {
            writeStatusJson();
            updateNotification();
            SleepToggleWidgetProvider.updateAllWidgets(this);
            SleepModeTileService.requestSync(this);
        }
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(periodicTick);
        if (agyManager != null) {
            agyManager.destroy();
            agyManager = null;
            activeAgyManager = null;
        }
        if (telemetryCollector != null) {
            telemetryCollector.stop();
        }
        us.thisness.sovereigndeck.bus.SmsMmsSyncEngine.get(this).stop();
        if (shizukuManager != null) {
            shizukuManager.unbind();
        }
        if (bridgeServer != null) {
            bridgeServer.destroy();
            bridgeServer = null;
        }
        try { unregisterReceiver(systemReceiver); } catch (Exception ignored) {}
        if (zenSettingsObserver != null) {
            try { getContentResolver().unregisterContentObserver(zenSettingsObserver); } catch (Exception ignored) {}
            zenSettingsObserver = null;
        }
        bedtimeExec.shutdownNow();
        stopAdvertising();
        stopScanning();
        if (dockUnlockActive) {
            applyDockUnlock(false, false);
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void registerReceivers() {
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_BATTERY_CHANGED);
        f.addAction(Intent.ACTION_POWER_CONNECTED);
        f.addAction(Intent.ACTION_POWER_DISCONNECTED);
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_USER_PRESENT);
        f.addAction(Intent.ACTION_USER_UNLOCKED);
        f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        f.addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED);
        f.addAction(NotificationManager.ACTION_NOTIFICATION_POLICY_CHANGED);
        f.addAction("android.app.action.AUTOMATIC_ZEN_RULE_STATUS_CHANGED");
        registerReceiver(systemReceiver, f, Context.RECEIVER_NOT_EXPORTED);
    }

    private void ingestSeedBridgeTokenIfPresent() {
        File extDir = getExternalFilesDir(null);
        if (extDir == null) return;
        File seed = new File(extDir, ".seed_bridge_token");
        if (!seed.exists()) return;
        try {
            String tok = new String(Files.readAllBytes(seed.toPath()), StandardCharsets.UTF_8).trim();
            if (provisionBridgeToken(this, tok)) {
                bridgeToken = tok;
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to ingest seed bridge token", e);
        } finally {
            if (!seed.delete()) {
                Log.w(TAG, "Could not delete seed bridge token file");
            }
        }
    }

    private void loadBridgeToken() {
        SharedPreferences prefs = dpPrefs(this);
        String prefTok = prefs.getString(KEY_BRIDGE_TOKEN, null);
        if (prefTok != null && prefTok.trim().length() >= 16) {
            bridgeToken = prefTok.trim();
            return;
        }
        File f = privateBridgeTokenFile(this);
        if (!f.exists()) return;
        try {
            String tok = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
            if (tok.length() >= 16) {
                bridgeToken = tok;
                prefs.edit().putString(KEY_BRIDGE_TOKEN, tok).apply();
            }
        } catch (Exception e) {
            Log.w(TAG, "Bridge token read error: " + e.getMessage());
        }
    }

    private String batteryStatusString() {
        switch (batteryStatusInt) {
            case BatteryManager.BATTERY_STATUS_CHARGING: return "CHARGING";
            case BatteryManager.BATTERY_STATUS_DISCHARGING: return "DISCHARGING";
            case BatteryManager.BATTERY_STATUS_FULL: return "FULL";
            case BatteryManager.BATTERY_STATUS_NOT_CHARGING: return "NOT_CHARGING";
            default: return "UNKNOWN";
        }
    }

    private String batteryPluggedString() {
        if ((batteryPluggedInt & BatteryManager.BATTERY_PLUGGED_WIRELESS) != 0) return "PLUGGED_WIRELESS";
        if ((batteryPluggedInt & BatteryManager.BATTERY_PLUGGED_AC) != 0) return "PLUGGED_AC";
        if ((batteryPluggedInt & BatteryManager.BATTERY_PLUGGED_USB) != 0) return "PLUGGED_USB";
        if ((batteryPluggedInt & BatteryManager.BATTERY_PLUGGED_DOCK) != 0) return "PLUGGED_DOCK";
        return "UNPLUGGED";
    }

    private String batteryHealthString() {
        switch (batteryHealthInt) {
            case BatteryManager.BATTERY_HEALTH_GOOD: return "GOOD";
            case BatteryManager.BATTERY_HEALTH_OVERHEAT: return "OVERHEAT";
            case BatteryManager.BATTERY_HEALTH_DEAD: return "DEAD";
            case BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE: return "OVER_VOLTAGE";
            case BatteryManager.BATTERY_HEALTH_COLD: return "COLD";
            default: return "UNKNOWN";
        }
    }

    private boolean isChargingNow() {
        return batteryPluggedInt != 0
                || batteryStatusInt == BatteryManager.BATTERY_STATUS_CHARGING
                || batteryStatusInt == BatteryManager.BATTERY_STATUS_FULL;
    }

    private JSONObject buildBatteryJson() throws Exception {
        JSONObject bat = new JSONObject();
        double tempC = Math.round(batteryTempTenths) / 10.0;
        bat.put("percentage", batteryLevel);
        bat.put("level", batteryLevel);
        bat.put("status", batteryStatusString());
        bat.put("plugged", batteryPluggedString());
        bat.put("charging", isChargingNow());
        bat.put("wireless_docked", wirelessDocked);
        bat.put("temperature", tempC);
        if (batteryVoltageMv > 0) {
            bat.put("voltage_mv", batteryVoltageMv);
        }
        bat.put("health", batteryHealthString());
        return bat;
    }

    private JSONObject buildPeerJson(String name, PeerState peer, long nowElapsed) throws Exception {
        JSONObject p = new JSONObject();
        p.put("name", name);
        p.put("proximal", peer.isProximal(nowElapsed, peerStaleMs, dockUnlockRssiDbm));
        p.put("last_rssi", peer.lastRssi);
        p.put("ema_rssi", Math.round(peer.emaRssi * 10.0) / 10.0);
        p.put("age_ms", peer.lastSeenElapsedMs > 0 ? (nowElapsed - peer.lastSeenElapsedMs) : -1);
        p.put("sleep_mode_flag", (peer.flags & Protocol.FLAG_SLEEP_MODE) != 0);
        p.put("packets", peer.verifiedPackets);
        return p;
    }

    private JSONObject buildDeskBeaconTelemetryJson(long nowElapsed) throws Exception {
        JSONObject db = new JSONObject();
        db.put("enabled", enabled);
        db.put("sleep_mode", sleepMode);
        db.put("sleep_mode_source", sleepModeSource);
        db.put("android_bedtime_active", androidBedtimeActive);
        db.put("android_bedtime_rule", androidBedtimeRule);
        db.put("android_bedtime_sync_enabled", syncAndroidBedtime);
        db.put("sleep_sync_lights_enabled", sleepSyncLights);
        db.put("bedtime_manual_override", bedtimeManualOverride);
        db.put("zen_mode", lastZenMode);
        db.put("advertising", advertisingActive);
        db.put("scanning", scanningActive);
        db.put("secret_loaded", secretKey != null);
        db.put("wireless_docked", wirelessDocked);
        db.put("raw_wireless_now", rawWirelessNow);
        db.put("dock_unlock_active", dockUnlockActive);
        db.put("device_unlocked", deviceUnlocked);
        db.put("screen_on", screenOn);
        db.put("device_admin_active", isAdminActive());
        db.put("has_write_secure_settings", hasWriteSecureSettings());
        db.put("mac", buildPeerJson(macNodeName, peerMac, nowElapsed));
        db.put("windows", buildPeerJson(windowsNodeName, peerWin, nowElapsed));
        return db;
    }

    private void initBridgeServer() {
        if (bridgeServer != null) return;
        bridgeServer = new DeskBridgeServer(this, btAdapter, new DeskBridgeServer.ServiceCallbacks() {
            @Override
            public JSONObject buildBridgeStatus() {
                JSONObject o = new JSONObject();
                try {
                    long nowElapsed = SystemClock.elapsedRealtime();
                    double tempC = Math.round(batteryTempTenths) / 10.0;
                    o.put("enabled", enabled);
                    o.put("sleep_mode", sleepMode);
                    o.put("sleep_mode_source", sleepModeSource);
                    o.put("android_bedtime_active", androidBedtimeActive);
                    o.put("android_bedtime_rule", androidBedtimeRule);
                    o.put("android_bedtime_sync_enabled", syncAndroidBedtime);
                    o.put("sleep_sync_lights_enabled", sleepSyncLights);
                    o.put("bedtime_manual_override", bedtimeManualOverride);
                    o.put("zen_mode", lastZenMode);
                    o.put("advertising", advertisingActive);
                    o.put("scanning", scanningActive);
                    o.put("secret_loaded", secretKey != null);
                    o.put("battery_level", batteryLevel);
                    o.put("charging", isChargingNow());
                    o.put("plugged", batteryPluggedString());
                    o.put("battery_status", batteryStatusString());
                    o.put("battery_temp_c", tempC);
                    o.put("wireless_docked", wirelessDocked);
                    o.put("raw_wireless_now", rawWirelessNow);
                    o.put("device_unlocked", deviceUnlocked);
                    o.put("screen_on", screenOn);
                    o.put("wakefulness", screenOn ? "Awake" : "Asleep");
                    o.put("dock_unlock_active", dockUnlockActive);
                    o.put("device_admin_active", isAdminActive());
                    o.put("has_write_secure_settings", hasWriteSecureSettings());
                    o.put("battery", buildBatteryJson());
                    o.put("deskbeacon", buildDeskBeaconTelemetryJson(nowElapsed));
                } catch (Exception ignored) {}
                return o;
            }

            @Override
            public void setSleepModeFromBridge(boolean active, String reason) {
                handler.post(() -> applySleepModeChange(active, reason));
            }

            @Override
            public void toggleSleepModeFromBridge(String reason) {
                handler.post(() -> applySleepModeChange(!sleepMode, reason, true));
            }

            @Override
            public void setSleepConfigFromBridge(Boolean syncBedtime, Boolean syncLights) {
                handler.post(() -> {
                    if (syncBedtime != null) {
                        syncAndroidBedtime = syncBedtime;
                        dpPrefs(DeskBeaconService.this).edit().putBoolean(KEY_SYNC_ANDROID_BEDTIME, syncAndroidBedtime).apply();
                        saveConfigOverride("syncAndroidBedtime", syncAndroidBedtime);
                        if (syncAndroidBedtime) {
                            bedtimeManualOverride = false;
                            checkAndroidBedtimeAsync("bridge_config", true);
                        }
                    }
                    if (syncLights != null) {
                        sleepSyncLights = syncLights;
                        dpPrefs(DeskBeaconService.this).edit().putBoolean(KEY_SLEEP_SYNC_LIGHTS, sleepSyncLights).apply();
                        saveConfigOverride("sleepSyncLights", sleepSyncLights);
                    }
                    writeStatusJson();
                    updateNotification();
                    SleepToggleWidgetProvider.updateAllWidgets(DeskBeaconService.this);
                    SleepModeTileService.requestSync(DeskBeaconService.this);
                });
            }

            @Override
            public boolean isSyncAndroidBedtimeEnabled() {
                return syncAndroidBedtime;
            }

            @Override
            public boolean isSleepSyncLightsEnabled() {
                return sleepSyncLights;
            }

            @Override
            public boolean isSleepModeActive() {
                return sleepMode;
            }

            @Override
            public boolean hasWriteSecureSettings() {
                return DeskBeaconService.this.hasWriteSecureSettings();
            }

            @Override
            public String getConfiguredAirpodsMac() {
                return airpodsMac;
            }

            @Override
            public String getConfiguredAirpodsName() {
                return airpodsName;
            }

            @Override
            public long getServiceStartElapsedMs() {
                return serviceStartElapsedMs;
            }

            @Override
            public AgyRuntimeManager getAgyRuntimeManager() {
                return agyManager;
            }

            @Override
            public ShizukuManager getShizukuManager() {
                return shizukuManager;
            }
        });
    }

    private void ensureBridgeRunning() {
        if (bridgeServer == null) initBridgeServer();
        bridgeServer.configure(bridgeToken, bridgePort, bridgeBindLan);
        bridgeServer.ensureRunningAsync(bridgeEnabled);
    }

    private void ingestSeedSecretIfPresent() {
        File extDir = getExternalFilesDir(null);
        if (extDir == null) return;
        File seed = new File(extDir, ".seed_secret.hex");
        if (!seed.exists()) return;
        try {
            String content = new String(Files.readAllBytes(seed.toPath()), StandardCharsets.UTF_8).trim();
            if (provisionSecret(this, content)) {
                secretKey = Protocol.hexToBytes(content);
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to ingest seed secret", e);
        } finally {
            if (!seed.delete()) {
                Log.w(TAG, "Could not delete seed file");
            }
        }
    }

    private void loadSecret() {
        SharedPreferences prefs = dpPrefs(this);
        String prefHex = prefs.getString(KEY_HMAC_SECRET_HEX, null);
        if (prefHex != null) {
            byte[] parsed = Protocol.hexToBytes(prefHex);
            if (parsed != null) {
                secretKey = parsed;
                if ("missing_secret".equals(lastError)) lastError = "";
                return;
            }
        }
        File f = privateSecretFile(this);
        if (!f.exists()) {
            lastError = "missing_secret";
            return;
        }
        try {
            String hex = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
            secretKey = Protocol.hexToBytes(hex);
            if (secretKey == null) {
                lastError = "invalid_secret_length";
            } else {
                prefs.edit().putString(KEY_HMAC_SECRET_HEX, hex).apply();
                if ("missing_secret".equals(lastError)) lastError = "";
            }
        } catch (Exception e) {
            lastError = "secret_read_err:" + e.getMessage();
        }
    }

    private void loadConfig() {
        File extDir = getExternalFilesDir(null);
        if (extDir == null) return;
        File cfg = new File(extDir, "config.json");
        if (!cfg.exists()) return;
        try {
            String txt = new String(Files.readAllBytes(cfg.toPath()), StandardCharsets.UTF_8);
            JSONObject obj = new JSONObject(txt);
            if (obj.has("enabled")) enabled = obj.getBoolean("enabled");
            if (obj.has("dockUnlockRssiDbm")) dockUnlockRssiDbm = obj.getInt("dockUnlockRssiDbm");
            if (obj.has("peerStaleMs")) peerStaleMs = obj.getLong("peerStaleMs");
            if (obj.has("extendedTimeoutMs")) extendedTimeoutMs = obj.getInt("extendedTimeoutMs");
            if (obj.has("normalTimeoutMs")) normalTimeoutMs = obj.getInt("normalTimeoutMs");
            if (obj.has("trickleHysteresisMs")) trickleHysteresisMs = obj.getLong("trickleHysteresisMs");
            if (obj.has("keepScreenAwakeFallback")) keepScreenAwakeFallback = obj.getBoolean("keepScreenAwakeFallback");
            if (obj.has("forceLockOnUndock")) forceLockOnUndock = obj.getBoolean("forceLockOnUndock");
            if (obj.has("macNodeName")) macNodeName = obj.optString("macNodeName", macNodeName);
            if (obj.has("windowsNodeName")) windowsNodeName = obj.optString("windowsNodeName", windowsNodeName);
            if (obj.has("bridgeEnabled")) bridgeEnabled = obj.getBoolean("bridgeEnabled");
            if (obj.has("bridgePort")) bridgePort = obj.getInt("bridgePort");
            if (obj.has("bridgeBindLan")) bridgeBindLan = obj.getBoolean("bridgeBindLan");
            if (obj.has("autoHealWirelessAdb")) autoHealWirelessAdb = obj.getBoolean("autoHealWirelessAdb");
            if (obj.has("deskSubnetPrefix")) deskSubnetPrefix = obj.optString("deskSubnetPrefix", deskSubnetPrefix);
            if (obj.has("airpodsMac")) airpodsMac = obj.optString("airpodsMac", airpodsMac);
            if (obj.has("airpodsName")) airpodsName = obj.optString("airpodsName", airpodsName);
            if (obj.has("syncAndroidBedtime")) {
                syncAndroidBedtime = obj.getBoolean("syncAndroidBedtime");
                dpPrefs(this).edit().putBoolean(KEY_SYNC_ANDROID_BEDTIME, syncAndroidBedtime).apply();
            }
            if (obj.has("sleepSyncLights")) {
                sleepSyncLights = obj.getBoolean("sleepSyncLights");
                dpPrefs(this).edit().putBoolean(KEY_SLEEP_SYNC_LIGHTS, sleepSyncLights).apply();
            }
        } catch (Exception e) {
            Log.w(TAG, "Invalid config.json: " + e.getMessage());
        }
    }

    private void saveConfigOverride(String key, boolean val) {
        File extDir = getExternalFilesDir(null);
        if (extDir == null) return;
        File cfg = new File(extDir, "config.json");
        try {
            JSONObject obj = cfg.exists()
                    ? new JSONObject(new String(Files.readAllBytes(cfg.toPath()), StandardCharsets.UTF_8))
                    : new JSONObject();
            obj.put(key, val);
            try (FileOutputStream fos = new FileOutputStream(cfg)) {
                fos.write(obj.toString(2).getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed saving config.json", e);
        }
    }

    private void pollBatterySticky() {
        Intent bat = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (bat != null) updateBatteryFromIntent(bat);
    }

    private void updateBatteryFromIntent(Intent intent) {
        int plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
        int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        batteryPluggedInt = plugged;
        batteryStatusInt = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN);
        batteryTempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0);
        batteryVoltageMv = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0);
        batteryHealthInt = intent.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN);

        if (level >= 0 && scale > 0) {
            batteryLevel = (level * 100) / scale;
        }

        boolean newRawWireless = (plugged & BatteryManager.BATTERY_PLUGGED_WIRELESS) != 0;
        long now = SystemClock.elapsedRealtime();

        boolean wasDocked = wirelessDocked;
        if (newRawWireless) {
            rawWirelessNow = true;
            wirelessDocked = true;
            trickleHoldUntilElapsedMs = 0L;
            if (sensorManager != null && sigMotionSensor != null) {
                sensorManager.cancelTriggerSensor(sigMotionListener, sigMotionSensor);
            }
            if (!wasDocked) {
                try {
                    us.thisness.sovereigndeck.bus.EventBusPrefs.onWirelessDockConnected(this);
                } catch (Throwable ignored) {}
            }
        } else {
            boolean wasRaw = rawWirelessNow;
            rawWirelessNow = false;
            if (wasRaw && batteryLevel >= 98 && trickleHysteresisMs > 0) {
                trickleHoldUntilElapsedMs = now + trickleHysteresisMs;
                wirelessDocked = true;
                if (sensorManager != null && sigMotionSensor != null) {
                    sensorManager.requestTriggerSensor(sigMotionListener, sigMotionSensor);
                }
                Log.i(TAG, "Full-battery trickle hold armed (" + (trickleHysteresisMs / 1000) + "s)");
            } else if (wirelessDocked && trickleHoldUntilElapsedMs > 0 && now < trickleHoldUntilElapsedMs) {
                // Still holding stationary at 100%
            } else {
                trickleHoldUntilElapsedMs = 0L;
                wirelessDocked = false;
            }
        }

        evaluateState("battery");
    }

    private void updateScreenAndLockState() {
        if (powerManager != null) {
            screenOn = powerManager.isInteractive();
        }
        if (keyguardManager != null) {
            deviceUnlocked = !keyguardManager.isDeviceLocked();
        }
    }

    private int currentFlags() {
        int f = 0;
        if (wirelessDocked) f |= Protocol.FLAG_WIRELESS_DOCKED;
        if (deviceUnlocked) f |= Protocol.FLAG_DEVICE_UNLOCKED;
        if (screenOn) f |= Protocol.FLAG_SCREEN_ON;
        if (rawWirelessNow) f |= Protocol.FLAG_RAW_WIRELESS;
        if (sleepMode) f |= Protocol.FLAG_SLEEP_MODE;
        return f;
    }

    private AdvertiseData buildAdvertiseData(int flags, long epochSec) {
        byte[] payload = Protocol.buildPayload(secretKey, Protocol.NODE_PHONE, flags, epochSec);
        return new AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .setIncludeTxPowerLevel(false)
                .addServiceUuid(Protocol.SERVICE_UUID)
                .addManufacturerData(Protocol.COMPANY_ID, payload)
                .build();
    }

    private void startAdvertising() {
        if (secretKey == null || btAdapter == null || !btAdapter.isEnabled()) return;
        if (advertisingStarting) return;
        if (checkSelfPermission(android.Manifest.permission.BLUETOOTH_ADVERTISE)
                != PackageManager.PERMISSION_GRANTED) {
            lastError = "missing_bt_advertise_perm";
            return;
        }
        advertiser = btAdapter.getBluetoothLeAdvertiser();
        if (advertiser == null) {
            lastError = "no_ble_advertiser";
            return;
        }
        stopAdvertising();
        advertisingStarting = true;
        long epochSec = System.currentTimeMillis() / 1000L;
        int flags = currentFlags();
        lastFlagsSent = flags;
        lastBucketSent = Protocol.currentBucket(epochSec);

        AdvertisingSetParameters params = new AdvertisingSetParameters.Builder()
                .setLegacyMode(true)
                .setConnectable(false)
                .setScannable(false)
                .setInterval(400) // 250ms (units of 0.625ms)
                .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_MEDIUM)
                .build();

        try {
            advertiser.startAdvertisingSet(params, buildAdvertiseData(flags, epochSec),
                    null, null, null, advSetCallback);
        } catch (Exception e) {
            advertisingStarting = false;
            lastError = "adv_exception:" + e.getMessage();
            Log.e(TAG, "startAdvertisingSet failed", e);
        }
    }

    private void refreshAdvertisement(boolean force) {
        if (secretKey == null || advertisingStarting) return;
        if (!advertisingActive || currentAdvSet == null) {
            if (btAdapter != null && btAdapter.isEnabled()) startAdvertising();
            return;
        }
        long epochSec = System.currentTimeMillis() / 1000L;
        long bucket = Protocol.currentBucket(epochSec);
        int flags = currentFlags();
        if (!force && flags == lastFlagsSent && bucket == lastBucketSent) {
            return;
        }
        lastFlagsSent = flags;
        lastBucketSent = bucket;
        try {
            currentAdvSet.setAdvertisingData(buildAdvertiseData(flags, epochSec));
        } catch (Exception e) {
            Log.w(TAG, "setAdvertisingData failed, restarting", e);
            startAdvertising();
        }
    }

    private void stopAdvertising() {
        if (advertiser != null && currentAdvSet != null) {
            try {
                advertiser.stopAdvertisingSet(advSetCallback);
            } catch (Exception ignored) {}
        }
        currentAdvSet = null;
        advertisingActive = false;
    }

    private void ensureScanning(boolean forceRestart) {
        if (secretKey == null || btAdapter == null || !btAdapter.isEnabled()) return;
        if (checkSelfPermission(android.Manifest.permission.BLUETOOTH_SCAN)
                != PackageManager.PERMISSION_GRANTED) {
            lastError = "missing_bt_scan_perm";
            return;
        }
        int desiredMode = wirelessDocked
                ? ScanSettings.SCAN_MODE_BALANCED
                : ScanSettings.SCAN_MODE_LOW_POWER;
        if (!forceRestart && scanningActive && currentScanMode == desiredMode) return;

        scanner = btAdapter.getBluetoothLeScanner();
        if (scanner == null) return;
        stopScanning();

        ScanFilter filterUuid = new ScanFilter.Builder()
                .setServiceUuid(Protocol.SERVICE_UUID)
                .build();
        ScanFilter filterMfg = new ScanFilter.Builder()
                .setManufacturerData(Protocol.COMPANY_ID, new byte[0])
                .build();
        ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(desiredMode)
                .setReportDelay(0)
                .build();
        try {
            scanner.startScan(java.util.Arrays.asList(filterUuid, filterMfg), settings, scanCallback);
            scanningActive = true;
            currentScanMode = desiredMode;
        } catch (Exception e) {
            scanningActive = false;
            lastError = "scan_exception:" + e.getMessage();
            Log.e(TAG, "startScan failed", e);
        }
    }

    private void stopScanning() {
        if (scanner != null && scanningActive) {
            try {
                scanner.stopScan(scanCallback);
            } catch (Exception ignored) {}
        }
        scanningActive = false;
        currentScanMode = -1;
    }

    private void handleScanResult(ScanResult result) {
        if (secretKey == null || result == null) return;
        ScanRecord rec = result.getScanRecord();
        if (rec == null) return;

        byte[] payload = rec.getManufacturerSpecificData(Protocol.COMPANY_ID);
        if (payload == null) {
            String devName = rec.getDeviceName();
            if (devName == null && result.getDevice() != null) {
                try { devName = result.getDevice().getName(); } catch (SecurityException ignored) {}
            }
            payload = Protocol.decodeLocalName(devName);
        }
        if (payload == null) return;

        long nowEpoch = System.currentTimeMillis() / 1000L;
        Protocol.DecodedPacket pkt = Protocol.verifyPayload(secretKey, payload, nowEpoch);
        if (pkt == null) return;

        long nowElapsed = SystemClock.elapsedRealtime();
        int rssi = result.getRssi();
        if (pkt.nodeId == Protocol.NODE_MAC) {
            peerMac.record(rssi, pkt.flags, nowElapsed);
            if (telemetryCollector != null) telemetryCollector.recordDeskBeaconPeer(macNodeName, peerMac.emaRssi);
        } else if (pkt.nodeId == Protocol.NODE_WINDOWS) {
            peerWin.record(rssi, pkt.flags, nowElapsed);
            if (telemetryCollector != null) telemetryCollector.recordDeskBeaconPeer(windowsNodeName, peerWin.emaRssi);
        } else {
            return;
        }

        evaluateState("ble_peer_" + Protocol.nodeName(pkt.nodeId));
    }

    private boolean hasWriteSecureSettings() {
        return checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS)
                == PackageManager.PERMISSION_GRANTED;
    }

    private boolean isAdminActive() {
        return dpm != null && dpm.isAdminActive(adminComponent);
    }

    private void evaluateState(String reason) {
        long nowElapsed = SystemClock.elapsedRealtime();

        if (!rawWirelessNow && wirelessDocked && trickleHoldUntilElapsedMs > 0
                && nowElapsed >= trickleHoldUntilElapsedMs) {
            trickleHoldUntilElapsedMs = 0L;
            wirelessDocked = false;
        }

        ensureScanning(false);

        boolean macProx = peerMac.isProximal(nowElapsed, peerStaleMs, dockUnlockRssiDbm);
        boolean winProx = peerWin.isProximal(nowElapsed, peerStaleMs, dockUnlockRssiDbm);
        boolean anyLaptopProx = macProx || winProx;

        int peerCount = (macProx ? 1 : 0) + (winProx ? 1 : 0);
        if (peerCount != lastWidgetPeerCount) {
            lastWidgetPeerCount = peerCount;
            dpPrefs(this).edit().putInt(KEY_PROXIMAL_PEERS, peerCount).apply();
            SleepToggleWidgetProvider.updateAllWidgets(this);
        }

        boolean shouldKeepUnlocked = enabled && wirelessDocked && anyLaptopProx;

        if (shouldKeepUnlocked != dockUnlockActive) {
            applyDockUnlock(shouldKeepUnlocked, !shouldKeepUnlocked);
            updateNotification();
            writeStatusJson();
            Log.i(TAG, "DockUnlock -> " + shouldKeepUnlocked
                    + " (reason=" + reason + ", docked=" + wirelessDocked
                    + ", mac=" + macProx + ", win=" + winProx + ")");
        } else if (shouldKeepUnlocked) {
            ensureExtendedSettingApplied();
        }

        if (shouldKeepUnlocked && autoHealWirelessAdb) {
            maybeAutoHealWirelessAdb(nowElapsed);
        }

        refreshAdvertisement(false);
    }

    private void maybeAutoHealWirelessAdb(long nowElapsed) {
        if (!hasWriteSecureSettings()) return;
        if (lastAdbAutoHealElapsedMs > 0 && (nowElapsed - lastAdbAutoHealElapsedMs) < 30_000L) return;
        try {
            int adbWifi = Settings.Global.getInt(getContentResolver(), "adb_wifi_enabled", 0);
            if (adbWifi == 1) return;
            String lanIp = DeskBridgeServer.findSiteLocalIpv4();
            if (lanIp.isEmpty()) return;
            if (!deskSubnetPrefix.isEmpty() && !lanIp.startsWith(deskSubnetPrefix)) return;
            lastAdbAutoHealElapsedMs = nowElapsed;
            Settings.Global.putInt(getContentResolver(), "adb_wifi_enabled", 1);
            Log.i(TAG, "Auto-healed Wireless Debugging (adb_wifi_enabled=1) on " + lanIp);
        } catch (Exception e) {
            Log.w(TAG, "Auto-heal adb_wifi_enabled failed: " + e.getMessage());
        }
    }

    private void ensureExtendedSettingApplied() {
        if (!hasWriteSecureSettings()) return;
        try {
            int cur = Settings.Secure.getInt(getContentResolver(), "lock_screen_lock_after_timeout", -1);
            if (cur != extendedTimeoutMs) {
                Settings.Secure.putInt(getContentResolver(), "lock_screen_lock_after_timeout", extendedTimeoutMs);
            }
            if (keepScreenAwakeFallback) {
                int stay = Settings.Global.getInt(getContentResolver(), Settings.Global.STAY_ON_WHILE_PLUGGED_IN, 0);
                if (stay != 4) {
                    Settings.Global.putInt(getContentResolver(), Settings.Global.STAY_ON_WHILE_PLUGGED_IN, 4);
                }
            }
        } catch (Exception e) {
            lastError = "settings_write_err:" + e.getMessage();
        }
    }

    private void applyDockUnlock(boolean active, boolean lockIfScreenOff) {
        if (!hasWriteSecureSettings()) {
            lastError = "missing_write_secure_settings";
            dockUnlockActive = false;
            return;
        }
        try {
            if (active) {
                Settings.Secure.putInt(getContentResolver(),
                        "lock_screen_lock_after_timeout", extendedTimeoutMs);
                if (keepScreenAwakeFallback) {
                    Settings.Global.putInt(getContentResolver(),
                            Settings.Global.STAY_ON_WHILE_PLUGGED_IN, 4);
                }
                dockUnlockActive = true;
            } else {
                Settings.Secure.putInt(getContentResolver(),
                        "lock_screen_lock_after_timeout", normalTimeoutMs);
                if (keepScreenAwakeFallback) {
                    Settings.Global.putInt(getContentResolver(),
                            Settings.Global.STAY_ON_WHILE_PLUGGED_IN, 0);
                }
                dockUnlockActive = false;
                if (forceLockOnUndock && lockIfScreenOff && powerManager != null && !powerManager.isInteractive() && isAdminActive()) {
                    Log.i(TAG, "Screen is off on undock/departure (forceLockOnUndock=true) -> dpm.lockNow()");
                    dpm.lockNow();
                }
            }
        } catch (Exception e) {
            lastError = "apply_err:" + e.getMessage();
            Log.e(TAG, "applyDockUnlock failed", e);
        }
    }

    private void createNotificationChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "DeskBeacon & Bridge Status", NotificationManager.IMPORTANCE_MIN);
        ch.setShowBadge(false);
        ch.setSound(null, null);
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(
                this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Intent sleepIntent = new Intent(this, DeskBeaconService.class);
        sleepIntent.setAction(ACTION_TOGGLE_SLEEP_MODE);
        PendingIntent sleepPi = PendingIntent.getForegroundService(
                this, 1, sleepIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification.Action sleepAction = new Notification.Action.Builder(
                Icon.createWithResource(this, sleepMode ? R.drawable.ic_sleep_active : R.drawable.ic_sleep_moon),
                sleepMode ? "Wake & Unmute" : "Display Off & Mute",
                sleepPi).build();

        return new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle(sleepMode ? "Homelab · Displays Off & Muted" : "Homelab · Beacon & Bridge")
                .setContentText(text)
                .setSmallIcon(sleepMode ? R.drawable.ic_sleep_active : android.R.drawable.stat_sys_data_bluetooth)
                .setOngoing(true)
                .setContentIntent(pi)
                .addAction(sleepAction)
                .build();
    }

    private void updateNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        long now = SystemClock.elapsedRealtime();
        StringBuilder sb = new StringBuilder();
        if (sleepMode) {
            if ("android_bedtime".equals(sleepModeSource)) {
                sb.append(sleepSyncLights
                        ? "Android Bedtime · Displays off, muted & lights off"
                        : "Android Bedtime · Displays off & muted");
            } else {
                sb.append(sleepSyncLights
                        ? "Displays off, muted & lights off · Tap Wake"
                        : "Displays off & muted · Tap Wake & Unmute");
            }
        } else if (!enabled) {
            sb.append("Paused");
        } else if (dockUnlockActive) {
            sb.append("Docked · Stay Unlocked");
        } else if (wirelessDocked) {
            sb.append("Docked · Waiting for laptop BLE");
        } else {
            sb.append("Beacon Active");
        }
        if (peerMac.isProximal(now, peerStaleMs, dockUnlockRssiDbm)) {
            sb.append(String.format(Locale.US, " · %s %.0f dBm", macNodeName, peerMac.emaRssi));
        }
        if (peerWin.isProximal(now, peerStaleMs, dockUnlockRssiDbm)) {
            sb.append(String.format(Locale.US, " · %s %.0f dBm", windowsNodeName, peerWin.emaRssi));
        }
        nm.notify(NOTIF_ID, buildNotification(sb.toString()));
    }

    private void writeStatusJson() {
        File extDir = getExternalFilesDir(null);
        if (extDir == null) return;
        long nowElapsed = SystemClock.elapsedRealtime();
        try {
            JSONObject obj = new JSONObject();
            obj.put("timestamp_ms", System.currentTimeMillis());
            obj.put("app", "Homelab");
            obj.put("version", DeskBridgeServer.VERSION);
            obj.put("uptime_seconds", Math.round(Math.max(0L, nowElapsed - serviceStartElapsedMs) / 100.0) / 10.0);
            obj.put("enabled", enabled);
            obj.put("sleep_mode", sleepMode);
            obj.put("sleep_mode_changed_ms", sleepModeChangedMs);
            obj.put("sleep_mode_source", sleepModeSource);
            obj.put("android_bedtime_active", androidBedtimeActive);
            obj.put("android_bedtime_rule", androidBedtimeRule);
            obj.put("android_bedtime_sync_enabled", syncAndroidBedtime);
            obj.put("sleep_sync_lights_enabled", sleepSyncLights);
            obj.put("bedtime_manual_override", bedtimeManualOverride);
            obj.put("zen_mode", lastZenMode);
            obj.put("secret_loaded", secretKey != null);
            obj.put("advertising", advertisingActive);
            obj.put("scanning", scanningActive);
            obj.put("has_write_secure_settings", hasWriteSecureSettings());
            obj.put("device_admin_active", isAdminActive());
            obj.put("battery_level", batteryLevel);
            obj.put("battery_temp_c", Math.round(batteryTempTenths) / 10.0);
            obj.put("charging", isChargingNow());
            obj.put("raw_wireless_now", rawWirelessNow);
            obj.put("wireless_docked", wirelessDocked);
            obj.put("trickle_hold_active", trickleHoldUntilElapsedMs > nowElapsed);
            obj.put("device_unlocked", deviceUnlocked);
            obj.put("screen_on", screenOn);
            obj.put("dock_unlock_active", dockUnlockActive);
            obj.put("dock_unlock_rssi_threshold", dockUnlockRssiDbm);
            obj.put("extended_timeout_ms", extendedTimeoutMs);
            obj.put("normal_timeout_ms", normalTimeoutMs);
            obj.put("keep_screen_awake_fallback", keepScreenAwakeFallback);
            obj.put("force_lock_on_undock", forceLockOnUndock);
            obj.put("current_lock_after_timeout_ms",
                    Settings.Secure.getInt(getContentResolver(), "lock_screen_lock_after_timeout", -1));
            obj.put("bridge_running", bridgeServer != null && bridgeServer.isRunning());
            obj.put("bridge_bind_ip", bridgeServer != null ? bridgeServer.getBoundIp() : "");
            obj.put("bridge_port", bridgePort);
            obj.put("bridge_token_loaded", bridgeServer != null && bridgeServer.isTokenLoaded());
            obj.put("bridge_overlay_granted", bridgeServer != null && bridgeServer.hasOverlayPermission());
            obj.put("bridge_error", bridgeServer != null ? bridgeServer.getLastError() : "");
            obj.put("adb_wifi_enabled", bridgeServer != null && bridgeServer.isAdbWifiEnabled());
            obj.put("adb_tls_port", bridgeServer != null ? bridgeServer.getQuickAdbTlsPort() : -1);
            obj.put("last_error", lastError);
            obj.put("mac", buildPeerJson(macNodeName, peerMac, nowElapsed));
            obj.put("windows", buildPeerJson(windowsNodeName, peerWin, nowElapsed));

            File f = new File(extDir, "status.json");
            try (FileOutputStream fos = new FileOutputStream(f)) {
                fos.write(obj.toString(2).getBytes(StandardCharsets.UTF_8));
            }
            sendBroadcast(new Intent(ACTION_STATUS_UPDATED).setPackage(getPackageName()));
        } catch (Exception e) {
            Log.w(TAG, "writeStatusJson error", e);
        }
    }
}
