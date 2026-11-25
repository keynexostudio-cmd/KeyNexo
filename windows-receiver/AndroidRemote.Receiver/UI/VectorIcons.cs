using System.Drawing;
using System.Drawing.Drawing2D;

namespace AndroidRemote.Receiver.UI;

public enum VectorIconKind
{
    None,
    General,
    Security,
    Permissions,
    Settings,
    Diagnostics,
    Connection,
    Wifi,
    Devices,
    Pairing,
    Info,
    Warning
}

/// <summary>
/// Locally rendered, DPI-scalable vector icons using GDI+ GraphicsPath.
/// Zero external assets, zero network dependency, zero emoji reliance.
/// </summary>
public static class VectorIcons
{
    public static void Draw(Graphics g, VectorIconKind kind, RectangleF bounds, Color color, float strokeWidth = 1.65f)
    {
        if (kind == VectorIconKind.None || bounds.Width <= 2f || bounds.Height <= 2f)
        {
            return;
        }

        GraphicsState state = g.Save();
        try
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.PixelOffsetMode = PixelOffsetMode.HighQuality;

            float s = Math.Min(bounds.Width, bounds.Height);
            float ox = bounds.X + (bounds.Width - s) / 2f;
            float oy = bounds.Y + (bounds.Height - s) / 2f;
            float u = s / 20f; // normalized 20x20 grid

            using var pen = new Pen(color, strokeWidth)
            {
                StartCap = LineCap.Round,
                EndCap = LineCap.Round,
                LineJoin = LineJoin.Round
            };
            using var brush = new SolidBrush(color);

            switch (kind)
            {
                case VectorIconKind.General:
                    DrawHome(g, pen, ox, oy, u);
                    break;
                case VectorIconKind.Security:
                    DrawLock(g, pen, brush, ox, oy, u);
                    break;
                case VectorIconKind.Permissions:
                    DrawShield(g, pen, ox, oy, u);
                    break;
                case VectorIconKind.Settings:
                    DrawSliders(g, pen, brush, ox, oy, u);
                    break;
                case VectorIconKind.Diagnostics:
                    DrawActivity(g, pen, ox, oy, u);
                    break;
                case VectorIconKind.Connection:
                    DrawLink(g, pen, ox, oy, u);
                    break;
                case VectorIconKind.Wifi:
                    DrawWifi(g, pen, brush, ox, oy, u);
                    break;
                case VectorIconKind.Devices:
                    DrawPhone(g, pen, brush, ox, oy, u);
                    break;
                case VectorIconKind.Pairing:
                    DrawKey(g, pen, ox, oy, u);
                    break;
                case VectorIconKind.Info:
                    DrawInfo(g, pen, brush, ox, oy, u);
                    break;
                case VectorIconKind.Warning:
                    DrawWarning(g, pen, brush, ox, oy, u);
                    break;
            }
        }
        finally
        {
            g.Restore(state);
        }
    }

    private static void DrawHome(Graphics g, Pen pen, float ox, float oy, float u)
    {
        PointF[] roof =
        {
            new(ox + 2.5f * u, oy + 9.5f * u),
            new(ox + 10f * u, oy + 3f * u),
            new(ox + 17.5f * u, oy + 9.5f * u)
        };
        g.DrawLines(pen, roof);

        PointF[] body =
        {
            new(ox + 4.8f * u, oy + 8.8f * u),
            new(ox + 4.8f * u, oy + 16.8f * u),
            new(ox + 15.2f * u, oy + 16.8f * u),
            new(ox + 15.2f * u, oy + 8.8f * u)
        };
        g.DrawLines(pen, body);
        g.DrawLine(pen, ox + 8.5f * u, oy + 16.8f * u, ox + 8.5f * u, oy + 12.2f * u);
        g.DrawLine(pen, ox + 8.5f * u, oy + 12.2f * u, ox + 11.5f * u, oy + 12.2f * u);
        g.DrawLine(pen, ox + 11.5f * u, oy + 12.2f * u, ox + 11.5f * u, oy + 16.8f * u);
    }

    private static void DrawLock(Graphics g, Pen pen, Brush brush, float ox, float oy, float u)
    {
        g.DrawArc(pen, ox + 6.4f * u, oy + 3f * u, 7.2f * u, 7.2f * u, 180, 180);
        g.DrawLine(pen, ox + 6.4f * u, oy + 6.6f * u, ox + 6.4f * u, oy + 9.2f * u);
        g.DrawLine(pen, ox + 13.6f * u, oy + 6.6f * u, ox + 13.6f * u, oy + 9.2f * u);

        using GraphicsPath body = FluentDrawing.CreateRoundedRectPath(
            new RectangleF(ox + 4.2f * u, oy + 9.2f * u, 11.6f * u, 8f * u),
            2.2f * u);
        g.DrawPath(pen, body);
        g.FillEllipse(brush, ox + 9f * u, oy + 12.2f * u, 2f * u, 2f * u);
    }

    private static void DrawShield(Graphics g, Pen pen, float ox, float oy, float u)
    {
        using var path = new GraphicsPath();
        path.AddLine(ox + 10f * u, oy + 2.6f * u, ox + 16.6f * u, oy + 5.2f * u);
        path.AddLine(ox + 16.6f * u, oy + 5.2f * u, ox + 16.6f * u, oy + 10.2f * u);
        path.AddBezier(
            ox + 16.6f * u, oy + 10.2f * u,
            ox + 16.6f * u, oy + 14.2f * u,
            ox + 13.4f * u, oy + 16.4f * u,
            ox + 10f * u, oy + 17.6f * u);
        path.AddBezier(
            ox + 10f * u, oy + 17.6f * u,
            ox + 6.6f * u, oy + 16.4f * u,
            ox + 3.4f * u, oy + 14.2f * u,
            ox + 3.4f * u, oy + 10.2f * u);
        path.AddLine(ox + 3.4f * u, oy + 10.2f * u, ox + 3.4f * u, oy + 5.2f * u);
        path.CloseFigure();
        g.DrawPath(pen, path);

        // Subtle check inside shield
        g.DrawLines(pen, new[]
        {
            new PointF(ox + 7.4f * u, oy + 10.2f * u),
            new PointF(ox + 9.3f * u, oy + 12.1f * u),
            new PointF(ox + 12.8f * u, oy + 8.3f * u)
        });
    }

    private static void DrawSliders(Graphics g, Pen pen, Brush brush, float ox, float oy, float u)
    {
        float y1 = oy + 5.5f * u;
        float y2 = oy + 10f * u;
        float y3 = oy + 14.5f * u;

        g.DrawLine(pen, ox + 3f * u, y1, ox + 17f * u, y1);
        g.DrawLine(pen, ox + 3f * u, y2, ox + 17f * u, y2);
        g.DrawLine(pen, ox + 3f * u, y3, ox + 17f * u, y3);

        float r = 1.9f * u;
        g.FillEllipse(brush, ox + 7f * u - r, y1 - r, r * 2f, r * 2f);
        g.FillEllipse(brush, ox + 13f * u - r, y2 - r, r * 2f, r * 2f);
        g.FillEllipse(brush, ox + 8.5f * u - r, y3 - r, r * 2f, r * 2f);
    }

    private static void DrawActivity(Graphics g, Pen pen, float ox, float oy, float u)
    {
        PointF[] pts =
        {
            new(ox + 2.4f * u, oy + 10.5f * u),
            new(ox + 6f * u, oy + 10.5f * u),
            new(ox + 8.2f * u, oy + 4.2f * u),
            new(ox + 11.6f * u, oy + 15.8f * u),
            new(ox + 14f * u, oy + 10.5f * u),
            new(ox + 17.6f * u, oy + 10.5f * u)
        };
        g.DrawLines(pen, pts);
    }

    private static void DrawLink(Graphics g, Pen pen, float ox, float oy, float u)
    {
        using GraphicsPath left = FluentDrawing.CreateRoundedRectPath(
            new RectangleF(ox + 2.8f * u, oy + 7.2f * u, 6.8f * u, 5.6f * u), 2.8f * u);
        using GraphicsPath right = FluentDrawing.CreateRoundedRectPath(
            new RectangleF(ox + 10.4f * u, oy + 7.2f * u, 6.8f * u, 5.6f * u), 2.8f * u);
        g.DrawPath(pen, left);
        g.DrawPath(pen, right);
        g.DrawLine(pen, ox + 7.6f * u, oy + 10f * u, ox + 12.4f * u, oy + 10f * u);
    }

    private static void DrawWifi(Graphics g, Pen pen, Brush brush, float ox, float oy, float u)
    {
        g.DrawArc(pen, ox + 2.5f * u, oy + 4.5f * u, 15f * u, 15f * u, 225, 90);
        g.DrawArc(pen, ox + 5.5f * u, oy + 7.8f * u, 9f * u, 9f * u, 225, 90);
        g.FillEllipse(brush, ox + 8.8f * u, oy + 13.8f * u, 2.4f * u, 2.4f * u);
    }

    private static void DrawPhone(Graphics g, Pen pen, Brush brush, float ox, float oy, float u)
    {
        using GraphicsPath body = FluentDrawing.CreateRoundedRectPath(
            new RectangleF(ox + 5.4f * u, oy + 2.6f * u, 9.2f * u, 14.8f * u), 2f * u);
        g.DrawPath(pen, body);
        g.FillEllipse(brush, ox + 9.1f * u, oy + 14.2f * u, 1.8f * u, 1.8f * u);
    }

    private static void DrawKey(Graphics g, Pen pen, float ox, float oy, float u)
    {
        g.DrawEllipse(pen, ox + 3f * u, oy + 6.5f * u, 6.4f * u, 6.4f * u);
        g.DrawLine(pen, ox + 9.4f * u, oy + 9.7f * u, ox + 17.2f * u, oy + 9.7f * u);
        g.DrawLine(pen, ox + 14.4f * u, oy + 9.7f * u, ox + 14.4f * u, oy + 12.8f * u);
        g.DrawLine(pen, ox + 17.2f * u, oy + 9.7f * u, ox + 17.2f * u, oy + 12.2f * u);
    }

    private static void DrawInfo(Graphics g, Pen pen, Brush brush, float ox, float oy, float u)
    {
        g.DrawEllipse(pen, ox + 2.8f * u, oy + 2.8f * u, 14.4f * u, 14.4f * u);
        g.FillEllipse(brush, ox + 9.1f * u, oy + 6.2f * u, 1.8f * u, 1.8f * u);
        g.DrawLine(pen, ox + 10f * u, oy + 9.5f * u, ox + 10f * u, oy + 14.2f * u);
    }

    private static void DrawWarning(Graphics g, Pen pen, Brush brush, float ox, float oy, float u)
    {
        using var path = new GraphicsPath();
        path.AddPolygon(new[]
        {
            new PointF(ox + 10f * u, oy + 3f * u),
            new PointF(ox + 17.4f * u, oy + 16.4f * u),
            new PointF(ox + 2.6f * u, oy + 16.4f * u)
        });
        g.DrawPath(pen, path);
        g.DrawLine(pen, ox + 10f * u, oy + 8f * u, ox + 10f * u, oy + 12f * u);
        g.FillEllipse(brush, ox + 9.1f * u, oy + 13.6f * u, 1.8f * u, 1.8f * u);
    }
}
