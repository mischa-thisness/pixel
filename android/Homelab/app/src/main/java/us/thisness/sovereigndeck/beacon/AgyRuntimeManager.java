package us.thisness.sovereigndeck.beacon;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;
import android.os.UserManager;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Zero-Termux native Antigravity CLI (`libagy.so`) supervisor embedded in SovereignDeck.
 *
 * Android 10-17 W^X / SELinux permits execve() of native ELF executables packaged in
 * jniLibs/arm64-v8a/libagy.so (extracted to nativeLibraryDir via useLegacyPackaging=true).
 * Runs inside DeskBeaconService's always-on Foreground Service, survives reboots via
 * BootReceiver + ACTION_USER_UNLOCKED, and injects SovereignDeck's local :1822 hardware
 * bridge env vars (GPS, TTS, notifications, clipboard, Bluetooth, system controls).
 */
public final class AgyRuntimeManager {
    private static final String TAG = "AgyRuntime";
    private static final String PREFS_NAME = "sovereigndeck_agy_prefs";
    private static final String KEY_AUTOSTART = "agy_autostart";
    private static final String KEY_DEFAULT_MODEL = "agy_default_model";
    public static final String DEFAULT_MODEL_LABEL = "Gemini 4 Neon (XHigh)";
    private static final int MAX_LOG_LINES = 50;
    private static final Pattern URL_PATTERN = Pattern.compile("(https://[A-Za-z0-9._~:/?#\\[\\]@!$&'()*+,;=%-]+)");
    private static final Pattern ACCOUNT_PATTERN = Pattern.compile("Signed in as\\s+([^\\s(]+@[^\\s(]+)", Pattern.CASE_INSENSITIVE);

    private final Context appCtx;
    private final ExecutorService bgExec = Executors.newCachedThreadPool();
    private final Deque<String> recentLogs = new ArrayDeque<>();
    private final Object daemonLock = new Object();
    private final Object authLock = new Object();

    private volatile String cachedVersion = "";
    private volatile boolean authenticated = false;
    private volatile String signedInAccount = "";
    private volatile double weeklyLeftPct = -1.0;
    private volatile double fiveHLeftPct = -1.0;
    private volatile String weeklyReset = "";
    private volatile long lastAuthCheckMs = 0L;
    private volatile long lastUsageCheckMs = 0L;
    private volatile String lastError = "";
    private volatile String pendingAuthUrl = "";
    private volatile String bridgeToken = "";
    private volatile int bridgePort = 1822;

    private Process daemonProc = null;
    private volatile long daemonStartedAtMs = 0L;
    private volatile long nextRestartAllowedMs = 0L;
    private volatile int consecutiveFailures = 0;
    private volatile boolean desiredRunning = true;

    private Process authProc = null;
    private OutputStream authStdin = null;

    public AgyRuntimeManager(Context ctx) {
        this.appCtx = ctx.getApplicationContext();
    }

    public void setBridgeCredentials(String token, int port) {
        this.bridgeToken = token != null ? token.trim() : "";
        this.bridgePort = (port >= 1024 && port <= 65535) ? port : 1822;
    }

    public boolean isUserUnlocked() {
        try {
            UserManager um = (UserManager) appCtx.getSystemService(Context.USER_SERVICE);
            return um == null || um.isUserUnlocked();
        } catch (Exception e) {
            return true;
        }
    }

    public File getBinaryFile() {
        String libDir = appCtx.getApplicationInfo().nativeLibraryDir;
        if (libDir == null || libDir.isEmpty()) return null;
        return new File(libDir, "libagy.so");
    }

    public boolean isBinaryPresent() {
        File bin = getBinaryFile();
        return bin != null && bin.isFile() && bin.canExecute();
    }

