using System.Collections.ObjectModel;
using System.ComponentModel;
using System.Runtime.CompilerServices;
using System.Windows;
using System.Windows.Media;
using System.Windows.Threading;
using PixelWin.Models;
using PixelWin.Services;
using MediaBrush = System.Windows.Media.Brush;
using MediaColor = System.Windows.Media.Color;

namespace PixelWin.ViewModels;

public sealed class PixelViewModel : INotifyPropertyChanged, IDisposable
{
    // Exact 1:1 shared color tokens with macOS Pixel.app (PixelTheme)
    private static readonly SolidColorBrush TextPrimaryBrush = CreateFrozenBrush(245, 247, 250);
    private static readonly SolidColorBrush TextSecondaryBrush = CreateFrozenBrush(166, 176, 190);
    private static readonly SolidColorBrush CyanBrush = CreateFrozenBrush(100, 210, 255);          // #64D2FF
    private static readonly SolidColorBrush CyanSoftBrush = CreateFrozenBrush(45, 100, 210, 255);
    private static readonly SolidColorBrush GreenBrush = CreateFrozenBrush(48, 209, 88);           // #30D158
    private static readonly SolidColorBrush GreenSoftBrush = CreateFrozenBrush(45, 48, 209, 88);
    private static readonly SolidColorBrush AmberBrush = CreateFrozenBrush(255, 159, 10);          // #FF9F0A
    private static readonly SolidColorBrush AmberSoftBrush = CreateFrozenBrush(46, 255, 159, 10);
    private static readonly SolidColorBrush PillBgBrush = CreateFrozenBrush(18, 255, 255, 255);     // #12FFFFFF
    private static readonly SolidColorBrush MutedDotBrush = CreateFrozenBrush(102, 166, 176, 190);

    private readonly Dispatcher _dispatcher;
    private readonly PixelEngine _engine;
    private readonly DeskLuxViewModel? _deskLux;
    private readonly DispatcherTimer _refreshTimer;
    private readonly DispatcherTimer _dockWatchTimer;
    private readonly SemaphoreSlim _refreshGate = new(1, 1);
    private DateTime _lastAutoDockHealUtc = DateTime.MinValue;

    private PixelTelemetry _telemetry = new();
    private DeskPresenceSnapshot _deskPresence = new();
    private BeamPixelAudioState _beamAudio = new();
    private MirrorMode? _activeMirrorMode;
    private int _activeTab;
    private string _busyMessage = "";
    private string _bannerText = "";
    private bool _startAtLogin;
    private bool _autoUpdateEnabled;
    private bool _isPopoverVisible;
    private bool _disposed;

    public event PropertyChangedEventHandler? PropertyChanged;
    public event Action? TrayNeedsUpdate;
    public event Action? QuitRequested;

    public PixelEngine Engine => _engine;
    public DeskLuxViewModel? DeskLux => _deskLux;
    public ObservableCollection<PixelNotificationItem> Notifications { get; } = new();

    public PixelViewModel(Dispatcher dispatcher, PixelEngine engine, DeskLuxViewModel? deskLux = null)
    {
        _dispatcher = dispatcher;
        _engine = engine;
        _deskLux = deskLux;
        if (_deskLux != null)
        {
            _deskLux.PropertyChanged += (_, args) =>
            {
                if (args.PropertyName == nameof(DeskLuxViewModel.StatusMessage))
                    _dispatcher.BeginInvoke(() => OnPropertyChanged(nameof(FooterLeftText)));
                else if (args.PropertyName == nameof(DeskLuxViewModel.TargetNits))
                    _dispatcher.BeginInvoke(() => TrayNeedsUpdate?.Invoke());
            };
        }
        _startAtLogin = _engine.GetStartAtLogin();
        _autoUpdateEnabled = _engine.GetAutoUpdateEnabled();

        _engine.MirrorStateChanged += mode => _dispatcher.BeginInvoke(() =>
        {
            _activeMirrorMode = mode;
            RaiseMirrorProps();
            TrayNeedsUpdate?.Invoke();
        });
        _engine.BeamAudioStateChanged += st => _dispatcher.BeginInvoke(() => ApplyBeamAudio(st, notifyTray: true));
        _engine.BannerMessage += msg => _dispatcher.BeginInvoke(() => BannerText = msg);

        _refreshTimer = new DispatcherTimer(DispatcherPriority.Background, _dispatcher)
        {
            Interval = TimeSpan.FromSeconds(5)
        };
        _refreshTimer.Tick += (_, _) => _ = RefreshAsync(allowDiscovery: false);

        _dockWatchTimer = new DispatcherTimer(DispatcherPriority.Background, _dispatcher)
        {
            Interval = TimeSpan.FromSeconds(15)
        };
        _dockWatchTimer.Tick += (_, _) => CheckDockedOfflineHeal();
        _dockWatchTimer.Start();
    }

