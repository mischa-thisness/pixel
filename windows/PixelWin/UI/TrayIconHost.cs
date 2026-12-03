using System.Drawing;
using System.Runtime.InteropServices;
using System.Windows.Interop;
using WinForms = System.Windows.Forms;

namespace PixelWin.UI;

/// <summary>
/// Direct Win32 Shell_NotifyIconW host on the WPF Dispatcher thread with TaskbarCreated recovery,
/// exact taskbar anchor via Shell_NotifyIconGetRect, and global hotkey Ctrl+Alt+P.
/// </summary>
public sealed class TrayIconHost : IDisposable
{
    private const uint WM_APP = 0x8000;
    private const uint WM_TRAYICON = WM_APP + 51;
    private const uint WM_SETTINGCHANGE = 0x001A;
    private const uint WM_HOTKEY = 0x0312;
    private const uint WM_LBUTTONUP = 0x0202;
    private const uint WM_RBUTTONUP = 0x0205;
    private const uint WM_CONTEXTMENU = 0x007B;
    private const uint WM_POWERBROADCAST = 0x0218;
    private const uint WM_DEVICECHANGE = 0x0219;
    private const int PBT_APMRESUMESUSPEND = 0x0007;
    private const int PBT_APMRESUMEAUTOMATIC = 0x0012;
    private const int DBT_DEVNODES_CHANGED = 0x0007;
    private const int DBT_DEVICEARRIVAL = 0x8000;
    private const int DBT_DEVICEREMOVECOMPLETE = 0x8004;

    private const uint NIM_ADD = 0x00000000;
    private const uint NIM_MODIFY = 0x00000001;
    private const uint NIM_DELETE = 0x00000002;
    private const uint NIF_MESSAGE = 0x00000001;
    private const uint NIF_ICON = 0x00000002;
    private const uint NIF_TIP = 0x00000004;

    private const uint ICON_UID = 1;
    private const int HOTKEY_FLYOUT = 0x9101;

    private const uint MOD_ALT = 0x0001;
    private const uint MOD_CONTROL = 0x0002;
    private const uint MOD_NOREPEAT = 0x4000;
    private const uint VK_P = 0x50;

    private readonly HwndSource _hwndSource;
    private readonly uint _taskbarCreatedMsg;
    private readonly Func<WinForms.ContextMenuStrip> _contextMenuFactory;
    private IntPtr _currentHicon;
    private string _tooltip;
    private bool _added;
    private bool _disposed;

    public bool FlyoutHotkeyRegistered { get; }
    public bool NimAddOk => _added;

    public event Action<Point>? LeftClicked;
    public event Action<Point?>? FlyoutHotkeyPressed;
    public event Action? ThemeChanged;
    /// <summary>Resume from sleep or a device was attached/removed (broadcast to this hidden top-level window).</summary>
    public event Action? DevicesMayHaveChanged;

    public TrayIconHost(IntPtr initialHicon, string tooltip, Func<WinForms.ContextMenuStrip> contextMenuFactory)
    {
        _currentHicon = initialHicon;
        _tooltip = TruncateTip(tooltip);
        _contextMenuFactory = contextMenuFactory;
        _taskbarCreatedMsg = RegisterWindowMessageW("TaskbarCreated");

        var parameters = new HwndSourceParameters("PixelWinTrayHost")
        {
            Width = 0,
            Height = 0,
            PositionX = 0,
            PositionY = 0,
            WindowStyle = unchecked((int)0x80000000)
        };
        _hwndSource = new HwndSource(parameters);
        _hwndSource.AddHook(WndProc);

        RegisterIcon();
        FlyoutHotkeyRegistered = RegisterHotKey(_hwndSource.Handle, HOTKEY_FLYOUT, MOD_CONTROL | MOD_ALT | MOD_NOREPEAT, VK_P);
    }

    public void UpdateIconAndTooltip(IntPtr newHicon, string tooltip)
    {
        if (_disposed)
        {
            if (newHicon != IntPtr.Zero) TrayIconRenderer.DestroyIcon(newHicon);
            return;
        }

        string safeTip = TruncateTip(tooltip);
        var oldHicon = _currentHicon;
        _currentHicon = newHicon;
        _tooltip = safeTip;

        if (!_added)
        {
            RegisterIcon();
        }
        else
        {
            var data = BuildData(NIF_ICON | NIF_TIP);
            if (!Shell_NotifyIconW(NIM_MODIFY, ref data))
                RegisterIcon();
        }

        if (oldHicon != IntPtr.Zero && oldHicon != _currentHicon)
            TrayIconRenderer.DestroyIcon(oldHicon);
    }

    public void UpdateTooltipOnly(string tooltip)
    {
        if (_disposed) return;
        _tooltip = TruncateTip(tooltip);
        if (!_added)
        {
            RegisterIcon();
            return;
        }
        var data = BuildData(NIF_TIP);
        if (!Shell_NotifyIconW(NIM_MODIFY, ref data))
            RegisterIcon();
    }

    public Point? TryGetAnchorPoint()
    {
        if (!_added || _disposed) return null;
        var id = new NOTIFYICONIDENTIFIER
        {
            cbSize = (uint)Marshal.SizeOf<NOTIFYICONIDENTIFIER>(),
            hWnd = _hwndSource.Handle,
            uID = ICON_UID,
            guidItem = Guid.Empty
        };
        if (Shell_NotifyIconGetRect(ref id, out RECT r) == 0 && (r.Right > r.Left || r.Bottom > r.Top))
            return new Point((r.Left + r.Right) / 2, (r.Top + r.Bottom) / 2);
        return null;
    }

