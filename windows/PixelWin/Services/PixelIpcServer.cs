using System.Globalization;
using System.IO;
using System.IO.Pipes;
using System.Runtime.InteropServices;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Text;
using System.Text.Json;
using PixelWin.Models;

namespace PixelWin.Services;

/// <summary>
/// ACL-secured local Named Pipe control server (\\.\pipe\PixelWin_IPC_v1) + CLI runner.
/// Supports: --tray, toggle, status [--json], mirror [off|on|flex|cam] [--codec ...], flex, webcam,
/// stop, reconnect, notifications [--json], beam-audio, warp, wake, sleep, lock, desk-presence, update, doctor [--json], help.
/// </summary>
public sealed class PixelIpcServer : IDisposable
{
    public const string PipeName = "PixelWin_IPC_v1";
    private static readonly UTF8Encoding Utf8NoBom = new(encoderShouldEmitUTF8Identifier: false);

    private static readonly HashSet<string> CliCommands = new(StringComparer.OrdinalIgnoreCase)
    {
        "toggle", "status", "mirror", "flex", "webcam", "stop", "reconnect", "notifications",
        "beam-audio", "warp", "wake", "sleep", "lock", "desk-presence", "update", "doctor", "mcp", "mcp-config", "help",
        "--toggle", "--status", "--mirror", "--flex", "--webcam", "--stop", "--reconnect",
        "--notifications", "--beam-audio", "--warp", "--wake", "--sleep", "--lock",
        "--desk-presence", "--update", "--doctor", "--mcp", "--mcp-config", "--help", "-h"
    };

    /// <summary>Pipe instances: one listening plus the clients being served concurrently.</summary>
    private const int MaxPipeInstances = 8;
    private const double DefaultCliReplyTimeoutSeconds = 60;

    private readonly Func<string, Task<string>> _handler;
    private readonly CancellationTokenSource _cts = new();
    private readonly Task _loopTask;
    // Guards _activeClients together with pipe creation and disposal, so the decision "a connected
    // instance still holds the name, a non-first instance is safe" cannot race a client finishing.
    private readonly object _instanceLock = new();
    private int _activeClients;

    public PixelIpcServer(Func<string, Task<string>> handler)
    {
        _handler = handler;
        // An elevated tray must not take commands (such as `update`) from unelevated clients.
        if (PixelEngine.IsUacElevated())
        {
            PixelEngine.Log("[ipc] pipe server disabled: process is elevated (run PixelWin without administrator rights)");
            _loopTask = Task.CompletedTask;
            return;
        }
        _loopTask = Task.Run(ListenLoopAsync);
    }

    /// <summary>
    /// A pipe instance only the current user (and Administrators) can open. With
    /// <paramref name="firstInstance"/> the call fails when any process already owns the name, so a
    /// squatter that created the pipe before the tray started is detected instead of joined.
    /// Throws when the user SID is unknown: there is no broader fallback ACL.
    /// </summary>
    private static NamedPipeServerStream CreateSecuredPipe(bool firstInstance)
    {
        SecurityIdentifier currentUserSid = WindowsIdentity.GetCurrent().User
            ?? throw new InvalidOperationException("current user SID unavailable; pipe not created");

        var ps = new PipeSecurity();
        ps.AddAccessRule(new PipeAccessRule(
            new SecurityIdentifier(WellKnownSidType.BuiltinAdministratorsSid, null),
            PipeAccessRights.FullControl,
            AccessControlType.Allow));
        // Current user SID only, so other local accounts cannot connect. The tray never serves this pipe while elevated.
        ps.AddAccessRule(new PipeAccessRule(
            currentUserSid,
            PipeAccessRights.ReadWrite | PipeAccessRights.Synchronize | PipeAccessRights.CreateNewInstance,
            AccessControlType.Allow));

        var options = PipeOptions.Asynchronous | (firstInstance ? PipeOptions.FirstPipeInstance : PipeOptions.None);
        return NamedPipeServerStreamAcl.Create(
            PipeName,
            PipeDirection.InOut,
            MaxPipeInstances,
            PipeTransmissionMode.Byte,
            options,
            0,
            0,
            ps);
    }

