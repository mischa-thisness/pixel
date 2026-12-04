using System.Drawing;
using System.IO;
using System.Security.Principal;
using System.Text.Json;
using System.Windows;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using Microsoft.Win32;
using PixelWin.Models;
using PixelWin.Services;
using PixelWin.Services.DeskLux;
using PixelWin.UI;
using PixelWin.ViewModels;
using WinForms = System.Windows.Forms;

namespace PixelWin;

public partial class App : System.Windows.Application
{
    private const string MutexName = @"Local\PixelWin_SingleInstance_v1";
    private const string ToggleEventName = @"Local\PixelWin_ToggleFlyout_v1";

    private Mutex? _singleInstanceMutex;
    private readonly List<EventWaitHandle> _ipcEvents = new();
    private readonly List<RegisteredWaitHandle> _ipcRegs = new();

    private PixelEngine? _engine;
    private DeskLuxCoordinator? _deskLuxCoord;
    private DeskLuxViewModel? _deskLuxVm;
    private DeskLuxAgentServer? _deskLuxAgentServer;
    private PixelViewModel? _vm;
    private PixelWindow? _window;
    private OsdWindow? _osd;
    private TrayIconHost? _tray;
    private PixelIpcServer? _ipc;
    private PixelAgentServer? _agentServer;
    private DispatcherTimer? _displayChangeDebounce;

    private readonly List<CalibrationPatchWindow> _patches = new();
    private string _currentCalPattern = "split";
    private bool _calFullScreen = true;
    private int _calScreenIndex;
    private bool _syncedPeerOverlay;

    private (bool Connected, bool Mirroring, bool BeamAudio, bool LightTaskbar)? _lastIconKey;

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

        // 0. Unified DeskLux CLI commands (`PixelWin.exe desk <status|set|step|preset|sync|calibrate|displays-off|...>` or `desklux`/`brightness`)
        if (DeskLuxCliRunner.IsDeskPrefix(e.Args))
        {
            int code = DeskLuxCliRunner.Run(e.Args);
            Shutdown(code);
            return;
        }

        bool startHidden = e.Args.Any(a => a.Equals("--tray", StringComparison.OrdinalIgnoreCase)
                                        || a.Equals("--minimized", StringComparison.OrdinalIgnoreCase)
                                        || a.Equals("--background", StringComparison.OrdinalIgnoreCase));

