package us.thisness.sovereigndeck.shizuku;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.IBinder;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.xmlpull.v1.XmlPullParser;
import android.util.Xml;

import rikka.shizuku.Shizuku;
import us.thisness.sovereigndeck.BuildConfig;

/**
 * Manages Shizuku UID 2000 (shell) binding and exposes guardrailed, allowlisted privileged
 * Android capabilities to both the Homelab/Antigravity UI and the :1822 bridge API.
 */
public final class ShizukuManager {
    private static final String TAG = "ShizukuMgr";
    public static final int REQUEST_CODE = 18220;

    /**
     * Curated reversible stock bloat allowlist (never touches Play Services, Wallet, Camera, RCS, or Telephony).
     */
    public static final Map<String, String> SAFE_BLOAT_PACKAGES;
    static {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("com.google.android.apps.tips", "Pixel Tips");
        m.put("com.google.android.retaildemo", "Retail Demo Mode");
        m.put("com.verizon.mips.services", "Verizon Carrier Stub");
        m.put("com.verizon.services", "Verizon Services Stub");
        m.put("com.google.android.apps.magazines", "Google News");
        m.put("com.google.android.videos", "Google TV");
        m.put("com.google.android.apps.aiwallpapers", "AI Wallpapers");
        m.put("com.google.android.feedback", "Market Feedback Agent");
        m.put("com.google.android.adservices.api", "Android AdServices");
        SAFE_BLOAT_PACKAGES = Collections.unmodifiableMap(m);
    }

    private static final List<String> SOVEREIGN_DOZE_WHITELIST = Arrays.asList(
            "us.thisness.sovereigndeck",
            "moe.shizuku.privileged.api",
            "com.termux",
            "com.termux.api",
            "com.termux.boot",
            "com.ttxapps.drivesync",
            "com.mobilerun.portal",
            "com.tailscale.ipn",
            "com.android.virtualization.terminal"
    );

    private static volatile ShizukuManager INSTANCE;

    public static ShizukuManager get(Context ctx) {
        if (INSTANCE == null) {
            synchronized (ShizukuManager.class) {
                if (INSTANCE == null) {
                    INSTANCE = new ShizukuManager(ctx.getApplicationContext());
                }
            }
        }
        return INSTANCE;
    }

    private final Context appCtx;
    private volatile IShizukuShellService shellService = null;
    private volatile boolean bindingInProgress = false;
    private volatile String lastError = "";
    private volatile CountDownLatch bindLatch = new CountDownLatch(0);

    private final Shizuku.OnBinderReceivedListener binderReceivedListener = () -> {
        Log.i(TAG, "Shizuku binder received");
        if (hasPermission()) {
            ensureBoundAsync();
        }
    };

    private final Shizuku.OnBinderDeadListener binderDeadListener = () -> {
        Log.w(TAG, "Shizuku binder dead");
        shellService = null;
        bindingInProgress = false;
    };

    private final Shizuku.OnRequestPermissionResultListener permResultListener = (requestCode, grantResult) -> {
        if (requestCode == REQUEST_CODE && grantResult == PackageManager.PERMISSION_GRANTED) {
            Log.i(TAG, "Shizuku permission granted");
            ensureBoundAsync();
        }
    };