    private async Task ListenLoopAsync()
    {
        // One listening instance is always held, so the pipe name never lapses between clients. When
        // no instance (listening or connected) is held, the next one must be the first instance of the name.
        NamedPipeServerStream? listening = null;
        int firstInstanceFailures = 0;
        while (!_cts.IsCancellationRequested)
        {
            try
            {
                if (listening == null)
                {
                    bool first = true;
                    try
                    {
                        lock (_instanceLock)
                        {
                            first = _activeClients == 0;
                            listening = CreateSecuredPipe(firstInstance: first);
                        }
                        firstInstanceFailures = 0;
                    }
                    catch (Exception ex) when (ex is UnauthorizedAccessException or IOException or InvalidOperationException)
                    {
                        if (!first)
                        {
                            // Every instance is busy serving a client; wait for one to finish.
                            await Task.Delay(200, _cts.Token);
                            continue;
                        }
                        // Another process holds \\.\pipe\PixelWin_IPC_v1 (an exiting tray, or a squatter),
                        // or the user SID is unknown. Fail closed and retry slowly.
                        if (++firstInstanceFailures == 1 || firstInstanceFailures % 30 == 0)
                            PixelEngine.Log($"[ipc] pipe not created, CLI commands are not served: {ex.Message}");
                        await Task.Delay(2000, _cts.Token);
                        continue;
                    }
                }

                NamedPipeServerStream pipe = listening;
                listening = null;
                try
                {
                    await pipe.WaitForConnectionAsync(_cts.Token);
                }
                catch
                {
                    await pipe.DisposeAsync();
                    throw;
                }

                // Serve each client on its own task so a slow command (device discovery can take
                // 20 s) never blocks the next CLI call, then offer the next instance right away.
                lock (_instanceLock) _activeClients++;
                _ = Task.Run(() => ServeClientAsync(pipe));
            }
            catch (OperationCanceledException)
            {
                if (_cts.IsCancellationRequested) break;
            }
            catch (Exception ex)
            {
                PixelEngine.Log($"[ipc] error: {ex.Message}");
                try { await Task.Delay(100, _cts.Token); } catch (OperationCanceledException) { break; }
            }
        }
        if (listening != null) await listening.DisposeAsync();
    }

    private async Task ServeClientAsync(NamedPipeServerStream pipe)
    {
        try
        {
            var reqBuf = new byte[1024];
            using var readCts = CancellationTokenSource.CreateLinkedTokenSource(_cts.Token);
            readCts.CancelAfter(3000);

            using var reqMs = new MemoryStream();
            while (reqMs.Length < 4096)
            {
                int n = await pipe.ReadAsync(reqBuf, 0, reqBuf.Length, readCts.Token);
                if (n <= 0) break;
                reqMs.Write(reqBuf, 0, n);
                if (Array.IndexOf(reqBuf, (byte)'\n', 0, n) >= 0) break;
            }

            string cmd = Utf8NoBom.GetString(reqMs.ToArray()).Trim();
            if (!string.IsNullOrEmpty(cmd))
            {
                string reply = await _handler(cmd);
                byte[] outBytes = Utf8NoBom.GetBytes(reply + "\n");
                await pipe.WriteAsync(outBytes, 0, outBytes.Length, _cts.Token);
                await pipe.FlushAsync(_cts.Token);
            }
        }
        catch (OperationCanceledException)
        {
        }
        catch (ObjectDisposedException)
        {
            // The server is shutting down.
        }
        catch (Exception ex)
        {
            PixelEngine.Log($"[ipc] error: {ex.Message}");
        }
        finally
        {
            lock (_instanceLock)
            {
                try { pipe.Dispose(); } catch { }
                _activeClients--;
            }
        }
    }

    /// <summary>
    /// Pipe client that lets the server identify, but never impersonate, the caller
    /// (SECURITY_IDENTIFICATION instead of the default SECURITY_IMPERSONATION).
    /// </summary>
    internal static NamedPipeClientStream CreateClient(string pipeName, PipeOptions options = PipeOptions.None) =>
        new(".", pipeName, PipeDirection.InOut, options, TokenImpersonationLevel.Identification);

