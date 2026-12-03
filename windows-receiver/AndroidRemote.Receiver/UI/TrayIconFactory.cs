using System.Drawing;
using System.Drawing.Drawing2D;
using System.Reflection;
using System.Runtime.InteropServices;

namespace AndroidRemote.Receiver.UI;

/// <summary>
/// Loads the official multiresolution KeyNexo+ application icon (Proposal 2) for the window,
/// taskbar and system tray, falling back to a programmatic icon only if the embedded asset is missing.
/// </summary>
public static class TrayIconFactory
{
    private const string EmbeddedKeyNexoIconResource = "AndroidRemote.Receiver.Assets.keynexo.ico";

    [DllImport("user32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool DestroyIcon(IntPtr hIcon);

    public static Icon CreateAppIcon()
    {
        try
        {
            using var stream = Assembly.GetExecutingAssembly().GetManifestResourceStream(EmbeddedKeyNexoIconResource);
            if (stream != null)
            {
                using var loaded = new Icon(stream, new Size(32, 32));
                return (Icon)loaded.Clone();
            }
        }
        catch
        {
            // Fall through to safe programmatic fallback icon below.
        }

        return CreateFallbackIcon();
    }

    private static Icon CreateFallbackIcon()
    {
        using var bmp = new Bitmap(32, 32, System.Drawing.Imaging.PixelFormat.Format32bppArgb);
        using (Graphics g = Graphics.FromImage(bmp))
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.Clear(Color.Transparent);

            // Rounded dark slate tile with bright emerald accent border (visible on both dark and light taskbars)
            using var tilePath = CreateRoundedRect(new Rectangle(2, 2, 28, 28), 7);
            using var bgBrush = new SolidBrush(Color.FromArgb(20, 27, 38));
            using var borderPen = new Pen(Color.FromArgb(16, 185, 129), 2.2f);
            g.FillPath(bgBrush, tilePath);
            g.DrawPath(borderPen, tilePath);

            // Stylized trackpad rectangle inside
            using var padPath = CreateRoundedRect(new Rectangle(7, 7, 18, 12), 3);
            using var padBrush = new SolidBrush(Color.FromArgb(37, 50, 68));
            using var padPen = new Pen(Color.FromArgb(148, 163, 184), 1.2f);
            g.FillPath(padBrush, padPath);
            g.DrawPath(padPen, padPath);

            // Mouse pointer / arrow accent in bright emerald-white
            PointF[] cursor =
            {
                new(14f, 11f),
                new(14f, 22f),
                new(17.2f, 19.2f),
                new(19.6f, 24.0f),
                new(21.6f, 23.0f),
                new(19.2f, 18.2f),
                new(23.0f, 18.2f)
            };
            using var cursorBrush = new SolidBrush(Color.FromArgb(52, 211, 153));
            using var cursorOutline = new Pen(Color.FromArgb(241, 245, 249), 1.0f);
            g.FillPolygon(cursorBrush, cursor);
            g.DrawPolygon(cursorOutline, cursor);
        }

        IntPtr hIcon = bmp.GetHicon();
        try
        {
            using Icon temp = Icon.FromHandle(hIcon);
            return (Icon)temp.Clone();
        }
        finally
        {
            DestroyIcon(hIcon);
        }
    }

    private static GraphicsPath CreateRoundedRect(Rectangle bounds, int radius)
    {
        int diameter = radius * 2;
        var path = new GraphicsPath();
        path.AddArc(bounds.X, bounds.Y, diameter, diameter, 180, 90);
        path.AddArc(bounds.Right - diameter, bounds.Y, diameter, diameter, 270, 90);
        path.AddArc(bounds.Right - diameter, bounds.Bottom - diameter, diameter, diameter, 0, 90);
        path.AddArc(bounds.X, bounds.Bottom - diameter, diameter, diameter, 90, 90);
        path.CloseFigure();
        return path;
    }
}