    private void CheckDockedOfflineHeal()
    {
        if (_disposed || _isPopoverVisible || _telemetry.Connected) return;
        if ((DateTime.UtcNow - _lastAutoDockHealUtc).TotalSeconds < 45.0) return;
        _ = Task.Run(async () =>
        {
            var desk = _engine.ProbeDeskPresence();
            if (!desk.PixelSeen || !desk.PixelDocked) return;
            _lastAutoDockHealUtc = DateTime.UtcNow;
            await RefreshAsync(allowDiscovery: true);
        });
    }

    public int ActiveTab
    {
        get => _activeTab;
        set
        {
            if (_activeTab == value) return;
            _activeTab = value;
            OnPropertyChanged();
            OnPropertyChanged(nameof(FooterLeftText));
            if (value == 1 && _deskLux != null)
                _ = _deskLux.RefreshAsync(showStatus: false);
        }
    }

    public bool IsConnected => _telemetry.Connected;
    public bool IsMirroring => _activeMirrorMode.HasValue;
    public bool BeamAudioStreaming => _beamAudio.Streaming;
    public bool BeamAudioConnecting => _beamAudio.Connecting;
    public string BeamAudioRoute => _beamAudio.Route;
    public MirrorMode? ActiveMirrorMode => _activeMirrorMode;
    public PixelTelemetry CurrentTelemetry => _telemetry;
    public DeskPresenceSnapshot CurrentDeskPresence => _deskPresence;

    public bool IsMirrorScreenOff => _activeMirrorMode == MirrorMode.ScreenOff;
    public bool IsMirrorScreenOn => _activeMirrorMode == MirrorMode.ScreenOn;
    public bool IsMirrorFlex => _activeMirrorMode == MirrorMode.FlexDisplay;
    public bool IsMirrorWebcam => _activeMirrorMode == MirrorMode.Webcam;

    public string MirrorScreenOffLabel => IsMirrorScreenOff ? "Stop Mirror" : "Mirror (Screen Off)";
    public string MirrorScreenOnLabel => IsMirrorScreenOn ? "Stop" : "Screen On";
    public string MirrorFlexLabel => IsMirrorFlex ? "Stop Flex" : "Flex Display";
    public string MirrorWebcamLabel => IsMirrorWebcam ? "Stop Cam" : "1080p60 Cam";

    public string MirrorScreenOffIcon => IsMirrorScreenOff ? "stop.fill" : "iphone.gen3.slash";
    public string MirrorScreenOnIcon => IsMirrorScreenOn ? "stop.fill" : "iphone.gen3";
    public string MirrorFlexIcon => IsMirrorFlex ? "stop.fill" : "macwindow.on.rectangle";
    public string MirrorWebcamIcon => IsMirrorWebcam ? "stop.fill" : "camera.fill";

    public string TransportBadge => _telemetry.TransportLabel.ToUpperInvariant();

    // 1:1 status color & header icon priority with macOS Pixel.app
    public MediaBrush StatusAccentBrush => IsMirroring ? CyanBrush : ((BeamAudioStreaming || IsConnected) ? GreenBrush : AmberBrush);
    public MediaBrush StatusSoftBrush => IsMirroring ? CyanSoftBrush : ((BeamAudioStreaming || IsConnected) ? GreenSoftBrush : AmberSoftBrush);
    public string HeaderIconName =>
        IsMirroring ? "iphone.gen3.radiowaves.left.and.right" :
        BeamAudioStreaming ? "hifispeaker.fill" :
        IsConnected ? "iphone.gen3" :
        "iphone.gen3.slash";

    public MediaBrush WarpDotBrush => _telemetry.WarpPeerRunning ? GreenBrush : MutedDotBrush;

    public string HeaderStatusLine
    {
        get
        {
            if (!_telemetry.Connected)
                return "Click Reconnect to scan USB, LAN & Tailscale";
            string bat = _telemetry.BatteryLevel >= 0 ? $"{_telemetry.BatteryLevel}%" : "--";
            string chg = string.IsNullOrEmpty(_telemetry.ChargingLabel) ? "" : $" ⚡{_telemetry.ChargingLabel}";
            string tmp = _telemetry.TempC > 0 ? $" · {_telemetry.TempC:F1}°C" : "";
            string scr = _telemetry.ScreenOn ? " · Awake" : " · Sleep";
            string lck = _telemetry.Locked ? " · Locked" : " · Unlocked";
            return $"{bat}{chg}{tmp}{scr}{lck}";
        }
    }

    public string SelectedCodec
    {
        get => _engine.Prefs.VideoCodec;
        set
        {
            string norm = value.ToLowerInvariant();
            if (norm is not ("av1" or "h265" or "h264")) return;
            if (_engine.Prefs.VideoCodec == norm) return;
            _engine.Prefs.VideoCodec = norm;
            _engine.SavePrefs();
            OnPropertyChanged();
            BannerText = $"Mirror codec set to {norm.ToUpperInvariant()} (D3D11/NVDEC)";
        }
    }

    public bool MirrorIncludesAudio
    {
        get => _engine.Prefs.MirrorIncludesAudio;
        set
        {
            if (_engine.Prefs.MirrorIncludesAudio == value) return;
            _engine.Prefs.MirrorIncludesAudio = value;
            _engine.SavePrefs();
            OnPropertyChanged();
        }
    }