    /// <summary>
    /// True when the connected pipe was created by this user (or by Administrators), so a pipe of
    /// the same name created first by another account is never sent commands or text.
    /// </summary>
    internal static bool IsTrustedPipeServer(PipeStream client)
    {
        try
        {
            var owner = client.GetAccessControl().GetOwner(typeof(SecurityIdentifier)) as SecurityIdentifier;
            if (owner == null) return false;
            using var me = WindowsIdentity.GetCurrent();
            return (me.User != null && owner.Equals(me.User)) || owner.IsWellKnown(WellKnownSidType.BuiltinAdministratorsSid);
        }
        catch
        {
            return false;
        }
    }

    public static bool IsCliInvocation(string[] args)
    {
        if (args.Length == 0) return false;
        string first = args[0];
        if (first.Equals("--tray", StringComparison.OrdinalIgnoreCase)
            || first.Equals("--minimized", StringComparison.OrdinalIgnoreCase)
            || first.Equals("--background", StringComparison.OrdinalIgnoreCase))
            return false;
        return CliCommands.Contains(first);
    }

    public static int RunCli(string[] args)
    {
        if (!Console.IsOutputRedirected)
            AttachConsole(ATTACH_PARENT_PROCESS);
        try { Console.OutputEncoding = Encoding.UTF8; } catch { }

        string primary = args[0].TrimStart('-').ToLowerInvariant();
        if (primary is "help" or "h")
        {
            WriteStdout(HelpText);
            return 0;
        }
        if (primary == "mcp")
        {
            // RunCli is called from App.OnStartup on the WPF dispatcher thread. The stdio loop blocks on
            // async engine calls, so it must run on a thread-pool thread with no SynchronizationContext,
            // or the first adb/HTTP-backed tool call deadlocks waiting for the blocked dispatcher.
            return Task.Run(PixelAgentServer.RunStdioMcp).GetAwaiter().GetResult();
        }
        if (primary == "mcp-config")
        {
            string client = args.Length > 1 ? args[1] : "http";
            WriteStdout(PixelAgentServer.FormatMcpClientConfig(client) + "\n");
            return 0;
        }
        if (primary == "doctor")
        {
            // Always runs in this process (it checks whether the tray is reachable, so it must not
            // depend on it), off the dispatcher thread for the same reason as --mcp.
            bool doctorJson = args.Any(a => a.Equals("--json", StringComparison.OrdinalIgnoreCase));
            return Task.Run(() => RunDoctorCliAsync(doctorJson)).GetAwaiter().GetResult();
        }

        string cmdLine = string.Join(" ", args.Select((a, idx) =>
            idx == 0 && a.StartsWith("--", StringComparison.Ordinal) ? a[2..] : a));

        // 1. Try talking to the running tray instance via Named Pipe. Once the command has been sent
        //    it is never re-run standalone (toggles would flip twice): a timeout or a dropped reply is an error.
        switch (TryCallPipe(cmdLine, out string pipeOut))
        {
            case PipeCallResult.Replied:
                WriteStdout(pipeOut);
                return pipeOut.StartsWith("ERROR:", StringComparison.OrdinalIgnoreCase) ? 1 : 0;
            case PipeCallResult.Failed:
                WriteStdout(pipeOut + "\n");
                return 1;
        }

        // 2. Fallback when PixelWin tray is not yet running:
        //    - `toggle`: fall back to normal launch (handled by caller returning -100)
        if (primary == "toggle")
            return -100;

        //    - Standalone direct execution against pinned ADB / Beam / WarpKM / DeskPresence
        return Task.Run(() => RunStandaloneCliAsync(args)).GetAwaiter().GetResult();
    }

    private enum PipeCallResult
    {
        /// <summary>No trusted tray answered the connect; the caller may run the command itself.</summary>
        NotServed,
        /// <summary>The tray replied; the response holds its reply.</summary>
        Replied,
        /// <summary>The command was sent but no reply arrived; the response holds an "ERROR:" line.</summary>
        Failed
    }

