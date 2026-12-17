using System.Globalization;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;
using PixelWin.Models;
using PixelWin.ViewModels;
using WinForms = System.Windows.Forms;

namespace PixelWin.UI;

public partial class PixelWindow : Window
{
    private readonly PixelViewModel _vm;
    private DateTime _lastHiddenAt = DateTime.MinValue;
    private DateTime _lastShownAt = DateTime.MinValue;
    private System.Drawing.Point? _lastAnchorPhysical;

    public PixelWindow(PixelViewModel vm)
    {
        InitializeComponent();
        _vm = vm;
        DataContext = _vm;

        SizeChanged += (_, _) => { if (IsVisible) PositionNearTray(_lastAnchorPhysical); };
        Deactivated += (_, _) =>
        {
            if (IsVisible && (DateTime.UtcNow - _lastShownAt).TotalMilliseconds > 450)
                HideFlyout();
        };
    }

    public bool WasJustHidden => (DateTime.UtcNow - _lastHiddenAt).TotalMilliseconds < 250;

    public void ToggleFlyout(System.Drawing.Point? anchorPhysical = null, int? targetTab = null)
    {
        if (IsVisible)
        {
            if (targetTab.HasValue && _vm.ActiveTab != targetTab.Value)
            {
                _vm.ActiveTab = targetTab.Value;
                ShowFlyout(anchorPhysical, targetTab);
                return;
            }
            HideFlyout();
        }
        else
        {
            ShowFlyout(anchorPhysical, targetTab);
        }
    }

    public void ShowFlyout(System.Drawing.Point? anchorPhysical = null, int? targetTab = null)
    {
        _lastAnchorPhysical = anchorPhysical;
        _lastShownAt = DateTime.UtcNow;
        if (targetTab.HasValue)
            _vm.ActiveTab = targetTab.Value;
        _vm.SetPopoverVisible(true);
        Show();
        UpdateLayout();
        PositionNearTray(anchorPhysical);
        var hwnd = new WindowInteropHelper(this).Handle;
        if (hwnd != IntPtr.Zero)
            SetForegroundWindow(hwnd);
        Activate();
        Focus();
    }

    public void HideFlyout()
    {
        _lastHiddenAt = DateTime.UtcNow;
        _vm.SetPopoverVisible(false);
        Hide();
    }

    public void PositionNearTray(System.Drawing.Point? anchorPhysical = null)
    {
        var screen = anchorPhysical.HasValue
            ? WinForms.Screen.FromPoint(anchorPhysical.Value)
            : (WinForms.Screen.PrimaryScreen ?? WinForms.Screen.FromPoint(WinForms.Cursor.Position));
        var pt = anchorPhysical ?? WinForms.Cursor.Position;

        (double sx, double sy) = ResolveMonitorDpiScale(pt);

        double waLeft = screen.WorkingArea.Left / sx;
        double waTop = screen.WorkingArea.Top / sy;
        double waRight = screen.WorkingArea.Right / sx;
        double waBottom = screen.WorkingArea.Bottom / sy;
        double scTop = screen.Bounds.Top / sy;
        double scBottom = screen.Bounds.Bottom / sy;

        double w = ActualWidth > 0 ? ActualWidth : Width;
        double h = ActualHeight > 0 ? ActualHeight : Height;

        bool hasTopBar = (waTop - scTop) > 10;
        bool hasBottomBar = (scBottom - waBottom) > 10;
        double cursorDipX = pt.X / sx;
        double cursorDipY = pt.Y / sy;

        bool anchorTop = anchorPhysical.HasValue
            ? (cursorDipY < (waTop + waBottom) / 2.0)
            : (hasTopBar || !hasBottomBar);

        double left = anchorPhysical.HasValue ? cursorDipX - (w / 2.0) : waRight - w - 4;
        double top = anchorTop ? waTop + 2 : waBottom - h - 2;

        Left = Math.Round(Math.Max(waLeft - 4, Math.Min(left, waRight - w + 4)));
        Top = Math.Round(Math.Max(waTop - 4, Math.Min(top, waBottom - h + 4)));
    }

    private (double ScaleX, double ScaleY) ResolveMonitorDpiScale(System.Drawing.Point physicalPt)
    {
        try
        {
            var mon = MonitorFromPoint(new POINT { X = physicalPt.X, Y = physicalPt.Y }, MONITOR_DEFAULTTONEAREST);
            if (mon != IntPtr.Zero && GetDpiForMonitor(mon, MDT_EFFECTIVE_DPI, out uint dpiX, out uint dpiY) == 0 && dpiX > 0 && dpiY > 0)
            {
                return (dpiX / 96.0, dpiY / 96.0);
            }
        }
        catch { }

        var dpi = VisualTreeHelper.GetDpi(this);
        return (dpi.DpiScaleX > 0 ? dpi.DpiScaleX : 1.0, dpi.DpiScaleY > 0 ? dpi.DpiScaleY : 1.0);
    }