    public bool CanToggleMirrorAudio => !BeamAudioStreaming;

    public string MirrorHelperText => BeamAudioStreaming
        ? "Audio routed via Beam native mixer (mirror audio auto-muted)."
        : "Tip: Press Alt+O / Alt+Shift+O in mirror window to toggle Pixel OLED live.";

    public MediaBrush MirrorHelperBrush => BeamAudioStreaming ? GreenBrush : TextSecondaryBrush;

    // BeamWin Pixel Audio controls
    public string BeamAudioButtonLabel =>
        BeamAudioStreaming ? "Stop Beam Audio" :
        BeamAudioConnecting ? "Connecting Beam…" :
        "Stream → Beam";

    public string BeamAudioButtonIcon => BeamAudioStreaming ? "speaker.slash.fill" : "hifispeaker.fill";
    public MediaBrush BeamAudioButtonBg => BeamAudioStreaming ? AmberSoftBrush : GreenSoftBrush;
    public MediaBrush BeamAudioButtonFg => BeamAudioStreaming ? AmberBrush : GreenBrush;

    public string BeamAudioCaption => BeamAudioStreaming
        ? $"Active in Beam ({(string.IsNullOrWhiteSpace(BeamAudioRoute) ? "48kHz PCM" : BeamAudioRoute)}) · Mix/mute/dup in Beam → Link"
        : "Pixel audio mix, mute, buffer & speaker-dup live in Beam → Link.";

    // DeskPresence BLE Proximity & Bedtime Sleep Mode
    public MediaBrush DeskPresenceDotBrush =>
        _deskPresence.SleepMode ? AmberBrush :
        (_deskPresence.Running && _deskPresence.Enabled
            ? (_deskPresence.PixelSeen ? GreenBrush : AmberBrush)
            : MutedDotBrush);

    public string DeskPresenceText
    {
        get
        {
            if (_deskPresence.SleepMode) return "Sleep Mode ON · Displays dark & muted";
            if (!_deskPresence.Running) return "DeskPresence daemon offline";
            if (!_deskPresence.Enabled) return "Paused (auto-lock & wake suspended)";
            if (_deskPresence.PixelSeen)
            {
                string dock = _deskPresence.PixelDocked ? "Wireless Dock" : "Off Dock";
                return $"Pixel {_deskPresence.PixelRssi:F0} dBm · {dock}";
            }
            return "Scanning for signed Pixel BLE beacon…";
        }
    }

    public MediaBrush DeskPresenceTextBrush =>
        _deskPresence.SleepMode ? AmberBrush :
        !_deskPresence.Running ? TextSecondaryBrush :
        !_deskPresence.Enabled ? AmberBrush :
        _deskPresence.PixelSeen ? TextPrimaryBrush :
        TextSecondaryBrush;

    public string DeskPresenceToggleLabel => _deskPresence.Enabled ? "Pause" : "Resume";
    public string DeskPresenceSleepLabel => _deskPresence.SleepMode ? "Wake Desk (Exit Sleep Mode)" : "Bedtime Sleep Mode";
    public string DeskPresenceSleepIcon => _deskPresence.SleepMode ? "sun.max.fill" : "moon.fill";
    public MediaBrush DeskPresenceSleepBg => _deskPresence.SleepMode ? AmberSoftBrush : PillBgBrush;
    public MediaBrush DeskPresenceSleepFg => _deskPresence.SleepMode ? AmberBrush : TextPrimaryBrush;

    // WarpKM
    public bool WarpPeerRunning => _telemetry.WarpPeerRunning;

    public string WarpPeerStatusText => _telemetry.WarpPeerRunning
        ? "UHID Mouse & Keyboard active on Pixel (UDP :48890)"
        : "Pixel UHID peer not running";

    // Quick Actions
    public string WakeSleepLabel => _telemetry.ScreenOn ? "Sleep" : "Wake";
    public string WakeSleepIcon => _telemetry.ScreenOn ? "moon.fill" : "sun.max.fill";

    public bool StartAtLogin
    {
        get => _startAtLogin;
        set
        {
            if (_startAtLogin == value) return;
            _startAtLogin = value;
            OnPropertyChanged();
            _ = Task.Run(() =>
            {
                bool ok = _engine.SetStartAtLogin(value);
                if (!ok)
                {
                    bool actual = _engine.GetStartAtLogin();
                    _dispatcher.BeginInvoke(() =>
                    {
                        _startAtLogin = actual;
                        OnPropertyChanged(nameof(StartAtLogin));
                        if (!value && actual)
                            BannerText = "Run elevated to disable \\PixelWin-Tray scheduled task.";
                    });
                }
            });
        }
    }