    /// <summary>
    /// Seconds the CLI waits for the tray's reply (PIXEL_CLI_TIMEOUT, default 60). Longer than the slowest
    /// command path: device discovery with an offline phone (adb, mDNS, dns-sd, two connects) takes about 22 s.
    /// </summary>
    private static TimeSpan CliReplyTimeout() =>
        double.TryParse(Environment.GetEnvironmentVariable("PIXEL_CLI_TIMEOUT"), NumberStyles.Float,
            CultureInfo.InvariantCulture, out double s) && s > 0 && s <= 3600
            ? TimeSpan.FromSeconds(s)
            : TimeSpan.FromSeconds(DefaultCliReplyTimeoutSeconds);

    private static PipeCallResult TryCallPipe(string cmdLine, out string response)
    {
        TimeSpan replyTimeout = CliReplyTimeout();
        (PipeCallResult Result, string Body) outcome;
        try
        {
            outcome = Task.Run(async () =>
            {
                using var client = CreateClient(PipeName, PipeOptions.Asynchronous);
                try
                {
                    using var connectCts = new CancellationTokenSource(1200);
                    await client.ConnectAsync(connectCts.Token);
                }
                catch (Exception ex) when (ex is OperationCanceledException or TimeoutException or IOException or UnauthorizedAccessException)
                {
                    return (PipeCallResult.NotServed, "");
                }
                if (!IsTrustedPipeServer(client))
                {
                    PixelEngine.Log("[ipc] refusing to send the command: the pipe belongs to another account");
                    return (PipeCallResult.NotServed, "");
                }

                try
                {
                    using var ioCts = new CancellationTokenSource(replyTimeout);
                    byte[] req = Utf8NoBom.GetBytes(cmdLine + "\n");
                    await client.WriteAsync(req, ioCts.Token);
                    await client.FlushAsync(ioCts.Token);

                    using var ms = new MemoryStream();
                    var buf = new byte[4096];
                    int n;
                    while ((n = await client.ReadAsync(buf, ioCts.Token)) > 0)
                        ms.Write(buf, 0, n);

                    if (ms.Length == 0)
                        return (PipeCallResult.Failed, $"ERROR: the PixelWin tray closed the connection without a reply. See {PixelEngine.LogPath}");
                    return (PipeCallResult.Replied, Utf8NoBom.GetString(ms.ToArray()));
                }
                catch (OperationCanceledException)
                {
                    return (PipeCallResult.Failed,
                        $"ERROR: the PixelWin tray did not answer within {replyTimeout.TotalSeconds:0} s; the command may still be running there. " +
                        $"Set PIXEL_CLI_TIMEOUT to wait longer. See {PixelEngine.LogPath}");
                }
                catch (Exception ex) when (ex is IOException or ObjectDisposedException)
                {
                    return (PipeCallResult.Failed, $"ERROR: the connection to the PixelWin tray failed before it replied ({ex.Message}). See {PixelEngine.LogPath}");
                }
            }).GetAwaiter().GetResult();
        }
        catch (Exception ex)
        {
            // Failures before the command was sent (for example the pipe could not be created).
            PixelEngine.Log($"[ipc] CLI pipe call failed: {ex.Message}");
            outcome = (PipeCallResult.NotServed, "");
        }
        response = outcome.Body;
        return outcome.Result;
    }

    private static async Task<int> RunDoctorCliAsync(bool json)
    {
        using var engine = new PixelEngine();
        var report = await PixelDoctor.RunAsync(engine);
        WriteStdout((json ? report.ToJson() : report.ToText()) + "\n");
        return report.Ok ? 0 : 1;
    }