    private void Window_PreviewKeyDown(object sender, System.Windows.Input.KeyEventArgs e)
    {
        if (e.Key == Key.Escape)
        {
            HideFlyout();
            e.Handled = true;
            return;
        }
        if (e.Key == Key.F5 || (e.Key == Key.R && Keyboard.Modifiers == ModifierKeys.Control))
        {
            if (_vm.CanReconnect)
                _ = _vm.ReconnectAsync();
            e.Handled = true;
            return;
        }
        if (Keyboard.Modifiers == ModifierKeys.Control)
        {
            if (e.Key == Key.D1) { _vm.ActiveTab = 0; e.Handled = true; }
            else if (e.Key == Key.D2) { _vm.ActiveTab = 1; e.Handled = true; }
        }
    }

    private const uint MONITOR_DEFAULTTONEAREST = 2;
    private const int MDT_EFFECTIVE_DPI = 0;

    [StructLayout(LayoutKind.Sequential)]
    private struct POINT { public int X, Y; }

    [DllImport("user32.dll")]
    private static extern IntPtr MonitorFromPoint(POINT pt, uint dwFlags);

    [DllImport("shcore.dll")]
    private static extern int GetDpiForMonitor(IntPtr hmonitor, int dpiType, out uint dpiX, out uint dpiY);

    [DllImport("user32.dll")]
    private static extern bool SetForegroundWindow(IntPtr hWnd);

    private void TabControl_Click(object sender, RoutedEventArgs e) => _vm.ActiveTab = 0;
    private void TabNotifications_Click(object sender, RoutedEventArgs e) => _vm.ActiveTab = 1;
    private void ClearBanner_Click(object sender, RoutedEventArgs e) => _vm.BannerText = "";
    private void Reconnect_Click(object sender, RoutedEventArgs e) => _ = _vm.ReconnectAsync();
    private void RefreshNotifications_Click(object sender, RoutedEventArgs e) => _ = _vm.RefreshAsync(allowDiscovery: true);

    private void Codec_Click(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button b && b.Tag is string codec)
            _vm.SelectedCodec = codec;
    }

    private void MirrorScreenOff_Click(object sender, RoutedEventArgs e) => _ = _vm.ToggleOrStartMirrorAsync(MirrorMode.ScreenOff);
    private void MirrorScreenOn_Click(object sender, RoutedEventArgs e) => _ = _vm.ToggleOrStartMirrorAsync(MirrorMode.ScreenOn);
    private void MirrorFlex_Click(object sender, RoutedEventArgs e) => _ = _vm.ToggleOrStartMirrorAsync(MirrorMode.FlexDisplay);
    private void MirrorWebcam_Click(object sender, RoutedEventArgs e) => _ = _vm.ToggleOrStartMirrorAsync(MirrorMode.Webcam);

    private void WarpCursor_Click(object sender, RoutedEventArgs e) => _ = _vm.WarpCursorToPixelAsync();
    private void RestartWarpPeer_Click(object sender, RoutedEventArgs e) => _ = _vm.RestartWarpPeerAsync();
    private void ToggleDeskPresence_Click(object sender, RoutedEventArgs e) => _ = _vm.ToggleDeskPresencePauseAsync();
    private void ToggleDeskSleepMode_Click(object sender, RoutedEventArgs e) => _ = _vm.ToggleDeskPresenceSleepModeAsync();
    private void ToggleBeamAudio_Click(object sender, RoutedEventArgs e) => _ = _vm.ToggleBeamAudioAsync();

    private void WakeSleep_Click(object sender, RoutedEventArgs e) => _ = _vm.ToggleWakeSleepAsync();
    private void Lock_Click(object sender, RoutedEventArgs e) => _ = _vm.LockPixelAsync();
    private void VolDown_Click(object sender, RoutedEventArgs e) => _ = _vm.VolumeDownAsync();
    private void VolUp_Click(object sender, RoutedEventArgs e) => _ = _vm.VolumeUpAsync();
    private void PushClip_Click(object sender, RoutedEventArgs e) => _ = _vm.PushClipboardAsync();
    private void PullClip_Click(object sender, RoutedEventArgs e) => _ = _vm.PullClipboardAsync();
    private void OpenTermuxSsh_Click(object sender, RoutedEventArgs e) => _vm.OpenTermuxSsh();
    private void MediaPlayPause_Click(object sender, RoutedEventArgs e) => _ = _vm.MediaPlayPauseAsync();

    private void CopyNotif_Click(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button b && b.Tag is PixelNotificationItem item)
            _vm.CopyNotification(item);
    }

    private void OpenNotifApp_Click(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button b && b.Tag is PixelNotificationItem item)
            _ = _vm.OpenNotificationAppAsync(item);
    }

    private void DismissNotif_Click(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button b && b.Tag is PixelNotificationItem item)
            _ = _vm.DismissNotificationAsync(item);
    }

    private void Quit_Click(object sender, RoutedEventArgs e) => _vm.RequestQuit();
}