    public bool AutoUpdateEnabled
    {
        get => _autoUpdateEnabled;
        set
        {
            if (_autoUpdateEnabled == value) return;
            _autoUpdateEnabled = value;
            OnPropertyChanged();
            _ = Task.Run(() =>
            {
                bool ok = _engine.SetAutoUpdateEnabled(value);
                if (!ok)
                {
                    bool actual = _engine.GetAutoUpdateEnabled();
                    _dispatcher.BeginInvoke(() =>
                    {
                        _autoUpdateEnabled = actual;
                        OnPropertyChanged(nameof(AutoUpdateEnabled));
                        if (value && !actual)
                            BannerText = "Updater script not found (run windows\\install-autoupdate.ps1).";
                        else if (!value && actual)
                            BannerText = "Run elevated to disable \\PixelWin-Updater scheduled task.";
                    });
                }
            });
        }
    }

    // Notifications
    public string NotificationsCardTitle => _engine.Config.UnredactedNotifications
        ? "Live Pixel Notifications (Unredacted)"
        : "Live Pixel Notifications";

    public string NotificationsTabLabel => Notifications.Count > 0
        ? $"Alerts ({Notifications.Count})"
        : "Alerts";

    public bool HasNotifications => Notifications.Count > 0;

    public string EmptyNotificationsText => _telemetry.Connected
        ? "No active notifications."
        : (_engine.Config.UnredactedNotifications
            ? "Connect Pixel to view unredacted notifications."
            : "Connect Pixel to view notifications.");

    public bool IsBusy => !string.IsNullOrWhiteSpace(_busyMessage);
    public bool CanReconnect => !IsBusy;

    public string BusyMessage
    {
        get => _busyMessage;
        set
        {
            if (_busyMessage == value) return;
            _busyMessage = value;
            OnPropertyChanged();
            OnPropertyChanged(nameof(IsBusy));
            OnPropertyChanged(nameof(CanReconnect));
            OnPropertyChanged(nameof(FooterLeftText));
            OnPropertyChanged(nameof(FooterLeftBrush));
        }
    }

    public string BannerText
    {
        get => _bannerText;
        set
        {
            if (_bannerText == value) return;
            _bannerText = value;
            OnPropertyChanged();
        }
    }

    public string FooterLeftText
    {
        get
        {
            if (IsBusy) return _busyMessage;
            if (_activeTab == 1 && _deskLux != null && !string.IsNullOrWhiteSpace(_deskLux.StatusMessage))
                return _deskLux.StatusMessage;
            if (_telemetry.Connected && !string.IsNullOrEmpty(_telemetry.Serial))
                return $"{_telemetry.Serial} · Ctrl+Alt+P / D";
            return "Pixel + DeskLux · Ctrl+Alt+P / D";
        }
    }

    public MediaBrush FooterLeftBrush => IsBusy ? CyanBrush : TextSecondaryBrush;

    public string TrayTooltip
    {
        get
        {
            string luxPart = _deskLux != null ? $" · {Math.Round(_deskLux.TargetNits):F0}n" : "";
            if (!_telemetry.Connected)
                return $"Pixel + Displays{luxPart} · Pixel Offline (Ctrl+Alt+P / D)";
            string bat = _telemetry.BatteryLevel >= 0 ? $" · {_telemetry.BatteryLevel}%" : "";
            string mir = _activeMirrorMode.HasValue ? $" · {_activeMirrorMode.Value.ShortLabel()}" : "";
            string aud = BeamAudioStreaming ? " · Beam Audio" : "";
            return $"Pixel ({_telemetry.TransportLabel}){bat}{mir}{aud}{luxPart}";
        }
    }

    public void SetPopoverVisible(bool visible)
    {
        _isPopoverVisible = visible;
        if (visible)
        {
            _engine.LoadConfig();
            OnPropertyChanged(nameof(NotificationsCardTitle));
            OnPropertyChanged(nameof(EmptyNotificationsText));
            _ = Task.Run(() =>
            {
                bool actualLogin = _engine.GetStartAtLogin();
                bool actualAutoUpd = _engine.GetAutoUpdateEnabled();
                var updSnap = _engine.ProbeUpdaterState();
                _dispatcher.BeginInvoke(() =>
                {
                    if (_startAtLogin != actualLogin)
                    {
                        _startAtLogin = actualLogin;
                        OnPropertyChanged(nameof(StartAtLogin));
                    }
                    if (_autoUpdateEnabled != actualAutoUpd)
                    {
                        _autoUpdateEnabled = actualAutoUpd;
                        OnPropertyChanged(nameof(AutoUpdateEnabled));
                    }
                    if (string.IsNullOrWhiteSpace(BannerText))
                    {
                        if (updSnap.PendingRestart)
                            BannerText = "Update staged — will apply automatically once mirror closes.";
                        else if (updSnap.Status is "failed" or "dirty_skipped" && !string.IsNullOrWhiteSpace(updSnap.LastError))
                            BannerText = $"Auto-update ({updSnap.Status}): {updSnap.LastError}";
                    }
                });
            });
            _ = RefreshAsync(allowDiscovery: true);
            if (!_refreshTimer.IsEnabled)
                _refreshTimer.Start();
        }
        else
        {
            if (_refreshTimer.IsEnabled)
                _refreshTimer.Stop();
        }
    }