    private static async Task<int> RunStandaloneCliAsync(string[] args)
    {
        bool json = args.Any(a => a.Equals("--json", StringComparison.OrdinalIgnoreCase));
        string cmd = args[0].TrimStart('-').ToLowerInvariant();
        using var engine = new PixelEngine();

        switch (cmd)
        {
            case "status":
            {
                var tTask = engine.ProbeTelemetryAsync(allowDiscovery: true);
                var bTask = engine.ProbeBeamAudioAsync();
                var d = engine.ProbeDeskPresence();
                bool autoUpd = engine.GetAutoUpdateEnabled();
                var upd = engine.ProbeUpdaterState();
                await Task.WhenAll(tTask, bTask);
                var tools = await engine.GetToolVersionsAsync();
                WriteStdout(FormatStatus(tTask.Result, activeMirror: null, trayRunning: false, json: json,
                    beam: bTask.Result, desk: d, prefs: engine.Prefs,
                    autoUpdateEnabled: autoUpd, updater: upd,
                    tools: tools, deviceProblem: engine.LastDeviceProblem) + "\n");
                return tTask.Result.Connected ? 0 : 1;
            }
            case "reconnect":
            {
                string? serial = await engine.ResolveOrReconnectAdbAsync(allowDiscovery: true);
                WriteStdout(serial != null
                    ? $"Connected: {serial} ({engine.ClassifyTransport(serial)})\n"
                    : engine.DescribeNoDevice() + "\n");
                return serial != null ? 0 : 1;
            }
            case "notifications":
            {
                var t = await engine.ProbeTelemetryAsync(allowDiscovery: true);
                WriteStdout(FormatNotifications(t, json, engine.Config.UnredactedNotifications) + "\n");
                return t.Connected ? 0 : 1;
            }
            case "stop":
            {
                var (_, msg) = engine.StopMirror(killExternal: true);
                WriteStdout(msg + "\n");
                return 0;
            }
            case "beam-audio":
            {
                var (st, msg) = await engine.ToggleBeamAudioAsync();
                WriteStdout(msg + "\n");
                return st.Reachable ? 0 : 1;
            }
            case "warp":
            {
                string msg = await engine.JumpCursorToPixelAsync();
                WriteStdout(msg + "\n");
                return msg.Contains("live on Pixel", StringComparison.OrdinalIgnoreCase) ? 0 : 1;
            }
            case "wake":
            {
                string msg = await engine.SendKeyEventAsync(224, "Pixel woken up");
                WriteStdout(msg + "\n");
                return msg.StartsWith("Pixel woken", StringComparison.OrdinalIgnoreCase) ? 0 : 1;
            }
            case "sleep":
            {
                string msg = await engine.SendKeyEventAsync(223, "Pixel put to sleep");
                WriteStdout(msg + "\n");
                return msg.StartsWith("Pixel put", StringComparison.OrdinalIgnoreCase) ? 0 : 1;
            }
            case "lock":
            {
                string msg = await engine.SendKeyEventAsync(223, "Pixel locked & screen off");
                WriteStdout(msg + "\n");
                return msg.StartsWith("Pixel locked", StringComparison.OrdinalIgnoreCase) ? 0 : 1;
            }
            case "desk-presence":
            {
                var snap = engine.ProbeDeskPresence();
                string sub = args.Length > 1 ? args[1].ToLowerInvariant() : "toggle";
                bool targetEnable = sub switch
                {
                    "pause" or "off" => false,
                    "resume" or "on" => true,
                    _ => !snap.Enabled
                };
                var (_, msg) = await engine.SetDeskPresenceEnabledAsync(targetEnable);
                WriteStdout(msg + "\n");
                return 0;
            }
            case "update":
            {
                bool checkOnly = args.Any(a => a.Equals("--check", StringComparison.OrdinalIgnoreCase)
                                            || a.Equals("--check-only", StringComparison.OrdinalIgnoreCase));
                var (ok, msg) = await engine.CheckAndTriggerUpdateAsync(checkOnly: checkOnly, runInline: true);
                WriteStdout(msg + "\n");
                return ok ? 0 : 1;
            }
            case "mirror":
            case "flex":
            case "webcam":
            {
                WriteStdout("PixelWin tray is not running. Start PixelWin (--tray) first to manage persistent mirror sessions.\n");
                return 1;
            }
            default:
                WriteStdout(HelpText);
                return 1;
        }
    }

    public static string? ExtractCodecArg(string[] parts)
    {
        for (int i = 1; i < parts.Length; i++)
        {
            if (parts[i].Equals("--codec", StringComparison.OrdinalIgnoreCase) && i + 1 < parts.Length)
                return parts[i + 1].ToLowerInvariant();
            if (parts[i].StartsWith("--codec=", StringComparison.OrdinalIgnoreCase))
                return parts[i][8..].ToLowerInvariant();
        }
        return null;
    }

