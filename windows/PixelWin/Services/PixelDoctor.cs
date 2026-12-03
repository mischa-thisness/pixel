using System.IO;
using System.IO.Pipes;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;

namespace PixelWin.Services;

/// <summary>One doctor line. Status is pass, warn, fail, info or skip.</summary>
public sealed record DoctorCheck(string Id, string Status, string Summary, string Hint = "");

/// <summary>
/// What the caller already knows when the doctor runs inside the tray (it must not probe itself
/// over the pipe or the port). Null from the CLI, which probes the running tray from outside.
/// </summary>
public sealed record DoctorContext(bool TrayRunning, bool? ApiListening, int ApiPort, string? ApiError, bool? HotkeyRegistered);

public sealed class DoctorReport
{
    public List<DoctorCheck> Checks { get; } = new();
    public ToolVersions Tools { get; init; } = new("", null, "", "", null, "");
    public int Failures => Checks.Count(c => c.Status == "fail");
    public int Warnings => Checks.Count(c => c.Status == "warn");
    public bool Ok => Failures == 0;

    /// <summary>JSON shape shared with `pixel doctor --json` and `pixel_mcp.py --doctor --json`.</summary>
    public Dictionary<string, object?> ToDictionary() => new()
    {
        ["ok"] = Ok,
        ["version"] = PixelAgentServer.ServerVersion,
        ["platform"] = "windows",
        ["generated_utc"] = DateTime.UtcNow.ToString("yyyy-MM-ddTHH:mm:ssZ"),
        ["failures"] = Failures,
        ["warnings"] = Warnings,
        ["adb"] = new Dictionary<string, object?>
        {
            ["found"] = Tools.AdbPath.Length > 0,
            ["path"] = PixelPreflight.RedactHome(Tools.AdbPath),
            ["version"] = PixelPreflight.FormatVersion(Tools.AdbVersion),
            ["minimum"] = PixelPreflight.MinAdbVersion
        },
        ["scrcpy"] = new Dictionary<string, object?>
        {
            ["found"] = Tools.ScrcpyPath.Length > 0,
            ["path"] = PixelPreflight.RedactHome(Tools.ScrcpyPath),
            ["version"] = PixelPreflight.FormatVersion(Tools.ScrcpyVersion),
            ["minimum"] = PixelPreflight.MinScrcpyVersion
        },
        ["checks"] = Checks.Select(c => new Dictionary<string, object?>
        {
            ["id"] = c.Id,
            ["status"] = c.Status,
            ["summary"] = c.Summary,
            ["hint"] = c.Hint
        }).ToList()
    };

    public string ToJson() => JsonSerializer.Serialize(ToDictionary(), new JsonSerializerOptions { WriteIndented = true });

    public string ToText()
    {
        var sb = new StringBuilder();
        sb.AppendLine($"PixelWin doctor (v{PixelAgentServer.ServerVersion})");
        foreach (var c in Checks)
        {
            sb.AppendLine($"  {c.Status.ToUpperInvariant(),-5} {c.Id,-14} {c.Summary}");
            if (!string.IsNullOrWhiteSpace(c.Hint))
                sb.AppendLine($"  {"",-5} {"",-14} fix: {c.Hint}");
        }
        sb.Append(Ok
            ? $"Result: no problems found ({Warnings} warning(s))."
            : $"Result: {Failures} problem(s), {Warnings} warning(s).");
        sb.AppendLine();
        sb.Append("This report contains no serials, IP addresses or tokens; home paths are shown as ~.");
        return sb.ToString();
    }
}