    public async Task RefreshAsync(bool allowDiscovery = true)
    {
        if (_disposed) return;
        if (!await _refreshGate.WaitAsync(0)) return;
        try
        {
            var telemetryTask = _engine.ProbeTelemetryAsync(allowDiscovery);
            var beamTask = _engine.ProbeBeamAudioAsync();
            var deskTask = Task.Run(() => _engine.ProbeDeskPresence());
            await Task.WhenAll(telemetryTask, beamTask, deskTask);

            var telemetry = telemetryTask.Result;
            var beam = beamTask.Result;
            var desk = deskTask.Result;
            await _dispatcher.InvokeAsync(() =>
            {
                ApplyBeamAudio(beam, notifyTray: false);
                ApplyDeskPresence(desk);
                ApplyTelemetry(telemetry);
            });
        }
        catch (Exception ex)
        {
            PixelEngine.Log($"[refresh] error: {ex.Message}");
        }
        finally
        {
            _refreshGate.Release();
        }
    }

    public void ApplyPreviewSample(PixelTelemetry telemetry, DeskPresenceSnapshot desk, BeamPixelAudioState beam, string banner = "")
    {
        _bannerText = banner;
        OnPropertyChanged(nameof(BannerText));
        ApplyBeamAudio(beam, notifyTray: false);
        ApplyDeskPresence(desk);
        ApplyTelemetry(telemetry);
    }

    private void ApplyTelemetry(PixelTelemetry t)
    {
        _telemetry = t;
        if (!NotificationsEqual(Notifications, t.Notifications))
        {
            Notifications.Clear();
            foreach (var item in t.Notifications)
                Notifications.Add(item);
        }

        OnPropertyChanged(nameof(IsConnected));
        OnPropertyChanged(nameof(TransportBadge));
        OnPropertyChanged(nameof(StatusAccentBrush));
        OnPropertyChanged(nameof(StatusSoftBrush));
        OnPropertyChanged(nameof(HeaderIconName));
        OnPropertyChanged(nameof(HeaderStatusLine));
        OnPropertyChanged(nameof(WarpPeerRunning));
        OnPropertyChanged(nameof(WarpDotBrush));
        OnPropertyChanged(nameof(WarpPeerStatusText));
        OnPropertyChanged(nameof(WakeSleepLabel));
        OnPropertyChanged(nameof(WakeSleepIcon));
        OnPropertyChanged(nameof(NotificationsTabLabel));
        OnPropertyChanged(nameof(HasNotifications));
        OnPropertyChanged(nameof(EmptyNotificationsText));
        OnPropertyChanged(nameof(FooterLeftText));
        TrayNeedsUpdate?.Invoke();
    }

    private static bool NotificationsEqual(IList<PixelNotificationItem> a, IList<PixelNotificationItem> b)
    {
        if (a.Count != b.Count) return false;
        for (int i = 0; i < a.Count; i++)
        {
            if (!string.Equals(a[i].Id, b[i].Id, StringComparison.Ordinal)
                || !string.Equals(a[i].Title, b[i].Title, StringComparison.Ordinal)
                || !string.Equals(a[i].Text, b[i].Text, StringComparison.Ordinal)
                || !string.Equals(a[i].App, b[i].App, StringComparison.Ordinal))
            {
                return false;
            }
        }
        return true;
    }

    private void ApplyBeamAudio(BeamPixelAudioState st, bool notifyTray = true)
    {
        _beamAudio = st;
        OnPropertyChanged(nameof(BeamAudioStreaming));
        OnPropertyChanged(nameof(BeamAudioConnecting));
        OnPropertyChanged(nameof(BeamAudioRoute));
        OnPropertyChanged(nameof(CanToggleMirrorAudio));
        OnPropertyChanged(nameof(MirrorHelperText));
        OnPropertyChanged(nameof(MirrorHelperBrush));
        OnPropertyChanged(nameof(BeamAudioButtonLabel));
        OnPropertyChanged(nameof(BeamAudioButtonIcon));
        OnPropertyChanged(nameof(BeamAudioButtonBg));
        OnPropertyChanged(nameof(BeamAudioButtonFg));
        OnPropertyChanged(nameof(BeamAudioCaption));
        OnPropertyChanged(nameof(StatusAccentBrush));
        OnPropertyChanged(nameof(StatusSoftBrush));
        OnPropertyChanged(nameof(HeaderIconName));
        if (notifyTray) TrayNeedsUpdate?.Invoke();
    }

    private void ApplyDeskPresence(DeskPresenceSnapshot snap)
    {
        _deskPresence = snap;
        OnPropertyChanged(nameof(DeskPresenceDotBrush));
        OnPropertyChanged(nameof(DeskPresenceText));
        OnPropertyChanged(nameof(DeskPresenceTextBrush));
        OnPropertyChanged(nameof(DeskPresenceToggleLabel));
        OnPropertyChanged(nameof(DeskPresenceSleepLabel));
        OnPropertyChanged(nameof(DeskPresenceSleepIcon));
        OnPropertyChanged(nameof(DeskPresenceSleepBg));
        OnPropertyChanged(nameof(DeskPresenceSleepFg));
    }