    public static string FormatStatus(
        PixelTelemetry t,
        MirrorMode? activeMirror,
        bool trayRunning,
        bool json,
        BeamPixelAudioState? beam = null,
        DeskPresenceSnapshot? desk = null,
        PixelWinPrefs? prefs = null,
        bool autoUpdateEnabled = false,
        UpdaterSnapshot? updater = null,
        ToolVersions? tools = null,
        DeviceProblem? deviceProblem = null)
    {
        beam ??= new BeamPixelAudioState();
        desk ??= new DeskPresenceSnapshot();
        updater ??= new UpdaterSnapshot();
        string adbVersion = PixelPreflight.FormatVersion(tools?.AdbVersion);
        string scrcpyVersion = PixelPreflight.FormatVersion(tools?.ScrcpyVersion);
        string problemCode = t.Connected ? "" : deviceProblem?.Code ?? "";

        if (json)
        {
            var payload = new
            {
                tray_running = trayRunning,
                connected = t.Connected,
                serial = t.Serial,
                transport = t.TransportLabel,
                battery_percent = t.BatteryLevel,
                charging = t.ChargingLabel,
                temp_c = Math.Round(t.TempC, 1),
                screen_on = t.ScreenOn,
                locked = t.Locked,
                warp_peer_running = t.WarpPeerRunning,
                active_mirror = activeMirror?.CliName(),
                video_codec = prefs?.VideoCodec ?? "av1",
                mirror_includes_audio = prefs?.MirrorIncludesAudio ?? false,
                beam_audio_reachable = beam.Reachable,
                beam_audio_streaming = beam.Streaming,
                beam_audio_route = beam.Route,
                desk_presence_running = desk.Running,
                desk_presence_enabled = desk.Enabled,
                desk_presence_pixel_seen = desk.PixelSeen,
                desk_presence_rssi = Math.Round(desk.PixelRssi, 1),
                desk_presence_docked = desk.PixelDocked,
                notification_count = t.Notifications.Count,
                auto_update_enabled = autoUpdateEnabled,
                updater_status = updater.Status,
                pending_restart = updater.PendingRestart,
                adb_version = adbVersion,
                scrcpy_version = scrcpyVersion,
                device_problem = problemCode
            };
            return JsonSerializer.Serialize(payload, new JsonSerializerOptions { WriteIndented = true });
        }

        string updSuffix = updater.PendingRestart
            ? " (pending restart)"
            : (updater.Status is "failed" or "dirty_skipped" or "branch_skipped" ? $" ({updater.Status})" : "");
        string updLabel = (autoUpdateEnabled ? "On" : "Off") + updSuffix;

        if (!t.Connected)
            return $"Pixel 10 Pro XL: OFFLINE (tray={(trayRunning ? "running" : "standalone")}, mirror={activeMirror?.DisplayLabel() ?? "none"}, beam_audio={(beam.Streaming ? "on" : "off")}, auto_update={updLabel})\n" +
                   (deviceProblem != null ? $"  {deviceProblem.Describe()}\n  Run 'PixelWin.exe doctor' for a full check.\n" : "") +
                   $"  Log: {PixelEngine.LogPath}";

        string bat = t.BatteryLevel >= 0 ? $"{t.BatteryLevel}%" : "--";
        string chg = string.IsNullOrEmpty(t.ChargingLabel) ? "" : $" ({t.ChargingLabel})";
        string tmp = t.TempC > 0 ? $" | {t.TempC:F1}°C" : "";
        string scr = t.ScreenOn ? "Awake" : "Asleep";
        string lck = t.Locked ? "Locked" : "Unlocked";
        string warp = t.WarpPeerRunning ? "Running" : "Stopped";
        string mir = activeMirror?.DisplayLabel() ?? "None";
        string aud = beam.Streaming ? (string.IsNullOrWhiteSpace(beam.Route) ? "Streaming" : beam.Route) : "Off";
        string dp = !desk.Running ? "Offline" : (!desk.Enabled ? "Paused" : (desk.PixelSeen ? $"{desk.PixelRssi:F0} dBm" : "Scanning"));

        return $"Pixel 10 Pro XL [{t.TransportLabel} · {t.Serial}]\n" +
               $"  Battery: {bat}{chg}{tmp} | Screen: {scr} · {lck}\n" +
               $"  WarpKM: {warp} | Mirror: {mir} ({(prefs?.VideoCodec ?? "av1").ToUpperInvariant()}) | Beam Audio: {aud} | DeskPresence: {dp}\n" +
               $"  Notifications: {t.Notifications.Count} | Tray: {(trayRunning ? "Running" : "Standalone")} | Auto-Update: {updLabel}\n" +
               $"  Log: {PixelEngine.LogPath}";
    }

