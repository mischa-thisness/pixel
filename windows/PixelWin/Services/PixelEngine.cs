using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.IO.Pipes;
using System.Net.Http;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using Microsoft.Win32;
using PixelWin.Models;

namespace PixelWin.Services;

public sealed class PixelEngine : IDisposable
{
    private const string BeamApiBase = "http://127.0.0.1:18420";
    private const string ScheduledTaskName = "PixelWin-Tray";
    private const string UpdaterTaskName = "PixelWin-Updater";
    private const string RunRegistryPath = @"Software\Microsoft\Windows\CurrentVersion\Run";
    private const string RunValueName = "PixelWin";

    private static readonly string UserHome = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
    private static readonly string PixelConfigPath = Path.Combine(UserHome, ".config", "pixel", "config.json");
    private static readonly string PixelSecretsPath = Path.Combine(UserHome, ".config", "pixel", "secrets.json");
    private static readonly string BridgeConfigPath = Path.Combine(UserHome, ".config", "pixel-bridge", "config.json");
    private static readonly string BridgeSecretsPath = Path.Combine(UserHome, ".config", "pixel-bridge", "secrets.json");
    private static readonly string UpdaterStatePath = Path.Combine(UserHome, ".local", "state", "pixel-updater", "state.json");
    private static readonly string DeskPresenceStatusPath = Path.Combine(UserHome, ".config", "desk-presence", "status.json");
    private static readonly string[] DeskPresenceExeCandidates =
    {
        Path.Combine(UserHome, "Projects", "DeskPresence", "windows", "publish", "service", "DeskPresenceService.exe"),
        Path.Combine(UserHome, "Projects", "desk-presence", "windows", "publish", "service", "DeskPresenceService.exe")
    };
    private static readonly string MeshSshKeyPath = Path.Combine(UserHome, ".ssh", "id_ed25519_mesh");
    private static readonly string SshExePath = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.System), "OpenSSH", "ssh.exe");

    /// <summary>The inbox OpenSSH client, else ssh.exe from an absolute PATH entry; never a bare name.</summary>
    private static string? ResolveSshExe() =>
        File.Exists(SshExePath) ? SshExePath : PixelPreflight.FindOnAbsolutePath("ssh.exe");

    /// <summary>
    /// Per-user state lives in %LOCALAPPDATA%\PixelWin (prefs, status) and %LOCALAPPDATA%\PixelWin\Logs,
    /// never next to the executable: the exe usually sits inside the git checkout (publish\), where
    /// `git clean` or a rebuild would wipe it, and a read-only install location would make it unwritable.
    /// </summary>
    public static string DataDir => DataDirs.Value.Data;
    public static string LogDir => DataDirs.Value.Logs;
    public static string PrefsPath => Path.Combine(DataDir, "pixelwin-prefs.json");
    public static string StatusPath => Path.Combine(DataDir, "pixelwin-status.json");
    public static string LogPath => Path.Combine(LogDir, "pixelwin.log");

    /// <summary>Where builds before this change kept prefs, status and logs (publish\data).</summary>
    private static string LegacyDataDir => Path.Combine(AppContext.BaseDirectory, "data");

    private static readonly Lazy<(string Data, string Logs)> DataDirs = new(InitDataDirs, LazyThreadSafetyMode.ExecutionAndPublication);

    private static (string Data, string Logs) InitDataDirs()
    {
        string localAppData = "";
        try { localAppData = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData); } catch { }
        if (string.IsNullOrWhiteSpace(localAppData))
            return (LegacyDataDir, LegacyDataDir);

        string data = Path.Combine(localAppData, "PixelWin");
        string logs = Path.Combine(data, "Logs");
        try
        {
            Directory.CreateDirectory(logs);
            MigrateLegacyFile(Path.Combine(LegacyDataDir, "pixelwin-prefs.json"), Path.Combine(data, "pixelwin-prefs.json"));
            MigrateLegacyFile(Path.Combine(LegacyDataDir, "pixelwin.log"), Path.Combine(logs, "pixelwin.log"));
            MigrateLegacyFile(Path.Combine(LegacyDataDir, "pixelwin.log.1"), Path.Combine(logs, "pixelwin.log.1"));
        }
        catch { }
        return (data, logs);
    }

    /// <summary>One-time copy from the old publish\data location; never overwrites newer state.</summary>
    private static void MigrateLegacyFile(string from, string to)
    {
        try
        {
            if (File.Exists(from) && !File.Exists(to))
                File.Copy(from, to, overwrite: false);
        }
        catch { }
    }

    private static readonly UTF8Encoding Utf8NoBom = new(encoderShouldEmitUTF8Identifier: false);
    private static readonly HttpClient SharedHttp = new() { Timeout = TimeSpan.FromMilliseconds(1500) };
    // Tasker bridge: no proxy and no redirects, so auth headers and clipboard text only reach the
    // validated host (PixelValidation.TaskerHosts).
    private static readonly HttpClient TaskerHttp = new(new HttpClientHandler { AllowAutoRedirect = false, UseProxy = false })
    {
        Timeout = TimeSpan.FromMilliseconds(1500)
    };
    private static readonly object LogLock = new();
    private const long MaxLogBytes = 1024 * 1024;

    private readonly object _mirrorLock = new();
    private Process? _mirrorProcess;
    // One mirror start at a time (tray menu, IPC and HTTP threads), so a second start cannot spawn a scrcpy while
    // the first is still launching and leave one of them running untracked.
    private readonly SemaphoreSlim _mirrorStartGate = new(1, 1);
    // Bumped by every StopMirror (guarded by _mirrorLock); a start that sees it change while launching kills its own
    // process instead of registering it, so a stop never has to wait for a slow start.
    private long _mirrorGeneration;
    private MirrorMode? _activeMirrorMode;
    private string _lastActiveSerial = "";
    private readonly object _binLock = new();
    private string _adbExePath = "";
    private string _scrcpyExePath = "";
    private string _versionsForAdb = "";
    private string _versionsForScrcpy = "";
    private string _adbVersionText = "";
    private string _scrcpyVersionText = "";
    private Version? _adbVersion;
    private Version? _scrcpyVersion;
    private bool _disposed;

    public PixelBridgeConfig Config { get; private set; } = new();

    /// <summary>
    /// Why the config file was rejected by the most recent <see cref="LoadConfig"/> (null when it is
    /// fine). While set, <see cref="Config"/> holds fail-closed values and the agent API is disabled.
    /// </summary>
    public string? ConfigError { get; private set; }
    private string? _reportedConfigError;
    public PixelWinPrefs Prefs { get; private set; } = new();

    /// <summary>Absolute path of adb.exe, or "" when it is not installed (see <see cref="RefreshBinaryPaths"/>).</summary>
    public string AdbExecutablePath { get { lock (_binLock) return _adbExePath; } }
    /// <summary>Absolute path of scrcpy.exe, or "" when it is not installed.</summary>
    public string ScrcpyExecutablePath { get { lock (_binLock) return _scrcpyExePath; } }

    /// <summary>
    /// What the last `adb devices` said when no device was usable (adb missing, unauthorized,
    /// no permissions, offline, ...), or null when a device was online.
    /// </summary>
    public DeviceProblem? LastDeviceProblem { get; private set; }

    public MirrorMode? ActiveMirrorMode
    {
        get { lock (_mirrorLock) return _activeMirrorMode; }
    }

    public event Action<MirrorMode?>? MirrorStateChanged;
    public event Action<BeamPixelAudioState>? BeamAudioStateChanged;
    public event Action<string>? BannerMessage;
    /// Raised (on the probing thread) after every telemetry probe, so the tray follows probes made for agents.
    public event Action<PixelTelemetry>? TelemetryProbed;

    // Newest telemetry sample from any probe; read by the agent server and the tray across threads.
    private readonly object _telemetryCacheLock = new();
    private readonly SemaphoreSlim _telemetryProbeGate = new(1, 1);
    private PixelTelemetry? _lastTelemetry;

    public PixelEngine()
    {
        LoadConfig();
        LoadPrefs();
        RefreshBinaryPaths();
    }

    public static string ResolvePrimaryConfigPath()
    {
        string? envOverride = Environment.GetEnvironmentVariable("PIXEL_CONFIG_PATH");
        if (!string.IsNullOrWhiteSpace(envOverride))
            return envOverride.Trim();
        return PixelConfigPath;
    }

    /// <summary>
    /// The one file the config is read from: the primary config when it exists, else the legacy
    /// ~/.config/pixel-bridge/config.json (never with PIXEL_CONFIG_PATH). The files are not merged.
    /// Writes start from this file too, so the first write migrates a legacy config to the primary
    /// path. Same rule as config_source_path (mcp/pixel_mcp.py) and resolveConfigSourcePath (Swift).
    /// </summary>
    public static string ResolveConfigSourcePath()
    {
        string primary = ResolvePrimaryConfigPath();
        bool hasEnvOverride = !string.IsNullOrWhiteSpace(Environment.GetEnvironmentVariable("PIXEL_CONFIG_PATH"));
        if (File.Exists(primary) || hasEnvOverride) return primary;
        return File.Exists(BridgeConfigPath) ? BridgeConfigPath : primary;
    }

    /// <summary>
    /// Guardrail values used when the config file exists but cannot be trusted (unreadable, not
    /// valid JSON, or a value of the wrong type). Never fall back to the permissive defaults.
    /// </summary>
    private static PixelBridgeConfig FailClosedConfig() => new()
    {
        AgentMcpEnabled = false,
        AgentAllowInput = false,
        AgentAllowFileTransfer = false,
        AgentAllowCamera = false,
        AgentAllowConnectionChanges = false,
        AgentAllowDeviceConfig = false,
        AgentAllowMeshConfig = false,
        UnredactedNotifications = false,
        AgentUnredactedNotifications = false,
        AgentMaskNotificationCodes = true,
        AgentToolProfile = "read_only"
    };

    public void LoadConfig()
    {
        var cfg = new PixelBridgeConfig();
        string? error = null;
        string? pathToRead = null;
        try
        {
            string source = ResolveConfigSourcePath();
            pathToRead = File.Exists(source) ? source : null;

            if (pathToRead != null)
            {
                string raw = File.ReadAllText(pathToRead);
                // Typed deserialization: one value of the wrong JSON type rejects the whole file.
                var parsed = JsonSerializer.Deserialize<PixelBridgeConfig>(raw)
                    ?? throw new JsonException("top level must be a JSON object");
                if (parsed.AdbPort <= 0) parsed.AdbPort = 5555;
                if (parsed.TaskerPort <= 0) parsed.TaskerPort = 1821;
                if (parsed.PortalHttpPort <= 0) parsed.PortalHttpPort = 8080;
                if (parsed.PortalWsPort <= 0) parsed.PortalWsPort = 8081;
                if (parsed.TermuxSshPort <= 0) parsed.TermuxSshPort = 8022;
                if (parsed.AgentMcpPort < 1024 || parsed.AgentMcpPort > 65535) parsed.AgentMcpPort = 18434;
                if (string.IsNullOrWhiteSpace(parsed.DefaultScrcpyCodec)) parsed.DefaultScrcpyCodec = "av1";
                parsed.DeviceSerial ??= "";
                parsed.UsbSerial ??= "";
                parsed.AgentRemoteToken ??= "";
                parsed.TransferDir ??= "";
                parsed.WarpkmPeers ??= "";
                parsed.AdbPath ??= "";
                parsed.ScrcpyPath ??= "";
                parsed.MeshHosts ??= new Dictionary<string, string>();
                parsed.MeshTokenOrigins ??= new List<string>();
                if (parsed.MeshHosts.Values.Any(v => v == null) || parsed.MeshTokenOrigins.Any(v => v == null))
                    throw new JsonException("mesh_hosts and mesh_token_origins must hold strings");
                parsed.LanIp = SanitizeConfigString("lan_ip", parsed.LanIp);
                parsed.TailscaleIp = SanitizeConfigString("tailscale_ip", parsed.TailscaleIp);
                parsed.TailscaleDns = SanitizeConfigString("tailscale_dns", parsed.TailscaleDns);
                parsed.TermuxUser = SanitizeConfigString("termux_user", parsed.TermuxUser);
                cfg = parsed;
            }
        }
        catch (Exception ex)
        {
            // Fail closed: the file exists but cannot be trusted, so everything agent-facing is off.
            string firstLine = ex.Message.Split('\n')[0].Trim();
            error = $"{pathToRead ?? ResolvePrimaryConfigPath()}: {ex.GetType().Name}: {firstLine}";
            cfg = FailClosedConfig();
        }

        string? envSerial = Environment.GetEnvironmentVariable("PIXEL_ADB_SERIAL");
        if (!string.IsNullOrWhiteSpace(envSerial))
        {
            cfg.DeviceSerial = envSerial.Trim();
            cfg.UsbSerial = envSerial.Trim();
        }
        else if (!string.IsNullOrWhiteSpace(cfg.DeviceSerial) && string.IsNullOrWhiteSpace(cfg.UsbSerial))
        {
            cfg.UsbSerial = cfg.DeviceSerial;
        }
        else if (!string.IsNullOrWhiteSpace(cfg.UsbSerial) && string.IsNullOrWhiteSpace(cfg.DeviceSerial))
        {
            cfg.DeviceSerial = cfg.UsbSerial;
        }

        string? envPort = Environment.GetEnvironmentVariable("PIXEL_MCP_PORT");
        if (int.TryParse(envPort, out int pVal) && pVal >= 1024 && pVal <= 65535)
            cfg.AgentMcpPort = pVal;

        Config = cfg;
        ConfigError = error;

        // Called on every request: report a given problem once, not on every load.
        if (error != _reportedConfigError)
        {
            _reportedConfigError = error;
            if (error != null)
            {
                Log($"[config] INVALID CONFIG FILE, agent API disabled until fixed: {error}");
                BannerMessage?.Invoke(ConfigErrorBanner);
            }
            else
            {
                Log("[config] config file is valid again");
            }
        }
    }

    public const string ConfigErrorBanner = "Config file is invalid: agent API disabled until it is fixed (see pixelwin.log)";

    /// <summary>
    /// Host and user values end up in ssh/adb argument lists and URLs. A value that fails the
    /// shared validator (for example one that looks like a command-line option) is dropped on load.
    /// </summary>
    private static string SanitizeConfigString(string key, string? value)
    {
        string v = (value ?? "").Trim();
        if (PixelValidation.IsValidConfigString(key, v)) return v;
        Log($"[config] ignoring invalid {key} (must be an IP address or hostname; termux_user must be a plain login name)");
        return "";
    }

    public void LoadPrefs()
    {
        try
        {
            if (File.Exists(PrefsPath))
            {
                var p = JsonSerializer.Deserialize<PixelWinPrefs>(File.ReadAllText(PrefsPath));
                if (p != null)
                {
                    if (p.VideoCodec is not ("av1" or "h265" or "h264"))
                        p.VideoCodec = Config.DefaultScrcpyCodec is "av1" or "h265" or "h264" ? Config.DefaultScrcpyCodec : "av1";
                    Prefs = p;
                    return;
                }
            }
        }
        catch { }

        Prefs = new PixelWinPrefs
        {
            MirrorIncludesAudio = false,
            VideoCodec = Config.DefaultScrcpyCodec is "av1" or "h265" or "h264" ? Config.DefaultScrcpyCodec : "av1"
        };
    }

    public void SavePrefs()
    {
        try
        {
            Directory.CreateDirectory(DataDir);
            File.WriteAllText(PrefsPath, JsonSerializer.Serialize(Prefs, new JsonSerializerOptions { WriteIndented = true }));
        }
        catch { }
    }

    /// <summary>
    /// Re-resolves adb.exe and scrcpy.exe (ADB / SCRCPY env, "adb_path" / "scrcpy_path", WinGet,
    /// Android SDK, PATH). Runs at start and on every reconnect, so installing a tool while the tray
    /// is running is picked up without a restart. Cached versions are dropped when a path changes.
    /// </summary>
    public void RefreshBinaryPaths()
    {
        var cfg = Config;
        string adb = PixelPreflight.ResolveBinary("adb", cfg.AdbPath) ?? "";
        string scrcpy = PixelPreflight.ResolveBinary("scrcpy", cfg.ScrcpyPath) ?? "";
        bool changed;
        lock (_binLock)
        {
            changed = adb != _adbExePath || scrcpy != _scrcpyExePath;
            _adbExePath = adb;
            _scrcpyExePath = scrcpy;
        }
        if (changed)
            Log($"[preflight] adb={(adb.Length > 0 ? adb : "(not found)")} scrcpy={(scrcpy.Length > 0 ? scrcpy : "(not found)")}");
    }

    /// <summary>adb / scrcpy paths and versions. Versions are probed once per binary path and cached.</summary>
    public async Task<ToolVersions> GetToolVersionsAsync(bool refresh = false, CancellationToken ct = default)
    {
        string adb, scrcpy;
        bool needAdb, needScrcpy;
        lock (_binLock)
        {
            adb = _adbExePath;
            scrcpy = _scrcpyExePath;
            needAdb = refresh || _versionsForAdb != adb;
            needScrcpy = refresh || _versionsForScrcpy != scrcpy;
        }

        if (needAdb)
        {
            string text = "";
            if (adb.Length > 0)
            {
                var (_, o, e) = await RunProcessAsync(adb, new[] { "version" }, timeoutMs: 4000, ct: ct).ConfigureAwait(false);
                text = (o + "\n" + e).Trim();
            }
            lock (_binLock)
            {
                _versionsForAdb = adb;
                _adbVersionText = text;
                _adbVersion = PixelPreflight.ParseAdbVersion(text);
            }
        }
        if (needScrcpy)
        {
            string text = "";
            if (scrcpy.Length > 0)
            {
                var (_, o, e) = await RunProcessAsync(scrcpy, new[] { "--version" }, timeoutMs: 5000, ct: ct).ConfigureAwait(false);
                text = (o + "\n" + e).Trim();
            }
            lock (_binLock)
            {
                _versionsForScrcpy = scrcpy;
                _scrcpyVersionText = text;
                _scrcpyVersion = PixelPreflight.ParseScrcpyVersion(text);
            }
        }

        lock (_binLock)
        {
            return new ToolVersions(_adbExePath, _adbVersion, _adbVersionText, _scrcpyExePath, _scrcpyVersion, _scrcpyVersionText);
        }
    }

    /// <summary>The error a mirror start returns instead of launching a missing or too-old scrcpy, or null.</summary>
    public async Task<string?> ScrcpyLaunchBlockerAsync(CancellationToken ct = default)
    {
        if (ScrcpyExecutablePath.Length == 0) RefreshBinaryPaths();
        var v = await GetToolVersionsAsync(ct: ct).ConfigureAwait(false);
        return PixelPreflight.ScrcpyLaunchBlocker(v.ScrcpyPath.Length > 0, v.ScrcpyVersion);
    }

    /// <summary>Banner / CLI text for "no device": the specific reason and next step when known.</summary>
    public string DescribeNoDevice() =>
        LastDeviceProblem?.Describe() ?? "Pixel not found on USB, LAN mDNS, or Tailscale.";

    private static string LoadTaskerToken()
    {
        foreach (string p in new[] { PixelSecretsPath, BridgeSecretsPath })
        {
            try
            {
                if (File.Exists(p))
                {
                    using var doc = JsonDocument.Parse(File.ReadAllText(p));
                    if (doc.RootElement.TryGetProperty("tasker_token", out var tok))
                    {
                        string val = tok.GetString() ?? "";
                        if (!string.IsNullOrWhiteSpace(val)) return val;
                    }
                }
            }
            catch { }
        }
        return "";
    }

    // -------------------------------------------------------------------------
    // Process & ADB Execution (Single Pinned ADB Binary)
    // -------------------------------------------------------------------------

    /// <summary>
    /// Start info for a fully qualified .exe. Batch shims (.cmd / .bat) are never run: cmd.exe does
    /// not honour the C-runtime argument quoting, so notification or clipboard text could become
    /// shell syntax. Bare names are refused too, since CreateProcess would search the current directory.
    /// </summary>
    private ProcessStartInfo CreatePinnedStartInfo(string exe, IEnumerable<string> args)
    {
        if (!PixelPreflight.IsLaunchableExe(exe))
            throw new InvalidOperationException($"refusing to start '{Path.GetFileName(exe)}': not an absolute path to an existing .exe");

        var psi = new ProcessStartInfo
        {
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            RedirectStandardInput = true,
            StandardOutputEncoding = Encoding.UTF8,
            StandardErrorEncoding = Encoding.UTF8
        };

        psi.FileName = exe;
        foreach (string a in args) psi.ArgumentList.Add(a);

        // Pin ADB env var so scrcpy/sub-tools NEVER spawn a conflicting adb daemon
        string adbPath = AdbExecutablePath;
        if (adbPath.EndsWith(".exe", StringComparison.OrdinalIgnoreCase))
            psi.Environment["ADB"] = adbPath;

        return psi;
    }

    public async Task<(int ExitCode, string StdOut, string StdErr)> RunProcessAsync(
        string exeOrCmd,
        IEnumerable<string> args,
        int timeoutMs = 8000,
        string? stdinText = null,
        CancellationToken ct = default)
    {
        using var proc = new Process();
        try
        {
            proc.StartInfo = CreatePinnedStartInfo(exeOrCmd, args);
            proc.Start();
        }
        catch (Exception ex)
        {
            return (-1, "", ex.Message);
        }

        try
        {
            if (stdinText != null)
            {
                await proc.StandardInput.WriteAsync(stdinText).ConfigureAwait(false);
            }
            proc.StandardInput.Close();
        }
        catch { }

        var stdoutSink = new StringBuilder();
        var stderrSink = new StringBuilder();
        var stdoutTask = DrainAsync(proc.StandardOutput, stdoutSink);
        var stderrTask = DrainAsync(proc.StandardError, stderrSink);

        using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        cts.CancelAfter(timeoutMs);

        try
        {
            await proc.WaitForExitAsync(cts.Token).ConfigureAwait(false);
        }
        catch (OperationCanceledException)
        {
            try { proc.Kill(entireProcessTree: true); } catch { }
            return (-2, "", "timed out");
        }

        // The pipes reach EOF only when every holder closes them. A grandchild that inherited them (for
        // example an adb server the command started) can keep them open long after the process exited,
        // so wait briefly for the rest of the output and then use what was read.
        var drain = Task.WhenAll(stdoutTask, stderrTask);
        try
        {
            await drain.WaitAsync(OutputDrainAfterExit).ConfigureAwait(false);
        }
        catch (TimeoutException)
        {
            Log($"[proc] {Path.GetFileName(exeOrCmd)} exited, but its output pipes are still held open (a child process?); using the output read so far");
            _ = drain.ContinueWith(t => _ = t.Exception, TaskContinuationOptions.OnlyOnFaulted);
        }
        catch
        {
            // A read error: keep whatever arrived before it.
        }

        string stdout, stderr;
        lock (stdoutSink) stdout = stdoutSink.ToString();
        lock (stderrSink) stderr = stderrSink.ToString();
        return (proc.ExitCode, stdout.TrimEnd('\r', '\n'), stderr.TrimEnd('\r', '\n'));
    }

    private static readonly TimeSpan OutputDrainAfterExit = TimeSpan.FromSeconds(2);

    /// <summary>Copies a redirected stream into <paramref name="sink"/> (locked per chunk) until EOF.</summary>
    private static async Task DrainAsync(StreamReader reader, StringBuilder sink)
    {
        var buf = new char[4096];
        int n;
        while ((n = await reader.ReadAsync(buf.AsMemory()).ConfigureAwait(false)) > 0)
        {
            lock (sink) sink.Append(buf, 0, n);
        }
    }

    public Task<(int ExitCode, string StdOut, string StdErr)> RunAdbAsync(
        IEnumerable<string> args,
        int timeoutMs = 6000,
        CancellationToken ct = default)
    {
        string adb = AdbExecutablePath;
        if (adb.Length == 0)
            return Task.FromResult((-1, "", "adb not found"));
        return RunProcessAsync(adb, args, timeoutMs, null, ct);
    }

    /// <summary>
    /// Runs adb with its binary stdout copied straight into <paramref name="destination"/> (no text
    /// decoding, nothing held in memory). Returns the exit code and stderr.
    /// </summary>
    public async Task<(int ExitCode, string StdErr)> RunAdbToStreamAsync(
        IEnumerable<string> args,
        Stream destination,
        int timeoutMs = 10000,
        CancellationToken ct = default)
    {
        string adb = AdbExecutablePath;
        if (adb.Length == 0)
            return (-1, "adb not found");
        using var proc = new Process();
        try
        {
            proc.StartInfo = CreatePinnedStartInfo(adb, args);
            proc.Start();
        }
        catch (Exception ex)
        {
            return (-1, ex.Message);
        }
        // adb forwards stdin to the device; never let it read ours (the --mcp stdio stream).
        try { proc.StandardInput.Close(); } catch { }

        var stderrTask = proc.StandardError.ReadToEndAsync();
        using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        cts.CancelAfter(timeoutMs);
        try
        {
            await proc.StandardOutput.BaseStream.CopyToAsync(destination, cts.Token).ConfigureAwait(false);
            await proc.WaitForExitAsync(cts.Token).ConfigureAwait(false);
        }
        catch (OperationCanceledException)
        {
            try { proc.Kill(entireProcessTree: true); } catch { }
            return (-2, "timed out");
        }
        catch (Exception ex)
        {
            try { proc.Kill(entireProcessTree: true); } catch { }
            return (-1, ex.Message);
        }

        // Same bound as RunProcessAsync: an adb server started by this call inherits the stderr pipe and keeps
        // it open, so ReadToEnd may never finish after adb itself has exited.
        string stderr = "";
        try
        {
            stderr = await stderrTask.WaitAsync(OutputDrainAfterExit).ConfigureAwait(false);
        }
        catch (TimeoutException)
        {
            Log("[proc] adb exited, but its stderr pipe is still held open (a child process?); ignoring stderr");
            _ = stderrTask.ContinueWith(t => _ = t.Exception, TaskContinuationOptions.OnlyOnFaulted);
        }
        catch
        {
            // A read error: stderr is only used for the error text.
        }
        return (proc.ExitCode, stderr.Trim());
    }

    public async Task<string?> ResolveOrReconnectAdbAsync(bool allowDiscovery, CancellationToken ct = default)
    {
        // Pick up an adb installed (or removed) since the last look, without a restart.
        string currentAdb = AdbExecutablePath;
        if (allowDiscovery && (currentAdb.Length == 0 || !File.Exists(currentAdb)))
            RefreshBinaryPaths();

        var (online, staleOfflineTcp) = await ListAdbDevicesAsync(ct).ConfigureAwait(false);
        string? preferred = PickPreferredSerial(online);
        if (preferred != null)
        {
            _lastActiveSerial = preferred;
            return preferred;
        }

        if (!allowDiscovery)
            return null;

        // Clean up ghost offline wireless endpoints from prior port rotations
        foreach (string stale in staleOfflineTcp)
            _ = await RunAdbAsync(new[] { "disconnect", stale }, timeoutMs: 1500, ct: ct).ConfigureAwait(false);

        // Auto-discover Pixel rotating Android Wireless Debugging TLS port via native `adb mdns services`
        var targets = new List<string>();
        var (_, mdnsOut, _) = await RunAdbAsync(new[] { "mdns", "services" }, timeoutMs: 4000, ct: ct).ConfigureAwait(false);
        foreach (string line in mdnsOut.Split('\n', StringSplitOptions.RemoveEmptyEntries))
        {
            string trimmed = line.Trim();
            if (!trimmed.Contains("_adb-tls-connect._tcp", StringComparison.OrdinalIgnoreCase))
                continue;
            var parts = Regex.Split(trimmed, @"\s+");
            if (parts.Length < 3) continue;
            string serviceName = parts[0];
            string endpoint = parts[^1];
            string pinnedSerial = Config.EffectiveSerial;
            bool matchesPixel = PixelValidation.MdnsInstanceMatchesPinned(serviceName, pinnedSerial);

            int colon = endpoint.LastIndexOf(':');
            if (colon > 0 && int.TryParse(endpoint[(colon + 1)..], out int port))
            {
                // Only connect to an advertised endpoint on a configured device host (the pinned
                // phone's own advertisement first). An unconfigured address is never selected, and
                // connecting to it would hand adb's host authentication to whoever answers there.
                // Other services just lend their port to the configured hosts.
                if (IsConfiguredDeviceHost(PixelValidation.HostOfEndpoint(endpoint)))
                {
                    if (matchesPixel)
                    {
                        if (!targets.Contains(endpoint, StringComparer.OrdinalIgnoreCase)) targets.Insert(0, endpoint);
                    }
                    else
                    {
                        AddUnique(targets, endpoint);
                    }
                }
                if (!string.IsNullOrWhiteSpace(Config.LanIp)) AddUnique(targets, $"{Config.LanIp}:{port}");
                if (!string.IsNullOrWhiteSpace(Config.TailscaleIp)) AddUnique(targets, $"{Config.TailscaleIp}:{port}");
            }
        }

        // Static fallback ports (LAN -> Tailscale) if mDNS broadcast was missed or on WAN
        if (!string.IsNullOrWhiteSpace(Config.LanIp)) AddUnique(targets, $"{Config.LanIp}:{Config.AdbPort}");
        if (!string.IsNullOrWhiteSpace(Config.TailscaleIp)) AddUnique(targets, $"{Config.TailscaleIp}:{Config.AdbPort}");

        foreach (string target in targets)
        {
            var (rc, outStr, _) = await RunAdbAsync(new[] { "connect", target }, timeoutMs: 2500, ct: ct).ConfigureAwait(false);
            if (rc == 0 && (outStr.Contains("connected to", StringComparison.OrdinalIgnoreCase)
                         || outStr.Contains("already connected", StringComparison.OrdinalIgnoreCase)))
            {
                var (updated, _) = await ListAdbDevicesAsync(ct).ConfigureAwait(false);
                string? found = PickPreferredSerial(updated);
                if (found != null)
                {
                    _lastActiveSerial = found;
                    return found;
                }
            }
        }

        var (finalOnline, _) = await ListAdbDevicesAsync(ct).ConfigureAwait(false);
        string? finalFound = PickPreferredSerial(finalOnline);
        if (finalFound != null) _lastActiveSerial = finalFound;
        return finalFound;
    }

    private async Task<(List<string> Online, List<string> StaleOfflineTcp)> ListAdbDevicesAsync(CancellationToken ct)
    {
        var online = new List<string>();
        var staleOfflineTcp = new List<string>();
        var (rc, outStr, errStr) = await RunAdbAsync(new[] { "devices" }, timeoutMs: 4000, ct: ct).ConfigureAwait(false);
        LastDeviceProblem = PixelPreflight.DiagnoseDevices(AdbExecutablePath.Length > 0, rc, outStr, errStr);
        foreach (string rawLine in outStr.Split('\n', StringSplitOptions.RemoveEmptyEntries))
        {
            if (PixelPreflight.ParseDeviceLine(rawLine) is not { } entry) continue;
            if (entry.State == "device")
                online.Add(entry.Serial);
            else if (entry.State == "offline" && PixelValidation.IsNetworkSerial(entry.Serial))
                staleOfflineTcp.Add(entry.Serial);
        }
        return (online, staleOfflineTcp);
    }

    private string? PickPreferredSerial(List<string> online)
    {
        if (online.Count == 0) return null;
        string pinned = Config.EffectiveSerial;
        if (!string.IsNullOrWhiteSpace(pinned) && online.Contains(pinned, StringComparer.OrdinalIgnoreCase))
            return online.First(s => s.Equals(pinned, StringComparison.OrdinalIgnoreCase));
        string? firstUsb = online.FirstOrDefault(s => !PixelValidation.IsNetworkSerial(s));
        if (firstUsb != null) return firstUsb;
        if (!string.IsNullOrWhiteSpace(Config.LanIp))
        {
            string? lan = online.FirstOrDefault(s => s.StartsWith(Config.LanIp + ":", StringComparison.OrdinalIgnoreCase));
            if (lan != null) return lan;
        }
        if (!string.IsNullOrWhiteSpace(Config.TailscaleIp))
        {
            string? ts = online.FirstOrDefault(s => s.StartsWith(Config.TailscaleIp + ":", StringComparison.OrdinalIgnoreCase));
            if (ts != null) return ts;
        }
        if (!string.IsNullOrWhiteSpace(pinned))
        {
            // A pinned phone is never swapped for some other network device.
            return online.FirstOrDefault(s => PixelValidation.MdnsInstanceMatchesPinned(s, pinned));
        }
        return online[0];
    }

    private bool IsConfiguredDeviceHost(string host)
    {
        string wanted = host.Trim();
        if (wanted.Length == 0) return false;
        foreach (string? configured in new[] { Config.LanIp, Config.TailscaleIp, Config.TailscaleDns })
        {
            if (!string.IsNullOrWhiteSpace(configured) && string.Equals(wanted, configured.Trim(), StringComparison.OrdinalIgnoreCase))
                return true;
        }
        return false;
    }

    private static void AddUnique(List<string> list, string val)
    {
        if (!string.IsNullOrWhiteSpace(val) && !val.StartsWith(":") && !list.Contains(val, StringComparer.OrdinalIgnoreCase))
            list.Add(val);
    }

    public string ClassifyTransport(string serial)
    {
        if (string.IsNullOrWhiteSpace(serial)) return "Offline";
        if (!PixelValidation.IsNetworkSerial(serial))
            return "USB";
        if ((!string.IsNullOrWhiteSpace(Config.TailscaleIp) && serial.StartsWith(Config.TailscaleIp + ":", StringComparison.OrdinalIgnoreCase))
            || serial.StartsWith("100.", StringComparison.Ordinal))
            return "Tailscale";
        return "Wi-Fi LAN";
    }

    public async Task<(List<Dictionary<string, string>> Devices, List<string> StaleOffline, string? Preferred)> ListAdbDevicesDetailedAsync(CancellationToken ct = default)
    {
        var devices = new List<Dictionary<string, string>>();
        var stale = new List<string>();
        var online = new List<string>();
        var (rc, outStr, errStr) = await RunAdbAsync(new[] { "devices", "-l" }, timeoutMs: 4000, ct: ct).ConfigureAwait(false);
        LastDeviceProblem = PixelPreflight.DiagnoseDevices(AdbExecutablePath.Length > 0, rc, outStr, errStr);
        foreach (string rawLine in outStr.Split('\n', StringSplitOptions.RemoveEmptyEntries))
        {
            if (PixelPreflight.ParseDeviceLine(rawLine) is not { } entry) continue;
            var parts = Regex.Split(rawLine.Trim(), @"\s+");
            string serial = entry.Serial;
            string state = entry.State;
            var meta = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
            for (int i = 2; i < parts.Length; i++)
            {
                int idx = parts[i].IndexOf(':');
                if (idx > 0) meta[parts[i][..idx]] = parts[i][(idx + 1)..];
            }
            if (state == "device") online.Add(serial);
            else if (state == "offline" && PixelValidation.IsNetworkSerial(serial)) stale.Add(serial);
            devices.Add(new Dictionary<string, string>
            {
                ["serial"] = serial,
                ["state"] = state,
                ["transport"] = ClassifyTransport(serial),
                ["model"] = meta.GetValueOrDefault("model", ""),
                ["device"] = meta.GetValueOrDefault("device", ""),
                ["transport_id"] = meta.GetValueOrDefault("transport_id", "")
            });
        }
        return (devices, stale, PickPreferredSerial(online));
    }

    // -------------------------------------------------------------------------
    // Live Telemetry & Unredacted Notifications Probe
    // -------------------------------------------------------------------------

    /// <summary>The newest recorded telemetry sample (its UpdatedUtc is the sample time), or null before the first probe.</summary>
    public PixelTelemetry? LastTelemetry
    {
        get { lock (_telemetryCacheLock) return _lastTelemetry; }
    }

    /// <summary>Probes the device and records the sample as the newest telemetry.</summary>
    public async Task<PixelTelemetry> ProbeTelemetryAsync(bool allowDiscovery = true, CancellationToken ct = default)
    {
        var t = await ProbeTelemetryUncachedAsync(allowDiscovery, ct).ConfigureAwait(false);
        lock (_telemetryCacheLock)
        {
            if (_lastTelemetry == null || t.UpdatedUtc >= _lastTelemetry.UpdatedUtc)
                _lastTelemetry = t;
        }
        try { TelemetryProbed?.Invoke(t); } catch (Exception ex) { Log($"[telemetry] listener failed: {ex.Message}"); }
        return t;
    }

    /// <summary>
    /// The recorded sample when it is at most <paramref name="maxAge"/> old, otherwise one cheap probe
    /// (adb devices, no discovery or reconnect) shared by concurrent callers. Used for status reads with
    /// refresh=false, so the agent resources and SSE frames never serve hours-old data and standalone
    /// --mcp (which has no tray refresh) reports the real device state.
    /// </summary>
    public async Task<PixelTelemetry> GetRecentTelemetryAsync(TimeSpan maxAge, CancellationToken ct = default)
    {
        var cached = LastTelemetry;
        if (cached != null && DateTime.UtcNow - cached.UpdatedUtc <= maxAge) return cached;
        await _telemetryProbeGate.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            cached = LastTelemetry;
            if (cached != null && DateTime.UtcNow - cached.UpdatedUtc <= maxAge) return cached;
            return await ProbeTelemetryAsync(allowDiscovery: false, ct).ConfigureAwait(false);
        }
        finally
        {
            _telemetryProbeGate.Release();
        }
    }

    private async Task<PixelTelemetry> ProbeTelemetryUncachedAsync(bool allowDiscovery, CancellationToken ct)
    {
        string? serial = await ResolveOrReconnectAdbAsync(allowDiscovery, ct).ConfigureAwait(false);
        if (string.IsNullOrWhiteSpace(serial))
        {
            return new PixelTelemetry
            {
                Connected = false,
                TransportLabel = "Offline",
                UpdatedUtc = DateTime.UtcNow
            };
        }

        string notifFlag = Config.UnredactedNotifications ? " --noredact" : "";
        string shellProbe =
            "echo ===BAT===; dumpsys battery | grep -E 'level:|temperature:|AC powered:|USB powered:|Wireless powered:'; " +
            "echo ===PWR===; dumpsys power | grep -E 'mWakefulness=' | head -n 1; " +
            "echo ===KEY===; dumpsys window policy | grep -E 'showing=|isStatusBarKeyguard' | head -n 2; " +
            "echo ===WARP===; ps -A | grep -q '[w]arpkm-android' && echo RUNNING || echo STOPPED; " +
            $"echo ===NOTIF===; dumpsys notification{notifFlag} | grep -E 'NotificationRecord\\(|android\\.title=|android\\.text=|android\\.bigText=' | head -n 240";

        var (rc, outStr, _) = await RunAdbAsync(new[] { "-s", serial, "shell", shellProbe }, timeoutMs: 7000, ct: ct).ConfigureAwait(false);
        if (rc != 0 && string.IsNullOrWhiteSpace(outStr))
        {
            return new PixelTelemetry
            {
                Connected = false,
                TransportLabel = "Offline",
                UpdatedUtc = DateTime.UtcNow
            };
        }

        return ParseTelemetryOutput(serial, outStr);
    }

    private PixelTelemetry ParseTelemetryOutput(string serial, string raw)
    {
        var t = new PixelTelemetry
        {
            Connected = true,
            Serial = serial,
            TransportLabel = ClassifyTransport(serial),
            UpdatedUtc = DateTime.UtcNow
        };

        string section = "";
        var notifLines = new List<string>();

        foreach (string rawLine in raw.Split('\n'))
        {
            string ln = rawLine.Trim();
            if (ln.StartsWith("===", StringComparison.Ordinal) && ln.EndsWith("===", StringComparison.Ordinal))
            {
                section = ln;
                continue;
            }

            switch (section)
            {
                case "===BAT===":
                    if (ln.StartsWith("level:", StringComparison.OrdinalIgnoreCase))
                    {
                        if (int.TryParse(ln[6..].Trim(), NumberStyles.Integer, CultureInfo.InvariantCulture, out int lvl))
                            t.BatteryLevel = lvl;
                    }
                    else if (ln.StartsWith("temperature:", StringComparison.OrdinalIgnoreCase))
                    {
                        if (double.TryParse(ln[12..].Trim(), NumberStyles.Float, CultureInfo.InvariantCulture, out double rawT))
                            t.TempC = rawT / 10.0;
                    }
                    else if (ln.Equals("Wireless powered: true", StringComparison.OrdinalIgnoreCase))
                        t.ChargingLabel = "Wireless";
                    else if (ln.Equals("USB powered: true", StringComparison.OrdinalIgnoreCase))
                        t.ChargingLabel = "USB";
                    else if (ln.Equals("AC powered: true", StringComparison.OrdinalIgnoreCase))
                        t.ChargingLabel = "AC";
                    break;

                case "===PWR===":
                    if (ln.Contains("Awake", StringComparison.OrdinalIgnoreCase))
                        t.ScreenOn = true;
                    break;

                case "===KEY===":
                    if (ln.Contains("true", StringComparison.OrdinalIgnoreCase))
                        t.Locked = true;
                    break;

                case "===WARP===":
                    if (ln.Equals("RUNNING", StringComparison.OrdinalIgnoreCase))
                        t.WarpPeerRunning = true;
                    break;

                case "===NOTIF===":
                    notifLines.Add(rawLine);
                    break;
            }
        }

        t.Notifications = ParseNotifications(notifLines, maxItems: 25);
        return t;
    }

    public static List<PixelNotificationItem> ParseNotifications(List<string> lines, int maxItems)
    {
        var items = new List<PixelNotificationItem>();
        var seen = new HashSet<string>(StringComparer.Ordinal);

        string curPkg = "";
        string curApp = "";
        string curKey = "";
        string curTitle = "";
        string curText = "";
        string curBigText = "";
        bool skipRecord = false;
        bool inRecord = false;

        void FlushCurrent()
        {
            if (!inRecord || skipRecord || string.IsNullOrEmpty(curPkg)) return;
            string body = !string.IsNullOrWhiteSpace(curBigText) ? curBigText : curText;
            if (string.IsNullOrWhiteSpace(curTitle) && string.IsNullOrWhiteSpace(body)) return;

            string title = string.IsNullOrWhiteSpace(curTitle) ? curApp : curTitle;
            string dedupe = $"{curApp}|{title}|{body}";
            if (!seen.Add(dedupe)) return;

            items.Add(new PixelNotificationItem
            {
                Id = !string.IsNullOrEmpty(curKey) ? curKey : $"{curPkg}|{title}",
                Key = curKey,
                Package = curPkg,
                App = curApp,
                Title = title,
                Text = body
            });
        }

        foreach (string rawLine in lines)
        {
            string ln = rawLine.Trim();
            if (ln.Contains("NotificationRecord(", StringComparison.Ordinal))
            {
                FlushCurrent();
                if (items.Count >= maxItems) break;

                inRecord = true;
                curPkg = "";
                curApp = "";
                curKey = "";
                curTitle = "";
                curText = "";
                curBigText = "";
                skipRecord = ln.Contains("GROUP_SUMMARY", StringComparison.Ordinal)
                          || ln.Contains("AUTOGROUP_SUMMARY", StringComparison.Ordinal);

                var pkgMatch = Regex.Match(ln, @"pkg=([^\s]+)");
                if (pkgMatch.Success)
                    curPkg = pkgMatch.Groups[1].Value;

                var keyMatch = Regex.Match(ln, @"key=([^\s]+?)(?::\s+Notification\(|\s|$)");
                if (keyMatch.Success)
                    curKey = keyMatch.Groups[1].Value.TrimEnd(':');

                // Friendly display name (handles Chrome WebAPKs via groupKey=Web:<domain>)
                var webMatch = Regex.Match(ln, @"groupKey=Web:([^\s)]+)");
                if (webMatch.Success)
                {
                    curApp = webMatch.Groups[1].Value;
                }
                else if (!string.IsNullOrEmpty(curPkg))
                {
                    string[] segs = curPkg.Split('.');
                    curApp = segs.Length > 0 ? segs[^1] : curPkg;
                }
                continue;
            }

            if (!inRecord || skipRecord) continue;

            // Take ONLY the first non-redacted value for each field (skips publicVersion "Contents hidden" duplicates)
            if (string.IsNullOrEmpty(curTitle) && ln.Contains("android.title=", StringComparison.Ordinal))
            {
                string val = ExtractExtraValue(ln, "android.title=");
                if (!string.IsNullOrEmpty(val)) curTitle = val;
            }
            else if (string.IsNullOrEmpty(curText) && ln.Contains("android.text=", StringComparison.Ordinal))
            {
                string val = ExtractExtraValue(ln, "android.text=");
                if (!string.IsNullOrEmpty(val)) curText = val;
            }
            else if (string.IsNullOrEmpty(curBigText) && ln.Contains("android.bigText=", StringComparison.Ordinal))
            {
                string val = ExtractExtraValue(ln, "android.bigText=");
                if (!string.IsNullOrEmpty(val)) curBigText = val;
            }
        }

        if (items.Count < maxItems)
            FlushCurrent();

        return items;
    }

    private static string ExtractExtraValue(string line, string marker)
    {
        int idx = line.IndexOf(marker, StringComparison.Ordinal);
        if (idx < 0) return "";
        string val = line[(idx + marker.Length)..].Trim();

        // Android dumpsys format: String (actual text), SpannableString (actual text), CharSequence (text)
        // Also handles multi-line bigText truncated by grep (e.g. "String (First line" without closing ')')
        int openParen = val.IndexOf('(');
        if (openParen >= 0)
        {
            if (val.EndsWith(")", StringComparison.Ordinal))
            {
                val = val[(openParen + 1)..^1];
            }
            else
            {
                string prefix = val[..openParen].Trim();
                if (prefix.Length > 0 && prefix.All(c => char.IsLetterOrDigit(c) || c == '.' || c == '$'))
                    val = val[(openParen + 1)..];
            }
        }

        val = val.Trim();
        if (val.Length == 0
            || val.Equals("null", StringComparison.OrdinalIgnoreCase)
            || val.Equals("Contents hidden", StringComparison.OrdinalIgnoreCase)
            || val.Equals("String ()", StringComparison.OrdinalIgnoreCase))
        {
            return "";
        }
        return val;
    }

    // -------------------------------------------------------------------------
    // Hardware AV1 / D3D11 / NVDEC Mirroring (scrcpy v5.0.1 on Windows)
    // -------------------------------------------------------------------------

    public async Task<(bool Ok, string Message)> StartMirrorAsync(
        MirrorMode mode,
        string? codecOverride = null,
        bool? includeAudioOverride = null,
        CancellationToken ct = default,
        string? bitrateOverride = null,
        string? resolutionOverride = null,
        int? maxFpsOverride = null)
    {
        await _mirrorStartGate.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            return await StartMirrorCoreAsync(mode, codecOverride, includeAudioOverride, ct, bitrateOverride, resolutionOverride, maxFpsOverride)
                .ConfigureAwait(false);
        }
        finally
        {
            _mirrorStartGate.Release();
        }
    }

    private async Task<(bool Ok, string Message)> StartMirrorCoreAsync(
        MirrorMode mode,
        string? codecOverride,
        bool? includeAudioOverride,
        CancellationToken ct,
        string? bitrateOverride,
        string? resolutionOverride,
        int? maxFpsOverride)
    {
        StopMirror(killExternal: false);
        long generation;
        lock (_mirrorLock) generation = _mirrorGeneration;

        // A missing or too-old scrcpy fails every mode with only "Mirror exited immediately", so check first.
        string? blocker = await ScrcpyLaunchBlockerAsync(ct).ConfigureAwait(false);
        if (blocker != null)
        {
            Log($"[scrcpy] {blocker}");
            BannerMessage?.Invoke(blocker);
            return (false, blocker);
        }

        string? serial = await ResolveOrReconnectAdbAsync(allowDiscovery: true, ct).ConfigureAwait(false);
        if (string.IsNullOrWhiteSpace(serial))
        {
            string err = LastDeviceProblem is { } problem
                ? problem.Describe()
                : "Pixel unreachable — check USB, LAN Wi-Fi, or Tailscale Wireless Debugging.";
            BannerMessage?.Invoke(err);
            return (false, err);
        }

        string codec = (codecOverride ?? Prefs.VideoCodec).ToLowerInvariant();
        if (codec is not ("av1" or "h265" or "h264")) codec = "av1";

        string bitrate = !string.IsNullOrWhiteSpace(bitrateOverride) ? bitrateOverride.Trim() : (mode == MirrorMode.FlexDisplay ? "12M" : "16M");
        int maxFps = Math.Clamp(maxFpsOverride ?? 120, 15, 120);
        string flexRes = !string.IsNullOrWhiteSpace(resolutionOverride) ? resolutionOverride.Trim() : "1280x960/240";
        string camRes = !string.IsNullOrWhiteSpace(resolutionOverride) ? resolutionOverride.Trim() : "1920x1080";

        // Live anti-collision check against BeamWin's native Pixel audio mixer (127.0.0.1:18420)
        var liveBeam = await ProbeBeamAudioAsync(ct).ConfigureAwait(false);
        BeamAudioStateChanged?.Invoke(liveBeam);
        bool beamAudioBusy = liveBeam.Streaming;
        bool includeAudio = !beamAudioBusy && (includeAudioOverride ?? Prefs.MirrorIncludesAudio);

        // Native Windows D3D11/NVDEC hardware decode (--hwdec=auto). NEVER pass macOS --hwdec=videotoolbox!
        var args = new List<string>
        {
            "-s", serial,
            "--hwdec=auto"
        };

        switch (mode)
        {
            case MirrorMode.ScreenOff:
                args.AddRange(new[]
                {
                    $"--video-codec={codec}",
                    $"--video-bit-rate={bitrate}",
                    $"--max-fps={maxFps}",
                    "--keyboard=uhid",
                    "--turn-screen-off",
                    "--power-off-on-close",
                    "--keep-active",
                    "--window-title=Pixel Mirror"
                });
                if (!includeAudio) args.Add("--no-audio");
                break;

            case MirrorMode.ScreenOn:
                args.AddRange(new[]
                {
                    $"--video-codec={codec}",
                    $"--video-bit-rate={bitrate}",
                    $"--max-fps={maxFps}",
                    "--keyboard=uhid",
                    "--keep-active",
                    "--window-title=Pixel Mirror"
                });
                if (!includeAudio) args.Add("--no-audio");
                break;

            case MirrorMode.FlexDisplay:
                args.AddRange(new[]
                {
                    $"--new-display={flexRes}",
                    "--flex-display",
                    "--no-vd-destroy-content",
                    $"--video-codec={codec}",
                    $"--video-bit-rate={bitrate}",
                    $"--max-fps={maxFps}",
                    "--keyboard=uhid",
                    "--mouse=uhid",
                    "--turn-screen-off",
                    "--keep-active",
                    "--window-title=Pixel Flex Display"
                });
                if (!includeAudio) args.Add("--no-audio");
                break;

            case MirrorMode.Webcam:
                args.AddRange(new[]
                {
                    "--video-source=camera",
                    "--camera-facing=back",
                    $"--camera-size={camRes}",
                    $"--camera-fps={Math.Min(60, maxFps)}",
                    "--window-title=Pixel Camera"
                });
                if (!includeAudio) args.Add("--no-audio");
                break;
        }

        ProcessStartInfo psi;
        try
        {
            psi = CreatePinnedStartInfo(ScrcpyExecutablePath, args);
        }
        catch (Exception ex)
        {
            string msg = $"scrcpy launch failed: {ex.Message}. {PixelPreflight.ScrcpyInstallHint}";
            Log($"[scrcpy] {msg}");
            BannerMessage?.Invoke(msg);
            return (false, msg);
        }
        var proc = new Process { StartInfo = psi, EnableRaisingEvents = true };
        var stderrLock = new object();
        var stderrBuf = new StringBuilder();
        int exitedFlag = 0;
        int capturedExitCode = -1;
        int capturedPid = 0;

        proc.ErrorDataReceived += (_, e) =>
        {
            if (!string.IsNullOrWhiteSpace(e.Data))
            {
                lock (stderrLock)
                {
                    if (stderrBuf.Length < 1000)
                        stderrBuf.AppendLine(e.Data);
                }
            }
        };
        proc.OutputDataReceived += (_, _) => { };

        proc.Exited += (_, _) =>
        {
            try { capturedExitCode = proc.ExitCode; } catch { }
            Interlocked.Exchange(ref exitedFlag, 1);

            bool wasTracked = false;
            lock (_mirrorLock)
            {
                if (ReferenceEquals(_mirrorProcess, proc))
                {
                    _mirrorProcess = null;
                    _activeMirrorMode = null;
                    wasTracked = true;
                }
            }
            if (wasTracked)
            {
                MirrorStateChanged?.Invoke(null);
            }
            try { proc.Dispose(); } catch { }
        };

        try
        {
            proc.Start();
            try { capturedPid = proc.Id; } catch { }
            try { proc.StandardInput.Close(); } catch { }
            proc.BeginOutputReadLine();
            proc.BeginErrorReadLine();
        }
        catch (Exception ex)
        {
            try { proc.Dispose(); } catch { }
            string msg = $"scrcpy launch failed: {ex.Message}";
            Log($"[scrcpy] {msg}");
            BannerMessage?.Invoke(msg);
            return (false, msg);
        }

        bool superseded;
        lock (_mirrorLock)
        {
            superseded = _mirrorGeneration != generation;
            if (!superseded && Volatile.Read(ref exitedFlag) == 0)
            {
                _mirrorProcess = proc;
                _activeMirrorMode = mode;
            }
        }
        if (superseded)
        {
            try
            {
                if (!proc.HasExited) proc.Kill(entireProcessTree: true);
            }
            catch { }
            string msg = "Mirror start cancelled: a stop was requested while it was starting.";
            Log($"[scrcpy] {msg}");
            return (false, msg);
        }
        if (Volatile.Read(ref exitedFlag) == 0)
            MirrorStateChanged?.Invoke(mode);

        // Give scrcpy 450ms to surface instant startup failures (e.g. disconnected device)
        await Task.Delay(450, ct).ConfigureAwait(false);
        bool hasExitedNow = Volatile.Read(ref exitedFlag) != 0;
        if (!hasExitedNow)
        {
            try { hasExitedNow = proc.HasExited; }
            catch (ObjectDisposedException) { hasExitedNow = true; }
            catch { }
        }

        if (hasExitedNow)
        {
            string errDetail;
            lock (stderrLock) errDetail = stderrBuf.ToString().Trim();
            string lastLine = errDetail.Split('\n', StringSplitOptions.RemoveEmptyEntries).LastOrDefault()
                              ?? $"exit {capturedExitCode}";
            string msg = $"Mirror exited immediately: {lastLine}";
            Log($"[scrcpy] {msg}");
            BannerMessage?.Invoke(msg);
            return (false, msg);
        }

        if (mode == MirrorMode.Webcam)
        {
            string okMsg = "1080p60 Cam active (D3D11/NVDEC)";
            Log($"[scrcpy] started pid={capturedPid} mode={mode} serial={serial}");
            BannerMessage?.Invoke(okMsg);
            return (true, okMsg);
        }
        else
        {
            string okMsg = $"{mode.DisplayLabel()} active ({codec.ToUpperInvariant()} · D3D11/NVDEC)";
            Log($"[scrcpy] started pid={capturedPid} mode={mode} serial={serial} codec={codec}");
            BannerMessage?.Invoke(okMsg);
            return (true, okMsg);
        }
    }

    // -------------------------------------------------------------------------
    // BeamWin Native Pixel Audio Mixer IPC (127.0.0.1:18420/pixel-audio)
    // -------------------------------------------------------------------------

    private static async Task<BeamPixelAudioState?> RequestBeamAudioAsync(string path, HttpMethod method, int timeoutMs = 700, CancellationToken ct = default)
    {
        try
        {
            using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            cts.CancelAfter(timeoutMs);
            using var req = new HttpRequestMessage(method, BeamApiBase + path);
            using var resp = await SharedHttp.SendAsync(req, cts.Token).ConfigureAwait(false);
            if (!resp.IsSuccessStatusCode) return null;
            string body = await resp.Content.ReadAsStringAsync(cts.Token).ConfigureAwait(false);
            using var doc = JsonDocument.Parse(body);
            var root = doc.RootElement;
            return new BeamPixelAudioState
            {
                Reachable = true,
                Streaming = root.TryGetProperty("streaming", out var st) && st.ValueKind == JsonValueKind.True,
                Connecting = root.TryGetProperty("connecting", out var cn) && cn.ValueKind == JsonValueKind.True,
                Route = root.TryGetProperty("output_route", out var rt) ? (rt.GetString() ?? "") : "",
                Status = root.TryGetProperty("status", out var sd) ? (sd.GetString() ?? "") : ""
            };
        }
        catch
        {
            return null;
        }
    }

    public async Task<BeamPixelAudioState> ProbeBeamAudioAsync(CancellationToken ct = default)
    {
        var st = await RequestBeamAudioAsync("/pixel-audio", HttpMethod.Get, timeoutMs: 450, ct: ct).ConfigureAwait(false);
        return st ?? new BeamPixelAudioState { Reachable = false };
    }

    public async Task<(BeamPixelAudioState State, string Message)> ControlBeamAudioAsync(string action, CancellationToken ct = default)
    {
        string norm = action.ToLowerInvariant();
        if (norm == "toggle") return await ToggleBeamAudioAsync(ct).ConfigureAwait(false);
        string path = norm == "start" ? "/pixel-audio/start" : (norm == "stop" ? "/pixel-audio/stop" : "/pixel-audio");
        HttpMethod method = path == "/pixel-audio" ? HttpMethod.Get : HttpMethod.Post;
        var st = await RequestBeamAudioAsync(path, method, timeoutMs: 1000, ct: ct).ConfigureAwait(false);
        if (st != null)
        {
            BeamAudioStateChanged?.Invoke(st);
            return (st, string.IsNullOrWhiteSpace(st.Status) ? $"Beam audio {norm} OK" : st.Status);
        }
        return (new BeamPixelAudioState { Reachable = false }, "Beam unreachable on :18420 — launch BeamWin first.");
    }

    public async Task<(BeamPixelAudioState State, string Banner)> ToggleBeamAudioAsync(CancellationToken ct = default)
    {
        var st = await RequestBeamAudioAsync("/pixel-audio/toggle", HttpMethod.Post, timeoutMs: 1000, ct: ct).ConfigureAwait(false);
        if (st == null)
        {
            // Try starting BeamWin tray silently via its Scheduled Task if not running
            _ = await RunProcessAsync(SchtasksExePath, new[] { "/Run", "/TN", "BeamWin-Tray" }, timeoutMs: 3000, ct: ct).ConfigureAwait(false);
            for (int i = 0; i < 12; i++)
            {
                await Task.Delay(200, ct).ConfigureAwait(false);
                var probe = await RequestBeamAudioAsync("/pixel-audio", HttpMethod.Get, timeoutMs: 350, ct: ct).ConfigureAwait(false);
                if (probe != null)
                {
                    st = await RequestBeamAudioAsync("/pixel-audio/start", HttpMethod.Post, timeoutMs: 1000, ct: ct).ConfigureAwait(false);
                    break;
                }
            }
        }

        if (st != null)
        {
            string msg = (st.Connecting || st.Streaming)
                ? $"Beam Pixel mixer: {(string.IsNullOrWhiteSpace(st.Status) ? "Connecting…" : st.Status)}"
                : "Stopped Pixel audio in Beam";
            return (st, msg);
        }

        return (new BeamPixelAudioState { Reachable = false }, "Beam unreachable on :18420 — launch BeamWin first.");
    }

    // -------------------------------------------------------------------------
    // DeskPresence BLE Proximity Integration (~/.config/desk-presence/status.json)
    // -------------------------------------------------------------------------

    public DeskPresenceSnapshot ProbeDeskPresence()
    {
        var snap = new DeskPresenceSnapshot();
        try
        {
            if (!File.Exists(DeskPresenceStatusPath))
                return snap;

            string raw = File.ReadAllText(DeskPresenceStatusPath);
            using var doc = JsonDocument.Parse(raw);
            var root = doc.RootElement;

            double tsMs = root.TryGetProperty("timestamp_ms", out var tsEl) && tsEl.TryGetDouble(out double d) ? d : 0;
            double nowSec = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() / 1000.0;
            double ageSec = nowSec - (tsMs / 1000.0);

            snap.Running = ageSec >= -5 && ageSec < 15;
            snap.Enabled = !root.TryGetProperty("enabled", out var enEl) || enEl.ValueKind != JsonValueKind.False;
            snap.LastEvent = root.TryGetProperty("last_event", out var evEl) ? (evEl.GetString() ?? "") : "";

            if (root.TryGetProperty("pixel", out var px) && px.ValueKind == JsonValueKind.Object)
            {
                int pxAge = px.TryGetProperty("age_ms", out var ageEl) && ageEl.TryGetInt32(out int a) ? a : -1;
                bool seen = px.TryGetProperty("seen", out var seenEl) && seenEl.ValueKind == JsonValueKind.True;
                snap.PixelSeen = seen && pxAge >= 0 && pxAge < 15000;
                snap.PixelRssi = px.TryGetProperty("ema_rssi", out var rssiEl) && rssiEl.TryGetDouble(out double r) ? r : -127;
                snap.PixelDocked = px.TryGetProperty("wireless_docked", out var dkEl) && dkEl.ValueKind == JsonValueKind.True;
            }
        }
        catch { }
        return snap;
    }

    public Task<(DeskPresenceSnapshot Snapshot, string Banner)> ToggleDeskPresencePauseAsync(bool currentlyEnabled, CancellationToken ct = default)
        => SetDeskPresenceEnabledAsync(!currentlyEnabled, ct);

    public async Task<(DeskPresenceSnapshot Snapshot, string Banner)> SetDeskPresenceEnabledAsync(bool enable, CancellationToken ct = default)
    {
        string flag = enable ? "--resume" : "--pause";
        string? exePath = DeskPresenceExeCandidates.FirstOrDefault(File.Exists);
        bool applied = false;

        if (!string.IsNullOrEmpty(exePath))
        {
            var (rc, _, _) = await RunProcessAsync(exePath, new[] { flag }, timeoutMs: 3000, ct: ct).ConfigureAwait(false);
            applied = rc == 0;
            await Task.Delay(280, ct).ConfigureAwait(false);
        }
        else
        {
            // Direct config fallback if DeskPresenceService.exe path differs
            try
            {
                string cfgPath = Path.Combine(UserHome, ".config", "desk-presence", "config.json");
                if (File.Exists(cfgPath))
                {
                    var node = System.Text.Json.Nodes.JsonNode.Parse(File.ReadAllText(cfgPath))?.AsObject();
                    if (node != null)
                    {
                        string key = node.ContainsKey("enabled") ? "enabled" : "Enabled";
                        node[key] = enable;
                        File.WriteAllText(cfgPath, node.ToJsonString(new JsonSerializerOptions { WriteIndented = true }));
                        applied = true;
                        await Task.Delay(1100, ct).ConfigureAwait(false);
                    }
                }
            }
            catch { }
        }

        var snap = ProbeDeskPresence();
        if (!applied && !snap.Running)
            return (snap, "DeskPresence not installed or daemon offline.");

        string msg = enable ? "DeskPresence resumed" : "DeskPresence paused (no auto-lock/wake)";
        return (snap, msg);
    }

    // -------------------------------------------------------------------------
    // Start at Login (Scheduled Task \PixelWin-Tray or HKCU Run fallback)
    // -------------------------------------------------------------------------

    private static bool IsElevatedProcess()
    {
        try
        {
            using var id = WindowsIdentity.GetCurrent();
            return new WindowsPrincipal(id).IsInRole(WindowsBuiltInRole.Administrator);
        }
        catch { return false; }
    }

    // Absolute system paths: an elevated process must never resolve these through the exe directory.
    private static readonly string PowerShellExePath = Path.Combine(Environment.SystemDirectory, "WindowsPowerShell", "v1.0", "powershell.exe");
    private static readonly string SchtasksExePath = Path.Combine(Environment.SystemDirectory, "schtasks.exe");

    private const int TokenElevationTypeClass = 18;   // TOKEN_INFORMATION_CLASS.TokenElevationType
    private const int TokenElevationTypeFull = 2;     // TOKEN_ELEVATION_TYPE.TokenElevationTypeFull

    [System.Runtime.InteropServices.DllImport("advapi32.dll", SetLastError = true)]
    private static extern bool GetTokenInformation(IntPtr tokenHandle, int tokenInformationClass, out int tokenInformation, int tokenInformationLength, out int returnLength);

    /// <summary>
    /// True when this process runs with the full token of a UAC split-token administrator ("Run as
    /// administrator" or a RunLevel Highest task). PixelWin loads code from user-writable locations
    /// (its own publish folder, update.ps1/build.ps1, the WinGet adb/scrcpy paths), so running it
    /// elevated would let any process of the same user gain admin rights without a UAC prompt.
    /// With UAC turned off there is no split token and no integrity boundary, so this stays false.
    /// </summary>
    public static bool IsUacElevated()
    {
        try
        {
            using var id = WindowsIdentity.GetCurrent();
            return GetTokenInformation(id.Token, TokenElevationTypeClass, out int type, sizeof(int), out _)
                && type == TokenElevationTypeFull;
        }
        catch { return false; }
    }

    /// <summary>
    /// Older builds registered \PixelWin-Tray and \PixelWin-Updater with RunLevel Highest. Switch any
    /// such task to Limited, keeping its triggers, action and settings. Changing a Highest task needs
    /// an elevated caller, so this is run from an elevated start. TrayTaskReady is true when the tray
    /// task exists, now runs Limited and is enabled, so it can be started to relaunch unelevated.
    /// </summary>
    public static (bool TrayTaskReady, string Report) DowngradeHighestScheduledTasks()
    {
        string ps = $@"
$ErrorActionPreference = 'Stop'
$out = @()
$ready = $false
foreach ($name in @('{ScheduledTaskName}', '{UpdaterTaskName}')) {{
    $t = Get-ScheduledTask -TaskName $name -ErrorAction SilentlyContinue
    if ($null -eq $t) {{ $out += ""$name=absent""; continue }}
    if ([string]$t.Principal.RunLevel -eq 'Highest') {{
        try {{
            $t.Principal.RunLevel = 'Limited'
            Set-ScheduledTask -InputObject $t | Out-Null
            $out += ""$name=downgraded""
        }} catch {{ $out += ""$name=downgrade_failed""; continue }}
    }} else {{ $out += ""$name="" + [string]$t.Principal.RunLevel }}
    if ($name -eq '{ScheduledTaskName}') {{
        # Re-read: only relaunch through a task that really runs Limited, or the restart would loop.
        $now = Get-ScheduledTask -TaskName $name
        if ([string]$now.Principal.RunLevel -eq 'Limited' -and [string]$now.State -ne 'Disabled') {{ $ready = $true }}
    }}
}}
$out -join ' '
if ($ready) {{ 'TRAY_READY' }}";
        var (ok, stdout) = RunHiddenPowerShellCapture(ps, timeoutMs: 20_000);
        string report = string.Join(" ", stdout.Split('\n', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)
            .Where(l => l != "TRAY_READY"));
        bool ready = ok && stdout.Split('\n').Any(l => l.Trim() == "TRAY_READY");
        return (ready, ok ? report : $"task check failed ({report})");
    }

    /// <summary>
    /// Starts \PixelWin-Tray a few seconds from now, after this (elevated) instance has exited and
    /// released the single-instance mutex. The Task Scheduler starts it with the task's own Limited
    /// run level, so the new instance runs unelevated.
    /// </summary>
    public static bool ScheduleTrayTaskRestart()
    {
        try
        {
            var psi = new ProcessStartInfo(PowerShellExePath)
            {
                UseShellExecute = false,
                CreateNoWindow = true
            };
            psi.ArgumentList.Add("-NoProfile");
            psi.ArgumentList.Add("-NonInteractive");
            psi.ArgumentList.Add("-WindowStyle");
            psi.ArgumentList.Add("Hidden");
            psi.ArgumentList.Add("-Command");
            psi.ArgumentList.Add($"Start-Sleep -Seconds 4; Start-ScheduledTask -TaskName '{ScheduledTaskName}'");
            using var p = Process.Start(psi);
            return p != null;
        }
        catch { return false; }
    }

    /// <summary>
    /// True when the task exists and is enabled. Reads the task's XML definition (schtasks /XML), whose
    /// element names and values are the same in every display language; the /FO LIST text is localized
    /// ("Status:" / "Disabled"), so parsing it read disabled tasks as enabled on non-English Windows.
    /// </summary>
    private static bool IsScheduledTaskEnabled(string taskName = ScheduledTaskName)
    {
        try
        {
            var psi = new ProcessStartInfo(SchtasksExePath)
            {
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardOutput = true,
                RedirectStandardError = true
            };
            psi.ArgumentList.Add("/Query");
            psi.ArgumentList.Add("/TN");
            psi.ArgumentList.Add(taskName);
            psi.ArgumentList.Add("/XML");
            using var p = Process.Start(psi);
            if (p == null) return false;
            var stdoutTask = p.StandardOutput.ReadToEndAsync();
            _ = p.StandardError.ReadToEndAsync();
            if (!p.WaitForExit(5000))
            {
                try { p.Kill(); } catch { }
                return false;
            }
            if (p.ExitCode != 0 || !stdoutTask.Wait(1000)) return false;
            return TaskXmlIsEnabled(stdoutTask.Result) ?? false;
        }
        catch { return false; }
    }

    /// <summary>
    /// Settings/Enabled of a Task Scheduler XML definition: true when the element is absent (the
    /// default), false when it is "false", null when the text is not a task definition.
    /// </summary>
    internal static bool? TaskXmlIsEnabled(string xml)
    {
        try
        {
            // The declaration says UTF-16; parsing from a string ignores it.
            var root = System.Xml.Linq.XDocument.Parse(xml.Trim()).Root;
            System.Xml.Linq.XNamespace ns = "http://schemas.microsoft.com/windows/2004/02/mit/task";
            if (root == null || root.Name != ns + "Task") return null;
            var enabled = root.Element(ns + "Settings")?.Element(ns + "Enabled");
            if (enabled == null) return true;
            return !string.Equals(enabled.Value.Trim(), "false", StringComparison.OrdinalIgnoreCase);
        }
        catch (System.Xml.XmlException) { return null; }
    }

    public bool GetStartAtLogin()
    {
        if (IsScheduledTaskEnabled(ScheduledTaskName)) return true;
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(RunRegistryPath, writable: false);
            return !string.IsNullOrWhiteSpace(key?.GetValue(RunValueName) as string);
        }
        catch { return false; }
    }

    public bool SetStartAtLogin(bool enable)
    {
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(RunRegistryPath, writable: true);
            if (enable)
            {
                string? exePath = Environment.ProcessPath;
                if (string.IsNullOrWhiteSpace(exePath)) return false;

                if (IsElevatedProcess())
                {
                    // PixelWin never needs admin rights: the task always runs Limited, never Highest,
                    // even when the process registering it is an administrator.
                    string ps = $@"
$action = New-ScheduledTaskAction -Execute '{exePath.Replace("'", "''")}' -Argument '--tray'
$trigger = New-ScheduledTaskTrigger -AtLogOn -User ""$env:COMPUTERNAME\$env:USERNAME""
$principal = New-ScheduledTaskPrincipal -UserId ""$env:COMPUTERNAME\$env:USERNAME"" -LogonType Interactive -RunLevel Limited
$settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit ([TimeSpan]::Zero) -MultipleInstances IgnoreNew -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1)
Register-ScheduledTask -TaskName '{ScheduledTaskName}' -Action $action -Trigger $trigger -Principal $principal -Settings $settings -Force | Out-Null";
                    if (RunHiddenPowerShellSync(ps))
                    {
                        key?.DeleteValue(RunValueName, throwOnMissingValue: false);
                        return true;
                    }
                }
                key?.SetValue(RunValueName, $"\"{exePath}\" --tray");
                return true;
            }
            else
            {
                key?.DeleteValue(RunValueName, throwOnMissingValue: false);
                RunHiddenPowerShellSync($"Disable-ScheduledTask -TaskName '{ScheduledTaskName}' -ErrorAction SilentlyContinue | Out-Null");
                return !IsScheduledTaskEnabled(ScheduledTaskName);
            }
        }
        catch
        {
            return false;
        }
    }

    // -------------------------------------------------------------------------
    // Auto-Update Integration (windows/update.ps1 & \PixelWin-Updater)
    // -------------------------------------------------------------------------

    /// <summary>
    /// windows\update.ps1 of the checkout this exe was built from, or null. Only fixed layouts are
    /// accepted (no walk up the directory tree), and the script is run only when it and its folder
    /// are owned by the current user (or Administrators / SYSTEM) and are not writable by broad
    /// groups such as Users, Authenticated Users or Everyone.
    /// </summary>
    public static string? ResolveUpdateScriptPath()
    {
        foreach (string candidate in UpdateScriptCandidates())
        {
            if (!File.Exists(candidate)) continue;
            string? problem = UpdateScriptTrustProblem(candidate);
            if (problem == null) return candidate;
            Log($"[update] ignoring {candidate}: {problem}");
        }
        return null;
    }

    private static IEnumerable<string> UpdateScriptCandidates()
    {
        // <repo>\windows\PixelWin\publish\PixelWin.exe (build.ps1) or
        // <repo>\windows\PixelWin\bin\<configuration>\<tfm>\PixelWin.exe (dotnet build).
        DirectoryInfo? project = null;
        try
        {
            var baseDir = new DirectoryInfo(Path.TrimEndingDirectorySeparator(AppContext.BaseDirectory));
            if (baseDir.Name.Equals("publish", StringComparison.OrdinalIgnoreCase))
                project = baseDir.Parent;
            else if (baseDir.Parent?.Parent is { } bin && bin.Name.Equals("bin", StringComparison.OrdinalIgnoreCase))
                project = bin.Parent;
        }
        catch { }
        if (project != null && project.Name.Equals("PixelWin", StringComparison.OrdinalIgnoreCase)
            && project.Parent is { } windowsDir && windowsDir.Name.Equals("windows", StringComparison.OrdinalIgnoreCase))
            yield return Path.Combine(windowsDir.FullName, "update.ps1");

        yield return Path.Combine(UserHome, "Projects", "pixel", "windows", "update.ps1");
        yield return Path.Combine(UserHome, "Projects", "Pixel", "windows", "update.ps1");
    }

    private const FileSystemRights UntrustedWriteRights =
        FileSystemRights.WriteData | FileSystemRights.AppendData | FileSystemRights.DeleteSubdirectoriesAndFiles |
        FileSystemRights.Delete | FileSystemRights.ChangePermissions | FileSystemRights.TakeOwnership;

    /// <summary>Why update.ps1 must not be run (untrusted owner or broadly writable), or null when it may.</summary>
    internal static string? UpdateScriptTrustProblem(string scriptPath)
    {
        try
        {
            using var me = WindowsIdentity.GetCurrent();
            var trustedOwners = new List<SecurityIdentifier>
            {
                new(WellKnownSidType.BuiltinAdministratorsSid, null),
                new(WellKnownSidType.LocalSystemSid, null)
            };
            if (me.User != null) trustedOwners.Add(me.User);
            var broad = new[]
            {
                new SecurityIdentifier(WellKnownSidType.WorldSid, null),
                new SecurityIdentifier(WellKnownSidType.BuiltinUsersSid, null),
                new SecurityIdentifier(WellKnownSidType.AuthenticatedUserSid, null),
                new SecurityIdentifier(WellKnownSidType.InteractiveSid, null)
            };

            var file = new FileInfo(scriptPath);
            var targets = new List<(string Label, FileSystemSecurity Acl)> { ("script", file.GetAccessControl()) };
            if (file.Directory != null) targets.Add(("folder", file.Directory.GetAccessControl()));
            foreach (var (label, acl) in targets)
            {
                if (acl.GetOwner(typeof(SecurityIdentifier)) is not SecurityIdentifier owner || !trustedOwners.Contains(owner))
                    return $"the {label} is owned by another account";
                foreach (FileSystemAccessRule rule in acl.GetAccessRules(true, true, typeof(SecurityIdentifier)))
                {
                    if (rule.AccessControlType == AccessControlType.Allow
                        && rule.IdentityReference is SecurityIdentifier sid && broad.Contains(sid)
                        && (rule.FileSystemRights & UntrustedWriteRights) != 0)
                        return $"the {label} is writable by {sid.Value}";
                }
            }
            return null;
        }
        catch (Exception ex)
        {
            return $"cannot read its permissions ({ex.Message})";
        }
    }

    public UpdaterSnapshot ProbeUpdaterState()
    {
        var snap = new UpdaterSnapshot();
        try
        {
            if (!File.Exists(UpdaterStatePath))
                return snap;
            using var doc = JsonDocument.Parse(File.ReadAllText(UpdaterStatePath));
            var root = doc.RootElement;
            snap.Status = root.TryGetProperty("status", out var s) ? (s.GetString() ?? "unknown") : "unknown";
            snap.CurrentSha = root.TryGetProperty("current_sha", out var c) ? (c.GetString() ?? "") : "";
            snap.RemoteSha = root.TryGetProperty("remote_sha", out var r) ? (r.GetString() ?? "") : "";
            snap.PendingRestart = root.TryGetProperty("pending_restart", out var p) && p.ValueKind == JsonValueKind.True;
            snap.LastError = root.TryGetProperty("last_error", out var e) ? (e.GetString() ?? "") : "";
            snap.LastCheckedUtc = root.TryGetProperty("last_checked_utc", out var lc) ? (lc.GetString() ?? "") : "";
            snap.LastUpdatedUtc = root.TryGetProperty("last_updated_utc", out var lu) ? (lu.GetString() ?? "") : "";
        }
        catch { }
        return snap;
    }

    public bool GetAutoUpdateEnabled() => IsScheduledTaskEnabled(UpdaterTaskName);

    public bool SetAutoUpdateEnabled(bool enable)
    {
        try
        {
            if (enable)
            {
                string? script = ResolveUpdateScriptPath();
                if (string.IsNullOrWhiteSpace(script)) return false;
                // Always Limited: update.ps1 and build.ps1 live in the user-writable checkout, so
                // running them elevated would hand admin rights to anything that can edit them.
                const string runLevel = "Limited";
                string escaped = script.Replace("'", "''");
                string psExe = PowerShellExePath.Replace("'", "''");
                string ps = $@"
$action = New-ScheduledTaskAction -Execute '{psExe}' -Argument '-NoProfile -NonInteractive -WindowStyle Hidden -ExecutionPolicy Bypass -File ""{escaped}""'
$t1 = New-ScheduledTaskTrigger -AtLogOn -User ""$env:COMPUTERNAME\$env:USERNAME""
$t2 = New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes(1) -RepetitionInterval (New-TimeSpan -Minutes 5) -RepetitionDuration (New-TimeSpan -Days 3650)
$principal = New-ScheduledTaskPrincipal -UserId ""$env:COMPUTERNAME\$env:USERNAME"" -LogonType Interactive -RunLevel {runLevel}
$settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable -ExecutionTimeLimit (New-TimeSpan -Minutes 10) -MultipleInstances IgnoreNew
Register-ScheduledTask -TaskName '{UpdaterTaskName}' -Action $action -Trigger @($t1, $t2) -Principal $principal -Settings $settings -Force | Out-Null";
                return RunHiddenPowerShellSync(ps);
            }
            else
            {
                RunHiddenPowerShellSync($"Disable-ScheduledTask -TaskName '{UpdaterTaskName}' -ErrorAction SilentlyContinue | Out-Null");
                return !IsScheduledTaskEnabled(UpdaterTaskName);
            }
        }
        catch
        {
            return false;
        }
    }

    public async Task<(bool Ok, string Message)> CheckAndTriggerUpdateAsync(bool checkOnly = false, bool runInline = false, CancellationToken ct = default)
    {
        // update.ps1 pulls and runs build.ps1 from the user-writable checkout: never run it elevated.
        if (IsUacElevated())
            return (false, "Refusing to run the updater from an elevated (administrator) process. Run PixelWin without administrator rights.");

        string? script = ResolveUpdateScriptPath();
        if (string.IsNullOrWhiteSpace(script))
            return (false, "Updater script not found (expected windows\\update.ps1).");

        if (runInline)
        {
            var args = new List<string> { "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", script };
            if (checkOnly) args.Add("-CheckOnly");
            var (rc, stdout, stderr) = await RunProcessAsync(PowerShellExePath, args, timeoutMs: 120_000, ct: ct).ConfigureAwait(false);
            string detail = !string.IsNullOrWhiteSpace(stdout) ? stdout : stderr;
            return (rc == 0, string.IsNullOrWhiteSpace(detail) ? (rc == 0 ? "Update complete." : $"Update failed (exit {rc}).") : detail);
        }

        // Fast ~120ms pre-check first; only spawn detached background updater if an update/restart is needed
        var (checkRc, checkOut, checkErr) = await RunProcessAsync(
            PowerShellExePath,
            new[] { "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", script, "-CheckOnly" },
            timeoutMs: 8000,
            ct: ct).ConfigureAwait(false);

        if (checkRc != 0)
        {
            string err = !string.IsNullOrWhiteSpace(checkErr) ? checkErr : checkOut;
            return (false, string.IsNullOrWhiteSpace(err) ? "Update check failed (offline?)." : $"Update check failed: {err}");
        }

        string line = checkOut.Split('\n', StringSplitOptions.RemoveEmptyEntries).LastOrDefault()?.Trim() ?? "";
        if (line.StartsWith("UP_TO_DATE", StringComparison.OrdinalIgnoreCase))
        {
            string sha = line.Length > 11 ? line[11..].Trim() : "";
            return (true, string.IsNullOrEmpty(sha) ? "PixelWin is up to date." : $"PixelWin is up to date ({sha}).");
        }

        if (checkOnly)
            return (true, line);

        // Launch update.ps1 detached so it can safely rebuild and restart PixelWin without killing this IPC reply
        try
        {
            var psi = new ProcessStartInfo(PowerShellExePath)
            {
                UseShellExecute = false,
                CreateNoWindow = true
            };
            psi.ArgumentList.Add("-NoProfile");
            psi.ArgumentList.Add("-NonInteractive");
            psi.ArgumentList.Add("-WindowStyle");
            psi.ArgumentList.Add("Hidden");
            psi.ArgumentList.Add("-ExecutionPolicy");
            psi.ArgumentList.Add("Bypass");
            psi.ArgumentList.Add("-File");
            psi.ArgumentList.Add(script);
            if (line.StartsWith("BUILD_FAILED", StringComparison.OrdinalIgnoreCase))
                psi.ArgumentList.Add("-Force");
            Process.Start(psi);
            return (true, $"Updating PixelWin in background ({line})…");
        }
        catch (Exception ex)
        {
            return (false, $"Failed to launch updater: {ex.Message}");
        }
    }

    private static (bool Ok, string Stdout) RunHiddenPowerShellCapture(string script, int timeoutMs)
    {
        try
        {
            var psi = new ProcessStartInfo(PowerShellExePath)
            {
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardOutput = true,
                RedirectStandardError = true
            };
            psi.ArgumentList.Add("-NoProfile");
            psi.ArgumentList.Add("-NonInteractive");
            psi.ArgumentList.Add("-WindowStyle");
            psi.ArgumentList.Add("Hidden");
            psi.ArgumentList.Add("-Command");
            psi.ArgumentList.Add(script);
            using var p = Process.Start(psi);
            if (p == null) return (false, "");
            var stdoutTask = p.StandardOutput.ReadToEndAsync();
            _ = p.StandardError.ReadToEndAsync();
            if (!p.WaitForExit(timeoutMs))
            {
                try { p.Kill(entireProcessTree: true); } catch { }
                return (false, "timed out");
            }
            string stdout = stdoutTask.Wait(1000) ? stdoutTask.Result : "";
            return (p.ExitCode == 0, stdout.Trim());
        }
        catch (Exception ex) { return (false, ex.Message); }
    }

    private static bool RunHiddenPowerShellSync(string script)
    {
        try
        {
            var psi = new ProcessStartInfo(PowerShellExePath)
            {
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardOutput = true,
                RedirectStandardError = true
            };
            psi.ArgumentList.Add("-NoProfile");
            psi.ArgumentList.Add("-NonInteractive");
            psi.ArgumentList.Add("-WindowStyle");
            psi.ArgumentList.Add("Hidden");
            psi.ArgumentList.Add("-Command");
            psi.ArgumentList.Add(script);
            using var p = Process.Start(psi);
            if (p == null) return false;
            // Drain both pipes so a chatty script cannot block on a full buffer.
            _ = p.StandardOutput.ReadToEndAsync();
            _ = p.StandardError.ReadToEndAsync();
            if (!p.WaitForExit(20_000))
            {
                // ExitCode would throw on a running process; a hung registration counts as failed.
                try { p.Kill(entireProcessTree: true); } catch { }
                return false;
            }
            return p.ExitCode == 0;
        }
        catch { return false; }
    }

    public (bool Stopped, string Message) StopMirror(bool killExternal = true)
    {
        Process? proc;
        lock (_mirrorLock)
        {
            proc = _mirrorProcess;
            _mirrorProcess = null;
            _activeMirrorMode = null;
            _mirrorGeneration++;
        }

        bool stoppedAny = false;
        if (proc != null)
        {
            try
            {
                if (!proc.HasExited)
                {
                    proc.Kill(entireProcessTree: true);
                    proc.WaitForExit(1500);
                    stoppedAny = true;
                }
            }
            catch { }
            try { proc.Dispose(); } catch { }
        }

        // No tracked process (e.g. started before a tray restart): stop only scrcpy windows this app opens, never
        // another device's or another tool's scrcpy session.
        if (killExternal && !stoppedAny)
        {
            try
            {
                foreach (var p in Process.GetProcessesByName("scrcpy"))
                {
                    try
                    {
                        if (IsPixelMirrorWindowTitle(p.MainWindowTitle))
                        {
                            p.Kill(entireProcessTree: true);
                            stoppedAny = true;
                        }
                    }
                    catch { }
                    finally { p.Dispose(); }
                }
            }
            catch { }
        }

        MirrorStateChanged?.Invoke(null);
        return (stoppedAny, stoppedAny ? "Stopped scrcpy mirror window." : "No active mirror window.");
    }

    /// <summary>The --window-title values StartMirrorAsync passes to scrcpy.</summary>
    private static readonly string[] PixelMirrorWindowTitles = { "Pixel Mirror", "Pixel Flex Display", "Pixel Camera" };

    internal static bool IsPixelMirrorWindowTitle(string? title) =>
        !string.IsNullOrEmpty(title) && Array.IndexOf(PixelMirrorWindowTitles, title) >= 0;

    // -------------------------------------------------------------------------
    // WarpKMWin Direct Cursor Integration (Named Pipe WarpKMWin_IPC_v1)
    // -------------------------------------------------------------------------

    private static async Task<string?> SendWarpKmIpcAsync(string command, int timeoutMs = 2000)
    {
        try
        {
            using var client = PixelIpcServer.CreateClient("WarpKMWin_IPC_v1", PipeOptions.Asynchronous);
            using var cts = new CancellationTokenSource(timeoutMs);
            await client.ConnectAsync(cts.Token).ConfigureAwait(false);
            if (!PixelIpcServer.IsTrustedPipeServer(client))
            {
                Log("[warpkm] refusing to send: the WarpKMWin pipe belongs to another account");
                return null;
            }

            byte[] req = Utf8NoBom.GetBytes(command + "\n");
            await client.WriteAsync(req, cts.Token).ConfigureAwait(false);

            using var ms = new MemoryStream();
            var buf = new byte[2048];
            int n;
            while ((n = await client.ReadAsync(buf, cts.Token).ConfigureAwait(false)) > 0)
            {
                ms.Write(buf, 0, n);
            }
            return Utf8NoBom.GetString(ms.ToArray()).Trim();
        }
        catch
        {
            return null;
        }
    }

    public async Task<string> JumpCursorToPixelAsync()
    {
        string? reply = await SendWarpKmIpcAsync("jump pixel", timeoutMs: 2500).ConfigureAwait(false);
        if (reply == null)
            return "WarpKMWin is not running — launch WarpKMWin to warp cursor.";

        if (reply.Contains("offline", StringComparison.OrdinalIgnoreCase))
        {
            _ = await SendWarpKmIpcAsync("pixel-start", timeoutMs: 8000).ConfigureAwait(false);
            await Task.Delay(1300).ConfigureAwait(false);
            string? retry = await SendWarpKmIpcAsync("jump pixel", timeoutMs: 2500).ConfigureAwait(false);
            return retry != null && retry.Contains("\"ok\":true", StringComparison.OrdinalIgnoreCase)
                ? "WarpKM cursor live on Pixel! (Ctrl+Alt+Win+Esc to release)"
                : "Started Pixel WarpKM peer — wait 1s & click Warp again.";
        }

        return reply.Contains("\"ok\":true", StringComparison.OrdinalIgnoreCase)
            ? "WarpKM cursor live on Pixel! (push edge or Ctrl+Alt+Win+Esc)"
            : $"WarpKM: {reply}";
    }

    public async Task<string> RestartWarpPeerAsync()
    {
        string? reply = await SendWarpKmIpcAsync("pixel-start", timeoutMs: 8000).ConfigureAwait(false);
        if (reply == null)
            return "WarpKMWin not reachable on IPC pipe — launch WarpKMWin first.";
        if (reply.Contains("\"ok\":true", StringComparison.OrdinalIgnoreCase))
            return "Restarting WarpKM UHID peer on Pixel via WarpKMWin…";
        return $"WarpKM: {reply}";
    }

    // -------------------------------------------------------------------------
    // Quick Device Actions (Wake/Lock, Volume, Clipboard, Termux, Power, Notifs)
    // -------------------------------------------------------------------------

    public async Task<string> SendKeyEventAsync(int keyCode, string label, bool longPress = false)
    {
        string? serial = await ResolveOrReconnectAdbAsync(allowDiscovery: true).ConfigureAwait(false);
        if (string.IsNullOrWhiteSpace(serial)) return "Pixel offline — click Reconnect.";

        var cmd = longPress
            ? new[] { "-s", serial, "shell", "input", "keyevent", "--longpress", keyCode.ToString(CultureInfo.InvariantCulture) }
            : new[] { "-s", serial, "shell", "input", "keyevent", keyCode.ToString(CultureInfo.InvariantCulture) };

        var (rc, _, err) = await RunAdbAsync(cmd, timeoutMs: 4000).ConfigureAwait(false);
        return rc == 0 ? label : $"Keyevent failed: {err}";
    }

    public async Task<string> MediaPlayPauseAsync()
    {
        string? serial = await ResolveOrReconnectAdbAsync(allowDiscovery: true).ConfigureAwait(false);
        if (string.IsNullOrWhiteSpace(serial)) return "Pixel offline.";
        var (rc, _, err) = await RunAdbAsync(new[] { "-s", serial, "shell", "cmd", "media_session", "dispatch", "play-pause" }, 4000).ConfigureAwait(false);
        return rc == 0 ? "Toggled Pixel media play/pause" : $"Media toggle failed: {err}";
    }

    public async Task<string> PushClipboardToPixelAsync(string text, bool allowEmpty = false)
    {
        // The tray button refuses to push an empty Windows clipboard; agents may clear the phone's.
        text ??= "";
        if (text.Length == 0 && !allowEmpty)
            return "Windows clipboard is empty.";

        // Tier 1: Tasker HTTP (:1821)
        if (await TryTaskerPostAsync("/clipboard/set", new { text }).ConfigureAwait(false))
            return $"Sent {text.Length} chars to Pixel clipboard (Tasker)";

        // Tier 2: Termux SSH (:8022) via stdin (safe for arbitrary unicode/quotes)
        var (sshOk, _) = await TryTermuxSshAsync("termux-clipboard-set", stdinText: text, timeoutMs: 5000).ConfigureAwait(false);
        if (sshOk)
            return $"Sent {text.Length} chars to Pixel clipboard (Termux)";

        // Tier 3: Mobilerun / Droidrun Portal ContentProvider over ADB
        string? serial = await ResolveOrReconnectAdbAsync(allowDiscovery: true).ConfigureAwait(false);
        if (!string.IsNullOrWhiteSpace(serial))
        {
            string escaped = text.Replace("'", "'\"'\"'");
            var (rc, outStr, errStr) = await RunAdbAsync(
                new[] { "-s", serial, "shell", $"content call --uri content://com.droidrun.portal/ --method set_clipboard --arg '{escaped}'" },
                timeoutMs: 5000).ConfigureAwait(false);
            if (rc == 0 && !outStr.Contains("Could not find provider", StringComparison.OrdinalIgnoreCase)
                        && !errStr.Contains("Could not find provider", StringComparison.OrdinalIgnoreCase))
            {
                return $"Sent {text.Length} chars to Pixel clipboard (Portal)";
            }
        }

        return "Clipboard push failed (ensure Termux sshd :8022 or Tasker :1821 is active).";
    }

    /// <summary>
    /// Value of the <c>result</c> key in <c>content call ... --method get_clipboard</c> output, else null.
    /// The output is one Bundle, <c>Result: Bundle[{result=&lt;text&gt;}]</c>; the text may contain quotes,
    /// braces, newlines or the word "error", so it is taken verbatim between <c>result=</c> and the final
    /// <c>}]</c>. A Bundle that leads with an <c>error</c> key, has no <c>result</c> key, or is not a Bundle
    /// is a failure. Keep identical to pixel_mcp.py parse_portal_clipboard / PixelEngine.swift.
    /// </summary>
    public static string? ParsePortalClipboard(string? output)
    {
        string text = (output ?? "").TrimEnd('\r', '\n');
        int start = text.IndexOf("Bundle[{", StringComparison.Ordinal);
        if (start < 0 || !text.EndsWith("}]", StringComparison.Ordinal))
            return null;
        int innerStart = start + "Bundle[{".Length;
        int innerEnd = text.Length - 2;
        if (innerEnd < innerStart)
            return null;
        string inner = text[innerStart..innerEnd];
        if (inner.StartsWith("result=", StringComparison.Ordinal))
            return inner["result=".Length..];
        if (inner.StartsWith("error=", StringComparison.Ordinal))
            return null;
        int idx = inner.IndexOf(", result=", StringComparison.Ordinal);
        return idx >= 0 ? inner[(idx + ", result=".Length)..] : null;
    }

    public async Task<(bool Ok, string Text, string Status)> PullClipboardFromPixelAsync()
    {
        // Tier 1: Tasker HTTP (:1821)
        string? taskerClip = await TryTaskerGetClipboardAsync().ConfigureAwait(false);
        if (!string.IsNullOrEmpty(taskerClip))
            return (true, taskerClip, $"Pulled {taskerClip.Length} chars from Pixel (Tasker)");

        // Tier 2: Termux SSH (:8022)
        var (sshOk, sshOut) = await TryTermuxSshAsync("termux-clipboard-get", stdinText: null, timeoutMs: 5000).ConfigureAwait(false);
        if (sshOk && !string.IsNullOrEmpty(sshOut))
            return (true, sshOut, $"Pulled {sshOut.Length} chars from Pixel (Termux)");

        // Tier 3: Portal ContentProvider over ADB
        string? serial = await ResolveOrReconnectAdbAsync(allowDiscovery: true).ConfigureAwait(false);
        if (!string.IsNullOrWhiteSpace(serial))
        {
            var (rc, outStr, _) = await RunAdbAsync(
                new[] { "-s", serial, "shell", "content call --uri content://com.droidrun.portal/ --method get_clipboard" },
                timeoutMs: 5000).ConfigureAwait(false);
            string? val = rc == 0 ? ParsePortalClipboard(outStr) : null;
            if (!string.IsNullOrEmpty(val))
                return (true, val, $"Pulled {val.Length} chars from Pixel (Portal)");
        }

        return (false, "", "Pixel clipboard empty (Android 17 background reads need Tasker or foreground Termux).");
    }

    public string OpenTermuxSshWindow()
    {
        string host = (!string.IsNullOrWhiteSpace(Config.TailscaleIp) ? Config.TailscaleIp : Config.LanIp).Trim();
        if (host.Length == 0)
            return "No Termux host configured (set tailscale_ip or lan_ip).";

        // ssh is started from an argument vector, never through cmd.exe or ShellExecute, so config
        // values cannot be interpreted as shell syntax. Host and user also pass the shared validator.
        List<string>? sshArgs = BuildTermuxSshArgs(host, batchMode: false);
        if (sshArgs == null)
            return "Termux SSH not opened: tailscale_ip/lan_ip or termux_user in the config is not a valid host or login name.";

        string? sshBin = ResolveSshExe();
        if (sshBin == null)
            return "Termux SSH not opened: ssh.exe was not found. Install the Windows OpenSSH client (Settings > Optional features).";
        string user = (Config.TermuxUser ?? "").Trim();
        string target = user.Length == 0 ? host : $"{user}@{host}";

        try
        {
            // wt.exe is an app execution alias under %LOCALAPPDATA%\Microsoft\WindowsApps; never start it by bare name.
            string? wtExe = PixelPreflight.FindOnAbsolutePath("wt.exe",
                Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Microsoft", "WindowsApps"));
            if (wtExe == null) throw new FileNotFoundException("wt.exe not found");
            // `--` prevents Windows Terminal from interpreting `-p <port>` as `wt new-tab --profile`
            var wt = new ProcessStartInfo { FileName = wtExe, UseShellExecute = false };
            foreach (string a in new[] { "new-tab", "--title", "Pixel Termux", "--", sshBin }) wt.ArgumentList.Add(a);
            foreach (string a in sshArgs) wt.ArgumentList.Add(a);
            using var wtProc = Process.Start(wt);
            return $"Opened Termux SSH tab ({target}:{Config.TermuxSshPort})";
        }
        catch
        {
            try
            {
                // No Windows Terminal: ssh.exe is a console program, so it gets its own console window.
                var ssh = new ProcessStartInfo { FileName = sshBin, UseShellExecute = false, CreateNoWindow = false };
                foreach (string a in sshArgs) ssh.ArgumentList.Add(a);
                using var sshProc = Process.Start(ssh);
                return $"Opened Termux SSH ({target}:{Config.TermuxSshPort})";
            }
            catch (Exception ex)
            {
                return $"Failed to open terminal: {ex.Message}";
            }
        }
    }

    public async Task<string> LaunchPackageOnPixelAsync(string packageName, string? displayName = null)
    {
        if (string.IsNullOrWhiteSpace(packageName)) return "No package specified.";
        string? serial = await ResolveOrReconnectAdbAsync(allowDiscovery: true).ConfigureAwait(false);
        if (string.IsNullOrWhiteSpace(serial)) return "Pixel offline.";
        var (rc, _, err) = await RunAdbAsync(
            new[] { "-s", serial, "shell", "monkey", "-p", packageName, "-c", "android.intent.category.LAUNCHER", "1" },
            timeoutMs: 5000).ConfigureAwait(false);
        string shown = string.IsNullOrWhiteSpace(displayName) ? packageName : displayName;
        return rc == 0 ? $"Opened {shown} on Pixel" : $"Launch failed for {packageName}: {err}";
    }

    public async Task<string> DismissNotificationAsync(PixelNotificationItem item)
    {
        if (string.IsNullOrWhiteSpace(item.Key))
            return "Notification key unavailable for dismissal.";

        string? serial = await ResolveOrReconnectAdbAsync(allowDiscovery: true).ConfigureAwait(false);
        if (string.IsNullOrWhiteSpace(serial)) return "Pixel offline.";

        string escapedKey = item.Key.Replace("'", "'\"'\"'");
        var (rc, outStr, errStr) = await RunAdbAsync(
            new[] { "-s", serial, "shell", $"cmd notification snooze --for 86400000 '{escapedKey}'" },
            timeoutMs: 5000).ConfigureAwait(false);

        bool hasErr = errStr.Contains("Exception", StringComparison.OrdinalIgnoreCase)
                   || outStr.Contains("Exception", StringComparison.OrdinalIgnoreCase)
                   || errStr.Contains("Error", StringComparison.OrdinalIgnoreCase);

        if (rc == 0 && !hasErr)
            return $"Dismissed notification from {item.App}";

        string detail = !string.IsNullOrWhiteSpace(errStr) ? errStr : outStr;
        return $"Dismiss failed: {detail}";
    }

    /// <summary>
    /// Hosts for the Tasker HTTP tier: the tailnet IP only, plus lan_ip when the user opted in with
    /// tasker_allow_lan and tasker_auth "hmac" (see PixelValidation.TaskerHosts).
    /// </summary>
    private List<string> TaskerHosts()
    {
        var cfg = Config;
        return PixelValidation.TaskerHosts(cfg.TailscaleIp, cfg.LanIp, cfg.TaskerAllowLan, cfg.TaskerAuth);
    }

    private static void AddTaskerAuth(HttpRequestMessage req, string token, string mode, string path, byte[] body)
    {
        foreach (var h in PixelValidation.TaskerAuthHeaders(token, mode, req.Method.Method, path, body))
            req.Headers.TryAddWithoutValidation(h.Key, h.Value);
    }

    private async Task<bool> TryTaskerPostAsync(string path, object payload)
    {
        byte[] body = Encoding.UTF8.GetBytes(JsonSerializer.Serialize(payload));
        string token = LoadTaskerToken();
        string mode = PixelValidation.TaskerAuthMode(Config.TaskerAuth);
        foreach (string host in TaskerHosts())
        {
            try
            {
                string url = $"http://{host}:{Config.TaskerPort}{path}";
                var content = new ByteArrayContent(body);
                content.Headers.ContentType = new System.Net.Http.Headers.MediaTypeHeaderValue("application/json");
                using var req = new HttpRequestMessage(HttpMethod.Post, url) { Content = content };
                AddTaskerAuth(req, token, mode, path, body);
                using var resp = await TaskerHttp.SendAsync(req).ConfigureAwait(false);
                if (resp.IsSuccessStatusCode)
                    return true;
            }
            catch { }
        }
        return false;
    }

    private async Task<string?> TryTaskerGetClipboardAsync()
    {
        string token = LoadTaskerToken();
        string mode = PixelValidation.TaskerAuthMode(Config.TaskerAuth);
        foreach (string host in TaskerHosts())
        {
            try
            {
                string url = $"http://{host}:{Config.TaskerPort}/clipboard/get";
                using var req = new HttpRequestMessage(HttpMethod.Get, url);
                AddTaskerAuth(req, token, mode, "/clipboard/get", Array.Empty<byte>());
                using var resp = await TaskerHttp.SendAsync(req).ConfigureAwait(false);
                if (!resp.IsSuccessStatusCode) continue;
                string body = (await resp.Content.ReadAsStringAsync().ConfigureAwait(false)).TrimEnd('\r', '\n');
                if (string.IsNullOrEmpty(body)) continue;
                if (body.TrimStart().StartsWith('{'))
                {
                    using var doc = JsonDocument.Parse(body);
                    if (doc.RootElement.TryGetProperty("text", out var t)) return t.GetString();
                    if (doc.RootElement.TryGetProperty("clipboard", out var c)) return c.GetString();
                }
                return body;
            }
            catch { }
        }
        return null;
    }

    /// <summary>
    /// Builds the ssh argument vector for the Termux host. The login name goes through -l and the
    /// host follows an end-of-options marker, so neither can be parsed as an ssh option. Returns
    /// null when the host or user fails validation.
    /// </summary>
    private List<string>? BuildTermuxSshArgs(string host, bool batchMode)
    {
        string user = (Config.TermuxUser ?? "").Trim();
        if (!PixelValidation.IsValidHost(host)) return null;
        if (user.Length > 0 && !PixelValidation.IsValidSshUser(user)) return null;

        var args = new List<string> { "-p", Config.TermuxSshPort.ToString(CultureInfo.InvariantCulture) };
        if (batchMode)
        {
            args.AddRange(new[] { "-o", "BatchMode=yes", "-o", "ConnectTimeout=2" });
        }
        args.AddRange(new[] { "-o", "StrictHostKeyChecking=accept-new" });
        if (File.Exists(MeshSshKeyPath))
        {
            args.AddRange(new[] { "-i", MeshSshKeyPath, "-o", "IdentitiesOnly=yes" });
        }
        if (user.Length > 0)
        {
            args.AddRange(new[] { "-l", user });
        }
        args.Add("--");
        args.Add(host);
        return args;
    }

    private async Task<(bool Ok, string Output)> TryTermuxSshAsync(string remoteCmd, string? stdinText, int timeoutMs)
    {
        string? sshBin = ResolveSshExe();
        if (sshBin == null)
            return (false, "ssh.exe not found");
        var hosts = new List<string>();
        AddUnique(hosts, Config.LanIp);
        AddUnique(hosts, Config.TailscaleIp);

        foreach (string host in hosts)
        {
            var args = BuildTermuxSshArgs(host, batchMode: true);
            if (args == null)
            {
                Log("[ssh] skipping Termux SSH: host or termux_user failed validation");
                continue;
            }
            args.Add(remoteCmd);

            var (rc, stdout, _) = await RunProcessAsync(sshBin, args, timeoutMs, stdinText).ConfigureAwait(false);
            if (rc == 0)
                return (true, stdout);
        }

        return (false, "");
    }

    public static void Log(string msg)
    {
        lock (LogLock)
        {
            try
            {
                Directory.CreateDirectory(LogDir);
                if (File.Exists(LogPath) && new FileInfo(LogPath).Length > MaxLogBytes)
                {
                    string rotated = LogPath + ".1";
                    File.Move(LogPath, rotated, overwrite: true);
                }
                File.AppendAllText(LogPath, $"[{DateTime.Now:yyyy-MM-dd HH:mm:ss}] {msg}{Environment.NewLine}");
            }
            catch { }
        }
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        StopMirror(killExternal: false);
    }
}