    private void RegisterIcon()
    {
        var data = BuildData(NIF_MESSAGE | NIF_ICON | NIF_TIP);
        _added = Shell_NotifyIconW(NIM_ADD, ref data);
    }

    private NOTIFYICONDATAW BuildData(uint flags) => new()
    {
        cbSize = (uint)Marshal.SizeOf<NOTIFYICONDATAW>(),
        hWnd = _hwndSource.Handle,
        uID = ICON_UID,
        uFlags = flags,
        uCallbackMessage = WM_TRAYICON,
        hIcon = _currentHicon,
        szTip = _tooltip
    };

    private IntPtr WndProc(IntPtr hwnd, int msg, IntPtr wParam, IntPtr lParam, ref bool handled)
    {
        if ((uint)msg == _taskbarCreatedMsg)
        {
            _added = false;
            RegisterIcon();
            ThemeChanged?.Invoke();
            handled = true;
            return IntPtr.Zero;
        }

        if ((uint)msg == WM_SETTINGCHANGE)
        {
            string? area = lParam != IntPtr.Zero ? Marshal.PtrToStringUni(lParam) : null;
            if (string.IsNullOrEmpty(area) || area.Equals("ImmersiveColorSet", StringComparison.OrdinalIgnoreCase))
            {
                ThemeChanged?.Invoke();
            }
            return IntPtr.Zero;
        }

        if ((uint)msg == WM_POWERBROADCAST)
        {
            int evt = (int)wParam.ToInt64();
            if (evt == PBT_APMRESUMEAUTOMATIC || evt == PBT_APMRESUMESUSPEND)
                DevicesMayHaveChanged?.Invoke();
            return IntPtr.Zero;
        }

        if ((uint)msg == WM_DEVICECHANGE)
        {
            int evt = (int)wParam.ToInt64();
            if (evt == DBT_DEVNODES_CHANGED || evt == DBT_DEVICEARRIVAL || evt == DBT_DEVICEREMOVECOMPLETE)
                DevicesMayHaveChanged?.Invoke();
            return IntPtr.Zero;
        }

        if ((uint)msg == WM_HOTKEY)
        {
            if (wParam.ToInt32() == HOTKEY_FLYOUT)
            {
                FlyoutHotkeyPressed?.Invoke(TryGetAnchorPoint());
                handled = true;
            }
            return IntPtr.Zero;
        }

        if ((uint)msg == WM_TRAYICON)
        {
            uint mouseMsg = (uint)(lParam.ToInt64() & 0xFFFF);
            if (mouseMsg == WM_LBUTTONUP)
            {
                LeftClicked?.Invoke(TryGetAnchorPoint() ?? WinForms.Cursor.Position);
                handled = true;
            }
            else if (mouseMsg == WM_RBUTTONUP || mouseMsg == WM_CONTEXTMENU)
            {
                ShowContextMenu();
                handled = true;
            }
        }

        return IntPtr.Zero;
    }

    private void ShowContextMenu()
    {
        var menu = _contextMenuFactory();
        menu.Closed += (_, _) => _hwndSource.Dispatcher.BeginInvoke(() => menu.Dispose());
        SetForegroundWindow(_hwndSource.Handle);
        menu.Show(WinForms.Cursor.Position);
    }

    private static string TruncateTip(string tip) => tip.Length > 127 ? tip[..127] : tip;

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        UnregisterHotKey(_hwndSource.Handle, HOTKEY_FLYOUT);
        if (_added)
        {
            var data = BuildData(0);
            Shell_NotifyIconW(NIM_DELETE, ref data);
            _added = false;
        }
        if (_currentHicon != IntPtr.Zero)
        {
            TrayIconRenderer.DestroyIcon(_currentHicon);
            _currentHicon = IntPtr.Zero;
        }
        _hwndSource.RemoveHook(WndProc);
        _hwndSource.Dispose();
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct NOTIFYICONDATAW
    {
        public uint cbSize;
        public IntPtr hWnd;
        public uint uID;
        public uint uFlags;
        public uint uCallbackMessage;
        public IntPtr hIcon;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 128)] public string szTip;
        public uint dwState;
        public uint dwStateMask;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 256)] public string szInfo;
        public uint uTimeoutOrVersion;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 64)] public string szInfoTitle;
        public uint dwInfoFlags;
        public Guid guidItem;
        public IntPtr hBalloonIcon;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct NOTIFYICONIDENTIFIER
    {
        public uint cbSize;
        public IntPtr hWnd;
        public uint uID;
        public Guid guidItem;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct RECT { public int Left, Top, Right, Bottom; }

    [DllImport("shell32.dll", CharSet = CharSet.Unicode)] private static extern bool Shell_NotifyIconW(uint dwMessage, ref NOTIFYICONDATAW lpData);
    [DllImport("shell32.dll")] private static extern int Shell_NotifyIconGetRect(ref NOTIFYICONIDENTIFIER identifier, out RECT iconLocation);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern uint RegisterWindowMessageW(string lpString);
    [DllImport("user32.dll")] private static extern bool RegisterHotKey(IntPtr hWnd, int id, uint fsModifiers, uint vk);
    [DllImport("user32.dll")] private static extern bool UnregisterHotKey(IntPtr hWnd, int id);
    [DllImport("user32.dll")] private static extern bool SetForegroundWindow(IntPtr hWnd);
}