/// <summary>
/// `PixelWin.exe doctor [--json]`, the tray's "Copy Diagnostics Report" item and
/// `pixel_status(diagnostics=true)`: read-only checks of everything Pixel depends on, each with a fix.
/// Keep the check ids and statuses identical to PixelPreflight.swift and pixel_mcp.py.
/// </summary>
public static class PixelDoctor
{
    public static async Task<DoctorReport> RunAsync(PixelEngine engine, DoctorContext? ctx = null, CancellationToken ct = default)
    {
        engine.LoadConfig();
        var cfg = engine.Config;
        engine.RefreshBinaryPaths();
        var tools = await engine.GetToolVersionsAsync(refresh: true, ct).ConfigureAwait(false);
        var report = new DoctorReport { Tools = tools };

        // 1. Config file
        string cfgPath = PixelEngine.ResolvePrimaryConfigPath();
        if (engine.ConfigError != null)
            report.Checks.Add(new("config", "fail",
                $"config file is invalid, agent API disabled: {PixelPreflight.RedactHome(engine.ConfigError)}",
                "Fix the JSON or the value named above (see config/config.example.json), or remove the file."));
        else if (!File.Exists(cfgPath))
            report.Checks.Add(new("config", "info", $"no config file at {PixelPreflight.RedactHome(cfgPath)}; using defaults",
                "Optional: copy config/config.example.json there to pin a device or set Wireless debugging addresses."));
        else
            report.Checks.Add(new("config", "pass", $"{PixelPreflight.RedactHome(cfgPath)} is valid"));

        // 2. adb
        string? adbOverride = PixelPreflight.OverrideProblem("adb", cfg.AdbPath);
        if (tools.AdbPath.Length == 0)
        {
            report.Checks.Add(new("adb", "fail", "adb not found" + (adbOverride != null ? $" ({adbOverride})" : ""), PixelPreflight.AdbInstallHint));
        }
        else
        {
            string where = PixelPreflight.RedactHome(tools.AdbPath);
            if (PixelPreflight.AdbTooOld(tools.AdbVersion))
                report.Checks.Add(new("adb", "warn",
                    $"platform-tools {PixelPreflight.FormatVersion(tools.AdbVersion)} at {where} is older than {PixelPreflight.MinAdbVersion}; Wireless debugging discovery (adb mdns) may not work",
                    PixelPreflight.AdbUpgradeHint));
            else if (tools.AdbVersion == null)
                report.Checks.Add(new("adb", "warn", $"adb at {where} did not report a platform-tools version (very old or not adb)",
                    PixelPreflight.AdbUpgradeHint));
            else if (adbOverride != null)
                report.Checks.Add(new("adb", "warn", $"platform-tools {PixelPreflight.FormatVersion(tools.AdbVersion)} at {where}; {adbOverride}",
                    "Fix or remove the override."));
            else
                report.Checks.Add(new("adb", "pass", $"platform-tools {PixelPreflight.FormatVersion(tools.AdbVersion)} at {where}"));
        }

        // 3. scrcpy
        string? scrcpyOverride = PixelPreflight.OverrideProblem("scrcpy", cfg.ScrcpyPath);
        if (tools.ScrcpyPath.Length == 0)
        {
            report.Checks.Add(new("scrcpy", "fail", "scrcpy not found; mirroring, Flex Display and the webcam are unavailable" +
                (scrcpyOverride != null ? $" ({scrcpyOverride})" : ""), PixelPreflight.ScrcpyInstallHint));
        }
        else
        {
            string where = PixelPreflight.RedactHome(tools.ScrcpyPath);
            if (PixelPreflight.ScrcpyTooOld(tools.ScrcpyVersion))
                report.Checks.Add(new("scrcpy", "fail",
                    $"scrcpy {PixelPreflight.FormatVersion(tools.ScrcpyVersion)} at {where} is older than {PixelPreflight.MinScrcpyVersion}; every mirror mode needs --hwdec and Flex Display needs --flex-display",
                    PixelPreflight.ScrcpyUpgradeHint));
            else if (tools.ScrcpyVersion == null)
                report.Checks.Add(new("scrcpy", "warn", $"scrcpy at {where} did not report a version; mirroring may fail",
                    PixelPreflight.ScrcpyUpgradeHint));
            else if (scrcpyOverride != null)
                report.Checks.Add(new("scrcpy", "warn", $"scrcpy {PixelPreflight.FormatVersion(tools.ScrcpyVersion)} at {where}; {scrcpyOverride}",
                    "Fix or remove the override."));
            else
                report.Checks.Add(new("scrcpy", "pass", $"scrcpy {PixelPreflight.FormatVersion(tools.ScrcpyVersion)} at {where} (all mirror modes supported)"));
        }

        // 4. Device (read-only: `adb devices -l`, no reconnect)
        if (tools.AdbPath.Length == 0)
        {
            report.Checks.Add(new("device", "skip", "not checked: adb is missing"));
        }
        else
        {
            var (devs, _, _) = await engine.ListAdbDevicesDetailedAsync(ct).ConfigureAwait(false);
            var problem = engine.LastDeviceProblem;
            if (problem == null)
            {
                var online = devs.Where(d => d.GetValueOrDefault("state") == "device").ToList();
                string kinds = string.Join(", ", online
                    .GroupBy(d => d.GetValueOrDefault("transport", "?"))
                    .Select(g => $"{g.Key} x{g.Count()}"));
                report.Checks.Add(new("device", "pass", $"{online.Count} device(s) ready ({kinds})"));
            }
            else
            {
                report.Checks.Add(new("device", problem.Code == "no_device_found" ? "warn" : "fail",
                    $"{problem.Code}: {problem.Message}", problem.Hint));
            }
        }

        // 5. Tray and 6. agent API
        bool trayRunning = ctx?.TrayRunning ?? await Task.Run(IsTrayReachable, ct).ConfigureAwait(false);
        var startup = ReadStartupStatus();
        bool? hotkey = ctx?.HotkeyRegistered ?? (trayRunning ? startup.Hotkey : null);
        if (!trayRunning)
            report.Checks.Add(new("tray", "info", "tray not running (the CLI and --mcp work standalone)", "Start PixelWin (--tray) for the flyout, hotkey and mirror sessions."));
        else if (hotkey == false)
            report.Checks.Add(new("tray", "warn", "tray running, but the Ctrl+Alt+P hotkey is not registered (another app holds it)", "Close the app that uses Ctrl+Alt+P, then restart PixelWin."));
        else
            report.Checks.Add(new("tray", "pass", "tray running (IPC pipe reachable)"));

        int port = ctx is { ApiPort: > 0 } ? ctx.ApiPort : cfg.AgentMcpPort;
        if (engine.ConfigError != null)
        {
            report.Checks.Add(new("agent_api", "info", "disabled until the config file is fixed"));
        }
        else if (!cfg.AgentMcpEnabled)
        {
            report.Checks.Add(new("agent_api", "info", "disabled (agent_mcp_enabled is false)"));
        }
        else
        {
            bool listening = ctx?.ApiListening ?? await IsPortListeningAsync(port, ct).ConfigureAwait(false);
            string apiError = ctx?.ApiError ?? startup.McpError;
            if (listening && trayRunning)
                report.Checks.Add(new("agent_api", "pass", $"listening on 127.0.0.1:{port}"));
            else if (listening)
                report.Checks.Add(new("agent_api", "warn", $"port {port} is in use but the tray is not running (another program or a standalone server holds it)",
                    "Close the other program, or set agent_mcp_port in the config file."));
            else if (trayRunning)
                report.Checks.Add(new("agent_api", "warn", "tray running but the agent API is not listening" +
                    (string.IsNullOrWhiteSpace(apiError) ? "" : $": {apiError}"), $"See the log ({PixelPreflight.RedactHome(PixelEngine.LogPath)}); another program may hold port {port}."));
            else
                report.Checks.Add(new("agent_api", "info", $"not running (starts with the tray on 127.0.0.1:{port})"));
        }

        // 7. Updater
        try
        {
            bool autoUpd = engine.GetAutoUpdateEnabled();
            var upd = engine.ProbeUpdaterState();
            if (upd.Status is "failed" or "dirty_skipped" or "branch_skipped")
                report.Checks.Add(new("updater", "warn", $"last update {upd.Status}" + (string.IsNullOrWhiteSpace(upd.LastError) ? "" : $": {upd.LastError}"),
                    "Run 'PixelWin.exe update --check' and see the updater log."));
            else if (upd.PendingRestart)
                report.Checks.Add(new("updater", "info", "update staged; it applies once the mirror closes"));
            else if (!autoUpd)
                report.Checks.Add(new("updater", "info", "auto-update off"));
            else
                report.Checks.Add(new("updater", "pass", $"auto-update on ({upd.Status})"));
        }
        catch (Exception ex)
        {
            report.Checks.Add(new("updater", "warn", $"could not read updater state: {ex.Message}"));
        }

        // 8. Optional companions
        var beam = await engine.ProbeBeamAudioAsync(ct).ConfigureAwait(false);
        report.Checks.Add(beam.Reachable
            ? new("beam", "pass", "BeamWin audio bridge reachable on 127.0.0.1:18420")
            : new("beam", "info", "BeamWin audio bridge not reachable on 127.0.0.1:18420 (optional)"));
        var desk = engine.ProbeDeskPresence();
        report.Checks.Add(desk.Running
            ? new("desk_presence", "pass", desk.Enabled ? "DeskPresence running" : "DeskPresence running (paused)")
            : new("desk_presence", "info", "DeskPresence not running (optional)"));

        report.Checks.Add(new("logs", "info", $"log: {PixelPreflight.RedactHome(PixelEngine.LogPath)}"));
        return report;
    }