        // 1. Pixel CLI / IPC commands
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
                TrySignalEvent(ToggleEventName);
            }
            Shutdown(0);
            return;
        }

        // 3. Boot DeskLux + Pixel Engines, ViewModels, Windows, IPC, Agent Servers (:18434 & :18432), and Win32 Tray Host
        _deskLuxCoord = new DeskLuxCoordinator();
        _deskLuxVm = new DeskLuxViewModel(Dispatcher, _deskLuxCoord);
        _deskLuxAgentServer = new DeskLuxAgentServer(_deskLuxCoord, _deskLuxVm, onStateChanged: () =>
            Dispatcher.BeginInvoke(() => { if (_deskLuxVm != null) _ = _deskLuxVm.RefreshAsync(showStatus: false); }));
        _deskLuxAgentServer.Start();

        _engine = new PixelEngine();
        _vm = new PixelViewModel(Dispatcher, _engine, _deskLuxVm);
        _vm.QuitRequested += () => Shutdown(0);
        _vm.TrayNeedsUpdate += UpdateTrayVisuals;

        _window = new PixelWindow(_vm);
        _osd = new OsdWindow();

        _deskLuxVm.OsdRequested += (nits, maxNits, detail, title) =>
            Dispatcher.BeginInvoke(() => _osd?.ShowStatus(nits, maxNits, detail, title));
        _deskLuxVm.TrayNeedsUpdate += () =>
        {
            UpdateTrayVisuals();
            _deskLuxAgentServer?.BroadcastSseStatus();
        };
        _deskLuxVm.CalibrationStudioRequested += ToggleCalibrationPatches;
        _deskLuxVm.BeforeDisplaysOffRequested += () => Dispatcher.BeginInvoke(() => _window?.HideFlyout());

        // Named EventWaitHandles: Pixel + 100% DeskLuxWin backwards-compatible IPC events
        RegisterIpcEvent(ToggleEventName, () =>
            Dispatcher.BeginInvoke(() => _window?.ToggleFlyout(_tray?.TryGetAnchorPoint(), targetTab: 0)));
        RegisterIpcEvent(DeskLuxCliRunner.ToggleEventName, () =>
            Dispatcher.BeginInvoke(() => _window?.ToggleFlyout(_tray?.TryGetAnchorPoint(), targetTab: 1)));
        RegisterIpcEvent(DeskLuxCliRunner.WakeEventName, () =>
            Dispatcher.BeginInvoke(() => _window?.ShowFlyout(_tray?.TryGetAnchorPoint(), targetTab: 1)));
        RegisterIpcEvent(DeskLuxCliRunner.RefreshEventName, () =>
            Dispatcher.BeginInvoke(() => { if (_deskLuxVm != null) _ = _deskLuxVm.RefreshAsync(showStatus: false); }));
        RegisterIpcEvent(DeskLuxCliRunner.CalibrateEventName, () =>
            Dispatcher.BeginInvoke(ToggleCalibrationPatches));
        RegisterIpcEvent(DeskLuxCliRunner.OsdEventName, () =>
            Dispatcher.BeginInvoke(HandleCliOsdSignal));
        RegisterIpcEvent(DeskLuxCliRunner.PatchEventName, () =>
            Dispatcher.BeginInvoke(HandleCliPatchSignal));
        RegisterIpcEvent(DeskLuxCliRunner.SuppressWmiEventName, () =>
            _deskLuxCoord?.LocalEngine.SuppressWmiEcho(2200));
        RegisterIpcEvent(DeskLuxCliRunner.DisplaysOffEventName, () =>
            Dispatcher.BeginInvoke(() => _deskLuxVm?.TurnOffAllDisplaysKeepAwake()));

        _ipc = new PixelIpcServer(cmd => _vm.HandleIpcCommandAsync(cmd, () => _window?.ToggleFlyout(_tray?.TryGetAnchorPoint(), targetTab: 0)));
        _agentServer = new PixelAgentServer(_vm, _engine);
        _agentServer.Start();

        bool initialLight = TrayIconRenderer.IsLightTaskbar();
        _lastIconKey = (false, false, false, initialLight);
        IntPtr initialHicon = TrayIconRenderer.CreatePixelHicon(connected: false, mirroring: false, beamAudio: false);
        _tray = new TrayIconHost(initialHicon, _vm.TrayTooltip, BuildContextMenu);
        _tray.LeftClicked += anchor =>
        {
            if (_window == null || _window.WasJustHidden) return;
            _window.ToggleFlyout(anchor);
        };
        _tray.FlyoutHotkeyPressed += anchor => _window?.ToggleFlyout(anchor, targetTab: 0);
        _tray.DisplaysHotkeyPressed += anchor => _window?.ToggleFlyout(anchor, targetTab: 1);
        _tray.StepDownHotkeyPressed += () => _deskLuxVm?.StepFromHotkey(-1);
        _tray.StepUpHotkeyPressed += () => _deskLuxVm?.StepFromHotkey(+1);
        _tray.MatchHotkeyPressed += () => { if (_deskLuxVm != null) _ = _deskLuxVm.SyncFromCurrentDisplayAsync(); };
        _tray.ThemeChanged += UpdateTrayVisuals;

        _displayChangeDebounce = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(650) };
        _displayChangeDebounce.Tick += (_, _) =>
        {
            _displayChangeDebounce.Stop();
            if (_deskLuxVm != null) _ = _deskLuxVm.RefreshAsync(showStatus: false);
        };
        SystemEvents.DisplaySettingsChanged += OnDisplaySettingsChanged;

        WriteStartupDiagnostics();
        PixelEngine.Log(
            $"[boot] Unified PixelWin v1.5.0 started pid={Environment.ProcessId} elevated={IsElevated()} " +
            $"hk_p={_tray.FlyoutHotkeyRegistered} hk_d={_tray.DisplaysHotkeyRegistered} hk_step={_tray.StepHotkeysRegistered} hk_l={_tray.MatchHotkeyRegistered} " +
            $"pixel_mcp=http://127.0.0.1:{_agentServer?.Port}/mcp desklux_mcp=http://127.0.0.1:{_deskLuxAgentServer?.Port}/mcp (running={_deskLuxAgentServer?.IsRunning}) " +
            $"adb={_engine.AdbExecutablePath} scrcpy={_engine.ScrcpyExecutablePath}");

        // Initial one-shot probes for Pixel & Displays (no periodic polling while closed)
        _ = _vm.RefreshAsync(allowDiscovery: true);
        _ = _deskLuxVm.RefreshAsync(showStatus: false);

        if (!startHidden)
        {
            _window.ShowFlyout(_tray.TryGetAnchorPoint());
        }
    }

    private static bool TrySignalEvent(string name)
    {
        try
        {
            using var existing = EventWaitHandle.OpenExisting(name);
            existing.Set();
            return true;
        }
        catch { return false; }
    }

    private void RegisterIpcEvent(string name, Action handler)
    {
        var ev = new EventWaitHandle(false, EventResetMode.AutoReset, name);
        var reg = ThreadPool.RegisterWaitForSingleObject(
            ev,
            (_, _) => handler(),
            null, Timeout.Infinite, executeOnlyOnce: false);
        _ipcEvents.Add(ev);
        _ipcRegs.Add(reg);
    }

    private void HandleCliOsdSignal()
    {
        try
        {
            if (!File.Exists(DeskLuxCliRunner.OsdPayloadPath)) return;
            string json = File.ReadAllText(DeskLuxCliRunner.OsdPayloadPath);
            var payload = JsonSerializer.Deserialize<CliOsdPayload>(json);
            if (payload != null)
            {
                double maxNits = payload.MaxNits > 0 ? payload.MaxNits : (_deskLuxVm?.MasterMaxNits ?? 500.0);
                string title = string.IsNullOrWhiteSpace(payload.Title) ? "Desk Brightness" : payload.Title;
                _osd?.ShowStatus(payload.TargetNits, maxNits, payload.Detail ?? "", title);
            }
        }
        catch { }
    }

    private void HandleCliPatchSignal()
    {
        try
        {
            if (!File.Exists(DeskLuxCliRunner.PatchPayloadPath)) return;
            string mode = File.ReadAllText(DeskLuxCliRunner.PatchPayloadPath).Trim();
            if (!string.IsNullOrEmpty(mode))
                ApplyRemotePatch(mode);
        }
        catch { }
    }

    private void OnDisplaySettingsChanged(object? sender, EventArgs e)
    {
        Dispatcher.BeginInvoke(() =>
        {
            _displayChangeDebounce?.Stop();
            _displayChangeDebounce?.Start();
        });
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

    // -----------------------------------------------------------------------
    // DeskLux Calibration Studio Patch Windows
    // -----------------------------------------------------------------------

    private (string Role, string Title) ClassifyScreen(WinForms.Screen screen, int screenCount)
    {
        string? swiftGdi = _deskLuxVm?.CachedSwift?.GdiDeviceName;
        string? legionGdi = _deskLuxVm?.CachedLegion?.GdiDeviceName;

        if (!string.IsNullOrEmpty(swiftGdi) &&
            string.Equals(screen.DeviceName, swiftGdi, StringComparison.OrdinalIgnoreCase))
            return ("swift", "ASUS PG32UCDP (Swift · Reference)");

        if (!string.IsNullOrEmpty(legionGdi) &&
            string.Equals(screen.DeviceName, legionGdi, StringComparison.OrdinalIgnoreCase))
            return ("legion", "Lenovo Legion Pro 7 OLED");

        bool likelySwift = screen.Bounds.Width >= 3200 || (screen.Primary && screenCount > 1 && _deskLuxVm?.CachedSwift != null);
        if (likelySwift)
            return ("swift", "ASUS PG32UCDP (Swift · Reference)");
        if (_deskLuxVm?.CachedLegion != null)
            return ("legion", "Lenovo Legion Pro 7 OLED");
        return ("other", $"Display ({screen.Bounds.Width}×{screen.Bounds.Height})");
    }

    private void ToggleCalibrationPatches()
    {
        if (_patches.Count > 0)
        {
            CloseCalibrationStudio(syncPeerOff: _syncedPeerOverlay);
            return;
        }
        OpenCalibrationStudio(fullScreen: _calFullScreen, syncPeer: true);
    }

    private void OpenCalibrationStudio(bool fullScreen, bool syncPeer)
    {
        ClosePatchWindowsOnly();
        _window?.HideFlyout();
        _calFullScreen = fullScreen;
        var screens = WinForms.Screen.AllScreens;
        if (screens.Length == 0) return;

        if (fullScreen)
        {
            for (int i = 0; i < screens.Length; i++)
            {
                var screen = screens[i];
                bool isPrimary = screen.Primary || (i == 0 && WinForms.Screen.PrimaryScreen == null);
                var (role, title) = ClassifyScreen(screen, screens.Length);

                var win = new CalibrationPatchWindow(
                    title, role, screen.Bounds,
                    showControlDock: isPrimary,
                    isFullScreen: true,
                    vm: _deskLuxVm,
                    isRemotePassive: false,
                    showNextScreen: false);
                win.SetPattern(_currentCalPattern);
                win.CloseAllRequested += () => CloseCalibrationStudio(syncPeerOff: _syncedPeerOverlay);
                win.PatternChangeRequested += ChangeCalibrationPattern;
                win.ToggleFullScreenRequested += () => OpenCalibrationStudio(fullScreen: false, syncPeer: false);
                win.Closed += (_, _) => _patches.Remove(win);
                _patches.Add(win);
                win.Show();
                if (isPrimary) win.Activate();
            }
        }
        else
        {
            var targetScreen = screens[_calScreenIndex % screens.Length];
            int w = Math.Min(1100, (int)(targetScreen.WorkingArea.Width * 0.78));
            int h = Math.Min(760, (int)(targetScreen.WorkingArea.Height * 0.78));
            var rect = new Rectangle(
                targetScreen.WorkingArea.Left + (targetScreen.WorkingArea.Width - w) / 2,
                targetScreen.WorkingArea.Top + (targetScreen.WorkingArea.Height - h) / 2,
                w, h);
            var (role, _) = ClassifyScreen(targetScreen, screens.Length);
            var win = new CalibrationPatchWindow(
                "DeskLux Calibration Studio (Drag Window)", role, rect,
                showControlDock: true,
                isFullScreen: false,
                vm: _deskLuxVm,
                isRemotePassive: false,
                showNextScreen: screens.Length > 1);
            win.SetPattern(_currentCalPattern);
            win.CloseAllRequested += () => CloseCalibrationStudio(syncPeerOff: _syncedPeerOverlay);
            win.PatternChangeRequested += ChangeCalibrationPattern;
            win.ToggleFullScreenRequested += () => OpenCalibrationStudio(fullScreen: true, syncPeer: false);
            win.NextScreenRequested += () =>
            {
                var currentScreens = WinForms.Screen.AllScreens;
                if (currentScreens.Length > 1)
                {
                    _calScreenIndex = (_calScreenIndex + 1) % currentScreens.Length;
                    OpenCalibrationStudio(fullScreen: false, syncPeer: false);
                }
            };
            win.Closed += (_, _) => _patches.Remove(win);
            _patches.Add(win);
            win.Show();
            win.Activate();
        }

        if (syncPeer && _deskLuxCoord != null && _deskLuxVm?.SyncPeer == true)
        {
            _syncedPeerOverlay = true;
            string sub = $"{Math.Round(_deskLuxVm.RetinaNits):F0} nits · BetterDisplay";
            _ = _deskLuxCoord.MacBridge.SetMacCalibrationOverlayAsync(_currentCalPattern, sub);
        }
    }

    private void ApplyRemotePatch(string mode)
    {
        string low = mode.Trim().ToLowerInvariant();
        if (low == "off")
        {
            CloseCalibrationStudio(syncPeerOff: false);
            return;
        }

        string pat = low is "split" or "white" or "gray" or "ui" ? low : "split";
        _currentCalPattern = pat;

        if (_patches.Count > 0)
        {
            foreach (var p in _patches) p.SetPattern(pat);
            return;
        }

        var screens = WinForms.Screen.AllScreens;
        if (screens.Length == 0) return;

        _syncedPeerOverlay = false;
        foreach (var screen in screens)
        {
            var (role, title) = ClassifyScreen(screen, screens.Length);
            var win = new CalibrationPatchWindow(
                title, role, screen.Bounds,
                showControlDock: false,
                isFullScreen: true,
                vm: _deskLuxVm,
                isRemotePassive: true,
                showNextScreen: false);
            win.SetPattern(pat);
            win.CloseAllRequested += () => CloseCalibrationStudio(syncPeerOff: false);
            win.PatternChangeRequested += ChangeCalibrationPattern;
            win.Closed += (_, _) => _patches.Remove(win);
            _patches.Add(win);
            win.Show();
        }
    }

    private void ChangeCalibrationPattern(string pattern)
    {
        _currentCalPattern = pattern;
        foreach (var p in _patches) p.SetPattern(pattern);
        if (_syncedPeerOverlay && _deskLuxCoord != null && _deskLuxVm?.SyncPeer == true)
        {
            string sub = $"{Math.Round(_deskLuxVm.RetinaNits):F0} nits · BetterDisplay";
            _ = _deskLuxCoord.MacBridge.SetMacCalibrationOverlayAsync(pattern, sub);
        }
    }

    private void ClosePatchWindowsOnly()
    {
        foreach (var p in _patches.ToList()) { try { p.Close(); } catch { } }
        _patches.Clear();
    }

    private void CloseCalibrationStudio(bool syncPeerOff = true)
    {
        bool shouldNotifyPeer = syncPeerOff && _syncedPeerOverlay;
        _syncedPeerOverlay = false;
        ClosePatchWindowsOnly();
        if (shouldNotifyPeer && _deskLuxCoord != null && _deskLuxVm?.SyncPeer == true)
        {
            _ = _deskLuxCoord.MacBridge.SetMacCalibrationOverlayAsync("off", "");
        }
    }

    // -----------------------------------------------------------------------
    // Unified Tray Context Menu (Pixel + Displays / DeskLux)
    // -----------------------------------------------------------------------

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
        menu.Items.Add("Open Pixel (Ctrl+Alt+P)", null, (_, _) => _window?.ShowFlyout(_tray?.TryGetAnchorPoint(), targetTab: 0));
        menu.Items.Add($"Open Displays · {Math.Round(_deskLuxVm?.TargetNits ?? 240):F0} nits (Ctrl+Alt+D)", null,
            (_, _) => _window?.ShowFlyout(_tray?.TryGetAnchorPoint(), targetTab: 1));
        menu.Items.Add(new WinForms.ToolStripSeparator());

        // Displays (DeskLux) submenu
        var displaysSub = new WinForms.ToolStripMenuItem("Displays (DeskLux)");
        displaysSub.DropDownItems.Add("Calibration Studio…", null, (_, _) => ToggleCalibrationPatches());
        displaysSub.DropDownItems.Add("Turn Off All Displays (Keep Awake)", null, (_, _) => _deskLuxVm?.TurnOffAllDisplaysKeepAwake());
        displaysSub.DropDownItems.Add("Wake All Displays", null, (_, _) => _deskLuxVm?.WakeAllDisplays());
        displaysSub.DropDownItems.Add(new WinForms.ToolStripSeparator());
        foreach (var (key, label) in DeskLuxConfig.OrderedPresetKeys)
        {
            string capturedKey = key;
            string pLabel = _deskLuxCoord != null && _deskLuxCoord.Config.TryGetPreset(capturedKey, out double nits)
                ? $"Preset: {label} ({Math.Round(nits):F0} nits)"
                : $"Preset: {label}";
            displaysSub.DropDownItems.Add(pLabel, null, (_, _) => { if (_deskLuxVm != null) _ = _deskLuxVm.ApplyPresetAsync(capturedKey); });
        }
        displaysSub.DropDownItems.Add(new WinForms.ToolStripSeparator());
        displaysSub.DropDownItems.Add("Match All Displays to Local (Ctrl+Alt+L)", null, (_, _) => { if (_deskLuxVm != null) _ = _deskLuxVm.SyncFromCurrentDisplayAsync(); });
        displaysSub.DropDownItems.Add("Sync All 3 Displays Now", null, (_, _) => { if (_deskLuxVm != null) _deskLuxVm.ApplyTargetNow(_deskLuxVm.TargetNits, showOsd: true, title: "Synced All Displays"); });
        displaysSub.DropDownItems.Add("Refresh All 3 Displays", null, (_, _) => { if (_deskLuxVm != null) _ = _deskLuxVm.RefreshAsync(showStatus: true); });
        displaysSub.DropDownItems.Add($"Push Config → {_deskLuxCoord?.PeerHostName ?? "Peer"}", null, (_, _) => { if (_deskLuxVm != null) _ = _deskLuxVm.SyncConfigToMacAsync(); });
        if (displaysSub.DropDown is WinForms.ToolStripDropDownMenu dd)
        {
            dd.ShowImageMargin = false;
            dd.Renderer = new DarkMenuRenderer();
            dd.BackColor = System.Drawing.Color.FromArgb(18, 22, 30);
            dd.ForeColor = System.Drawing.Color.FromArgb(245, 247, 250);
        }
        menu.Items.Add(displaysSub);
        menu.Items.Add("Turn Off All Displays (Keep Awake)", null, (_, _) => _deskLuxVm?.TurnOffAllDisplaysKeepAwake());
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
            menu.Items.Add(
                _vm.CurrentDeskPresence.SleepMode ? "Exit Bedtime Sleep Mode" : "Bedtime Sleep Mode",
                null,
                (_, _) => { if (_vm != null) _ = _vm.ToggleDeskPresenceSleepModeAsync(); });
        }
        menu.Items.Add(_vm?.CurrentTelemetry.ScreenOn == true ? "Sleep / Lock Pixel" : "Wake Pixel", null, (_, _) => { if (_vm != null) _ = _vm.ToggleWakeSleepAsync(); });
        menu.Items.Add("Open Termux SSH", null, (_, _) => _vm?.OpenTermuxSsh());
        menu.Items.Add("Reconnect Wireless ADB", null, (_, _) => { if (_vm != null) _ = _vm.ReconnectAsync(); });
        menu.Items.Add("Check for Updates", null, (_, _) => { if (_vm != null) _ = _vm.CheckForUpdatesAsync(); });
        menu.Items.Add(new WinForms.ToolStripSeparator());
        menu.Items.Add("Quit Pixel & Displays", null, (_, _) => Shutdown(0));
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
        using var dlCoord = new DeskLuxCoordinator();
        using var dlVm = new DeskLuxViewModel(Dispatcher, dlCoord);
        using var vm = new PixelViewModel(Dispatcher, engine, dlVm);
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
        RenderWindowPng(win, Path.Combine(outDir, "win_ui_displays.png"));
        vm.ActiveTab = 2;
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
                version = "1.5.0",
                unified_desklux = true,
                elevated = IsElevated(),
                started_utc = DateTime.UtcNow.ToString("O"),
                nim_add_ok = _tray?.NimAddOk ?? false,
                hotkey_ctrl_alt_p = _tray?.FlyoutHotkeyRegistered ?? false,
                hotkey_ctrl_alt_d = _tray?.DisplaysHotkeyRegistered ?? false,
                hotkey_ctrl_alt_step = _tray?.StepHotkeysRegistered ?? false,
                hotkey_ctrl_alt_l = _tray?.MatchHotkeyRegistered ?? false,
                adb_path = _engine?.AdbExecutablePath,
                scrcpy_path = _engine?.ScrcpyExecutablePath,
                mcp_url = _agentServer != null ? $"http://127.0.0.1:{_agentServer.Port}/mcp" : "",
                desklux_mcp_url = _deskLuxAgentServer != null ? $"http://127.0.0.1:{_deskLuxAgentServer.Port}/mcp" : "",
                desklux_mcp_running = _deskLuxAgentServer?.IsRunning ?? false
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
        try { SystemEvents.DisplaySettingsChanged -= OnDisplaySettingsChanged; } catch { }
        try { _displayChangeDebounce?.Stop(); } catch { }
        ClosePatchWindowsOnly();
        foreach (var reg in _ipcRegs) { try { reg.Unregister(null); } catch { } }
        foreach (var ev in _ipcEvents) { try { ev.Dispose(); } catch { } }
        _ipcRegs.Clear();
        _ipcEvents.Clear();
        try { _deskLuxAgentServer?.Dispose(); } catch { }
        try { _agentServer?.Dispose(); } catch { }
        try { _ipc?.Dispose(); } catch { }
        try { _tray?.Dispose(); } catch { }
        try { _vm?.Dispose(); } catch { }
        try { _deskLuxVm?.Dispose(); } catch { }
        try { _deskLuxCoord?.Dispose(); } catch { }
        try { _engine?.Dispose(); } catch { }
        try { _singleInstanceMutex?.ReleaseMutex(); _singleInstanceMutex?.Dispose(); } catch { }
        base.OnExit(e);
    }
}
