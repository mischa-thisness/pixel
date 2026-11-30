using System.Collections.Concurrent;
using System.IO;
using System.Windows;
using System.Windows.Documents;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using MediaBrush = System.Windows.Media.Brush;
using WpfRect = System.Windows.Shapes.Rectangle;

namespace PixelWin.UI;

/// <summary>
/// Renders crisp, HiDPI macOS SF Symbol alpha masks from SharedSymbolAssets, dynamically tinted
/// via inherited TextElement.Foreground (or explicit Foreground) with zero emoji fallback.
/// </summary>
public sealed class SfIcon : FrameworkElement
{
    private static readonly ConcurrentDictionary<string, ImageBrush> BrushCache = new(StringComparer.Ordinal);

    public static readonly DependencyProperty ForegroundProperty =
        TextElement.ForegroundProperty.AddOwner(
            typeof(SfIcon),
            new FrameworkPropertyMetadata(
                System.Windows.Media.Brushes.White,
                FrameworkPropertyMetadataOptions.Inherits | FrameworkPropertyMetadataOptions.AffectsRender,
                OnForegroundChanged));

    public static readonly DependencyProperty SymbolProperty = DependencyProperty.Register(
        nameof(Symbol), typeof(string), typeof(SfIcon),
        new FrameworkPropertyMetadata("iphone.gen3", FrameworkPropertyMetadataOptions.AffectsRender, OnSymbolChanged));

    public static readonly DependencyProperty SizeProperty = DependencyProperty.Register(
        nameof(Size), typeof(double), typeof(SfIcon),
        new FrameworkPropertyMetadata(14.0, FrameworkPropertyMetadataOptions.AffectsMeasure, OnSizeChanged));

    private readonly WpfRect _rect;

    public MediaBrush Foreground
    {
        get => (MediaBrush)GetValue(ForegroundProperty);
        set => SetValue(ForegroundProperty, value);
    }

    public string Symbol
    {
        get => (string)GetValue(SymbolProperty);
        set => SetValue(SymbolProperty, value);
    }

    public double Size
    {
        get => (double)GetValue(SizeProperty);
        set => SetValue(SizeProperty, value);
    }

    public SfIcon()
    {
        Focusable = false;
        IsHitTestVisible = false;
        HorizontalAlignment = System.Windows.HorizontalAlignment.Center;
        VerticalAlignment = VerticalAlignment.Center;
        Width = Size;
        Height = Size;

        _rect = new WpfRect
        {
            HorizontalAlignment = System.Windows.HorizontalAlignment.Stretch,
            VerticalAlignment = VerticalAlignment.Stretch,
            Fill = Foreground,
            SnapsToDevicePixels = false
        };
        RenderOptions.SetBitmapScalingMode(_rect, BitmapScalingMode.HighQuality);

        AddVisualChild(_rect);
        AddLogicalChild(_rect);
        ApplySymbolMask(Symbol);
    }

    protected override int VisualChildrenCount => 1;
    protected override Visual GetVisualChild(int index) => index == 0 ? _rect : throw new ArgumentOutOfRangeException(nameof(index));

    protected override System.Windows.Size MeasureOverride(System.Windows.Size constraint)
    {
        var s = new System.Windows.Size(Size, Size);
        _rect.Measure(s);
        return s;
    }

    protected override System.Windows.Size ArrangeOverride(System.Windows.Size arrangeBounds)
    {
        _rect.Arrange(new Rect(0, 0, arrangeBounds.Width, arrangeBounds.Height));
        return arrangeBounds;
    }

    private static void OnForegroundChanged(DependencyObject d, DependencyPropertyChangedEventArgs e)
    {
        if (d is SfIcon icon)
            icon._rect.Fill = e.NewValue as MediaBrush ?? System.Windows.Media.Brushes.White;
    }

    private static void OnSymbolChanged(DependencyObject d, DependencyPropertyChangedEventArgs e)
    {
        if (d is SfIcon icon && e.NewValue is string sym)
            icon.ApplySymbolMask(sym);
    }

    private static void OnSizeChanged(DependencyObject d, DependencyPropertyChangedEventArgs e)
    {
        if (d is SfIcon icon && e.NewValue is double sz)
        {
            icon.Width = sz;
            icon.Height = sz;
        }
    }

    private void ApplySymbolMask(string sym)
    {
        _rect.OpacityMask = GetMaskBrush(sym);
    }

    private static ImageBrush GetMaskBrush(string sym)
    {
        return BrushCache.GetOrAdd(sym, static key =>
        {
            byte[] bytes = ResolveSymbolBytes(key);
            var bi = new BitmapImage();
            using (var ms = new MemoryStream(bytes))
            {
                bi.BeginInit();
                bi.CacheOption = BitmapCacheOption.OnLoad;
                bi.StreamSource = ms;
                bi.EndInit();
                bi.Freeze();
            }
            var brush = new ImageBrush(bi)
            {
                Stretch = Stretch.Uniform,
                AlignmentX = AlignmentX.Center,
                AlignmentY = AlignmentY.Center
            };
            RenderOptions.SetBitmapScalingMode(brush, BitmapScalingMode.HighQuality);
            brush.Freeze();
            return brush;
        });
    }

    private static byte[] ResolveSymbolBytes(string sym) => sym switch
    {
        "iphone.gen3" => SharedSymbolAssets.TrayConnectedPng,
        "iphone.gen3.slash" => SharedSymbolAssets.TrayOfflinePng,
        "iphone.gen3.radiowaves.left.and.right" => SharedSymbolAssets.TrayMirroringPng,
        "hifispeaker.fill" => SharedSymbolAssets.SymHifispeakerPng,
        "arrow.clockwise" => SharedSymbolAssets.SymRefreshPng,
        "info.circle.fill" => SharedSymbolAssets.SymInfoPng,
        "xmark" => SharedSymbolAssets.SymXmarkPng,
        "display" => SharedSymbolAssets.SymDisplayPng,
        "stop.fill" => SharedSymbolAssets.SymStopPng,
        "macwindow.on.rectangle" => SharedSymbolAssets.SymFlexPng,
        "camera.fill" => SharedSymbolAssets.SymCameraPng,
        "cursorarrow.motionlines" => SharedSymbolAssets.SymCursorMotionPng,
        "cursorarrow.click.2" => SharedSymbolAssets.SymCursorClickPng,
        "bolt.fill" => SharedSymbolAssets.SymBoltPng,
        "wave.3.right.circle.fill" => SharedSymbolAssets.SymBlePng,
        "wand.and.stars" => SharedSymbolAssets.SymWandPng,
        "speaker.slash.fill" => SharedSymbolAssets.SymSpeakerSlashPng,
        "moon.fill" => SharedSymbolAssets.SymMoonPng,
        "sun.max.fill" => SharedSymbolAssets.SymSunPng,
        "lock.fill" => SharedSymbolAssets.SymLockPng,
        "speaker.wave.1.fill" => SharedSymbolAssets.SymVolDownPng,
        "speaker.wave.3.fill" => SharedSymbolAssets.SymVolUpPng,
        "terminal.fill" => SharedSymbolAssets.SymTerminalPng,
        "doc.on.clipboard" => SharedSymbolAssets.SymClipPushPng,
        "arrow.down.doc" => SharedSymbolAssets.SymClipPullPng,
        "bell.badge.fill" => SharedSymbolAssets.SymBellPng,
        "playpause.fill" => SharedSymbolAssets.SymPlaypausePng,
        _ => SharedSymbolAssets.TrayConnectedPng
    };
}
