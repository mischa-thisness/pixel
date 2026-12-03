using System.IO;
using System.Security.Principal;
using System.Text.Json;
using System.Windows;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using PixelWin.Models;
using PixelWin.Services;
using PixelWin.UI;
using PixelWin.ViewModels;
using WinForms = System.Windows.Forms;

namespace PixelWin;

public partial class App : System.Windows.Application
{
    private const string MutexName = @"Local\PixelWin_SingleInstance_v1";
    private const string ToggleEventName = @"Local\PixelWin_ToggleFlyout_v1";

    private Mutex? _singleInstanceMutex;
    private EventWaitHandle? _toggleEvent;
    private RegisteredWaitHandle? _toggleReg;

    private PixelEngine? _engine;
    private PixelViewModel? _vm;
    private PixelWindow? _window;
    private TrayIconHost? _tray;
    private PixelIpcServer? _ipc;
    private PixelAgentServer? _agentServer;

    private (bool Connected, bool Mirroring, bool BeamAudio, bool LightTaskbar)? _lastIconKey;
    private System.Windows.Threading.DispatcherTimer? _deviceChangeDebounce;

    protected override void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);

        // Headless visual preview generator (renders tray icons + offscreen WPF flyout without acquiring mutex)
        if (e.Args.Length >= 2 && e.Args[0].Equals("--export-preview", StringComparison.OrdinalIgnoreCase))
        {
            RunExportPreview(e.Args[1]);
            Shutdown(0);
            return;
        }

        // Every mode (CLI, --mcp stdio, tray) leaves the caller's working directory, often a cloned
        // repository opened in an editor, so nothing can ever be resolved against it. All paths the
        // app uses are absolute; relative capture paths resolve against the captures root. Relative
        // file overrides given in the environment keep pointing where the user meant.
        foreach (string envKey in new[] { "PIXEL_CONFIG_PATH", "PIXEL_MESH_TOKEN_FILE" })
        {
            string envVal = (Environment.GetEnvironmentVariable(envKey) ?? "").Trim();
            if (envVal.Length == 0) continue;
            try { if (!Path.IsPathFullyQualified(envVal)) Environment.SetEnvironmentVariable(envKey, Path.GetFullPath(envVal)); } catch { }
        }
        try { Environment.CurrentDirectory = Environment.SystemDirectory; } catch { }

        bool startHidden = e.Args.Any(a => a.Equals("--tray", StringComparison.OrdinalIgnoreCase)
                                        || a.Equals("--minimized", StringComparison.OrdinalIgnoreCase)
                                        || a.Equals("--background", StringComparison.OrdinalIgnoreCase));

        // 1. CLI / IPC commands
        if (PixelIpcServer.IsCliInvocation(e.Args))
        {
            int code = PixelIpcServer.RunCli(e.Args);
            if (code != -100)
            {
                Shutdown(code);
                return;
            }
            startHidden = false;
        }

        // 2. Single-instance enforcement
        _singleInstanceMutex = new Mutex(true, MutexName, out bool createdNew);
        if (!createdNew)
        {
            if (!startHidden)
            {
                try
                {
                    using var existing = EventWaitHandle.OpenExisting(ToggleEventName);
                    existing.Set();
                }
                catch { }
            }
            Shutdown(0);
            return;
        }

        // 2b. Never run the tray elevated: it loads code from user-writable paths and would serve
        //     unelevated callers. Fix old RunLevel Highest tasks, then hand over to an unelevated start.
        if (PixelEngine.IsUacElevated())
        {
            ExitElevatedStart();
            return;
        }

        _toggleEvent = new EventWaitHandle(false, EventResetMode.AutoReset, ToggleEventName);
        _toggleReg = ThreadPool.RegisterWaitForSingleObject(
            _toggleEvent,
            (_, _) => Dispatcher.BeginInvoke(() => _window?.ToggleFlyout(_tray?.TryGetAnchorPoint())),
            null, Timeout.Infinite, executeOnlyOnce: false);

        // 3. Boot Engine, ViewModel, Flyout Window, IPC Pipe, and Win32 Tray Host
        _engine = new PixelEngine();
        _vm = new PixelViewModel(Dispatcher, _engine);
        _vm.QuitRequested += () => Shutdown(0);
        _vm.TrayNeedsUpdate += UpdateTrayVisuals;

        _window = new PixelWindow(_vm);
        _ipc = new PixelIpcServer(cmd => _vm.HandleIpcCommandAsync(cmd, () => _window?.ToggleFlyout(_tray?.TryGetAnchorPoint())));
        _agentServer = new PixelAgentServer(_vm, _engine);
        _agentServer.Start();
        // Say it in the flyout, not only in the log: MCP clients configured for this port reach nothing
        // (or another process) while the listener is down.
        if (!_agentServer.IsListening && !string.IsNullOrEmpty(_agentServer.StartError))
            _vm.BannerText = $"Agent API / MCP is off: {_agentServer.StartError}. Run 'PixelWin.exe doctor'.";

        bool initialLight = TrayIconRenderer.IsLightTaskbar();
        _lastIconKey = (false, false, false, initialLight);
        IntPtr initialHicon = TrayIconRenderer.CreatePixelHicon(connected: false, mirroring: false, beamAudio: false);
        _tray = new TrayIconHost(initialHicon, _vm.TrayTooltip, BuildContextMenu);
        _tray.LeftClicked += anchor =>
        {
            if (_window == null || _window.WasJustHidden) return;
            _window.ToggleFlyout(anchor);
        };
        _tray.FlyoutHotkeyPressed += anchor => _window?.ToggleFlyout(anchor);
        _tray.ThemeChanged += UpdateTrayVisuals;
        // Re-probe after resume and USB plug/unplug so the tray icon does not keep showing the old state
        // until the flyout is opened. Bursts of WM_DEVICECHANGE collapse into one refresh.
        _deviceChangeDebounce = new System.Windows.Threading.DispatcherTimer { Interval = TimeSpan.FromSeconds(2.5) };
        _deviceChangeDebounce.Tick += (_, _) =>
        {
            _deviceChangeDebounce.Stop();
            _ = _vm?.RefreshAsync(allowDiscovery: true);
        };
        _tray.DevicesMayHaveChanged += () =>
        {
            _deviceChangeDebounce.Stop();
            _deviceChangeDebounce.Start();
        };

        WriteStartupDiagnostics();
        PixelEngine.Log($"[boot] PixelWin v1.4.0 started pid={Environment.ProcessId} elevated={IsElevated()} hotkey_ctrl_alt_p={_tray.FlyoutHotkeyRegistered} mcp={(_agentServer?.IsListening == true ? $"http://127.0.0.1:{_agentServer.Port}/mcp" : "disabled (" + (_agentServer?.StartError ?? "not started") + ")")} adb={(_engine.AdbExecutablePath.Length > 0 ? _engine.AdbExecutablePath : "(not found)")} scrcpy={(_engine.ScrcpyExecutablePath.Length > 0 ? _engine.ScrcpyExecutablePath : "(not found)")}");

        // Initial one-shot probe (no periodic background polling while flyout is closed!)
        _ = _vm.RefreshAsync(allowDiscovery: true);
        _ = _vm.RunStartupPreflightAsync();

        if (!startHidden)
        {
            _window.ShowFlyout(_tray.TryGetAnchorPoint());
        }
    }

    private void ExitElevatedStart()
    {
        var (trayTaskReady, report) = PixelEngine.DowngradeHighestScheduledTasks();
        bool relaunching = trayTaskReady && PixelEngine.ScheduleTrayTaskRestart();
        PixelEngine.Log($"[boot] PixelWin started elevated (pid={Environment.ProcessId}); not running elevated. tasks: {report}; " +
                        (relaunching ? "restarting unelevated via the \\PixelWin-Tray task" : "no usable \\PixelWin-Tray task to restart from"));

        if (!relaunching)
        {
            System.Windows.MessageBox.Show(
                "PixelWin does not need administrator rights and will not run elevated.\n\n" +
                "Start it again normally (not with \"Run as administrator\").",
                "PixelWin",
                MessageBoxButton.OK,
                MessageBoxImage.Information);
        }

        // OnExit releases the single-instance mutex before the delayed task start fires.
        Shutdown(0);
    }

    private void UpdateTrayVisuals()
    {
        if (_tray == null || _vm == null) return;
        if (!Dispatcher.CheckAccess())
        {
            Dispatcher.BeginInvoke(UpdateTrayVisuals);
            return;
        }

        var key = (_vm.IsConnected, _vm.IsMirroring, _vm.BeamAudioStreaming, TrayIconRenderer.IsLightTaskbar());
        string tip = _vm.TrayTooltip;
        if (_lastIconKey != key)
        {
            _lastIconKey = key;
            IntPtr hicon = TrayIconRenderer.CreatePixelHicon(key.IsConnected, key.IsMirroring, key.BeamAudioStreaming);
            _tray.UpdateIconAndTooltip(hicon, tip);
        }
        else
        {
            _tray.UpdateTooltipOnly(tip);
        }
    }

    private WinForms.ContextMenuStrip BuildContextMenu()
    {
        var menu = new WinForms.ContextMenuStrip
        {
            ShowImageMargin = false,
            Renderer = new DarkMenuRenderer(),
            BackColor = System.Drawing.Color.FromArgb(18, 22, 30),
            ForeColor = System.Drawing.Color.FromArgb(245, 247, 250),
            Font = new System.Drawing.Font("Segoe UI", 9.5f)
        };
        menu.Items.Add("Open Pixel (Ctrl+Alt+P)", null, (_, _) => _window?.ShowFlyout(_tray?.TryGetAnchorPoint()));
        menu.Items.Add(new WinForms.ToolStripSeparator());

        if (_vm?.ActiveMirrorMode != null)
        {
            menu.Items.Add($"Stop {_vm.ActiveMirrorMode.Value.DisplayLabel()}", null, (_, _) => _vm.StopMirror(killExternal: true));
        }
        else
        {
            menu.Items.Add("Mirror Pixel (Screen Off)", null, (_, _) => { if (_vm != null) _ = _vm.ToggleOrStartMirrorAsync(MirrorMode.ScreenOff); });
            menu.Items.Add("Mirror Pixel (Screen On)", null, (_, _) => { if (_vm != null) _ = _vm.ToggleOrStartMirrorAsync(MirrorMode.ScreenOn); });
            menu.Items.Add("Open Flex Display", null, (_, _) => { if (_vm != null) _ = _vm.ToggleOrStartMirrorAsync(MirrorMode.FlexDisplay); });
            menu.Items.Add("1080p60 Camera", null, (_, _) => { if (_vm != null) _ = _vm.ToggleOrStartMirrorAsync(MirrorMode.Webcam); });
        }

        menu.Items.Add(new WinForms.ToolStripSeparator());
        menu.Items.Add(
            _vm?.BeamAudioStreaming == true ? "Stop Pixel → Beam Audio" : "Stream Pixel Audio → Beam",
            null,
            (_, _) => { if (_vm != null) _ = _vm.ToggleBeamAudioAsync(); });
        menu.Items.Add("Warp Cursor to Pixel (WarpKM)", null, (_, _) => { if (_vm != null) _ = _vm.WarpCursorToPixelAsync(); });
        if (_vm?.CurrentDeskPresence.Running == true)
        {
            menu.Items.Add(
                _vm.CurrentDeskPresence.Enabled ? "Pause DeskPresence" : "Resume DeskPresence",
                null,
                (_, _) => { if (_vm != null) _ = _vm.ToggleDeskPresencePauseAsync(); });
        }
        menu.Items.Add(_vm?.CurrentTelemetry.ScreenOn == true ? "Sleep / Lock Pixel" : "Wake Pixel", null, (_, _) => { if (_vm != null) _ = _vm.ToggleWakeSleepAsync(); });
        menu.Items.Add("Open Termux SSH", null, (_, _) => _vm?.OpenTermuxSsh());
        menu.Items.Add("Reconnect Wireless ADB", null, (_, _) => { if (_vm != null) _ = _vm.ReconnectAsync(); });
        menu.Items.Add("Check for Updates", null, (_, _) => { if (_vm != null) _ = _vm.CheckForUpdatesAsync(); });
        menu.Items.Add("Copy Diagnostics Report", null, (_, _) =>
        {
            if (_vm == null) return;
            var ctx = new DoctorContext(
                TrayRunning: true,
                ApiListening: _agentServer?.IsListening,
                ApiPort: _agentServer?.Port ?? 0,
                ApiError: _agentServer?.StartError,
                HotkeyRegistered: _tray?.FlyoutHotkeyRegistered);
            _ = _vm.CopyDiagnosticsAsync(ctx);
        });
        menu.Items.Add(new WinForms.ToolStripSeparator());
        menu.Items.Add("Quit Pixel", null, (_, _) => Shutdown(0));
        return menu;
    }

    private sealed class DarkMenuRenderer : WinForms.ToolStripProfessionalRenderer
    {
        public DarkMenuRenderer() : base(new DarkColorTable()) { }

        protected override void OnRenderItemText(WinForms.ToolStripItemTextRenderEventArgs e)
        {
            e.TextColor = System.Drawing.Color.FromArgb(245, 247, 250);
            base.OnRenderItemText(e);
        }

        protected override void OnRenderSeparator(WinForms.ToolStripSeparatorRenderEventArgs e)
        {
            int y = e.Item.Height / 2;
            using var pen = new System.Drawing.Pen(System.Drawing.Color.FromArgb(36, 255, 255, 255));
            e.Graphics.DrawLine(pen, 8, y, e.Item.Width - 8, y);
        }
    }

    private sealed class DarkColorTable : WinForms.ProfessionalColorTable
    {
        private static readonly System.Drawing.Color Surface = System.Drawing.Color.FromArgb(18, 22, 30);
        private static readonly System.Drawing.Color Border = System.Drawing.Color.FromArgb(52, 60, 76);
        private static readonly System.Drawing.Color Hover = System.Drawing.Color.FromArgb(36, 56, 78);

        public override System.Drawing.Color ToolStripDropDownBackground => Surface;
        public override System.Drawing.Color MenuBorder => Border;
        public override System.Drawing.Color MenuItemBorder => Hover;
        public override System.Drawing.Color MenuItemSelected => Hover;
        public override System.Drawing.Color MenuItemSelectedGradientBegin => Hover;
        public override System.Drawing.Color MenuItemSelectedGradientEnd => Hover;
        public override System.Drawing.Color ImageMarginGradientBegin => Surface;
        public override System.Drawing.Color ImageMarginGradientMiddle => Surface;
        public override System.Drawing.Color ImageMarginGradientEnd => Surface;
    }

    private void RunExportPreview(string outDir)
    {
        Directory.CreateDirectory(outDir);
        TrayIconRenderer.SavePreviewIcons(outDir);

        using var engine = new PixelEngine();
        using var vm = new PixelViewModel(Dispatcher, engine);
        var sampleTelemetry = new PixelTelemetry
        {
            Connected = true,
            Serial = "PIXEL_PREVIEW_01",
            TransportLabel = "USB",
            BatteryLevel = 92,
            ChargingLabel = "Wireless",
            TempC = 31.4,
            ScreenOn = true,
            Locked = false,
            WarpPeerRunning = true,
            Notifications = new List<PixelNotificationItem>
            {
                new() { Id = "1", Key = "k1", Package = "com.google.android.apps.messaging", App = "messaging", Title = "Alex", Text = "Testing unified Pixel applet notifications parity." },
                new() { Id = "2", Key = "k2", Package = "com.google.android.gm", App = "gm", Title = "Build Status", Text = "macOS Pixel.app and Windows PixelWin icons matched 1:1." }
            }
        };
        var sampleDesk = new DeskPresenceSnapshot
        {
            Running = true,
            Enabled = true,
            PixelSeen = true,
            PixelRssi = -56,
            PixelDocked = true
        };
        var sampleBeam = new BeamPixelAudioState
        {
            Reachable = true,
            Streaming = false,
            Route = "→ Headphones",
            Status = "Standby"
        };
        vm.ApplyPreviewSample(sampleTelemetry, sampleDesk, sampleBeam);

        var win = new PixelWindow(vm)
        {
            ShowActivated = false,
            Topmost = false,
            Left = -32000,
            Top = -32000
        };
        win.Show();
        win.UpdateLayout();

        RenderWindowPng(win, Path.Combine(outDir, "win_ui_control.png"));
        vm.ActiveTab = 1;
        win.UpdateLayout();
        RenderWindowPng(win, Path.Combine(outDir, "win_ui_notifications.png"));
        win.Close();
    }

    private static void RenderWindowPng(Window win, string path)
    {
        double scale = 2.0; // 2x Retina-grade preview (192 DPI)
        int w = (int)Math.Ceiling(win.ActualWidth * scale);
        int h = (int)Math.Ceiling(win.ActualHeight * scale);
        var rtb = new RenderTargetBitmap(w, h, 96.0 * scale, 96.0 * scale, PixelFormats.Pbgra32);
        rtb.Render(win);
        var enc = new PngBitmapEncoder();
        enc.Frames.Add(BitmapFrame.Create(rtb));
        using var fs = File.Create(path);
        enc.Save(fs);
    }

    private void WriteStartupDiagnostics()
    {
        try
        {
            Directory.CreateDirectory(PixelEngine.DataDir);
            var payload = new
            {
                pid = Environment.ProcessId,
                elevated = IsElevated(),
                started_utc = DateTime.UtcNow.ToString("O"),
                nim_add_ok = _tray?.NimAddOk ?? false,
                hotkey_ctrl_alt_p = _tray?.FlyoutHotkeyRegistered ?? false,
                adb_path = _engine?.AdbExecutablePath,
                scrcpy_path = _engine?.ScrcpyExecutablePath,
                mcp_url = _agentServer?.IsListening == true ? $"http://127.0.0.1:{_agentServer.Port}/mcp" : "",
                mcp_error = _agentServer?.StartError ?? ""
            };
            File.WriteAllText(PixelEngine.StatusPath, JsonSerializer.Serialize(payload, new JsonSerializerOptions { WriteIndented = true }));
        }
        catch { }
    }

    private static bool IsElevated()
    {
        try
        {
            using var id = WindowsIdentity.GetCurrent();
            return new WindowsPrincipal(id).IsInRole(WindowsBuiltInRole.Administrator);
        }
        catch { return false; }
    }

    protected override void OnExit(ExitEventArgs e)
    {
        try { _toggleReg?.Unregister(null); } catch { }
        _deviceChangeDebounce?.Stop();
        try { _toggleEvent?.Dispose(); } catch { }
        try { _agentServer?.Dispose(); } catch { }
        try { _ipc?.Dispose(); } catch { }
        try { _tray?.Dispose(); } catch { }
        try { _vm?.Dispose(); } catch { }
        try { _engine?.Dispose(); } catch { }
        try { _singleInstanceMutex?.ReleaseMutex(); _singleInstanceMutex?.Dispose(); } catch { }
        base.OnExit(e);
    }
}