    private File getHomeDir() {
        File dir = new File(appCtx.getFilesDir(), "agy-home");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private File getTmpDir() {
        File dir = new File(appCtx.getCacheDir(), "agy-tmp");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private File getWorkspaceDir() {
        File dir = new File(getHomeDir(), "workspace");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private SharedPreferences cePrefs() {
        return appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public boolean isAutostartEnabled() {
        if (!isUserUnlocked()) return true;
        return cePrefs().getBoolean(KEY_AUTOSTART, true);
    }

    public void setAutostartEnabled(boolean enabled) {
        desiredRunning = enabled;
        if (isUserUnlocked()) {
            cePrefs().edit().putBoolean(KEY_AUTOSTART, enabled).apply();
        }
    }

    public String getConfiguredModelLabel() {
        if (!isUserUnlocked()) return DEFAULT_MODEL_LABEL;
        String val = cePrefs().getString(KEY_DEFAULT_MODEL, DEFAULT_MODEL_LABEL);
        return (val != null && !val.trim().isEmpty()) ? val.trim() : DEFAULT_MODEL_LABEL;
    }

    public JSONObject setModelConfigSync(String modelLabel, boolean restartDaemon) {
        JSONObject res = new JSONObject();
        try {
            if (!isUserUnlocked()) {
                res.put("ok", false);
                res.put("error", "device_locked_direct_boot");
                return res;
            }
            String clean = (modelLabel != null && !modelLabel.trim().isEmpty())
                    ? modelLabel.trim()
                    : getConfiguredModelLabel();
            cePrefs().edit().putString(KEY_DEFAULT_MODEL, clean).apply();
            ensureHomeScaffold();
            // Force-update model in agy-cli settings.json
            File settingsFile = new File(getHomeDir(), ".gemini/antigravity-cli/settings.json");
            JSONObject sObj = readJsonFileOrEmpty(settingsFile);
            sObj.put("model", clean);
            writeUtf8File(settingsFile, sObj.toString(2) + "\n");
            if (restartDaemon && isDaemonRunning()) {
                stopDaemonSync();
                startDaemonSync();
            }
            res.put("ok", true);
            res.put("default_model", clean);
            res.put("daemon_restarted", restartDaemon);
            res.put("status", getStatusJson());
        } catch (Exception e) {
            try {
                res.put("ok", false);
                res.put("error", e.getMessage());
            } catch (Exception ignored) {}
        }
        return res;
    }

    private static JSONObject readJsonFileOrEmpty(File f) {
        try {
            if (f != null && f.isFile()) {
                try (InputStream is = new java.io.FileInputStream(f)) {
                    String raw = readAllBounded(is, 65_536).trim();
                    if (raw.startsWith("{")) return new JSONObject(raw);
                }
            }
        } catch (Exception ignored) {}
        return new JSONObject();
    }

    private static void writeUtf8File(File f, String content) throws Exception {
        File parent = f.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private void appendLog(String line) {
        if (line == null) return;
        String clean = line.trim();
        if (clean.isEmpty()) return;
        synchronized (recentLogs) {
            while (recentLogs.size() >= MAX_LOG_LINES) {
                recentLogs.removeFirst();
            }
            recentLogs.addLast(clean);
        }
        Matcher m = URL_PATTERN.matcher(clean);
        if (m.find()) {
            String url = m.group(1);
            if (url != null && (url.contains("accounts.google.com") || url.contains("antigravity.google"))) {
                pendingAuthUrl = url;
            }
        }
    }

    private void ensureHomeScaffold() {
        if (!isUserUnlocked()) return;
        File home = getHomeDir();
        new File(home, ".config").mkdirs();
        new File(home, ".cache").mkdirs();
        new File(home, ".gemini/config").mkdirs();
        new File(home, ".gemini/antigravity-cli").mkdirs();
        getTmpDir();
        getWorkspaceDir();

        // Seed minimal Antigravity CLI config naming this node from provisioned self_peer_name
        String selfPeer = us.thisness.sovereigndeck.data.MeshStateStore.getSelfPeerName(appCtx);
        File cfgFile = new File(home, ".gemini/config/config.json");
        if (!cfgFile.exists()) {
            try {
                JSONObject cfg = new JSONObject();
                JSONObject us = new JSONObject();
                us.put("cliRemoteControlHostname", selfPeer);
                us.put("remoteControlHostname", selfPeer);
                us.put("remoteControlEnabled", true);
                cfg.put("userSettings", us);
                writeUtf8File(cfgFile, cfg.toString(2) + "\n");
            } catch (Exception e) {
                Log.w(TAG, "Failed seeding agy config.json: " + e.getMessage());
            }
        }

        // Seed/merge Antigravity CLI settings.json (default model label + headless tool allowlist)
        File settingsFile = new File(home, ".gemini/antigravity-cli/settings.json");
        try {
            JSONObject sObj = readJsonFileOrEmpty(settingsFile);
            boolean changed = false;
            String curModel = sObj.optString("model", "").trim();
            if (curModel.isEmpty()) {
                sObj.put("model", getConfiguredModelLabel());
                changed = true;
            }
            JSONObject perms = sObj.optJSONObject("permissions");
            if (perms == null) {
                perms = new JSONObject();
                sObj.put("permissions", perms);
                changed = true;
            }
            JSONArray allow = perms.optJSONArray("allow");
            if (allow == null) {
                allow = new JSONArray();
                perms.put("allow", allow);
                changed = true;
            }
            String[] requiredAllows = new String[]{
                    "command(*)",
                    "read_file(*)",
                    "list_dir(*)",
                    "find_by_name(*)",
                    "grep_search(*)",
                    "mcp(sovereigndeck/*)",
                    "mcp(messages-mesh/*)",
                    "write_file(" + home.getAbsolutePath() + "/*)"
            };
            for (String rule : requiredAllows) {
                boolean present = false;
                for (int i = 0; i < allow.length(); i++) {
                    if (rule.equals(allow.optString(i))) {
                        present = true;
                        break;
                    }
                }
                if (!present) {
                    allow.put(rule);
                    changed = true;
                }
            }
            if (changed || !settingsFile.exists()) {
                writeUtf8File(settingsFile, sObj.toString(2) + "\n");
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed seeding agy settings.json: " + e.getMessage());
        }

        // Create W^X-compliant bash -> /system/bin/sh symlink so libagy.so run_command works on Android
        File binDir = new File(home, "bin");
        if (!binDir.exists()) binDir.mkdirs();
        File bashLink = new File(binDir, "bash");
        try {
            if (!bashLink.exists()) {
                android.system.Os.symlink("/system/bin/sh", bashLink.getAbsolutePath());
            }
        } catch (Throwable e) {
            Log.w(TAG, "Failed creating bash symlink: " + e.getMessage());
        }

        // Seed native Streamable HTTP MCP config for on-device SovereignDeck tools
        if (bridgeToken != null && !bridgeToken.isEmpty()) {
            File mcpCfgFile = new File(home, ".gemini/config/mcp_config.json");
            try {
                JSONObject mcpRoot = readJsonFileOrEmpty(mcpCfgFile);
                JSONObject servers = mcpRoot.optJSONObject("mcpServers");
                if (servers == null) {
                    servers = new JSONObject();
                    mcpRoot.put("mcpServers", servers);
                }
                JSONObject sdSrv = new JSONObject();
                sdSrv.put("serverUrl", "http://127.0.0.1:" + bridgePort + "/mcp");
                JSONObject hdrs = new JSONObject();
                hdrs.put("Authorization", "Bearer " + bridgeToken);
                sdSrv.put("headers", hdrs);
                sdSrv.put("disabled", false);
                servers.put("sovereigndeck", sdSrv);

                // Seed Streamable HTTP MCP for 4-device messages-mesh (if provisioned)
                String meshTok = us.thisness.sovereigndeck.data.MeshStateStore.INSTANCE.getToken(appCtx);
                String msgMcpUrl = us.thisness.sovereigndeck.data.MeshStateStore.getMessagesMcpUrl(appCtx);
                if (meshTok != null && !meshTok.isEmpty() && msgMcpUrl != null && !msgMcpUrl.isEmpty()) {
                    JSONObject msgSrv = new JSONObject();
                    msgSrv.put("serverUrl", msgMcpUrl);
                    JSONObject mHdrs = new JSONObject();
                    mHdrs.put("Authorization", "Bearer " + meshTok);
                    msgSrv.put("headers", mHdrs);
                    msgSrv.put("disabled", false);
                    servers.put("messages-mesh", msgSrv);
                }
                writeUtf8File(mcpCfgFile, mcpRoot.toString(2) + "\n");
            } catch (Exception e) {
                Log.w(TAG, "Failed seeding agy mcp_config.json: " + e.getMessage());
            }
        }

        // Write W^X-compliant pure-POSIX SovereignDeck :1822 bridge helper (invoked via /system/bin/sh)
        File bridgeHelper = new File(binDir, "sd-bridge.sh");
        try {
            String sh = "#!/system/bin/sh\n"
                    + "# Zero-dependency SovereignDeck :1822 bridge helper (Toybox nc + sh)\n"
                    + "PORT=\"${SOVEREIGNDECK_BRIDGE_PORT:-1822}\"\n"
                    + "TOK=\"${SOVEREIGNDECK_BRIDGE_TOKEN:-}\"\n"
                    + "CMD=\"$1\"\n"
                    + "case \"$CMD\" in\n"
                    + "  inspect)\n"
                    + "    METHOD=\"GET\"\n"
                    + "    REQ_PATH=\"/shizuku/inspect-raw/${2:-system_perf}\"\n"
                    + "    BODY=\"\"\n"
                    + "    ;;\n"
                    + "  inspect-json)\n"
                    + "    METHOD=\"GET\"\n"
                    + "    REQ_PATH=\"/shizuku/inspect/${2:-system_perf}\"\n"
                    + "    BODY=\"\"\n"
                    + "    ;;\n"
                    + "  get|GET)\n"
                    + "    METHOD=\"GET\"\n"
                    + "    REQ_PATH=\"${2:-/status}\"\n"
                    + "    BODY=\"\"\n"
                    + "    ;;\n"
                    + "  post|POST)\n"
                    + "    METHOD=\"POST\"\n"
                    + "    REQ_PATH=\"${2:-/shizuku/action}\"\n"
                    + "    BODY=\"${3:-{}}\"\n"
                    + "    ;;\n"
                    + "  *)\n"
                    + "    METHOD=\"GET\"\n"
                    + "    REQ_PATH=\"${1:-/status}\"\n"
                    + "    BODY=\"\"\n"
                    + "    ;;\n"
                    + "esac\n"
                    + "if [ \"$METHOD\" = \"POST\" ]; then\n"
                    + "  LEN=$(printf '%s' \"$BODY\" | /system/bin/toybox wc -c | /system/bin/toybox tr -d ' ')\n"
                    + "  printf 'POST %s HTTP/1.1\\r\\nHost: 127.0.0.1:%s\\r\\nAuthorization: Bearer %s\\r\\nContent-Type: application/json\\r\\nContent-Length: %s\\r\\nConnection: close\\r\\n\\r\\n%s' \\\n"
                    + "    \"$REQ_PATH\" \"$PORT\" \"$TOK\" \"$LEN\" \"$BODY\" \\\n"
                    + "    | /system/bin/nc -w 35 127.0.0.1 \"$PORT\" \\\n"
                    + "    | /system/bin/toybox tr -d '\\r' \\\n"
                    + "    | /system/bin/toybox sed '1,/^$/d'\n"
                    + "else\n"
                    + "  printf 'GET %s HTTP/1.1\\r\\nHost: 127.0.0.1:%s\\r\\nAuthorization: Bearer %s\\r\\nConnection: close\\r\\n\\r\\n' \\\n"
                    + "    \"$REQ_PATH\" \"$PORT\" \"$TOK\" \\\n"
                    + "    | /system/bin/nc -w 35 127.0.0.1 \"$PORT\" \\\n"
                    + "    | /system/bin/toybox tr -d '\\r' \\\n"
                    + "    | /system/bin/toybox sed '1,/^$/d'\n"
                    + "fi\n";
            writeUtf8File(bridgeHelper, sh);
        } catch (Exception e) {
            Log.w(TAG, "Failed writing sd-bridge.sh: " + e.getMessage());
        }

        // Seed on-device workspace AGENTS.md so local Pixel Antigravity knows its live :1822 & Shizuku tools
        File agentsFile = new File(getWorkspaceDir(), "AGENTS.md");
        try {
            String guide = "# " + selfPeer + " On-Device Antigravity Workspace\n\n"
                    + "You are running natively on Android inside the Homelab companion app.\n"
                    + "Prefer your native `sovereigndeck` MCP server (`127.0.0.1:1822/mcp`, 4-Tier PolicyGate + audit log) first:\n"
                    + "- **Tier 0 (Read-Only):** `pixel_status`, `pixel_shizuku_status`, `pixel_inspect(target)`, `pixel_bt_devices`, `pixel_location`, `pixel_telemetry_query(table, limit)`, `pixel_call_log(limit)`, `pixel_notifications_list`, `pixel_messages_list(limit)`, `pixel_ui_tree`\n"
                    + "- **Tier 1 (Reversible Control):** `pixel_notify`, `pixel_tts_speak`, `pixel_clipboard_get/set`, `pixel_dnd_set`, `pixel_brightness_set`, `pixel_media_control`, `pixel_bt_connect`, `pixel_launch_app`, `pixel_bg_restrict`, `pixel_screening_rule_set`, `pixel_telemetry_sync_now`, `pixel_messages_send`, `pixel_messages_sync_now`\n"
                    + "- **4-Device Text Mesh (`messages-mesh` MCP over Tailscale `:8447/mcp`):** `messages_list_threads`, `messages_list_messages`, `messages_search`, `messages_get_otp`, `messages_send`, `messages_stage_draft`, `messages_react`, `messages_update_thread`, `messages_status` (falls back to local `pixel_messages_*` when completely offline).\n"
                    + "Fallback POSIX helper (Stock Android has toybox/nc/sh, no curl): `sh $HOME/bin/sd-bridge.sh <subcommand> [arg]`\n\n"
                    + "## Live UID 2000 Telemetry & Audit Commands (Read-Only)\n"
                    + "- `sh $HOME/bin/sd-bridge.sh get /status` — live battery, Wi-Fi, BLE DeskBeacon proximity, Wireless ADB, agy & Shizuku summary\n"
                    + "- `sh $HOME/bin/sd-bridge.sh get /shizuku/status` — UID 2000 bridge health, system tunables, frozen bloat, Download APKs\n"
                    + "- `sh $HOME/bin/sd-bridge.sh get /bt/devices` — Bluetooth adapter & bonded/connected A2DP/HFP devices\n"
                    + "- `sh $HOME/bin/sd-bridge.sh get /location` — last-known GPS coordinates\n"
                    + "- `sh $HOME/bin/sd-bridge.sh inspect system_perf` — CPU/mem/IO PSI, storage, Tensor G5 thermal HAL, battery, power/Doze, top procs\n"
                    + "- `sh $HOME/bin/sd-bridge.sh inspect security_posture` — SELinux, verified boot, patch level, ADB/Private DNS, accessibility/listeners/admins, VPN/routes, sockets, dangerous AppOps, 3p packages\n"
                    + "- `sh $HOME/bin/sd-bridge.sh inspect reliability_logs` — app crash/ANR/LMK exit-info, dropbox crashes/tombstones, batterystats/wakelocks/alarms\n"
                    + "- `sh $HOME/bin/sd-bridge.sh inspect live_logs` — live logcat main/system/crash warnings+errors, radio (T-Mobile RIL) log, events log\n"
                    + "- `sh $HOME/bin/sd-bridge.sh inspect tmobile_cellular` — T-Mobile PLMN/bands/RSRP/RSRQ/SINR/TA/CQI, 5G NR/LTE/IWLAN, IMS VoLTE/VoNR, APNs/QoS/5QI\n"
                    + "- `sh $HOME/bin/sd-bridge.sh inspect bluetooth_full` — full Bluetooth manager dump: all bonded devices, active ACL/LE links, encryption, codecs/offload, GATT/scanners/advertising\n"
                    + "- `sh $HOME/bin/sd-bridge.sh inspect wifi_network` — Wi-Fi 7 MLO state, ALL nearby 2.4/5/6 GHz AP scan results, ip addr/neigh LAN peers, connectivity/Tailscale/Private DNS, netstats\n"
                    + "- `sh $HOME/bin/sd-bridge.sh inspect calls_comms_sensors` — Telecom dialer/CallScreening/InCallServices, recent call log summary, Audio routing/recording, active sensors, location listeners, notifications\n"
                    + "- `sh $HOME/bin/sd-bridge.sh inspect telemetry_catalog` — full inventory of UID 2000 accessible dumpsys services, cmd subcommands, and hardware features\n"
                    + "- Legacy inspect targets: `storage`, `battery`, `top`, `drivesync`, `linux_vm`\n\n"
                    + "## Live Action Endpoints (`sh $HOME/bin/sd-bridge.sh post <path> '<json>'`)\n"
                    + "- `POST /shizuku/action` — guarded UID 2000 actions: `grant_sovereign_perms`, `list_apks`, `install_apk`, `launch_pkg`, `screen_capture`, `ui_tap`, `ui_swipe`, `ui_text`, `ui_keyevent`, `set_quick_tap_voice`, `freeze_pkg`/`unfreeze_pkg`, `set_anim_scale`, `set_stay_awake`, `set_refresh_120hz`, `enable_phantom_guard`, `set_wireless_adb`\n"
                    + "- `POST /notify`, `POST /tts/speak`, `GET /clipboard/get`, `POST /clipboard/set`, `POST /sleep/set`, `POST /system/{dnd,brightness,media}`, `POST /agy/config`\n"
                    + "- Local Offline Field AI (Android 17 Debian VM): Ollama HTTP API on `:11434` (VM IP in `/sdcard/Download/.pixel-linux-ip`)\n";
            writeUtf8File(agentsFile, guide);
        } catch (Exception ignored) {}
    }

    private ProcessBuilder newProcess(List<String> args, File workDir) {
        File bin = getBinaryFile();
        List<String> cmd = new ArrayList<>();
        cmd.add(bin.getAbsolutePath());
        cmd.addAll(args);

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(workDir != null && workDir.isDirectory() ? workDir : getWorkspaceDir());

        File home = getHomeDir();
        File tmp = getTmpDir();
        Map<String, String> env = pb.environment();
        env.put("HOME", home.getAbsolutePath());
        env.put("XDG_CONFIG_HOME", new File(home, ".config").getAbsolutePath());
        env.put("XDG_CACHE_HOME", new File(home, ".cache").getAbsolutePath());
        env.put("TMPDIR", tmp.getAbsolutePath());
        env.put("TERM", "xterm-256color");
        env.put("LANG", "C.UTF-8");
        env.put("NO_COLOR", "1");
        String libDir = appCtx.getApplicationInfo().nativeLibraryDir;
        String homeBin = new File(home, "bin").getAbsolutePath();
        env.put("PATH", homeBin + ":" + (libDir != null ? libDir + ":" : "") + "/system/bin:/system/xbin");
        env.put("SHELL", "/system/bin/sh");
        env.put("SOVEREIGNDECK_BRIDGE_URL", "http://127.0.0.1:" + bridgePort);
        env.put("SOVEREIGNDECK_BRIDGE_PORT", String.valueOf(bridgePort));
        if (bridgeToken != null && !bridgeToken.isEmpty()) {
            env.put("SOVEREIGNDECK_BRIDGE_TOKEN", bridgeToken);
        }
        File extStorage = Environment.getExternalStorageDirectory();
        if (extStorage != null) {
            env.put("ANDROID_STORAGE_ROOT", extStorage.getAbsolutePath());
        }
        return pb;
    }

    public void onServiceUnlockedOrTick() {
        if (!isUserUnlocked() || !isBinaryPresent()) return;
        ensureHomeScaffold();
        desiredRunning = isAutostartEnabled();

        if (cachedVersion.isEmpty()) {
            bgExec.execute(this::refreshVersionSync);
        }
        long now = System.currentTimeMillis();
        if (now - lastAuthCheckMs > 30_000L) {
            lastAuthCheckMs = now;
            bgExec.execute(() -> {
                boolean authed = checkAuthStatusSync();
                if (authed && desiredRunning) {
                    ensureDaemonRunningAsync();
                }
            });
        } else if (authenticated && desiredRunning) {
            ensureDaemonRunningAsync();
        }
    }

    public String refreshVersionSync() {
        if (!isUserUnlocked() || !isBinaryPresent()) return "";
        try {
            ensureHomeScaffold();
            Process p = newProcess(Arrays.asList("--version"), getWorkspaceDir()).start();
            String out = readAllBounded(p.getInputStream(), 4096).trim();
            String err = readAllBounded(p.getErrorStream(), 4096).trim();
            if (p.waitFor(8, TimeUnit.SECONDS) && p.exitValue() == 0) {
                String picked = "";
                for (String ln : out.split("\n")) {
                    String t = ln.trim();
                    if (!t.isEmpty() && !t.startsWith("ERROR:") && !t.startsWith("I")) {
                        picked = t;
                        break;
                    }
                }
                if (picked.isEmpty() && !out.isEmpty()) picked = out.split("\n")[out.split("\n").length - 1].trim();
                if (!picked.isEmpty()) {
                    cachedVersion = picked;
                    lastError = "";
                } else if (!err.isEmpty()) {
                    lastError = "version_stderr:" + err.split("\n")[0];
                }
            }
        } catch (Exception e) {
            lastError = "version_err:" + e.getMessage();
            Log.w(TAG, "agy --version failed: " + e.getMessage());
        }
        return cachedVersion;
    }

    public boolean checkAuthStatusSync() {
        if (!isUserUnlocked() || !isBinaryPresent()) return false;
        try {
            ensureHomeScaffold();
            Process p = newProcess(Arrays.asList("login", "--status"), getWorkspaceDir()).redirectErrorStream(true).start();
            String out = readAllBounded(p.getInputStream(), 4096);
            boolean finished = p.waitFor(10, TimeUnit.SECONDS);
            boolean ok = finished && p.exitValue() == 0;
            authenticated = ok;
            if (ok) {
                Matcher m = ACCOUNT_PATTERN.matcher(out);
                if (m.find()) {
                    signedInAccount = m.group(1).trim();
                }
                pendingAuthUrl = "";
                if ("needs_login".equals(lastError)) lastError = "";
                long now = System.currentTimeMillis();
                if (now - lastUsageCheckMs > 120_000L || weeklyLeftPct < 0.0) {
                    lastUsageCheckMs = now;
                    bgExec.execute(this::refreshUsageSync);
                }
            } else {
                signedInAccount = "";
            }
            return ok;
        } catch (Exception e) {
            lastError = "auth_status_err:" + e.getMessage();
            return false;
        }
    }

    public JSONObject refreshUsageSync() {
        JSONObject res = new JSONObject();
        if (!isUserUnlocked() || !isBinaryPresent()) {
            try { res.put("ok", false); res.put("error", "unavailable"); } catch (Exception ignored) {}
            return res;
        }
        try {
            ensureHomeScaffold();
            Process p = newProcess(Arrays.asList("usage", "--json"), getWorkspaceDir()).start();
            String out = readAllBounded(p.getInputStream(), 16_384).trim();
            boolean finished = p.waitFor(12, TimeUnit.SECONDS);
            if (finished && p.exitValue() == 0 && out.startsWith("{")) {
                JSONObject ud = new JSONObject(out);
                JSONObject cmd = ud.optJSONObject("command");
                JSONObject data = cmd != null ? cmd.optJSONObject("data") : null;
                JSONArray groups = data != null ? data.optJSONArray("groups") : null;
                if (groups != null) {
                    for (int i = 0; i < groups.length(); i++) {
                        JSONObject g = groups.optJSONObject(i);
                        JSONArray buckets = g != null ? g.optJSONArray("buckets") : null;
                        if (buckets == null) continue;
                        for (int j = 0; j < buckets.length(); j++) {
                            JSONObject b = buckets.optJSONObject(j);
                            if (b == null) continue;
                            String bid = b.optString("id", "");
                            double pct = Math.round(b.optDouble("remaining_fraction", 1.0) * 1000.0) / 10.0;
                            if ("gemini-weekly".equals(bid)) {
                                weeklyLeftPct = pct;
                                weeklyReset = b.optString("reset_time", "");
                            } else if ("gemini-5h".equals(bid)) {
                                fiveHLeftPct = pct;
                            }
                        }
                    }
                }
                lastUsageCheckMs = System.currentTimeMillis();
                res.put("ok", true);
                res.put("account", signedInAccount);
                res.put("weekly_left_pct", weeklyLeftPct);
                res.put("five_h_left_pct", fiveHLeftPct);
                res.put("weekly_reset", weeklyReset);
                return res;
            }
            res.put("ok", false);
            res.put("error", "usage_failed");
        } catch (Exception e) {
            try { res.put("ok", false); res.put("error", e.getMessage()); } catch (Exception ignored) {}
        }
        return res;
    }

    public JSONObject logoutSync() {
        JSONObject res = new JSONObject();
        try {
            stopDaemonSync();
            synchronized (authLock) {
                if (authProc != null && authProc.isAlive()) {
                    try { authProc.destroyForcibly(); } catch (Exception ignored) {}
                }
                authProc = null;
                authStdin = null;
                pendingAuthUrl = "";
            }
            if (!isUserUnlocked() || !isBinaryPresent()) {
                res.put("ok", false);
                res.put("error", "unavailable");
                return res;
            }
            ensureHomeScaffold();
            Process p = newProcess(Arrays.asList("logout"), getWorkspaceDir()).redirectErrorStream(true).start();
            String out = readAllBounded(p.getInputStream(), 4096);
            boolean finished = p.waitFor(12, TimeUnit.SECONDS);
            boolean ok = finished && p.exitValue() == 0;
            authenticated = false;
            signedInAccount = "";
            weeklyLeftPct = -1.0;
            fiveHLeftPct = -1.0;
            weeklyReset = "";
            appendLog("[auth] logout rc=" + (finished ? p.exitValue() : -1) + (out.isEmpty() ? "" : " " + out.trim()));
            res.put("ok", ok);
            res.put("status", getStatusJson());
        } catch (Exception e) {
            try { res.put("ok", false); res.put("error", e.getMessage()); } catch (Exception ignored) {}
        }
        return res;
    }

    /**
     * Sanctioned 1-tap account switch: stops remote-control daemon, runs official `agy logout`,
     * re-enables autostart for post-login resume, and starts official `agy login --no-browser`
     * returning the Google OAuth URL for user approval.
     */
    public JSONObject switchAccountStartSync() {
        logoutSync();
        setAutostartEnabled(true);
        return startAuthFlowSync();
    }

    public boolean isDaemonRunning() {
        synchronized (daemonLock) {
            return daemonProc != null && daemonProc.isAlive();
        }
    }

    public void ensureDaemonRunningAsync() {
        if (!isUserUnlocked() || !isBinaryPresent() || !desiredRunning) return;
        if (isDaemonRunning()) return;
        long now = System.currentTimeMillis();
        if (now < nextRestartAllowedMs) return;
        bgExec.execute(this::startDaemonSync);
    }

    public JSONObject startDaemonSync() {
        JSONObject res = new JSONObject();
        try {
            if (!isUserUnlocked()) {
                res.put("ok", false);
                res.put("error", "device_locked_direct_boot");
                return res;
            }
            if (!isBinaryPresent()) {
                res.put("ok", false);
                res.put("error", "libagy_not_found");
                return res;
            }
            ensureHomeScaffold();
            setAutostartEnabled(true);

            synchronized (daemonLock) {
                if (daemonProc != null && daemonProc.isAlive()) {
                    res.put("ok", true);
                    res.put("already_running", true);
                    res.put("status", getStatusJson());
                    return res;
                }
                if (!checkAuthStatusSync()) {
                    lastError = "needs_login";
                    nextRestartAllowedMs = System.currentTimeMillis() + 60_000L;
                    res.put("ok", false);
                    res.put("error", "needs_login");
                    return res;
                }

                // Launch persistent interactive remote-control session (keeps tunnel open inside SovereignDeck's FGS;
                // does not depend on systemd which does not exist on Android).
                ProcessBuilder pb = newProcess(
                        Arrays.asList("--remote-control", "--mode", "auto"),
                        getWorkspaceDir()
                );
                pb.redirectErrorStream(true);
                Process p = pb.start();
                daemonProc = p;
                daemonStartedAtMs = System.currentTimeMillis();
                lastError = "";
                appendLog("[daemon] started native agy --remote-control on " + us.thisness.sovereigndeck.data.MeshStateStore.getSelfPeerName(appCtx));

                bgExec.execute(() -> {
                    try (BufferedReader br = new BufferedReader(
                            new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = br.readLine()) != null) {
                            appendLog("[daemon] " + line);
                        }
                    } catch (Exception ignored) {}
                    int code = -1;
                    try { code = p.waitFor(); } catch (InterruptedException ignored) {}
                    long ranMs = System.currentTimeMillis() - daemonStartedAtMs;
                    appendLog("[daemon] exited code=" + code + " after " + (ranMs / 1000L) + "s");
                    synchronized (daemonLock) {
                        if (daemonProc == p) {
                            daemonProc = null;
                        }
                    }
                    if (ranMs > 60_000L) {
                        consecutiveFailures = 0;
                    } else {
                        consecutiveFailures = Math.min(consecutiveFailures + 1, 5);
                    }
                    long backoffMs = 5_000L * (1L << Math.min(consecutiveFailures, 4));
                    nextRestartAllowedMs = System.currentTimeMillis() + backoffMs;
                    if (code != 0) {
                        lastError = "daemon_exit_" + code;
                    }
                });
            }

            // Give daemon 1.5s to verify it stayed up
            try { Thread.sleep(1500L); } catch (InterruptedException ignored) {}
            res.put("ok", isDaemonRunning());
            res.put("status", getStatusJson());
        } catch (Exception e) {
            lastError = "daemon_start_err:" + e.getMessage();
            try {
                res.put("ok", false);
                res.put("error", e.getMessage());
            } catch (Exception ignored) {}
        }
        return res;
    }

    public JSONObject stopDaemonSync() {
        JSONObject res = new JSONObject();
        setAutostartEnabled(false);
        synchronized (daemonLock) {
            if (daemonProc != null) {
                try { daemonProc.destroy(); } catch (Exception ignored) {}
                try {
                    if (!daemonProc.waitFor(2, TimeUnit.SECONDS)) {
                        daemonProc.destroyForcibly();
                    }
                } catch (Exception ignored) {}
                daemonProc = null;
                appendLog("[daemon] stopped by user/bridge");
            }
        }
        try {
            res.put("ok", true);
            res.put("status", getStatusJson());
        } catch (Exception ignored) {}
        return res;
    }

    public JSONObject startAuthFlowSync() {
        JSONObject res = new JSONObject();
        try {
            if (!isUserUnlocked() || !isBinaryPresent()) {
                res.put("ok", false);
                res.put("error", !isUserUnlocked() ? "device_locked" : "libagy_not_found");
                return res;
            }
            ensureHomeScaffold();
            synchronized (authLock) {
                if (authProc != null && authProc.isAlive()) {
                    try { authProc.destroyForcibly(); } catch (Exception ignored) {}
                }
                pendingAuthUrl = "";
                ProcessBuilder pb = newProcess(Arrays.asList("login", "--no-browser"), getWorkspaceDir());
                pb.redirectErrorStream(true);
                Process p = pb.start();
                authProc = p;
                authStdin = p.getOutputStream();

                bgExec.execute(() -> {
                    try (BufferedReader br = new BufferedReader(
                            new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = br.readLine()) != null) {
                            appendLog("[auth] " + line);
                        }
                    } catch (Exception ignored) {}
                    try {
                        int rc = p.waitFor();
                        appendLog("[auth] exited rc=" + rc);
                        if (rc == 0) {
                            authenticated = true;
                            pendingAuthUrl = "";
                            lastError = "";
                            if (desiredRunning) ensureDaemonRunningAsync();
                        }
                    } catch (InterruptedException ignored) {}
                });
            }

            // Wait up to 8s for OAuth URL to appear in output
            long deadline = System.currentTimeMillis() + 8_000L;
            while (System.currentTimeMillis() < deadline && pendingAuthUrl.isEmpty()) {
                Thread.sleep(200L);
            }
            res.put("ok", !pendingAuthUrl.isEmpty() || authenticated);
            res.put("authenticated", authenticated);
            res.put("auth_url", pendingAuthUrl);
            res.put("recent_logs", getRecentLogsArray());
        } catch (Exception e) {
            try {
                res.put("ok", false);
                res.put("error", e.getMessage());
            } catch (Exception ignored) {}
        }
        return res;
    }

    public JSONObject submitAuthCodeSync(String code) {
        JSONObject res = new JSONObject();
        try {
            if (code == null || code.trim().isEmpty()) {
                res.put("ok", false);
                res.put("error", "code_required");
                return res;
            }
            Process p;
            OutputStream stdin;
            synchronized (authLock) {
                p = authProc;
                stdin = authStdin;
            }
            if (p == null || !p.isAlive() || stdin == null) {
                res.put("ok", false);
                res.put("error", "no_active_auth_session");
                return res;
            }
            stdin.write((code.trim() + "\n").getBytes(StandardCharsets.UTF_8));
            stdin.flush();
            boolean done = p.waitFor(20, TimeUnit.SECONDS);
            boolean authed = checkAuthStatusSync();
            if (authed && desiredRunning) {
                ensureDaemonRunningAsync();
            }
            res.put("ok", authed);
            res.put("completed", done);
            res.put("authenticated", authed);
            res.put("recent_logs", getRecentLogsArray());
        } catch (Exception e) {
            try {
                res.put("ok", false);
                res.put("error", e.getMessage());
            } catch (Exception ignored) {}
        }
        return res;
    }

    public JSONObject runPromptSync(String prompt, String cwdPath, int timeoutSec, String model) {
        return runPromptSync(prompt, cwdPath, timeoutSec, model, "");
    }

    public JSONObject runPromptSync(String prompt, String cwdPath, int timeoutSec, String model, String effort) {
        JSONObject res = new JSONObject();
        long t0 = System.currentTimeMillis();
        try {
            if (!isUserUnlocked() || !isBinaryPresent()) {
                res.put("ok", false);
                res.put("error", !isUserUnlocked() ? "device_locked" : "libagy_not_found");
                return res;
            }
            if (prompt == null || prompt.trim().isEmpty()) {
                res.put("ok", false);
                res.put("error", "prompt_required");
                return res;
            }
            ensureHomeScaffold();
            int clampedTimeout = Math.max(10, Math.min(timeoutSec > 0 ? timeoutSec : 180, 420));
            File workDir = (cwdPath != null && !cwdPath.trim().isEmpty() && new File(cwdPath).isDirectory())
                    ? new File(cwdPath)
                    : getWorkspaceDir();

            List<String> args = new ArrayList<>();
            args.add("-p");
            args.add(prompt.trim());
            if (model != null && !model.trim().isEmpty()) {
                args.add("--model");
                args.add(model.trim());
            }
            if (effort != null && !effort.trim().isEmpty()) {
                args.add("--effort");
                args.add(effort.trim());
            }

            ProcessBuilder pb = newProcess(args, workDir);
            Process p = pb.start();
            StringBuilder outBuf = new StringBuilder();
            StringBuilder errBuf = new StringBuilder();
            Thread tOut = new Thread(() -> outBuf.append(readAllBounded(p.getInputStream(), 262_144)));
            Thread tErr = new Thread(() -> errBuf.append(readAllBounded(p.getErrorStream(), 32_768)));
            tOut.start();
            tErr.start();

            boolean finished = p.waitFor(clampedTimeout, TimeUnit.SECONDS);
            if (!finished) {
                p.destroyForcibly();
            }
            tOut.join(2000);
            tErr.join(2000);

            int rc = finished ? p.exitValue() : -1;
            long durMs = System.currentTimeMillis() - t0;
            res.put("ok", finished && rc == 0);
            res.put("timed_out", !finished);
            res.put("returncode", rc);
            res.put("duration_ms", durMs);
            res.put("stdout", outBuf.toString());
            res.put("stderr", errBuf.toString());
        } catch (Exception e) {
            try {
                res.put("ok", false);
                res.put("error", e.getMessage());
            } catch (Exception ignored) {}
        }
        return res;
    }

    public JSONArray getRecentLogsArray() {
        JSONArray arr = new JSONArray();
        synchronized (recentLogs) {
            for (String s : recentLogs) arr.put(s);
        }
        return arr;
    }

    public JSONObject getSummaryJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("binary_present", isBinaryPresent());
            o.put("version", cachedVersion);
            o.put("default_model", getConfiguredModelLabel());
            o.put("authenticated", authenticated);
            o.put("account", signedInAccount);
            if (weeklyLeftPct >= 0.0) o.put("weekly_left_pct", weeklyLeftPct);
            if (fiveHLeftPct >= 0.0) o.put("five_h_left_pct", fiveHLeftPct);
            o.put("weekly_reset", weeklyReset);
            o.put("daemon_running", isDaemonRunning());
            o.put("autostart", desiredRunning);
            o.put("has_pending_auth_url", !pendingAuthUrl.isEmpty());
            o.put("last_error", lastError);
        } catch (Exception ignored) {}
        return o;
    }

    public JSONObject getStatusJson() {
        JSONObject o = getSummaryJson();
        try {
            File bin = getBinaryFile();
            o.put("ok", true);
            o.put("user_unlocked", isUserUnlocked());
            o.put("binary_path", bin != null ? bin.getAbsolutePath() : "");
            o.put("binary_bytes", (bin != null && bin.exists()) ? bin.length() : 0L);
            o.put("home_dir", isUserUnlocked() ? getHomeDir().getAbsolutePath() : "");
            o.put("daemon_uptime_s", isDaemonRunning() ? ((System.currentTimeMillis() - daemonStartedAtMs) / 1000L) : 0L);
            o.put("pending_auth_url", pendingAuthUrl);
            o.put("recent_logs", getRecentLogsArray());
        } catch (Exception ignored) {}
        return o;
    }

    public void destroy() {
        synchronized (daemonLock) {
            if (daemonProc != null) {
                try { daemonProc.destroyForcibly(); } catch (Exception ignored) {}
                daemonProc = null;
            }
        }
        synchronized (authLock) {
            if (authProc != null) {
                try { authProc.destroyForcibly(); } catch (Exception ignored) {}
                authProc = null;
            }
        }
        bgExec.shutdownNow();
    }

    private static String readAllBounded(InputStream is, int maxBytes) {
        if (is == null) return "";
        try {
            byte[] buf = new byte[4096];
            StringBuilder sb = new StringBuilder();
            int total = 0;
            int n;
            while ((n = is.read(buf)) >= 0) {
                int take = Math.min(n, maxBytes - total);
                if (take > 0) {
                    sb.append(new String(buf, 0, take, StandardCharsets.UTF_8));
                    total += take;
                }
                if (total >= maxBytes) break;
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }
}