    private final ServiceConnection userServiceConn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            if (binder != null && binder.pingBinder()) {
                shellService = IShizukuShellService.Stub.asInterface(binder);
                lastError = "";
                Log.i(TAG, "ShizukuShellUserService connected (UID=" + getServiceUidSafe() + ")");
            }
            bindingInProgress = false;
            bindLatch.countDown();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            shellService = null;
            bindingInProgress = false;
            Log.w(TAG, "ShizukuShellUserService disconnected");
        }
    };

    private ShizukuManager(Context ctx) {
        this.appCtx = ctx;
        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener);
            Shizuku.addBinderDeadListener(binderDeadListener);
            Shizuku.addRequestPermissionResultListener(permResultListener);
        } catch (Throwable t) {
            lastError = "listener_init:" + t.getMessage();
            Log.w(TAG, "Shizuku listener init warning: " + t.getMessage());
        }
    }

    public boolean isShizukuAppInstalled() {
        try {
            appCtx.getPackageManager().getPackageInfo("moe.shizuku.privileged.api", 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public boolean isBinderAlive() {
        try {
            return Shizuku.pingBinder();
        } catch (Throwable t) {
            return false;
        }
    }

    public boolean hasPermission() {
        try {
            if (!Shizuku.pingBinder()) return false;
            if (Shizuku.isPreV11()) return false;
            return Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    public boolean isServiceBound() {
        IShizukuShellService svc = shellService;
        if (svc == null) return false;
        try {
            return svc.asBinder().pingBinder();
        } catch (Throwable t) {
            shellService = null;
            return false;
        }
    }

    public int getServiceUidSafe() {
        IShizukuShellService svc = shellService;
        if (svc == null) return -1;
        try {
            return svc.getUid();
        } catch (Throwable t) {
            return -1;
        }
    }

    public void requestPermission() {
        try {
            if (Shizuku.pingBinder() && !hasPermission()) {
                Shizuku.requestPermission(REQUEST_CODE);
            }
        } catch (Throwable t) {
            lastError = "perm_req:" + t.getMessage();
            Log.w(TAG, "Shizuku.requestPermission failed: " + t.getMessage());
        }
    }

    private Shizuku.UserServiceArgs buildUserServiceArgs() {
        return new Shizuku.UserServiceArgs(new ComponentName(appCtx.getPackageName(), ShizukuShellUserService.class.getName()))
                .daemon(false)
                .processNameSuffix("shizuku_shell")
                .debuggable(BuildConfig.DEBUG)
                .version(BuildConfig.VERSION_CODE);
    }

    public synchronized void ensureBoundAsync() {
        if (isServiceBound() || bindingInProgress) return;
        if (!isBinderAlive() || !hasPermission()) return;
        try {
            bindingInProgress = true;
            bindLatch = new CountDownLatch(1);
            Shizuku.bindUserService(buildUserServiceArgs(), userServiceConn);
        } catch (Throwable t) {
            bindingInProgress = false;
            lastError = "bind:" + t.getMessage();
            bindLatch.countDown();
            Log.w(TAG, "bindUserService failed: " + t.getMessage());
        }
    }

    public boolean ensureBoundSync(long waitMs) {
        if (isServiceBound()) return true;
        if (!isBinderAlive() || !hasPermission()) return false;
        ensureBoundAsync();
        try {
            bindLatch.await(Math.max(500L, waitMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        return isServiceBound();
    }

    public void unbind() {
        try {
            if (isBinderAlive()) {
                Shizuku.unbindUserService(buildUserServiceArgs(), userServiceConn, true);
            }
        } catch (Throwable ignored) {}
        shellService = null;
        bindingInProgress = false;
    }

    private JSONObject execUid2000(String[] cmd, int timeoutSec) {
        JSONObject err = new JSONObject();
        try {
            if (!isBinderAlive()) {
                err.put("ok", false);
                err.put("error", "shizuku_server_offline");
                return err;
            }
            if (!hasPermission()) {
                err.put("ok", false);
                err.put("error", "shizuku_permission_not_granted");
                return err;
            }
            if (!ensureBoundSync(4000L)) {
                err.put("ok", false);
                err.put("error", "shizuku_user_service_bind_timeout");
                return err;
            }
            IShizukuShellService svc = shellService;
            if (svc == null) {
                err.put("ok", false);
                err.put("error", "shizuku_service_null");
                return err;
            }
            String raw = svc.exec(cmd, timeoutSec);
            return new JSONObject(raw);
        } catch (Throwable t) {
            try {
                err.put("ok", false);
                err.put("error", "shizuku_exec_err:" + t.getMessage());
            } catch (Exception ignored) {}
            return err;
        }
    }

    // ==================== STATUS & TELEMETRY ====================

    public JSONObject getSummaryJson() {
        JSONObject j = new JSONObject();
        try {
            boolean alive = isBinderAlive();
            boolean perm = alive && hasPermission();
            boolean bound = perm && isServiceBound();
            j.put("installed", isShizukuAppInstalled());
            j.put("binder_alive", alive);
            j.put("permission_granted", perm);
            j.put("service_bound", bound);
            j.put("uid", bound ? getServiceUidSafe() : -1);
            if (!lastError.isEmpty()) j.put("last_error", lastError);
        } catch (Exception ignored) {}
        return j;
    }

    public JSONObject getStatusJson() {
        JSONObject j = getSummaryJson();
        try {
            j.put("ok", true);
            boolean alive = j.optBoolean("binder_alive", false);
            boolean perm = j.optBoolean("permission_granted", false);
            if (alive) {
                try { j.put("shizuku_version", Shizuku.getVersion()); } catch (Throwable ignored) {}
                try { j.put("shizuku_uid", Shizuku.getUid()); } catch (Throwable ignored) {}
            }
            if (alive && perm && ensureBoundSync(2500L)) {
                j.put("service_bound", true);
                j.put("uid", getServiceUidSafe());
                j.put("tunables", readTunablesSync());
                j.put("bloat", readBloatStatusSync());
                j.put("download_apks", listDownloadApksSync());
            } else {
                j.put("download_apks", listDownloadApksFallback());
            }
        } catch (Exception e) {
            try { j.put("error", e.getMessage()); } catch (Exception ignored) {}
        }
        return j;
    }

    private JSONObject readTunablesSync() {
        JSONObject t = new JSONObject();
        try {
            JSONObject r = execUid2000(new String[]{
                    "sh", "-c",
                    "echo \"ANIM=$(settings get global window_animation_scale)\";" +
                    "echo \"PHANTOM=$(settings get global settings_enable_monitor_phantom_procs)\";" +
                    "echo \"STAY=$(settings get global stay_on_while_plugged_in)\";" +
                    "echo \"MIN_HZ=$(settings get system min_refresh_rate)\";" +
                    "echo \"ADB_WIFI=$(settings get global adb_wifi_enabled)\""
            }, 8);
            String out = r.optString("stdout", "");
            for (String line : out.split("\n")) {
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq).trim();
                String v = line.substring(eq + 1).trim();
                switch (k) {
                    case "ANIM": t.put("anim_scale", "null".equals(v) || v.isEmpty() ? "1.0" : v); break;
                    case "PHANTOM": t.put("phantom_guard_enabled", "false".equalsIgnoreCase(v)); break;
                    case "STAY": t.put("stay_awake", !"0".equals(v) && !"null".equals(v) && !v.isEmpty()); break;
                    case "MIN_HZ": t.put("force_120hz", v.startsWith("120")); break;
                    case "ADB_WIFI": t.put("adb_wifi_enabled", "1".equals(v)); break;
                }
            }
        } catch (Exception ignored) {}
        return t;
    }

    private JSONArray readBloatStatusSync() {
        JSONArray arr = new JSONArray();
        try {
            JSONObject allRes = execUid2000(new String[]{"pm", "list", "packages"}, 10);
            JSONObject disRes = execUid2000(new String[]{"pm", "list", "packages", "-d"}, 10);
            String allOut = allRes.optString("stdout", "");
            String disOut = disRes.optString("stdout", "");
            for (Map.Entry<String, String> e : SAFE_BLOAT_PACKAGES.entrySet()) {
                String pkg = e.getKey();
                String token = "package:" + pkg;
                boolean installed = containsLine(allOut, token);
                boolean disabled = containsLine(disOut, token);
                JSONObject item = new JSONObject();
                item.put("package", pkg);
                item.put("label", e.getValue());
                item.put("installed", installed);
                item.put("frozen", disabled);
                arr.put(item);
            }
        } catch (Exception ignored) {}
        return arr;
    }

    private static boolean containsLine(String multiline, String exactLine) {
        if (multiline == null || multiline.isEmpty()) return false;
        for (String ln : multiline.split("\n")) {
            if (exactLine.equals(ln.trim())) return true;
        }
        return false;
    }

    public JSONArray listDownloadApksSync() {
        JSONArray arr = new JSONArray();
        try {
            JSONObject r = execUid2000(new String[]{
                    "sh", "-c",
                    "for f in /sdcard/Download/*.apk; do [ -f \"$f\" ] && stat -c '%n|%s|%Y' \"$f\"; done"
            }, 8);
            String out = r.optString("stdout", "");
            for (String ln : out.split("\n")) {
                String clean = ln.trim();
                if (clean.isEmpty() || !clean.contains("|")) continue;
                String[] p = clean.split("\\|");
                if (p.length >= 3) {
                    File f = new File(p[0]);
                    JSONObject item = new JSONObject();
                    item.put("name", f.getName());
                    item.put("path", p[0]);
                    item.put("bytes", Long.parseLong(p[1]));
                    item.put("mtime_s", Long.parseLong(p[2]));
                    arr.put(item);
                }
            }
        } catch (Exception ignored) {}
        return arr;
    }

    private JSONArray listDownloadApksFallback() {
        JSONArray arr = new JSONArray();
        try {
            File dl = new File("/sdcard/Download");
            File[] files = dl.listFiles((dir, name) -> name != null && name.toLowerCase(Locale.US).endsWith(".apk"));
            if (files != null) {
                for (File f : files) {
                    JSONObject item = new JSONObject();
                    item.put("name", f.getName());
                    item.put("path", f.getAbsolutePath());
                    item.put("bytes", f.length());
                    item.put("mtime_s", f.lastModified() / 1000L);
                    arr.put(item);
                }
            }
        } catch (Exception ignored) {}
        return arr;
    }

    // ==================== GUARDRAILED PRIVILEGED ACTIONS ====================

    public JSONObject grantSovereignPermissions() {
        StringBuilder script = new StringBuilder();
        for (String pkg : SOVEREIGN_DOZE_WHITELIST) {
            script.append("dumpsys deviceidle whitelist +").append(pkg).append(" >/dev/null 2>&1; ");
        }
        script.append("pm grant us.thisness.sovereigndeck android.permission.WRITE_SECURE_SETTINGS >/dev/null 2>&1; ");
        script.append("pm grant us.thisness.sovereigndeck android.permission.POST_NOTIFICATIONS >/dev/null 2>&1; ");
        script.append("pm grant us.thisness.sovereigndeck android.permission.ACCESS_FINE_LOCATION >/dev/null 2>&1; ");
        script.append("pm grant us.thisness.sovereigndeck android.permission.ACCESS_BACKGROUND_LOCATION >/dev/null 2>&1; ");
        script.append("pm grant us.thisness.sovereigndeck android.permission.READ_CALL_LOG >/dev/null 2>&1; ");
        script.append("pm grant us.thisness.sovereigndeck android.permission.READ_PHONE_STATE >/dev/null 2>&1; ");
        script.append("pm grant us.thisness.sovereigndeck android.permission.READ_PHONE_NUMBERS >/dev/null 2>&1; ");
        script.append("pm grant us.thisness.sovereigndeck android.permission.READ_CONTACTS >/dev/null 2>&1; ");
        script.append("pm grant us.thisness.sovereigndeck android.permission.READ_SMS >/dev/null 2>&1; ");
        script.append("pm grant us.thisness.sovereigndeck android.permission.RECEIVE_SMS >/dev/null 2>&1; ");
        script.append("pm grant us.thisness.sovereigndeck android.permission.SEND_SMS >/dev/null 2>&1; ");
        script.append("pm grant us.thisness.sovereigndeck android.permission.RECEIVE_MMS >/dev/null 2>&1; ");
        script.append("appops set us.thisness.sovereigndeck ACCESS_RESTRICTED_SETTINGS allow >/dev/null 2>&1; ");
        script.append("pm grant us.thisness.sovereigndeck android.permission.RECORD_AUDIO >/dev/null 2>&1; ");
        script.append("pm grant us.thisness.sovereigndeck android.permission.BLUETOOTH_SCAN >/dev/null 2>&1; ");
        script.append("pm grant us.thisness.sovereigndeck android.permission.BLUETOOTH_CONNECT >/dev/null 2>&1; ");
        script.append("appops set us.thisness.sovereigndeck SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1; ");
        script.append("cmd notification allow_listener us.thisness.sovereigndeck/us.thisness.sovereigndeck.bus.SovereignNotificationListener >/dev/null 2>&1; ");
        script.append("appops set com.ttxapps.drivesync MANAGE_EXTERNAL_STORAGE allow >/dev/null 2>&1; ");
        script.append("appops set com.ttxapps.drivesync RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1; ");
        script.append("appops set com.termux RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1; ");
        script.append("appops set com.android.virtualization.terminal MANAGE_EXTERNAL_STORAGE allow >/dev/null 2>&1; ");
        script.append("appops set com.android.virtualization.terminal RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1; ");
        script.append("settings put global settings_enable_monitor_phantom_procs false >/dev/null 2>&1; ");
        script.append("device_config put activity_manager max_phantom_processes 2147483647 >/dev/null 2>&1; ");
        script.append("echo sovereign_perms_applied");
        return execUid2000(new String[]{"sh", "-c", script.toString()}, 20);
    }

    public JSONObject installApkFromDownloads(String filename) {
        return installApkFromDownloads(filename, "");
    }

    public JSONObject installApkFromDownloads(String filename, String launchPkg) {
        JSONObject err = new JSONObject();
        try {
            if (filename == null || filename.trim().isEmpty()) {
                err.put("ok", false);
                err.put("error", "missing_filename");
                return err;
            }
            String clean = filename.trim();
            if (clean.contains("/") || clean.contains("\\") || clean.contains("..") || !clean.toLowerCase(Locale.US).endsWith(".apk")) {
                err.put("ok", false);
                err.put("error", "invalid_apk_filename");
                return err;
            }
            String fullPath = "/sdcard/Download/" + clean;
            JSONObject res = execUid2000(new String[]{"pm", "install", "-r", "-g", fullPath}, 90);
            String out = res.optString("stdout", "");
            boolean installed = res.optBoolean("ok", false) || out.contains("Success");
            res.put("ok", installed);
            res.put("apk", clean);
            if (installed && launchPkg != null && !launchPkg.trim().isEmpty()) {
                JSONObject launchRes = launchPackage(launchPkg.trim());
                res.put("launched", launchRes.optBoolean("ok", false));
                res.put("launch_package", launchPkg.trim());
            }
            return res;
        } catch (Exception e) {
            try { err.put("ok", false); err.put("error", e.getMessage()); } catch (Exception ignored) {}
            return err;
        }
    }

    public JSONObject launchPackage(String pkg) {
        JSONObject err = new JSONObject();
        try {
            String clean = pkg != null ? pkg.trim() : "";
            if (!clean.matches("^[a-zA-Z0-9._]{3,120}$")) {
                err.put("ok", false);
                err.put("error", "invalid_package_name");
                return err;
            }
            JSONObject res = execUid2000(new String[]{
                    "monkey", "-p", clean, "-c", "android.intent.category.LAUNCHER", "1"
            }, 15);
            res.put("package", clean);
            return res;
        } catch (Exception e) {
            try { err.put("ok", false); err.put("error", e.getMessage()); } catch (Exception ignored) {}
            return err;
        }
    }

    private static final Pattern BOUNDS_PATTERN = Pattern.compile("\\[(\\d+),(\\d+)\\]\\[(\\d+),(\\d+)\\]");

    /**
     * F2: Captures the live foreground UI hierarchy (uiautomator) and screenshot (screencap)
     * as UID 2000 and extracts a compact, coordinate-indexed element summary for Antigravity.
     */
    public JSONObject captureScreenSnapshot() {
        JSONObject out = new JSONObject();
        try {
            String xmlPath = "/sdcard/Download/.sd_screen_ui.xml";
            String pngPath = "/sdcard/Download/.sd_screen_cap.png";
            JSONObject r = execUid2000(new String[]{
                    "sh", "-c",
                    "screencap -p " + pngPath + " >/dev/null 2>&1; " +
                    "uiautomator dump " + xmlPath + " >/dev/null 2>&1; " +
                    "cat " + xmlPath + " 2>/dev/null"
            }, 18);
            String xml = r.optString("stdout", "");
            if (xml.isEmpty() && !r.optBoolean("ok", false)) {
                return r;
            }

            String fgPkg = "";
            List<String> lines = new ArrayList<>();
            JSONArray elements = new JSONArray();
            if (!xml.isEmpty()) {
                try {
                    XmlPullParser parser = Xml.newPullParser();
                    parser.setInput(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), "UTF-8");
                    int ev = parser.getEventType();
                    while (ev != XmlPullParser.END_DOCUMENT && elements.length() < 55) {
                        if (ev == XmlPullParser.START_TAG && "node".equals(parser.getName())) {
                            String pkg = parser.getAttributeValue(null, "package");
                            if (fgPkg.isEmpty() && pkg != null && !pkg.isEmpty() && !"com.android.systemui".equals(pkg)) {
                                fgPkg = pkg;
                            }
                            String text = parser.getAttributeValue(null, "text");
                            String desc = parser.getAttributeValue(null, "content-desc");
                            String bounds = parser.getAttributeValue(null, "bounds");
                            boolean clickable = "true".equals(parser.getAttributeValue(null, "clickable"));
                            String label = (text != null && !text.trim().isEmpty()) ? text.trim()
                                    : (desc != null ? desc.trim() : "");
                            if (!label.isEmpty() && bounds != null) {
                                Matcher m = BOUNDS_PATTERN.matcher(bounds);
                                int cx = -1, cy = -1;
                                if (m.find()) {
                                    cx = (Integer.parseInt(m.group(1)) + Integer.parseInt(m.group(3))) / 2;
                                    cy = (Integer.parseInt(m.group(2)) + Integer.parseInt(m.group(4))) / 2;
                                }
                                String cleanLabel = label.replace("\n", " ").trim();
                                if (cleanLabel.length() > 110) cleanLabel = cleanLabel.substring(0, 110) + "…";
                                JSONObject el = new JSONObject();
                                el.put("text", cleanLabel);
                                el.put("x", cx);
                                el.put("y", cy);
                                el.put("clickable", clickable);
                                elements.put(el);
                                lines.add((clickable ? "[btn] " : "- ") + cleanLabel + (cx >= 0 ? " @(" + cx + "," + cy + ")" : ""));
                            }
                        }
                        ev = parser.next();
                    }
                } catch (Exception ignored) {}
            }

            StringBuilder summary = new StringBuilder();
            summary.append("Foreground app: ").append(fgPkg.isEmpty() ? "unknown" : fgPkg);
            summary.append("\nScreenshot: ").append(pngPath);
            summary.append("\nVisible UI elements (").append(lines.size()).append("):\n");
            for (String ln : lines) {
                if (summary.length() > 2800) break;
                summary.append(ln).append('\n');
            }

            out.put("ok", true);
            out.put("foreground_package", fgPkg);
            out.put("screenshot_path", pngPath);
            out.put("element_count", elements.length());
            out.put("elements", elements);
            out.put("summary", summary.toString().trim());
            return out;
        } catch (Exception e) {
            try { out.put("ok", false); out.put("error", e.getMessage()); } catch (Exception ignored) {}
            return out;
        }
    }

    public JSONObject uiTap(int x, int y) {
        if (x < 0 || y < 0 || x > 4096 || y > 4096) {
            JSONObject err = new JSONObject();
            try { err.put("ok", false); err.put("error", "invalid_tap_coords"); } catch (Exception ignored) {}
            return err;
        }
        return execUid2000(new String[]{"input", "tap", String.valueOf(x), String.valueOf(y)}, 8);
    }

    public JSONObject uiSwipe(int x1, int y1, int x2, int y2, int durationMs) {
        int dur = Math.max(50, Math.min(durationMs > 0 ? durationMs : 280, 2000));
        return execUid2000(new String[]{
                "input", "swipe",
                String.valueOf(Math.max(0, Math.min(x1, 4096))),
                String.valueOf(Math.max(0, Math.min(y1, 4096))),
                String.valueOf(Math.max(0, Math.min(x2, 4096))),
                String.valueOf(Math.max(0, Math.min(y2, 4096))),
                String.valueOf(dur)
        }, 8);
    }

    public JSONObject uiText(String text) {
        if (text == null || text.isEmpty() || text.length() > 400) {
            JSONObject err = new JSONObject();
            try { err.put("ok", false); err.put("error", "invalid_text"); } catch (Exception ignored) {}
            return err;
        }
        // Escape spaces for Android input text without shell parsing (argv array)
        String escaped = text.replace(" ", "%s");
        return execUid2000(new String[]{"input", "text", escaped}, 8);
    }

    public JSONObject uiKeyevent(String key) {
        String clean = key != null ? key.trim() : "";
        if (!clean.matches("^[A-Z0-9_]{1,36}$")) {
            JSONObject err = new JSONObject();
            try { err.put("ok", false); err.put("error", "invalid_keyevent"); } catch (Exception ignored) {}
            return err;
        }
        return execUid2000(new String[]{"input", "keyevent", clean}, 8);
    }

    /**
     * F3: Bind Pixel Quick Tap (double-tap back of phone) to launch Antigravity Voice Mode.
     */
    public JSONObject configureQuickTapVoice(boolean enabled) {
        String comp = "us.thisness.sovereigndeck/.AntigravityVoiceLauncher";
        String script = enabled
                ? "settings put secure columbus_enabled 1 && " +
                  "settings put secure columbus_action launch && " +
                  "settings put secure columbus_launch_app '" + comp + "' && " +
                  "settings put secure columbus_launch_app_shortcut '" + comp + "' && echo quick_tap=antigravity_voice"
                : "settings put secure columbus_enabled 0 && echo quick_tap=off";
        return execUid2000(new String[]{"sh", "-c", script}, 10);
    }

    public JSONObject setPackageFrozen(String pkg, boolean freeze) {
        JSONObject err = new JSONObject();
        try {
            if (pkg == null || !SAFE_BLOAT_PACKAGES.containsKey(pkg.trim())) {
                err.put("ok", false);
                err.put("error", "package_not_in_safe_bloat_allowlist");
                return err;
            }
            String clean = pkg.trim();
            String[] cmd = freeze
                    ? new String[]{"pm", "disable-user", "--user", "0", clean}
                    : new String[]{"pm", "enable", clean};
            JSONObject res = execUid2000(cmd, 15);
            res.put("package", clean);
            res.put("frozen", freeze);
            return res;
        } catch (Exception e) {
            try { err.put("ok", false); err.put("error", e.getMessage()); } catch (Exception ignored) {}
            return err;
        }
    }

    public JSONObject setAnimationScale(String scaleStr) {
        String clean = "0.5";
        if ("0".equals(scaleStr) || "0.0".equals(scaleStr)) clean = "0.0";
        else if ("1".equals(scaleStr) || "1.0".equals(scaleStr)) clean = "1.0";
        else if ("0.5".equals(scaleStr)) clean = "0.5";
        return execUid2000(new String[]{
                "sh", "-c",
                "settings put global window_animation_scale " + clean + " && " +
                "settings put global transition_animation_scale " + clean + " && " +
                "settings put global animator_duration_scale " + clean + " && echo scale=" + clean
        }, 10);
    }

    public JSONObject setStayAwake(boolean on) {
        String val = on ? "7" : "0";
        return execUid2000(new String[]{"settings", "put", "global", "stay_on_while_plugged_in", val}, 10);
    }

    public JSONObject setForce120Hz(boolean on) {
        String[] cmd = on
                ? new String[]{"settings", "put", "system", "min_refresh_rate", "120.0"}
                : new String[]{"settings", "delete", "system", "min_refresh_rate"};
        return execUid2000(cmd, 10);
    }

    public JSONObject enablePhantomGuard() {
        return execUid2000(new String[]{
                "sh", "-c",
                "settings put global settings_enable_monitor_phantom_procs false && " +
                "device_config put activity_manager max_phantom_processes 2147483647 && echo phantom_guard=on"
        }, 10);
    }

    public JSONObject setWirelessAdb(boolean on) {
        return execUid2000(new String[]{"settings", "put", "global", "adb_wifi_enabled", on ? "1" : "0"}, 10);
    }

    public JSONObject restrictBackground(String pkg, boolean restricted) {
        JSONObject err = new JSONObject();
        try {
            String clean = pkg != null ? pkg.trim() : "";
            if (!clean.matches("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")) {
                err.put("ok", false);
                err.put("error", "invalid_package_name");
                return err;
            }
            if ("android".equals(clean)
                    || clean.startsWith("com.android.")
                    || "us.thisness.sovereigndeck".equals(clean)
                    || "com.tailscale.ipn".equals(clean)
                    || "moe.shizuku.privileged.api".equals(clean)
                    || "com.google.android.gms".equals(clean)
                    || "com.google.android.dialer".equals(clean)) {
                err.put("ok", false);
                err.put("error", "protected_core_package");
                return err;
            }
            String script = restricted
                    ? "appops set " + clean + " RUN_ANY_IN_BACKGROUND ignore && "
                      + "appops set " + clean + " RUN_IN_BACKGROUND ignore && "
                      + "appops set " + clean + " WAKE_LOCK ignore && "
                      + "am set-standby-bucket " + clean + " restricted && "
                      + "am force-stop " + clean + " && echo bg_restricted=" + clean
                    : "appops set " + clean + " RUN_ANY_IN_BACKGROUND allow && "
                      + "appops set " + clean + " RUN_IN_BACKGROUND allow && "
                      + "appops set " + clean + " WAKE_LOCK allow && "
                      + "am set-standby-bucket " + clean + " active && echo bg_restored=" + clean;
            JSONObject res = execUid2000(new String[]{"sh", "-c", script}, 15);
            res.put("package", clean);
            res.put("restricted", restricted);
            return res;
        } catch (Exception e) {
            try { err.put("ok", false); err.put("error", e.getMessage()); } catch (Exception ignored) {}
            return err;
        }
    }

    public JSONObject runAllowlistedInspect(String target) {
        String t = target != null ? target.trim().toLowerCase(Locale.US) : "storage";
        String cmd;
        int timeoutSec = 25;
        switch (t) {
            case "storage":
                cmd = "df -h /data; echo '---'; du -sh /sdcard/DCIM /sdcard/Download /sdcard/Pictures 2>/dev/null";
                break;
            case "battery":
                cmd = "dumpsys battery | head -n 35";
                break;
            case "top":
                cmd = "top -b -n 1 -m 18 2>/dev/null || ps -ef | head -n 30";
                break;
            case "drivesync":
                cmd = "appops get com.ttxapps.drivesync | grep -iE 'MANAGE_EXTERNAL_STORAGE|RUN_ANY_IN_BACKGROUND|WAKE_LOCK' | head -n 10; ls -lt /sdcard/DCIM/Camera | head -n 8";
                break;
            case "linux_vm":
                cmd = "ls -lh /sdcard/Download/supercharge-pixel-linux.sh /sdcard/Download/pixel-linux-* 2>/dev/null; ps -ef | grep -i crosvm | grep -v grep | head -n 6";
                break;
            case "system_perf":
                cmd = "echo '===IDENTITY==='; getprop ro.product.model; getprop ro.product.device; getprop ro.build.display.id; getprop ro.build.version.release; getprop ro.build.version.security_patch; uptime; cat /proc/loadavg; "
                        + "echo '===CPU-FREQ==='; for c in /sys/devices/system/cpu/cpu*/cpufreq/scaling_cur_freq; do [ -r \"$c\" ] && echo \"$c=$(cat $c)\"; done | head -n 16; "
                        + "echo '===MEMINFO==='; head -n 18 /proc/meminfo; "
                        + "echo '===IO-PSI==='; cat /proc/pressure/io 2>/dev/null; "
                        + "echo '===STORAGE==='; df -h /data /storage/emulated 2>/dev/null; "
                        + "echo '===THERMAL-HAL==='; dumpsys thermalservice | grep -A 45 'Current temperatures from HAL:' | head -n 45; "
                        + "echo '===BATTERY==='; dumpsys battery | head -n 30; "
                        + "echo '===POWER-DOZE==='; dumpsys power | grep -E 'mWakefulness=|mBatteryLevel=|mIsPowered=|mPlugType=|mDeviceIdleMode=|Wake Locks:|PARTIAL_WAKE_LOCK|SCREEN_BRIGHT_WAKE_LOCK|mLastWakeTime|mLastSleepTime' | head -n 30; "
                        + "echo '===TOP-PROCS==='; top -b -n 1 -m 18 2>/dev/null | head -n 26; "
                        + "echo '===MEM-TOP==='; dumpsys meminfo --short 2>/dev/null | grep -A 22 'Total PSS by process:' | head -n 24";
                break;
            case "security_posture":
                cmd = "echo '===SELINUX-VERIFIED-BOOT==='; getenforce; "
                        + "for p in ro.boot.verifiedbootstate ro.boot.vbmeta.device_state ro.boot.flash.locked ro.boot.warranty.sku ro.build.version.security_patch ro.build.type ro.debuggable ro.secure ro.adb.secure; do echo \"$p=$(getprop $p)\"; done; "
                        + "echo '===SETTINGS-POSTURE==='; for k in adb_enabled adb_wifi_enabled development_settings_enabled stay_on_while_plugged_in private_dns_mode private_dns_specifier install_non_market_apps; do echo \"global.$k=$(settings get global $k)\"; done; "
                        + "echo \"secure.enabled_accessibility_services=$(settings get secure enabled_accessibility_services)\"; "
                        + "echo \"secure.enabled_notification_listeners=$(settings get secure enabled_notification_listeners)\"; "
                        + "echo \"secure.lock_screen_show_notifications=$(settings get secure lock_screen_show_notifications)\"; "
                        + "echo '===DEVICE-ADMINS==='; dumpsys device_policy | grep -iE 'Admin:|ActiveAdmins|Owner' | head -n 20; "
                        + "echo '===VPN-ROUTES==='; ip route show table all 2>/dev/null | head -n 25; "
                        + "echo '===SOCKETS==='; ss -tuln 2>/dev/null | head -n 35 || cat /proc/net/tcp /proc/net/tcp6 2>/dev/null | head -n 25; "
                        + "echo '===DANGEROUS-APPOPS==='; dumpsys appops | grep -E 'Package |CAMERA:|RECORD_AUDIO:|FINE_LOCATION:|READ_SMS:|READ_CALL_LOG:|SYSTEM_ALERT_WINDOW:|MANAGE_EXTERNAL_STORAGE:' | grep -B 1 'allow' | head -n 60; "
                        + "echo '===SIDELOADED-3P-PKGS==='; pm list packages -3 -i | grep -v 'installer=com.android.vending' | head -n 45; "
                        + "echo '===TOTAL-3P-COUNT==='; pm list packages -3 | wc -l";
                break;
            case "reliability_logs":
                cmd = "echo '===EXIT-INFO-SUMMARY==='; dumpsys activity exit-info | grep -E 'Package |process=|reason=|description=|timestamp=' | head -n 90; "
                        + "echo '===DROPBOX-RECENT==='; dumpsys dropbox | grep -iE 'crash|anr|wtf|tombstone|watchdog|kernel_panic|lowmem' | tail -n 40; "
                        + "echo '===BATTERYSTATS-TOP==='; dumpsys batterystats | grep -E 'Time on battery|Screen on|Wake lock|Top app|Estimated power use|Capacity:|Computed drain:' | head -n 40; "
                        + "echo '===ALARMS-TOP==='; dumpsys alarm | grep -A 25 'Alarm Stats:' | head -n 30";
                break;
            case "live_logs":
                cmd = "echo '===LOGCAT-CRASH-RECENT==='; logcat -d -b crash -v threadtime -t 40 2>/dev/null; "
                        + "echo '===LOGCAT-MAIN-SYS-WARN-ERR==='; logcat -d -b main,system -v threadtime -t 140 '*:W' 2>/dev/null; "
                        + "echo '===LOGCAT-RADIO-TMOBILE==='; logcat -d -b radio -v threadtime -t 55 2>/dev/null; "
                        + "echo '===LOGCAT-EVENTS-RECENT==='; logcat -d -b events -v threadtime -t 45 2>/dev/null";
                break;
            case "tmobile_cellular":
                cmd = "echo '===TELEPHONY-REGISTRY==='; dumpsys telephony.registry | grep -E 'Phone Id=|mServiceState=|mSignalStrength=|mDataConnectionState=|mCellInfo=|mPreciseDataConnectionStates=|mCallState=|mActiveDataSubId=' | head -n 25; "
                        + "echo '===RADIO-PROPS==='; getprop | grep -iE 'gsm\\.version\\.baseband|gsm\\.operator|gsm\\.network\\.type|gsm\\.sim\\.state|persist\\.radio|ril\\.ecclist|ro\\.carrier|telephony\\.active_modems' | head -n 35; "
                        + "echo '===IMS-TELEPHONY==='; dumpsys phone | grep -iE 'mIms|ImsRegistration|VoLTE|VoNR|Wfc|CarrierConfig|NrState|ServiceState|isUsingCarrierAggregation|DataNetwork|SignalStrength' | tail -n 45; "
                        + "echo '===IMS-SERVICE==='; dumpsys ims 2>/dev/null | head -n 40";
                break;
            case "bluetooth_full":
                cmd = "echo '===BT-HEADER==='; dumpsys bluetooth_manager | head -n 35; "
                        + "echo '===BT-BONDED==='; dumpsys bluetooth_manager | grep -A 90 'Bonded devices:' | head -n 95; "
                        + "echo '===BT-ACTIVE-AUDIO==='; dumpsys bluetooth_manager | grep -iE 'A2dpOffload|BluetoothActiveDeviceManager|Active Device|A2DP:|HEARING_AID|LE_AUDIO|Codec|mCurrentDevice|HeadsetStateMachine' -A 2 | head -n 55; "
                        + "echo '===BT-BLE-SCANNERS-ADV==='; dumpsys bluetooth_manager | grep -iE 'AdvertisingSet|ScanManager|Scanner|GattService|ClientIf|Registered|Regular Scan' -A 2 | head -n 60";
                break;
            case "wifi_network":
                cmd = "echo '===WIFI-ACTIVE==='; dumpsys wifi | grep -E 'mWifiInfo|Wi-Fi is|CurState=|mNetworkInfo|LinkProperties|SSID:|MLO' | head -n 25; "
                        + "echo '===WIFI-SCAN-RESULTS==='; cmd wifi list-scan-results 2>/dev/null | head -n 80; "
                        + "echo '===IP-ADDR==='; ip -4 addr show 2>/dev/null; ip -6 addr show scope global 2>/dev/null | head -n 25; "
                        + "echo '===LAN-NEIGHBORS==='; ip neigh show 2>/dev/null | head -n 45; "
                        + "echo '===CONNECTIVITY==='; dumpsys connectivity | grep -E 'NetworkAgentInfo|PrivateDns|Validated|Active default network|TRANS_VPN|TRANS_WIFI|TRANS_CELLULAR' | head -n 35";
                break;
            case "calls_comms_sensors":
                cmd = "echo '===TELECOM==='; dumpsys telecom | head -n 55; "
                        + "echo '===TELECOM-RECENT-CALLS==='; dumpsys telecom | grep -iE 'Call |CallScreening|InCallService|ConnectionService|DefaultDialer|Analytics|mCalls' | head -n 35; "
                        + "echo '===CALLLOG-COUNT-AND-RECENT==='; content query --uri content://call_log/calls --projection type:duration:date:cached_name --sort 'date DESC' 2>/dev/null | head -n 20; "
                        + "echo '===AUDIO-ROUTES==='; dumpsys audio | grep -iE 'AudioMode|Recording Activity|CommunicationDevice|Active.*Track|Devices:|SCO|A2DP|Bluetooth|Microphone' | head -n 40; "
                        + "echo '===SENSORS-ACTIVE==='; dumpsys sensorservice | grep -E 'Active sensors:|Sensor List:|Connection|total sensors' -A 12 | head -n 45; "
                        + "echo '===LOCATION-ACTIVE==='; dumpsys location | grep -E 'Active Registrations|Last Known Locations|Provider ' -A 6 | head -n 35";
                break;
            case "telemetry_catalog":
                cmd = "echo '===DUMPSYS-SERVICES-COUNT==='; dumpsys -l | wc -l; "
                        + "echo '===DUMPSYS-SERVICES==='; dumpsys -l | tr '\\n' ' '; echo ''; "
                        + "echo '===CMD-SUBCOMMANDS==='; cmd -l 2>/dev/null | tr '\\n' ' '; echo ''; "
                        + "echo '===HW-FEATURES-KEY==='; pm list features | grep -iE 'telephony|ims|wifi|bluetooth|nfc|uwb|sensor|audio|camera|biometric|strongbox|virtualization|satellite' | head -n 45";
                break;
            case "thermal_quick":
                cmd = "dumpsys thermalservice | grep -E 'mName=(VIRTUAL-SKIN|soc_therm|rfpa_therm|battery),' | head -n 10";
                timeoutSec = 8;
                break;
            case "lan_quick":
                cmd = "ip neigh show 2>/dev/null | head -n 30";
                timeoutSec = 8;
                break;
            case "bedtime":
                cmd = "echo '===ZEN-SETTINGS==='; "
                        + "echo \"zen_mode=$(settings get global zen_mode)\"; "
                        + "echo \"zen_mode_config_etag=$(settings get global zen_mode_config_etag)\"; "
                        + "echo \"daltonizer=$(settings get secure accessibility_display_daltonizer_enabled)\"; "
                        + "echo '===DUMPSYS-ZEN==='; "
                        + "dumpsys notification | awk '/Zen Mode:/{flag=1} /mSuppressedEffects=|Zen Log:/{if(flag) exit} flag{print}'";
                timeoutSec = 10;
                break;
            default:
                cmd = "id; getprop ro.product.model; getprop ro.build.display.id; uptime; echo 'targets: system_perf security_posture reliability_logs live_logs tmobile_cellular bluetooth_full wifi_network calls_comms_sensors telemetry_catalog storage battery top drivesync linux_vm bedtime'";
                break;
        }
        return execUid2000(new String[]{"sh", "-c", cmd}, timeoutSec);
    }

    private static final Pattern ZEN_TYPE_BEDTIME_PAT =
            Pattern.compile("(?i)\\btype=(?:3|BEDTIME|TYPE_BEDTIME)\\b");
    private static final Pattern ZEN_RULE_NAME_PAT =
            Pattern.compile("\\bname=([^,\\]]+)");
    private static final Pattern ZEN_RULE_ID_PAT =
            Pattern.compile("\\bid=([^,\\]]+)");
    private static final Pattern ZEN_RULE_PKG_PAT =
            Pattern.compile("\\bpkg=([^,\\]]+)");
    private static final Pattern ZEN_RULE_COND_ID_PAT =
            Pattern.compile("\\bconditionId=([^,\\]]+)");
    private static final Pattern ZEN_RULE_ENABLED_PAT =
            Pattern.compile("(?i)\\benabled=true\\b");
    private static final Pattern ZEN_RULE_SNOOZING_PAT =
            Pattern.compile("(?i)\\bsnoozing=true\\b");
    private static final Pattern ZEN_RULE_OVERRIDE_FALSE_PAT =
            Pattern.compile("(?i)\\bconditionOverride=OVERRIDE_FALSE\\b");
    private static final Pattern ZEN_RULE_OVERRIDE_TRUE_PAT =
            Pattern.compile("(?i)\\bconditionOverride=OVERRIDE_TRUE\\b");
    private static final Pattern ZEN_RULE_ACTIVE_PAT =
            Pattern.compile("(?i)(?:\\bstate=STATE_TRUE\\b|\\bstate=1[,\\]]|\\bisAutomaticActive=true\\b|\\bactive=true\\b)");

    /**
     * Queries Android's authoritative live ZenModeConfig (strictly excluding historical Zen Log entries)
     * via Shizuku UID 2000 to detect whether native Android Bedtime Mode is actively engaged right now.
     */
    public JSONObject queryAndroidBedtimeState() {
        JSONObject out = new JSONObject();
        try {
            JSONObject r = execUid2000(new String[]{
                    "sh", "-c",
                    "echo \"ZEN_MODE=$(settings get global zen_mode)\"; "
                            + "echo \"ZEN_ETAG=$(settings get global zen_mode_config_etag)\"; "
                            + "dumpsys notification | awk '/Zen Mode:/{flag=1} /mSuppressedEffects=|Zen Log:/{if(flag) exit} flag{print}'"
            }, 8);
            if (!r.optBoolean("ok", false)) {
                out.put("ok", false);
                out.put("error", r.optString("error", "shizuku_bedtime_query_failed"));
                return out;
            }
            return parseBedtimeZenDump(r.optString("stdout", ""));
        } catch (Exception e) {
            try {
                out.put("ok", false);
                out.put("error", "bedtime_query_err:" + e.getMessage());
            } catch (Exception ignored) {}
            return out;
        }
    }

    public static JSONObject parseBedtimeZenDump(String raw) {
        JSONObject res = new JSONObject();
        int zenMode = 0;
        String zenEtag = "";
        boolean bedtimeActive = false;
        String matchedRule = "";
        int rulesScanned = 0;
        int bedtimeRulesFound = 0;
        try {
            String fullText = raw != null ? raw : "";
            for (String line : fullText.split("\n")) {
                String trimmed = line.trim();
                if (trimmed.startsWith("ZEN_MODE=")) {
                    String v = trimmed.substring("ZEN_MODE=".length()).trim();
                    try { zenMode = Integer.parseInt(v); } catch (NumberFormatException ignored) {}
                } else if (trimmed.startsWith("ZEN_ETAG=")) {
                    String v = trimmed.substring("ZEN_ETAG=".length()).trim();
                    if (!"null".equalsIgnoreCase(v)) zenEtag = v;
                }
            }

            // Strictly isolate live mConfig (never scan historical Zen Log snapshots or deletedRules)
            String text = fullText;
            int logCut = text.indexOf("Zen Log:");
            if (logCut >= 0) text = text.substring(0, logCut);
            int supCut = text.indexOf("mSuppressedEffects=");
            if (supCut >= 0) text = text.substring(0, supCut);
            int mConfigIdx = text.indexOf("mConfig=ZenModeConfig[");
            if (mConfigIdx >= 0) text = text.substring(mConfigIdx);
            int deletedCut = text.indexOf("deletedRules=");
            if (deletedCut >= 0) text = text.substring(0, deletedCut);

            // Scan every balanced ZenRule[...] block in the live automaticRules / manualRule section
            int idx = 0;
            while (idx < text.length()) {
                int start = text.indexOf("ZenRule[", idx);
                if (start < 0) break;
                int depth = 0;
                int end = start + "ZenRule[".length() - 1;
                for (int i = end; i < text.length(); i++) {
                    char c = text.charAt(i);
                    if (c == '[') depth++;
                    else if (c == ']') {
                        depth--;
                        if (depth == 0) {
                            end = i + 1;
                            break;
                        }
                    }
                }
                if (end <= start) end = Math.min(text.length(), start + 1200);
                String block = text.substring(start, end);
                idx = end;
                rulesScanned++;

                Matcher mName = ZEN_RULE_NAME_PAT.matcher(block);
                String ruleName = mName.find() ? mName.group(1).trim() : "";
                Matcher mId = ZEN_RULE_ID_PAT.matcher(block);
                String ruleId = mId.find() ? mId.group(1).trim() : "";
                Matcher mPkg = ZEN_RULE_PKG_PAT.matcher(block);
                String rulePkg = mPkg.find() ? mPkg.group(1).trim() : "";
                Matcher mCondId = ZEN_RULE_COND_ID_PAT.matcher(block);
                String condId = mCondId.find() ? mCondId.group(1).trim() : "";

                String lowerName = ruleName.toLowerCase(Locale.US);
                String lowerId = ruleId.toLowerCase(Locale.US);
                String lowerCond = condId.toLowerCase(Locale.US);
                String lowerPkg = rulePkg.toLowerCase(Locale.US);

                boolean isBedtimeRule = ZEN_TYPE_BEDTIME_PAT.matcher(block).find()
                        || lowerName.contains("bedtime")
                        || lowerName.contains("sleep")
                        || lowerId.contains("bedtime")
                        || lowerId.contains("wellbeing_bedtime")
                        || lowerId.contains("every_night")
                        || (lowerPkg.contains("wellbeing")
                        && (lowerCond.contains("winddown") || lowerCond.contains("bedtime") || lowerCond.contains("sleep")));

                if (!isBedtimeRule) continue;
                bedtimeRulesFound++;

                boolean enabled = ZEN_RULE_ENABLED_PAT.matcher(block).find();
                boolean snoozing = ZEN_RULE_SNOOZING_PAT.matcher(block).find();
                boolean overrideFalse = ZEN_RULE_OVERRIDE_FALSE_PAT.matcher(block).find();
                boolean overrideTrue = ZEN_RULE_OVERRIDE_TRUE_PAT.matcher(block).find();
                boolean condActive = overrideTrue || ZEN_RULE_ACTIVE_PAT.matcher(block).find();

                if (enabled && !snoozing && !overrideFalse && condActive) {
                    bedtimeActive = true;
                    matchedRule = !ruleName.isEmpty() ? ruleName : (!ruleId.isEmpty() ? ruleId : "Bedtime");
                    break;
                }
            }

            res.put("ok", true);
            res.put("bedtime_active", bedtimeActive);
            res.put("matched_rule", matchedRule);
            res.put("zen_mode", zenMode);
            res.put("zen_etag", zenEtag);
            res.put("rules_scanned", rulesScanned);
            res.put("bedtime_rules_found", bedtimeRulesFound);
        } catch (Exception e) {
            try {
                res.put("ok", false);
                res.put("error", "parse_err:" + e.getMessage());
            } catch (Exception ignored) {}
        }
        return res;
    }

    public JSONObject dispatchAction(JSONObject body) {
        JSONObject err = new JSONObject();
        try {
            String action = body.optString("action", "").trim().toLowerCase(Locale.US);
            switch (action) {
                case "status":
                    return getStatusJson();
                case "grant_sovereign_perms":
                    return grantSovereignPermissions();
                case "list_apks": {
                    JSONObject res = new JSONObject();
                    res.put("ok", true);
                    res.put("apks", listDownloadApksSync());
                    return res;
                }
                case "install_apk":
                    return installApkFromDownloads(
                            body.optString("filename", ""),
                            body.optString("launch_package", "")
                    );
                case "launch_pkg":
                    return launchPackage(body.optString("package", ""));
                case "screen_capture":
                    return captureScreenSnapshot();
                case "ui_tap":
                    return uiTap(body.optInt("x", -1), body.optInt("y", -1));
                case "ui_swipe":
                    return uiSwipe(
                            body.optInt("x1", 540), body.optInt("y1", 1500),
                            body.optInt("x2", 540), body.optInt("y2", 600),
                            body.optInt("duration_ms", 280)
                    );
                case "ui_text":
                    return uiText(body.optString("text", ""));
                case "ui_keyevent":
                    return uiKeyevent(body.optString("key", ""));
                case "set_quick_tap_voice":
                    return configureQuickTapVoice(body.optBoolean("enabled", true));
                case "freeze_pkg":
                    return setPackageFrozen(body.optString("package", ""), true);
                case "unfreeze_pkg":
                    return setPackageFrozen(body.optString("package", ""), false);
                case "set_anim_scale":
                    return setAnimationScale(body.optString("scale", "0.5"));
                case "set_stay_awake":
                    return setStayAwake(body.optBoolean("enabled", false));
                case "set_refresh_120hz":
                    return setForce120Hz(body.optBoolean("enabled", false));
                case "enable_phantom_guard":
                    return enablePhantomGuard();
                case "set_wireless_adb":
                    return setWirelessAdb(body.optBoolean("enabled", true));
                case "restrict_bg":
                    return restrictBackground(body.optString("package", ""), body.optBoolean("restricted", true));
                case "inspect":
                    return runAllowlistedInspect(body.optString("target", "storage"));
                default:
                    err.put("ok", false);
                    err.put("error", "unknown_shizuku_action:" + action);
                    return err;
            }
        } catch (Exception e) {
            try { err.put("ok", false); err.put("error", e.getMessage()); } catch (Exception ignored) {}
            return err;
        }
    }
}