    private static bool IsTrayReachable()
    {
        try
        {
            // Connecting and closing without a command is a no-op for the tray's pipe loop.
            using var client = PixelIpcServer.CreateClient(PixelIpcServer.PipeName);
            client.Connect(1000);
            return PixelIpcServer.IsTrustedPipeServer(client);
        }
        catch
        {
            return false;
        }
    }

    private static async Task<bool> IsPortListeningAsync(int port, CancellationToken ct)
    {
        try
        {
            using var tcp = new TcpClient();
            using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            cts.CancelAfter(700);
            await tcp.ConnectAsync(IPAddress.Loopback, port, cts.Token).ConfigureAwait(false);
            return true;
        }
        catch
        {
            return false;
        }
    }

    /// <summary>Hotkey and agent API state the running tray wrote to pixelwin-status.json at start.</summary>
    private static (bool? Hotkey, string McpError) ReadStartupStatus()
    {
        try
        {
            if (!File.Exists(PixelEngine.StatusPath)) return (null, "");
            using var doc = JsonDocument.Parse(File.ReadAllText(PixelEngine.StatusPath));
            var root = doc.RootElement;
            bool? hotkey = root.TryGetProperty("hotkey_ctrl_alt_p", out var hk) && hk.ValueKind is JsonValueKind.True or JsonValueKind.False
                ? hk.GetBoolean()
                : null;
            string mcpError = root.TryGetProperty("mcp_error", out var me) && me.ValueKind == JsonValueKind.String ? me.GetString() ?? "" : "";
            return (hotkey, mcpError);
        }
        catch
        {
            return (null, "");
        }
    }
}