    private void RaiseMirrorProps()
    {
        OnPropertyChanged(nameof(IsMirroring));
        OnPropertyChanged(nameof(IsMirrorScreenOff));
        OnPropertyChanged(nameof(IsMirrorScreenOn));
        OnPropertyChanged(nameof(IsMirrorFlex));
        OnPropertyChanged(nameof(IsMirrorWebcam));
        OnPropertyChanged(nameof(MirrorScreenOffLabel));
        OnPropertyChanged(nameof(MirrorScreenOnLabel));
        OnPropertyChanged(nameof(MirrorFlexLabel));
        OnPropertyChanged(nameof(MirrorWebcamLabel));
        OnPropertyChanged(nameof(MirrorScreenOffIcon));
        OnPropertyChanged(nameof(MirrorScreenOnIcon));
        OnPropertyChanged(nameof(MirrorFlexIcon));
        OnPropertyChanged(nameof(MirrorWebcamIcon));
        OnPropertyChanged(nameof(StatusAccentBrush));
        OnPropertyChanged(nameof(StatusSoftBrush));
        OnPropertyChanged(nameof(HeaderIconName));
    }

    public async Task ReconnectAsync()
    {
        BusyMessage = "Scanning USB, LAN mDNS & Tailscale…";
        try
        {
            string? serial = await _engine.ResolveOrReconnectAdbAsync(allowDiscovery: true);
            BannerText = serial != null
                ? $"Connected: {serial} ({_engine.ClassifyTransport(serial)})"
                : "Pixel not found on USB, LAN mDNS, or Tailscale.";
        }
        finally
        {
            BusyMessage = "";
        }
        await RefreshAsync(allowDiscovery: false);
    }

    public async Task ToggleOrStartMirrorAsync(MirrorMode mode)
    {
        if (_activeMirrorMode == mode)
        {
            StopMirror();
            return;
        }
        BusyMessage = $"Starting {mode.DisplayLabel()}…";
        try
        {
            await _engine.StartMirrorAsync(mode);
        }
        finally
        {
            BusyMessage = "";
        }
    }

    public void StopMirror(bool killExternal = true)
    {
        var (_, msg) = _engine.StopMirror(killExternal);
        BannerText = msg;
    }

    public async Task ToggleBeamAudioAsync()
    {
        BusyMessage = BeamAudioStreaming ? "Stopping Beam audio…" : "Connecting Beam audio…";
        try
        {
            var (st, msg) = await _engine.ToggleBeamAudioAsync();
            await _dispatcher.InvokeAsync(() =>
            {
                ApplyBeamAudio(st, notifyTray: true);
                BannerText = msg;
            });
        }
        finally
        {
            BusyMessage = "";
        }
    }

    public async Task ToggleDeskPresencePauseAsync()
    {
        bool curEnabled = _deskPresence.Enabled;
        var (snap, msg) = await _engine.ToggleDeskPresencePauseAsync(curEnabled);
        await _dispatcher.InvokeAsync(() =>
        {
            ApplyDeskPresence(snap);
            BannerText = msg;
        });
    }

    public async Task ToggleDeskPresenceSleepModeAsync()
    {
        bool curSleeping = _deskPresence.SleepMode;
        var (snap, msg) = await _engine.ToggleDeskPresenceSleepModeAsync(curSleeping);
        await _dispatcher.InvokeAsync(() =>
        {
            ApplyDeskPresence(snap);
            BannerText = msg;
        });
    }

    public async Task WarpCursorToPixelAsync()
    {
        BusyMessage = "Warping cursor to Pixel…";
        try
        {
            BannerText = await _engine.JumpCursorToPixelAsync();
        }
        finally
        {
            BusyMessage = "";
        }
    }

    public async Task RestartWarpPeerAsync()
    {
        BusyMessage = "Restarting WarpKM UHID peer…";
        try
        {
            BannerText = await _engine.RestartWarpPeerAsync();
            await Task.Delay(1200);
        }
        finally
        {
            BusyMessage = "";
        }
        await RefreshAsync(allowDiscovery: false);
    }

    public async Task ToggleWakeSleepAsync()
    {
        bool wasOn = _telemetry.ScreenOn;
        int kc = wasOn ? 223 : 224;
        BannerText = await _engine.SendKeyEventAsync(kc, wasOn ? "Pixel put to sleep" : "Pixel woken up");
        await Task.Delay(250);
        await RefreshAsync(allowDiscovery: false);
    }

    public async Task LockPixelAsync()
    {
        BannerText = await _engine.SendKeyEventAsync(223, "Pixel locked & screen off");
        await Task.Delay(250);
        await RefreshAsync(allowDiscovery: false);
    }

    public async Task VolumeUpAsync() => BannerText = await _engine.SendKeyEventAsync(24, "Pixel Volume +");
    public async Task VolumeDownAsync() => BannerText = await _engine.SendKeyEventAsync(25, "Pixel Volume −");
    public async Task MediaPlayPauseAsync() => BannerText = await _engine.MediaPlayPauseAsync();