    public static string FormatNotifications(PixelTelemetry t, bool json, bool unredacted = true)
    {
        if (json)
            return JsonSerializer.Serialize(t.Notifications, new JsonSerializerOptions { WriteIndented = true });

        if (!t.Connected) return "Pixel offline.";
        if (t.Notifications.Count == 0) return "No active notifications.";

        var sb = new StringBuilder();
        string modeLabel = unredacted ? "unredacted" : "standard";
        sb.AppendLine($"Pixel Notifications ({t.Notifications.Count}, {modeLabel}):");
        foreach (var n in t.Notifications)
        {
            sb.AppendLine($"  [{n.AppUpper}] {n.Title}");
            if (!string.IsNullOrWhiteSpace(n.Text))
                sb.AppendLine($"    {n.Text}");
        }
        return sb.ToString().TrimEnd();
    }

    private static void WriteStdout(string output)
    {
        if (Console.IsOutputRedirected)
        {
            using var stdout = Console.OpenStandardOutput();
            byte[] outBytes = Utf8NoBom.GetBytes(output);
            stdout.Write(outBytes, 0, outBytes.Length);
            stdout.Flush();
        }
        else
        {
            Console.Write(output);
        }
    }

    private static string HelpText =>
$"""
PixelWin — Android & Pixel Windows 11 Tray, Mirroring & MCP Suite (v1.4.0)

Usage:
  PixelWin.exe --tray                             Start hidden in system tray (+ embedded MCP :18434)
  PixelWin.exe toggle                             Toggle PixelWin flyout window
  PixelWin.exe status [--json]                    Show live Pixel, Mirror, Beam Audio & DeskPresence status
  PixelWin.exe mirror [off|on|flex|cam] [--codec av1|h265|h264]
                                                  Launch hardware D3D11/NVDEC scrcpy mirror window
  PixelWin.exe flex [--codec av1|h265|h264]       Launch scrcpy Flex Display (1280x960/240)
  PixelWin.exe webcam                             Launch Pixel 1080p60 back-camera webcam window
  PixelWin.exe stop                               Stop active scrcpy mirror window
  PixelWin.exe reconnect                          Auto-discover USB / mDNS LAN / Tailscale ADB
  PixelWin.exe notifications [--json]             Dump live Pixel notifications
  PixelWin.exe beam-audio                         Toggle Pixel audio streaming to BeamWin (:18420)
  PixelWin.exe warp                               Warp cursor to Pixel via WarpKMWin
  PixelWin.exe wake | sleep | lock                Control Pixel screen power / lock state
  PixelWin.exe desk-presence [pause|resume|toggle]
                                                  Control DeskPresence BLE proximity daemon
  PixelWin.exe update [--check]                   Check for and apply GitHub auto-updates
  PixelWin.exe doctor [--json]                    Check adb/scrcpy (paths, versions), the phone, config, tray, agent API and updater
  PixelWin.exe --mcp                              Run native stdio MCP server (proxies :18434 + standalone fallback)
  PixelWin.exe --mcp-config [http|stdio|claude|cursor|antigravity|codex|vscode]
                                                  Print ready-to-paste MCP client JSON snippet

Global Hotkey (when tray is running):
  Ctrl+Alt+P                                      Toggle PixelWin Flyout

Files:
  Preferences / status                            {PixelEngine.DataDir}
  Log                                             {PixelEngine.LogPath}
""";

    public void Dispose()
    {
        _cts.Cancel();
        try
        {
            using var wake = CreateClient(PipeName);
            wake.Connect(100);
        }
        catch { }
        try { _loopTask.Wait(300); } catch { }
        _cts.Dispose();
    }

    private const int ATTACH_PARENT_PROCESS = -1;
    [DllImport("kernel32.dll")]
    private static extern bool AttachConsole(int dwProcessId);
}
