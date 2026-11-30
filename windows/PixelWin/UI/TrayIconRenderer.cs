using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.IO;
using System.Runtime.InteropServices;
using Microsoft.Win32;

namespace PixelWin.UI;

/// <summary>
/// Renders pixel-identical macOS SF Symbol system tray icons for PixelWin so macOS (menu bar)
/// and Windows 11 (system tray) share the exact same 4-state icon &amp; color language:
///   1. Beam Audio Streaming -> hifispeaker.fill                      (macOS systemGreen #30D158)
///   2. Live Mirroring       -> iphone.gen3.radiowaves.left.and.right (macOS systemCyan #64D2FF)
///   3. Connected (Idle)     -> iphone.gen3                           (White on dark taskbar / Charcoal on light)
///   4. Offline              -> iphone.gen3.slash                     (macOS secondaryLabelColor #8E8E93)
/// </summary>
public static class TrayIconRenderer
{
    public static bool IsLightTaskbar()
    {
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize");
            if (key?.GetValue("SystemUsesLightTheme") is int v)
                return v == 1;
        }
        catch { }
        return false;
    }

    public static int GetRecommendedTrayIconSize()
    {
        try
        {
            int sm = GetSystemMetrics(SM_CXSMICON);
            return Math.Clamp(sm, 32, 64);
        }
        catch
        {
            return 32;
        }
    }

    public static IntPtr CreatePixelHicon(bool connected, bool mirroring, bool beamAudio = false, int size = 0)
    {
        int resolvedSize = size > 0 ? size : GetRecommendedTrayIconSize();
        using var bmp = RenderBitmap(resolvedSize, connected, mirroring, beamAudio);
        return bmp.GetHicon();
    }

    public static Bitmap RenderBitmap(int size, bool connected, bool mirroring, bool beamAudio = false, bool? forceLightTaskbar = null)
    {
        byte[] maskBytes;
        Color tint;

        if (beamAudio)
        {
            maskBytes = SharedSymbolAssets.TrayBeamAudioPng;
            tint = Color.FromArgb(255, 48, 209, 88); // macOS systemGreen #30D158
        }
        else if (mirroring)
        {
            maskBytes = SharedSymbolAssets.TrayMirroringPng;
            tint = Color.FromArgb(255, 100, 210, 255); // macOS systemCyan #64D2FF
        }
        else if (connected)
        {
            maskBytes = SharedSymbolAssets.TrayConnectedPng;
            bool light = forceLightTaskbar ?? IsLightTaskbar();
            tint = light
                ? Color.FromArgb(255, 28, 28, 30)   // Dark icon on light taskbar (mirrors macOS template)
                : Color.FromArgb(255, 255, 255, 255); // Crisp pure white on dark taskbar
        }
        else
        {
            maskBytes = SharedSymbolAssets.TrayOfflinePng;
            tint = Color.FromArgb(255, 142, 142, 147); // macOS secondaryLabelColor #8E8E93
        }

        using var ms = new MemoryStream(maskBytes);
        using var src = new Bitmap(ms);

        var dst = new Bitmap(size, size, PixelFormat.Format32bppArgb);
        using (var g = Graphics.FromImage(dst))
        {
            g.Clear(Color.Transparent);
            g.InterpolationMode = InterpolationMode.HighQualityBicubic;
            g.SmoothingMode = SmoothingMode.HighQuality;
            g.PixelOffsetMode = PixelOffsetMode.HighQuality;
            g.CompositingQuality = CompositingQuality.HighQuality;

            var cm = new ColorMatrix(new float[][]
            {
                new float[] { 0, 0, 0, 0, 0 },
                new float[] { 0, 0, 0, 0, 0 },
                new float[] { 0, 0, 0, 0, 0 },
                new float[] { 0, 0, 0, tint.A / 255f, 0 },
                new float[] { tint.R / 255f, tint.G / 255f, tint.B / 255f, 0, 1 }
            });
            using var attrs = new ImageAttributes();
            attrs.SetColorMatrix(cm, ColorMatrixFlag.Default, ColorAdjustType.Bitmap);
            g.DrawImage(src, new Rectangle(0, 0, size, size), 0, 0, src.Width, src.Height, GraphicsUnit.Pixel, attrs);
        }

        return dst;
    }

    /// <summary>
    /// Generates Assets\pixel.ico directly from Pixel.app's exact macOS AppIcon graphic.
    /// </summary>
    public static void SaveAppIconFile(string path)
    {
        int[] sizes = { 16, 24, 32, 48, 64, 256 };
        using var ms = new MemoryStream(SharedSymbolAssets.AppBadge256Png);
        using var master = new Bitmap(ms);
        var bitmaps = new List<Bitmap>(sizes.Length);
        try
        {
            foreach (var sz in sizes)
            {
                var scaled = new Bitmap(sz, sz, PixelFormat.Format32bppArgb);
                using (var g = Graphics.FromImage(scaled))
                {
                    g.Clear(Color.Transparent);
                    g.InterpolationMode = InterpolationMode.HighQualityBicubic;
                    g.SmoothingMode = SmoothingMode.HighQuality;
                    g.PixelOffsetMode = PixelOffsetMode.HighQuality;
                    g.DrawImage(master, 0, 0, sz, sz);
                }
                bitmaps.Add(scaled);
            }

            var dir = Path.GetDirectoryName(path);
            if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);
            File.WriteAllBytes(path, BuildMultiSizeIco(bitmaps));
        }
        finally
        {
            foreach (var b in bitmaps) b.Dispose();
        }
    }

    public static void SavePreviewIcons(string outDir)
    {
        Directory.CreateDirectory(outDir);
        var samples = new (string Name, bool Conn, bool Mir, bool Aud)[]
        {
            ("win_tray_connected.png", true, false, false),
            ("win_tray_mirroring.png", true, true, false),
            ("win_tray_beam_audio.png", true, false, true),
            ("win_tray_offline.png", false, false, false),
        };
        foreach (var s in samples)
        {
            using var bmp = RenderBitmap(64, s.Conn, s.Mir, s.Aud, forceLightTaskbar: false);
            bmp.Save(Path.Combine(outDir, s.Name), ImageFormat.Png);
        }
        File.WriteAllBytes(Path.Combine(outDir, "win_app_badge_256.png"), SharedSymbolAssets.AppBadge256Png);
    }

    private static byte[] BuildMultiSizeIco(IReadOnlyList<Bitmap> bitmaps)
    {
        var payloads = new List<byte[]>(bitmaps.Count);
        foreach (var bmp in bitmaps)
        {
            if (bmp.Width >= 256 || bmp.Height >= 256)
            {
                using var png = new MemoryStream();
                bmp.Save(png, ImageFormat.Png);
                payloads.Add(png.ToArray());
            }
            else
            {
                payloads.Add(EncodeDibIconImage(bmp));
            }
        }

        using var ms = new MemoryStream();
        using (var bw = new BinaryWriter(ms, System.Text.Encoding.ASCII, leaveOpen: true))
        {
            bw.Write((ushort)0);
            bw.Write((ushort)1);
            bw.Write((ushort)bitmaps.Count);
            uint offset = (uint)(6 + 16 * bitmaps.Count);
            for (int i = 0; i < bitmaps.Count; i++)
            {
                var b = bitmaps[i];
                var p = payloads[i];
                bw.Write((byte)(b.Width >= 256 ? 0 : b.Width));
                bw.Write((byte)(b.Height >= 256 ? 0 : b.Height));
                bw.Write((byte)0);
                bw.Write((byte)0);
                bw.Write((ushort)1);
                bw.Write((ushort)32);
                bw.Write((uint)p.Length);
                bw.Write(offset);
                offset += (uint)p.Length;
            }
            foreach (var p in payloads) bw.Write(p);
        }
        return ms.ToArray();
    }

    private static byte[] EncodeDibIconImage(Bitmap bmp)
    {
        int w = bmp.Width, h = bmp.Height;
        int xorBytes = w * h * 4;
        int andStride = ((w + 31) / 32) * 4;
        int andBytes = andStride * h;
        var data = new byte[40 + xorBytes + andBytes];
        using (var ms = new MemoryStream(data))
        using (var bw = new BinaryWriter(ms))
        {
            bw.Write(40); bw.Write(w); bw.Write(h * 2);
            bw.Write((ushort)1); bw.Write((ushort)32); bw.Write(0);
            bw.Write(xorBytes + andBytes);
            bw.Write(0); bw.Write(0); bw.Write(0); bw.Write(0);
        }
        var bd = bmp.LockBits(new Rectangle(0, 0, w, h), ImageLockMode.ReadOnly, PixelFormat.Format32bppArgb);
        try
        {
            var raw = new byte[Math.Abs(bd.Stride) * h];
            Marshal.Copy(bd.Scan0, raw, 0, raw.Length);
            int xorBase = 40, andBase = 40 + xorBytes;
            for (int y = 0; y < h; y++)
            {
                int srcRow = (h - 1 - y) * bd.Stride;
                int dstXor = xorBase + y * w * 4;
                int dstAnd = andBase + y * andStride;
                for (int x = 0; x < w; x++)
                {
                    int si = srcRow + x * 4, di = dstXor + x * 4;
                    data[di] = raw[si]; data[di + 1] = raw[si + 1]; data[di + 2] = raw[si + 2]; data[di + 3] = raw[si + 3];
                    if (raw[si + 3] == 0) data[dstAnd + (x >> 3)] |= (byte)(0x80 >> (x & 7));
                }
            }
        }
        finally { bmp.UnlockBits(bd); }
        return data;
    }

    private const int SM_CXSMICON = 49;

    [DllImport("user32.dll")]
    private static extern int GetSystemMetrics(int nIndex);

    [DllImport("user32.dll", SetLastError = true)]
    public static extern bool DestroyIcon(IntPtr hIcon);
}