    public async Task PushClipboardAsync()
    {
        string text = "";
        try
        {
            if (System.Windows.Clipboard.ContainsText())
                text = System.Windows.Clipboard.GetText();
        }
        catch { }

        if (string.IsNullOrEmpty(text))
        {
            BannerText = "Windows clipboard is empty.";
            return;
        }

        BusyMessage = "Sending clipboard to Pixel…";
        try
        {
            BannerText = await _engine.PushClipboardToPixelAsync(text);
        }
        finally
        {
            BusyMessage = "";
        }
    }

    public async Task PullClipboardAsync()
    {
        BusyMessage = "Reading Pixel clipboard…";
        try
        {
            var (ok, text, status) = await _engine.PullClipboardFromPixelAsync();
            if (ok && !string.IsNullOrEmpty(text))
            {
                try { System.Windows.Clipboard.SetText(text); } catch { }
            }
            BannerText = status;
        }
        finally
        {
            BusyMessage = "";
        }
    }

    public void OpenTermuxSsh() => BannerText = _engine.OpenTermuxSshWindow();

    public void CopyNotification(PixelNotificationItem item)
    {
        string payload = string.IsNullOrWhiteSpace(item.Text) ? item.Title : $"{item.Title}\n{item.Text}";
        try
        {
            System.Windows.Clipboard.SetText(payload);
            BannerText = $"Copied notification from {item.App} to clipboard";
        }
        catch (Exception ex)
        {
            BannerText = $"Clipboard copy failed: {ex.Message}";
        }
    }

    public async Task OpenNotificationAppAsync(PixelNotificationItem item) =>
        BannerText = await _engine.LaunchPackageOnPixelAsync(item.Package, item.App);

    public async Task DismissNotificationAsync(PixelNotificationItem item)
    {
        BusyMessage = $"Dismissing {item.App}…";
        try
        {
            BannerText = await _engine.DismissNotificationAsync(item);
        }
        finally
        {
            BusyMessage = "";
        }
        await RefreshAsync(allowDiscovery: false);
    }

    public async Task CheckForUpdatesAsync()
    {
        BusyMessage = "Checking for updates…";
        try
        {
            var (_, msg) = await _engine.CheckAndTriggerUpdateAsync(checkOnly: false, runInline: false);
            BannerText = msg;
        }
        finally
        {
            BusyMessage = "";
        }
    }

    public void RequestQuit() => QuitRequested?.Invoke();

    public async Task<string> HandleIpcCommandAsync(string rawCommand, Action toggleFlyoutAction)
    {
        string[] parts = rawCommand.Split(' ', StringSplitOptions.RemoveEmptyEntries);
        if (parts.Length == 0) return "ok";
        bool json = parts.Any(p => p.Equals("--json", StringComparison.OrdinalIgnoreCase));
        string? codecOverride = PixelIpcServer.ExtractCodecArg(parts);
        string cmd = parts[0].TrimStart('-').ToLowerInvariant();

        switch (cmd)
        {
            case "toggle":
                await _dispatcher.InvokeAsync(toggleFlyoutAction);
                return "OK: PixelWin flyout toggled";

            case "status":
            {
                var tTask = _engine.ProbeTelemetryAsync(allowDiscovery: true);
                var bTask = _engine.ProbeBeamAudioAsync();
                var d = _engine.ProbeDeskPresence();
                var updTask = Task.Run(() => (_engine.GetAutoUpdateEnabled(), _engine.ProbeUpdaterState()));
                await Task.WhenAll(tTask, bTask, updTask);
                var t = tTask.Result;
                var b = bTask.Result;
                var (autoUpd, upd) = updTask.Result;
                await _dispatcher.InvokeAsync(() =>
                {
                    ApplyBeamAudio(b, notifyTray: false);
                    ApplyDeskPresence(d);
                    ApplyTelemetry(t);
                });
                return PixelIpcServer.FormatStatus(t, _activeMirrorMode, trayRunning: true, json: json,
                    beam: b, desk: d, prefs: _engine.Prefs, autoUpdateEnabled: autoUpd, updater: upd);
            }

            case "notifications":
            {
                var t = await _engine.ProbeTelemetryAsync(allowDiscovery: true);
                await _dispatcher.InvokeAsync(() => ApplyTelemetry(t));
                return PixelIpcServer.FormatNotifications(t, json: json, unredacted: _engine.Config.UnredactedNotifications);
            }

            case "reconnect":
            {
                string? serial = await _engine.ResolveOrReconnectAdbAsync(allowDiscovery: true);
                await RefreshAsync(allowDiscovery: false);
                return serial != null ? $"Connected: {serial} ({_engine.ClassifyTransport(serial)})" : "ERROR: Pixel not found.";
            }

            case "beam-audio":
            {
                var (st, msg) = await _engine.ToggleBeamAudioAsync();
                await _dispatcher.InvokeAsync(() =>
                {
                    ApplyBeamAudio(st, notifyTray: true);
                    BannerText = msg;
                });
                return st.Reachable ? $"OK: {msg}" : $"ERROR: {msg}";
            }

            case "warp":
            {
                string msg = await _engine.JumpCursorToPixelAsync();
                await _dispatcher.InvokeAsync(() => BannerText = msg);
                return msg.Contains("live on Pixel", StringComparison.OrdinalIgnoreCase) ? $"OK: {msg}" : $"ERROR: {msg}";
            }

            case "wake":
            {
                string msg = await _engine.SendKeyEventAsync(224, "Pixel woken up");
                await _dispatcher.InvokeAsync(() => BannerText = msg);
                _ = RefreshAsync(allowDiscovery: false);
                return msg.StartsWith("Pixel woken", StringComparison.OrdinalIgnoreCase) ? $"OK: {msg}" : $"ERROR: {msg}";
            }

            case "sleep":
            {
                string msg = await _engine.SendKeyEventAsync(223, "Pixel put to sleep");
                await _dispatcher.InvokeAsync(() => BannerText = msg);
                _ = RefreshAsync(allowDiscovery: false);
                return msg.StartsWith("Pixel put", StringComparison.OrdinalIgnoreCase) ? $"OK: {msg}" : $"ERROR: {msg}";
            }

            case "lock":
            {
                string msg = await _engine.SendKeyEventAsync(223, "Pixel locked & screen off");
                await _dispatcher.InvokeAsync(() => BannerText = msg);
                _ = RefreshAsync(allowDiscovery: false);
                return msg.StartsWith("Pixel locked", StringComparison.OrdinalIgnoreCase) ? $"OK: {msg}" : $"ERROR: {msg}";
            }

            case "desk-presence":
            {
                string sub = parts.Length > 1 ? parts[1].ToLowerInvariant() : "toggle";
                if (sub is "sleep" or "sleep-toggle" or "sleep-on" or "sleep-off")
                {
                    bool targetSleep = sub switch
                    {
                        "sleep-on" => true,
                        "sleep-off" => false,
                        _ => !_deskPresence.SleepMode
                    };
                    var (sSnap, sMsg) = await _engine.SetDeskPresenceSleepModeAsync(targetSleep);
                    await _dispatcher.InvokeAsync(() =>
                    {
                        ApplyDeskPresence(sSnap);
                        BannerText = sMsg;
                    });
                    return $"OK: {sMsg}";
                }
                bool targetEnable = sub switch
                {
                    "pause" or "off" => false,
                    "resume" or "on" => true,
                    _ => !_deskPresence.Enabled
                };
                var (snap, msg) = await _engine.SetDeskPresenceEnabledAsync(targetEnable);
                await _dispatcher.InvokeAsync(() =>
                {
                    ApplyDeskPresence(snap);
                    BannerText = msg;
                });
                return $"OK: {msg}";
            }

            case "update":
            {
                bool checkOnly = parts.Any(p => p.Equals("--check", StringComparison.OrdinalIgnoreCase)
                                             || p.Equals("--check-only", StringComparison.OrdinalIgnoreCase));
                var (ok, msg) = await _engine.CheckAndTriggerUpdateAsync(checkOnly: checkOnly, runInline: false);
                await _dispatcher.InvokeAsync(() => BannerText = msg);
                return ok ? $"OK: {msg}" : $"ERROR: {msg}";
            }

            case "mirror":
            {
                string sub = parts.Length > 1 && !parts[1].StartsWith("--", StringComparison.Ordinal)
                    ? parts[1].ToLowerInvariant()
                    : "off";
                MirrorMode mode = sub switch
                {
                    "on" or "screenon" => MirrorMode.ScreenOn,
                    "flex" or "flexdisplay" => MirrorMode.FlexDisplay,
                    "cam" or "webcam" or "camera" => MirrorMode.Webcam,
                    _ => MirrorMode.ScreenOff
                };
                var (ok, msg) = await _engine.StartMirrorAsync(mode, codecOverride: codecOverride);
                return ok ? $"OK: {msg}" : $"ERROR: {msg}";
            }

            case "flex":
            {
                var (ok, msg) = await _engine.StartMirrorAsync(MirrorMode.FlexDisplay, codecOverride: codecOverride);
                return ok ? $"OK: {msg}" : $"ERROR: {msg}";
            }

            case "webcam":
            {
                var (ok, msg) = await _engine.StartMirrorAsync(MirrorMode.Webcam);
                return ok ? $"OK: {msg}" : $"ERROR: {msg}";
            }

            case "stop":
            {
                var (_, msg) = _engine.StopMirror(killExternal: true);
                await _dispatcher.InvokeAsync(() => BannerText = msg);
                return $"OK: {msg}";
            }

            default:
                return $"ERROR: Unknown command: {cmd}";
        }
    }

    private static SolidColorBrush CreateFrozenBrush(byte r, byte g, byte b)
        => CreateFrozenBrush(255, r, g, b);

    private static SolidColorBrush CreateFrozenBrush(byte a, byte r, byte g, byte b)
    {
        var br = new SolidColorBrush(MediaColor.FromArgb(a, r, g, b));
        br.Freeze();
        return br;
    }

    private void OnPropertyChanged([CallerMemberName] string? name = null)
        => PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        _refreshTimer.Stop();
        _dockWatchTimer.Stop();
        _refreshGate.Dispose();
    }
}
