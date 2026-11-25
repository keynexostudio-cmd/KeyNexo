using System.ComponentModel;
using System.Diagnostics.CodeAnalysis;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.Drawing.Text;
using System.Windows.Forms;

namespace AndroidRemote.Receiver.UI;

public static class FluentDrawing
{
    public static GraphicsPath CreateRoundedRectPath(RectangleF rect, float radius)
    {
        var path = new GraphicsPath();
        float maxR = Math.Min(rect.Width, rect.Height) / 2f;
        float r = Math.Clamp(radius, 0f, Math.Max(0f, maxR));
        if (r <= 0.5f)
        {
            path.AddRectangle(rect);
            return path;
        }

        float d = r * 2f;
        path.AddArc(rect.X, rect.Y, d, d, 180, 90);
        path.AddArc(rect.Right - d, rect.Y, d, d, 270, 90);
        path.AddArc(rect.Right - d, rect.Bottom - d, d, d, 0, 90);
        path.AddArc(rect.X, rect.Bottom - d, d, d, 90, 90);
        path.CloseFigure();
        return path;
    }

    public static float DpiScale(Control control)
    {
        int dpi = control.DeviceDpi > 0 ? control.DeviceDpi : 96;
        return dpi / 96f;
    }

    /// <summary>
    /// Walks up the parent chain to find a strictly opaque (A == 255) background color.
    /// </summary>
    public static Color ResolveOpaqueBackground(Control? control, Color fallback)
    {
        Control? current = control?.Parent;
        while (current is not null)
        {
            Color c = current.BackColor;
            if (c != Color.Transparent && c.A == 255 && c != SystemColors.Control)
            {
                return c;
            }
            current = current.Parent;
        }
        return fallback.A == 255 ? fallback : Color.FromArgb(255, fallback.R, fallback.G, fallback.B);
    }

    /// <summary>
    /// Renders a control onto a 100% private, freshly allocated, opaque-cleared 32bpp Bitmap and blits it atomically.
    /// Completely eliminates WinForms' shared BufferedGraphicsManager.Current backbuffer reuse and GetHdc() mixing,
    /// making cross-control pixel bleed-through, ghosting, and uninitialized black corners mathematically impossible.
    /// </summary>
    public static void RenderIsolated(Control control, Graphics targetGraphics, Color clearColor, Action<Graphics> draw)
    {
        int w = control.Width;
        int h = control.Height;
        if (w <= 0 || h <= 0) return;

        Color opaqueClear = clearColor.A == 255 ? clearColor : Color.FromArgb(255, clearColor.R, clearColor.G, clearColor.B);
        using var surface = new Bitmap(w, h, PixelFormat.Format32bppPArgb);
        using (Graphics g = Graphics.FromImage(surface))
        {
            g.Clear(opaqueClear);
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.PixelOffsetMode = PixelOffsetMode.HighQuality;
            g.TextRenderingHint = TextRenderingHint.ClearTypeGridFit;
            draw(g);
        }
        targetGraphics.DrawImageUnscaled(surface, 0, 0);
    }

    public static StringFormat CreateTextFormat(StringAlignment horizontal, bool ellipsis = true)
    {
        return new StringFormat(StringFormatFlags.NoWrap)
        {
            Alignment = horizontal,
            LineAlignment = StringAlignment.Center,
            Trimming = ellipsis ? StringTrimming.EllipsisCharacter : StringTrimming.None
        };
    }
}

public enum FluentButtonKind
{
    Primary,
    Secondary,
    Danger,
    Warning,
    OutlineNeutral
}

/// <summary>
/// Accessible rounded WinForms button using isolated per-paint Bitmap rendering (zero shared BufferedGraphics).
/// Inherits native Button for keyboard Tab/Space/Enter, click semantics, and UIA accessibility.
/// </summary>
public sealed class FluentButton : Button
{
    private ThemePalette _palette = ThemePalette.Dark;
    private FluentButtonKind _kind = FluentButtonKind.Secondary;
    private VectorIconKind _iconKind = VectorIconKind.None;
    private float _cornerRadius = 10f;
    private bool _isHovered;
    private bool _isPressed;
    private bool _isSelected;

    public FluentButton()
    {
        DoubleBuffered = false;
        SetStyle(ControlStyles.OptimizedDoubleBuffer, false);
        SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint | ControlStyles.Opaque | ControlStyles.ResizeRedraw, true);
        FlatStyle = FlatStyle.Flat;
        FlatAppearance.BorderSize = 0;
        Cursor = Cursors.Hand;
        UseVisualStyleBackColor = false;
        AccessibleRole = AccessibleRole.PushButton;
    }

    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public FluentButtonKind Kind
    {
        get => _kind;
        set { if (_kind == value) return; _kind = value; Invalidate(); }
    }

    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public VectorIconKind IconKind
    {
        get => _iconKind;
        set { if (_iconKind == value) return; _iconKind = value; Invalidate(); }
    }

    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public float CornerRadius
    {
        get => _cornerRadius;
        set { if (Math.Abs(_cornerRadius - value) < 0.01f) return; _cornerRadius = value; Invalidate(); }
    }

    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public bool IsSelected
    {
        get => _isSelected;
        set { if (_isSelected == value) return; _isSelected = value; Invalidate(); }
    }

    public void ApplyTheme(ThemePalette palette)
    {
        _palette = palette;
        BackColor = FluentDrawing.ResolveOpaqueBackground(this, palette.CardBackground);
        Invalidate();
    }

    protected override void OnMouseEnter(EventArgs e) { base.OnMouseEnter(e); if (!_isHovered) { _isHovered = true; Invalidate(); } }
    protected override void OnMouseLeave(EventArgs e) { base.OnMouseLeave(e); if (_isHovered || _isPressed) { _isHovered = false; _isPressed = false; Invalidate(); } }
    protected override void OnMouseDown(MouseEventArgs mevent) { base.OnMouseDown(mevent); if (mevent.Button == MouseButtons.Left && !_isPressed) { _isPressed = true; Invalidate(); } }
    protected override void OnMouseUp(MouseEventArgs mevent) { base.OnMouseUp(mevent); if (_isPressed) { _isPressed = false; Invalidate(); } }
    protected override void OnGotFocus(EventArgs e) { base.OnGotFocus(e); Invalidate(); }
    protected override void OnLostFocus(EventArgs e) { base.OnLostFocus(e); Invalidate(); }
    protected override void OnEnabledChanged(EventArgs e) { base.OnEnabledChanged(e); Cursor = Enabled ? Cursors.Hand : Cursors.Default; Invalidate(); }

    public override Size GetPreferredSize(Size proposedSize)
    {
        float scale = FluentDrawing.DpiScale(this);
        Size textSize = TextRenderer.MeasureText(Text, Font);
        int iconW = _iconKind != VectorIconKind.None ? (int)Math.Ceiling(22 * scale) : 0;
        int w = textSize.Width + iconW + Padding.Horizontal + (int)Math.Ceiling(24 * scale);
        int h = Math.Max(textSize.Height + Padding.Vertical + (int)Math.Ceiling(14 * scale), (int)Math.Ceiling(38 * scale));
        return new Size(Math.Max(w, MinimumSize.Width), Math.Max(h, MinimumSize.Height));
    }

    protected override void OnPaintBackground(PaintEventArgs pevent)
    {
        // Opaque isolated surface clears 100% of ClientRectangle in OnPaint.
    }

    protected override void OnPaint(PaintEventArgs pevent)
    {
        Color parentBg = FluentDrawing.ResolveOpaqueBackground(this, _palette.CardBackground);
        FluentDrawing.RenderIsolated(this, pevent.Graphics, parentBg, g =>
        {
            float scale = FluentDrawing.DpiScale(this);
            float radius = _cornerRadius * scale;
            RectangleF rect = new(1f, 1f, Width - 2.5f, Height - 2.5f);

            (Color fill, Color border, Color fg) = ResolveColors();

            using GraphicsPath path = FluentDrawing.CreateRoundedRectPath(rect, radius);
            if (fill != Color.Transparent)
            {
                using var fillBrush = new SolidBrush(fill);
                g.FillPath(fillBrush, path);
            }

            if (border != Color.Transparent)
            {
                using var borderPen = new Pen(border, _isSelected ? 1.5f : 1f);
                g.DrawPath(borderPen, path);
            }

            if (Focused && Enabled)
            {
                RectangleF focusRect = new(2.5f, 2.5f, Width - 5.5f, Height - 5.5f);
                using GraphicsPath focusPath = FluentDrawing.CreateRoundedRectPath(focusRect, Math.Max(2f, radius - 1.5f));
                using var focusPen = new Pen(_palette.FocusRing, 1.6f);
                g.DrawPath(focusPen, focusPath);
            }

            using var textBrush = new SolidBrush(fg);
            if (_iconKind != VectorIconKind.None)
            {
                float iconSize = 15f * scale;
                SizeF textSize = g.MeasureString(Text, Font, Width, StringFormat.GenericTypographic);
                float gap = 7f * scale;
                float totalW = iconSize + gap + textSize.Width;
                float startX = Math.Max(10f * scale, (Width - totalW) / 2f);
                RectangleF iconRect = new(startX, (Height - iconSize) / 2f, iconSize, iconSize);
                VectorIcons.Draw(g, _iconKind, iconRect, fg, 1.55f * scale);

                RectangleF textRect = new(startX + iconSize + gap, 0f, Math.Max(10f, Width - (startX + iconSize + gap) - 6f), Height);
                using StringFormat sf = FluentDrawing.CreateTextFormat(StringAlignment.Near);
                g.DrawString(Text, Font, textBrush, textRect, sf);
            }
            else
            {
                RectangleF textRect = new(6f, 0f, Math.Max(10f, Width - 12f), Height);
                using StringFormat sf = FluentDrawing.CreateTextFormat(StringAlignment.Center);
                g.DrawString(Text, Font, textBrush, textRect, sf);
            }
        });
    }

    private (Color Fill, Color Border, Color Fore) ResolveColors()
    {
        if (!Enabled)
        {
            return (_palette.DisabledBackground, _palette.SubtleBorder, _palette.DisabledText);
        }

        if (_isSelected)
        {
            return (_palette.SegmentSelectedBackground, _palette.SegmentSelectedBorder, _palette.SegmentSelectedText);
        }

        return _kind switch
        {
            FluentButtonKind.Primary => (
                _isPressed ? _palette.PrimaryAccentPressed : _isHovered ? _palette.PrimaryAccentHover : _palette.PrimaryAccent,
                Color.Transparent,
                _palette.PrimaryAccentForeground),

            FluentButtonKind.Danger => (
                _isPressed ? _palette.DangerPressed : _isHovered ? _palette.DangerHover : _palette.Danger,
                Color.Transparent,
                _palette.DangerForeground),

            FluentButtonKind.Warning => (
                _isPressed ? _palette.WarningBackground : _isHovered ? _palette.PillWarningBackground : _palette.WarningBackground,
                _palette.WarningBorder,
                _palette.Warning),

            FluentButtonKind.OutlineNeutral => (
                _isPressed ? _palette.SecondaryControlPressed : _isHovered ? _palette.SecondaryControl : Color.Transparent,
                _palette.SubtleBorder,
                _palette.PrimaryText),

            _ => (
                _isPressed ? _palette.SecondaryControlPressed : _isHovered ? _palette.SecondaryControlHover : _palette.SecondaryControl,
                _palette.SubtleBorder,
                _palette.PrimaryText)
        };
    }
}

/// <summary>
/// Rounded single-click sidebar navigation button using 100% isolated per-paint Bitmap rendering.
/// Zero shared BufferedGraphics buffer; mathematically immune to sibling bleed-through or ghosting.
/// </summary>
public sealed class FluentNavButton : Button
{
    private ThemePalette _palette = ThemePalette.Dark;
    private VectorIconKind _iconKind = VectorIconKind.General;
    private bool _isSelected;
    private bool _isHovered;
    private bool _isPressed;

    public FluentNavButton()
    {
        DoubleBuffered = false;
        SetStyle(ControlStyles.OptimizedDoubleBuffer, false);
        SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint | ControlStyles.Opaque | ControlStyles.ResizeRedraw, true);
        FlatStyle = FlatStyle.Flat;
        FlatAppearance.BorderSize = 0;
        Cursor = Cursors.Hand;
        UseVisualStyleBackColor = false;
        AccessibleRole = AccessibleRole.PushButton;
    }

    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public VectorIconKind IconKind
    {
        get => _iconKind;
        set { if (_iconKind == value) return; _iconKind = value; Invalidate(); }
    }

    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public bool IsSelected
    {
        get => _isSelected;
        set { if (_isSelected == value) return; _isSelected = value; Invalidate(); }
    }

    public bool IsHoveredState => _isHovered;

    public void ApplyTheme(ThemePalette palette)
    {
        _palette = palette;
        BackColor = palette.SidebarBackground;
        Invalidate();
    }

    public void SetSimulatedHover(bool hovered)
    {
        if (_isHovered == hovered) return;
        _isHovered = hovered;
        if (!hovered) _isPressed = false;
        Invalidate();
    }

    protected override void OnMouseEnter(EventArgs e) { base.OnMouseEnter(e); if (!_isHovered) { _isHovered = true; Invalidate(); } }
    protected override void OnMouseLeave(EventArgs e) { base.OnMouseLeave(e); if (_isHovered || _isPressed) { _isHovered = false; _isPressed = false; Invalidate(); } }
    protected override void OnMouseDown(MouseEventArgs mevent) { base.OnMouseDown(mevent); if (mevent.Button == MouseButtons.Left && !_isPressed) { _isPressed = true; Invalidate(); } }
    protected override void OnMouseUp(MouseEventArgs mevent) { base.OnMouseUp(mevent); if (_isPressed) { _isPressed = false; Invalidate(); } }
    protected override void OnGotFocus(EventArgs e) { base.OnGotFocus(e); Invalidate(); }
    protected override void OnLostFocus(EventArgs e) { base.OnLostFocus(e); Invalidate(); }

    protected override void OnPaintBackground(PaintEventArgs pevent)
    {
        // Opaque isolated surface clears 100% of ClientRectangle in OnPaint.
    }

    protected override void OnPaint(PaintEventArgs pevent)
    {
        Color sidebarBg = _palette.SidebarBackground;
        FluentDrawing.RenderIsolated(this, pevent.Graphics, sidebarBg, g =>
        {
            float scale = FluentDrawing.DpiScale(this);
            float radius = 9f * scale;
            RectangleF rect = new(1f, 1f, Width - 2.5f, Height - 2.5f);

            Color fill = _isSelected
                ? _palette.NavSelectedBackground
                : _isPressed
                    ? _palette.SecondaryControlPressed
                    : _isHovered
                        ? _palette.NavHoverBackground
                        : Color.Transparent;

            if (fill != Color.Transparent)
            {
                using GraphicsPath path = FluentDrawing.CreateRoundedRectPath(rect, radius);
                using var fillBrush = new SolidBrush(fill);
                g.FillPath(fillBrush, path);
            }

            if (_isSelected)
            {
                float barH = Math.Max(16f * scale, Height * 0.48f);
                float barY = (Height - barH) / 2f;
                using GraphicsPath bar = FluentDrawing.CreateRoundedRectPath(new RectangleF(4f * scale, barY, 3.2f * scale, barH), 1.6f * scale);
                using var accentBrush = new SolidBrush(_palette.PrimaryAccent);
                g.FillPath(accentBrush, bar);
            }

            if (Focused)
            {
                RectangleF focusRect = new(2f, 2f, Width - 4.5f, Height - 4.5f);
                using GraphicsPath focusPath = FluentDrawing.CreateRoundedRectPath(focusRect, Math.Max(2f, radius - 1f));
                using var focusPen = new Pen(_palette.FocusRing, 1.5f);
                g.DrawPath(focusPen, focusPath);
            }

            Color iconColor = _isSelected ? _palette.PrimaryAccent : _palette.SecondaryText;
            Color textColor = _isSelected ? _palette.PrimaryText : _palette.SecondaryText;
            if (_isHovered && !_isSelected)
            {
                textColor = _palette.PrimaryText;
            }

            float iconSize = 16f * scale;
            float iconX = 12f * scale;
            RectangleF iconRect = new(iconX, (Height - iconSize) / 2f, iconSize, iconSize);
            VectorIcons.Draw(g, _iconKind, iconRect, iconColor, 1.6f * scale);

            float textLeft = iconX + iconSize + 9f * scale;
            RectangleF textRect = new(textLeft, 0f, Math.Max(10f, Width - textLeft - 6f), Height);
            using Font drawFont = UiTypography.Create(Font.Size, _isSelected ? FontStyle.Bold : FontStyle.Regular);
            using var textBrush = new SolidBrush(textColor);
            using StringFormat sf = FluentDrawing.CreateTextFormat(StringAlignment.Near);
            g.DrawString(Text, drawFont, textBrush, textRect, sf);
        });
    }
}

/// <summary>
/// Rounded card container with explicit opaque background (no shared BufferedGraphics, no simulated transparency).
/// </summary>
public sealed class FluentCard : Panel
{
    private ThemePalette _palette = ThemePalette.Dark;
    private float _cornerRadius = 14f;

    public FluentCard()
    {
        DoubleBuffered = false;
        SetStyle(ControlStyles.OptimizedDoubleBuffer, false);
        SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint | ControlStyles.ResizeRedraw, true);
        AutoSize = true;
        AutoSizeMode = AutoSizeMode.GrowAndShrink;
        Padding = new Padding(18, 16, 18, 16);
        Margin = new Padding(0, 0, 0, 14);
    }

    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public float CornerRadius
    {
        get => _cornerRadius;
        set { if (Math.Abs(_cornerRadius - value) < 0.01f) return; _cornerRadius = value; Invalidate(); }
    }

    public void ApplyTheme(ThemePalette palette)
    {
        _palette = palette;
        BackColor = palette.CardBackground;
        ForeColor = palette.PrimaryText;
        Invalidate();
    }

    protected override void OnPaintBackground(PaintEventArgs e)
    {
        // Fill strictly with opaque AppBackground around corners, then rounded CardBackground in OnPaint.
        using var clearBrush = new SolidBrush(_palette.AppBackground);
        e.Graphics.FillRectangle(clearBrush, ClientRectangle);
    }

    protected override void OnPaint(PaintEventArgs e)
    {
        Graphics g = e.Graphics;
        GraphicsState saved = g.Save();
        try
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.PixelOffsetMode = PixelOffsetMode.HighQuality;

            using (var clearBrush = new SolidBrush(_palette.AppBackground))
            {
                g.FillRectangle(clearBrush, ClientRectangle);
            }

            float radius = _cornerRadius * FluentDrawing.DpiScale(this);
            RectangleF rect = new(0.5f, 0.5f, Width - 1.5f, Height - 1.5f);

            using GraphicsPath path = FluentDrawing.CreateRoundedRectPath(rect, radius);
            using (var bg = new SolidBrush(_palette.CardBackground))
            {
                g.FillPath(bg, path);
            }
            using (var border = new Pen(_palette.SubtleBorder, 1f))
            {
                g.DrawPath(border, path);
            }
        }
        finally
        {
            g.Restore(saved);
        }
    }
}

public enum PillTone
{
    Success,
    Warning,
    Danger,
    Neutral
}

/// <summary>
/// Pill-shaped live status indicator rendered onto a strictly isolated private Bitmap.
/// </summary>
public sealed class FluentStatusPill : Control
{
    private ThemePalette _palette = ThemePalette.Dark;
    private PillTone _tone = PillTone.Neutral;

    public FluentStatusPill()
    {
        DoubleBuffered = false;
        SetStyle(ControlStyles.OptimizedDoubleBuffer, false);
        SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint | ControlStyles.Opaque | ControlStyles.ResizeRedraw, true);
        AccessibleRole = AccessibleRole.StaticText;
        AutoSize = false;
        Height = 28;
    }

    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public PillTone Tone
    {
        get => _tone;
        set
        {
            if (_tone == value) return;
            _tone = value;
            Invalidate();
        }
    }

    [AllowNull]
    public override string Text
    {
        get => base.Text;
        set
        {
            string next = value ?? string.Empty;
            if (string.Equals(base.Text, next, StringComparison.Ordinal)) return;
            base.Text = next;
            AccessibleName = next;
            RecalculateWidth();
            Invalidate();
        }
    }

    public void ApplyTheme(ThemePalette palette)
    {
        _palette = palette;
        BackColor = FluentDrawing.ResolveOpaqueBackground(this, palette.HeaderBackground);
        RecalculateWidth();
        Invalidate();
    }

    private void RecalculateWidth()
    {
        float scale = FluentDrawing.DpiScale(this);
        Size sz = TextRenderer.MeasureText(Text ?? string.Empty, Font);
        int targetW = sz.Width + (int)Math.Ceiling(34 * scale);
        int targetH = Math.Max(28, (int)Math.Ceiling(sz.Height + 10 * scale));
        if (Width != targetW || Height != targetH)
        {
            Size = new Size(targetW, targetH);
        }
    }

    protected override void OnPaintBackground(PaintEventArgs pevent)
    {
    }

    protected override void OnPaint(PaintEventArgs e)
    {
        Color parentBg = FluentDrawing.ResolveOpaqueBackground(this, _palette.HeaderBackground);
        FluentDrawing.RenderIsolated(this, e.Graphics, parentBg, g =>
        {
            (Color bg, Color border, Color dot, Color fg) = _tone switch
            {
                PillTone.Success => (_palette.PillSuccessBackground, _palette.PillSuccessBorder, _palette.PrimaryAccent, _palette.PrimaryText),
                PillTone.Warning => (_palette.PillWarningBackground, _palette.PillWarningBorder, _palette.Warning, _palette.Warning),
                PillTone.Danger => (_palette.PillDangerBackground, _palette.PillDangerBorder, _palette.Danger, _palette.Danger),
                _ => (_palette.PillNeutralBackground, _palette.PillNeutralBorder, _palette.SecondaryText, _palette.SecondaryText)
            };

            RectangleF rect = new(0.5f, 0.5f, Width - 1.5f, Height - 1.5f);
            float radius = (Height - 2f) / 2f;
            using GraphicsPath path = FluentDrawing.CreateRoundedRectPath(rect, radius);
            using (var fillBrush = new SolidBrush(bg)) g.FillPath(fillBrush, path);
            using (var pen = new Pen(border, 1f)) g.DrawPath(pen, path);

            float scale = FluentDrawing.DpiScale(this);
            float dotSize = 7f * scale;
            float dotX = 11f * scale;
            using (var dotBrush = new SolidBrush(dot))
            {
                g.FillEllipse(dotBrush, dotX, (Height - dotSize) / 2f, dotSize, dotSize);
            }

            float textLeft = dotX + dotSize + 7f * scale;
            RectangleF textRect = new(textLeft, 0f, Math.Max(10f, Width - textLeft - 8f), Height);
            using var textBrush = new SolidBrush(fg);
            using StringFormat sf = FluentDrawing.CreateTextFormat(StringAlignment.Near);
            g.DrawString(Text, Font, textBrush, textRect, sf);
        });
    }
}

/// <summary>
/// Theme-aware owner-drawn ComboBox.
/// </summary>
public sealed class FluentComboBox : ComboBox
{
    private ThemePalette _palette = ThemePalette.Dark;

    public FluentComboBox()
    {
        DropDownStyle = ComboBoxStyle.DropDownList;
        DrawMode = DrawMode.OwnerDrawFixed;
        FlatStyle = FlatStyle.Flat;
        ItemHeight = 28;
        Cursor = Cursors.Hand;
    }

    public void ApplyTheme(ThemePalette palette)
    {
        _palette = palette;
        BackColor = palette.SecondaryControl;
        ForeColor = palette.PrimaryText;
        Invalidate();
    }

    protected override void OnDrawItem(DrawItemEventArgs e)
    {
        if (e.Index < 0 || e.Index >= Items.Count)
        {
            return;
        }

        bool isSelected = (e.State & DrawItemState.Selected) == DrawItemState.Selected;
        bool isComboEdit = (e.State & DrawItemState.ComboBoxEdit) == DrawItemState.ComboBoxEdit;

        Color bg = isComboEdit
            ? _palette.SecondaryControl
            : isSelected
                ? _palette.NavSelectedBackground
                : _palette.CardBackground;
        Color fg = isSelected && !isComboEdit ? _palette.PrimaryAccent : _palette.PrimaryText;

        using (var brush = new SolidBrush(bg))
        {
            e.Graphics.FillRectangle(brush, e.Bounds);
        }

        string text = GetItemText(Items[e.Index]) ?? string.Empty;
        Rectangle textRect = new(e.Bounds.X + 8, e.Bounds.Y, Math.Max(10, e.Bounds.Width - 16), e.Bounds.Height);
        TextRenderer.DrawText(e.Graphics, text, Font, textRect, fg, TextFormatFlags.VerticalCenter | TextFormatFlags.Left | TextFormatFlags.EndEllipsis);
    }
}

/// <summary>
/// Accessible WinForms toggle switch backed by an isolated pill glyph + native auto-wrapping Label.
/// Guarantees natural multiline wrapping in Spanish and English at every DPI without truncation.
/// </summary>
public sealed class FluentToggleSwitch : TableLayoutPanel
{
    private readonly TogglePillGlyph _glyph;
    private readonly Label _label;
    private ThemePalette _palette = ThemePalette.Dark;
    private bool _checked;
    private bool _isInteractive = true;

    public event EventHandler? CheckedChanged;

    public FluentToggleSwitch()
    {
        DoubleBuffered = false;
        SetStyle(ControlStyles.OptimizedDoubleBuffer, false);
        AutoSize = true;
        AutoSizeMode = AutoSizeMode.GrowAndShrink;
        ColumnCount = 2;
        RowCount = 1;
        Margin = new Padding(0, 4, 0, 6);
        Padding = new Padding(0);
        AccessibleRole = AccessibleRole.CheckButton;

        ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100f));

        _glyph = new TogglePillGlyph
        {
            Size = new Size(44, 24),
            Margin = new Padding(0, 2, 10, 0)
        };
        _label = new Label
        {
            AutoSize = true,
            Dock = DockStyle.Fill,
            Margin = new Padding(0, 3, 0, 2),
            Font = UiTypography.Create(9.25f, FontStyle.Regular)
        };

        _glyph.Click += (_, _) => ToggleIfEnabled();
        _label.Click += (_, _) => ToggleIfEnabled();

        Controls.Add(_glyph, 0, 0);
        Controls.Add(_label, 1, 0);
    }

    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public bool IsInteractive
    {
        get => _isInteractive;
        set
        {
            if (_isInteractive == value) return;
            _isInteractive = value;
            Cursor = value ? Cursors.Hand : Cursors.Default;
            _glyph.Cursor = Cursor;
            _label.Cursor = Cursor;
            ApplyTheme(_palette);
        }
    }

    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public bool Checked
    {
        get => _checked;
        set
        {
            if (_checked == value) return;
            _checked = value;
            _glyph.IsChecked = value;
            CheckedChanged?.Invoke(this, EventArgs.Empty);
        }
    }

    [AllowNull]
    public override string Text
    {
        get => _label.Text;
        set
        {
            string next = value ?? string.Empty;
            _label.Text = next;
            AccessibleName = next;
            _glyph.AccessibleName = next;
        }
    }

    public void SetMaxTextWidth(int maxTotalWidth)
    {
        int availLabelW = Math.Max(140, maxTotalWidth - 60);
        _label.MaximumSize = new Size(availLabelW, 0);
    }

    public void RecalculateWrappedHeight()
    {
        SetMaxTextWidth(Width > 120 ? Width : 480);
    }

    public void ApplyTheme(ThemePalette palette)
    {
        _palette = palette;
        bool active = Enabled && _isInteractive;
        BackColor = palette.CardBackground;
        _label.BackColor = palette.CardBackground;
        _label.ForeColor = active ? palette.PrimaryText : palette.SecondaryText;
        _glyph.ApplyTheme(palette, active);
    }

    protected override void OnEnabledChanged(EventArgs e)
    {
        base.OnEnabledChanged(e);
        bool active = Enabled && _isInteractive;
        Cursor = active ? Cursors.Hand : Cursors.Default;
        _glyph.Cursor = Cursor;
        _label.Cursor = Cursor;
        ApplyTheme(_palette);
    }

    private void ToggleIfEnabled()
    {
        if (!Enabled || !_isInteractive) return;
        Checked = !Checked;
    }

    private sealed class TogglePillGlyph : Control
    {
        private ThemePalette _palette = ThemePalette.Dark;
        private bool _isChecked;
        private bool _isEnabledVisual;

        public TogglePillGlyph()
        {
            DoubleBuffered = false;
            SetStyle(ControlStyles.OptimizedDoubleBuffer, false);
            SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint | ControlStyles.Opaque | ControlStyles.ResizeRedraw, true);
            AccessibleRole = AccessibleRole.CheckButton;
        }

        [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
        public bool IsChecked
        {
            get => _isChecked;
            set { if (_isChecked == value) return; _isChecked = value; Invalidate(); }
        }

        public void ApplyTheme(ThemePalette palette, bool enabledVisual)
        {
            _palette = palette;
            _isEnabledVisual = enabledVisual;
            BackColor = palette.CardBackground;
            Invalidate();
        }

        protected override void OnPaintBackground(PaintEventArgs pevent)
        {
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            FluentDrawing.RenderIsolated(this, e.Graphics, _palette.CardBackground, g =>
            {
                float scale = FluentDrawing.DpiScale(this);
                float trackW = Math.Min(Width - 4f, 38f * scale);
                float trackH = Math.Min(Height - 4f, 20f * scale);
                float trackY = (Height - trackH) / 2f;
                RectangleF trackRect = new(2f, trackY, trackW, trackH);

                Color trackFill = !_isEnabledVisual
                    ? _palette.DisabledBackground
                    : _isChecked ? _palette.PrimaryAccent : _palette.SecondaryControl;
                Color trackBorder = !_isEnabledVisual
                    ? _palette.SubtleBorder
                    : _isChecked ? _palette.PrimaryAccent : _palette.SubtleBorder;

                using (GraphicsPath trackPath = FluentDrawing.CreateRoundedRectPath(trackRect, trackH / 2f))
                {
                    using var fillBrush = new SolidBrush(trackFill);
                    g.FillPath(fillBrush, trackPath);
                    using var pen = new Pen(trackBorder, 1f);
                    g.DrawPath(pen, trackPath);
                }

                float thumbD = trackH - 6f;
                float thumbX = _isChecked ? trackRect.Right - thumbD - 3f : trackRect.Left + 3f;
                float thumbY = trackY + 3f;
                Color thumbColor = !_isEnabledVisual
                    ? _palette.DisabledText
                    : _isChecked ? _palette.PrimaryAccentForeground : _palette.PrimaryText;
                using var thumbBrush = new SolidBrush(thumbColor);
                g.FillEllipse(thumbBrush, thumbX, thumbY, thumbD, thumbD);
            });
        }
    }
}

/// <summary>
/// Rounded informational or warning callout panel with explicit opaque background and vector icon.
/// </summary>
public sealed class FluentInfoPanel : Panel
{
    private ThemePalette _palette = ThemePalette.Dark;
    private VectorIconKind _iconKind = VectorIconKind.Info;
    private bool _isWarning;
    private readonly Label _textLabel;

    public FluentInfoPanel()
    {
        DoubleBuffered = false;
        SetStyle(ControlStyles.OptimizedDoubleBuffer, false);
        SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint | ControlStyles.ResizeRedraw, true);
        AutoSize = true;
        AutoSizeMode = AutoSizeMode.GrowAndShrink;
        Padding = new Padding(40, 12, 14, 12);
        Margin = new Padding(0, 8, 0, 4);

        _textLabel = new Label
        {
            Dock = DockStyle.Fill,
            AutoSize = true,
            Font = UiTypography.Create(9f, FontStyle.Regular)
        };
        Controls.Add(_textLabel);
    }

    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public VectorIconKind IconKind
    {
        get => _iconKind;
        set { if (_iconKind == value) return; _iconKind = value; Invalidate(); }
    }

    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public bool IsWarning
    {
        get => _isWarning;
        set { if (_isWarning == value) return; _isWarning = value; ApplyTheme(_palette); }
    }

    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public string Message
    {
        get => _textLabel.Text;
        set
        {
            if (string.Equals(_textLabel.Text, value, StringComparison.Ordinal)) return;
            _textLabel.Text = value;
            AccessibleName = value;
        }
    }

    public void SetMaxTextWidth(int maxWidth)
    {
        _textLabel.MaximumSize = new Size(Math.Max(160, maxWidth - Padding.Horizontal), 0);
    }

    public void ApplyTheme(ThemePalette palette)
    {
        _palette = palette;
        Color bg = _isWarning ? palette.WarningBackground : palette.InfoBackground;
        BackColor = bg;
        _textLabel.BackColor = bg;
        _textLabel.ForeColor = _isWarning ? palette.Warning : palette.SecondaryText;
        Invalidate();
    }

    protected override void OnPaintBackground(PaintEventArgs e)
    {
        using var clearBrush = new SolidBrush(_palette.CardBackground);
        e.Graphics.FillRectangle(clearBrush, ClientRectangle);
    }

    protected override void OnPaint(PaintEventArgs e)
    {
        Graphics g = e.Graphics;
        GraphicsState saved = g.Save();
        try
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.PixelOffsetMode = PixelOffsetMode.HighQuality;

            using (var clearBrush = new SolidBrush(_palette.CardBackground))
            {
                g.FillRectangle(clearBrush, ClientRectangle);
            }

            float scale = FluentDrawing.DpiScale(this);
            RectangleF rect = new(0.5f, 0.5f, Width - 1.5f, Height - 1.5f);
            using GraphicsPath path = FluentDrawing.CreateRoundedRectPath(rect, 10f * scale);
            Color bg = _isWarning ? _palette.WarningBackground : _palette.InfoBackground;
            Color border = _isWarning ? _palette.WarningBorder : _palette.InfoBorder;
            Color iconColor = _isWarning ? _palette.Warning : _palette.PrimaryAccent;

            using (var bgBrush = new SolidBrush(bg)) g.FillPath(bgBrush, path);
            using (var pen = new Pen(border, 1f)) g.DrawPath(pen, path);

            float iconSize = 17f * scale;
            RectangleF iconRect = new(13f * scale, 12f * scale, iconSize, iconSize);
            VectorIcons.Draw(g, _iconKind, iconRect, iconColor, 1.6f * scale);
        }
        finally
        {
            g.Restore(saved);
        }
    }
}

/// <summary>
/// Section heading with vector icon rendered onto a strictly isolated private Bitmap.
/// </summary>
public sealed class FluentSectionHeading : Control
{
    private ThemePalette _palette = ThemePalette.Dark;
    private VectorIconKind _iconKind = VectorIconKind.None;

    public FluentSectionHeading()
    {
        DoubleBuffered = false;
        SetStyle(ControlStyles.OptimizedDoubleBuffer, false);
        SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint | ControlStyles.Opaque | ControlStyles.ResizeRedraw, true);
        Height = 28;
        Margin = new Padding(0, 0, 0, 10);
        AccessibleRole = AccessibleRole.StaticText;
    }

    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)]
    public VectorIconKind IconKind
    {
        get => _iconKind;
        set { if (_iconKind == value) return; _iconKind = value; Invalidate(); }
    }

    [AllowNull]
    public override string Text
    {
        get => base.Text;
        set
        {
            string next = value ?? string.Empty;
            if (string.Equals(base.Text, next, StringComparison.Ordinal)) return;
            base.Text = next;
            AccessibleName = next;
            Invalidate();
        }
    }

    public void ApplyTheme(ThemePalette palette)
    {
        _palette = palette;
        BackColor = palette.CardBackground;
        ForeColor = palette.PrimaryText;
        Invalidate();
    }

    protected override void OnPaintBackground(PaintEventArgs pevent)
    {
    }

    protected override void OnPaint(PaintEventArgs e)
    {
        FluentDrawing.RenderIsolated(this, e.Graphics, _palette.CardBackground, g =>
        {
            float scale = FluentDrawing.DpiScale(this);
            float textLeft = 0f;
            if (_iconKind != VectorIconKind.None)
            {
                float iconSize = 17f * scale;
                RectangleF iconRect = new(0f, (Height - iconSize) / 2f, iconSize, iconSize);
                VectorIcons.Draw(g, _iconKind, iconRect, _palette.PrimaryAccent, 1.65f * scale);
                textLeft = iconSize + 8f * scale;
            }

            RectangleF textRect = new(textLeft, 0f, Math.Max(10f, Width - textLeft), Height);
            using var textBrush = new SolidBrush(_palette.PrimaryText);
            using StringFormat sf = FluentDrawing.CreateTextFormat(StringAlignment.Near);
            g.DrawString(Text, Font, textBrush, textRect, sf);
        });
    }
}

/// <summary>
/// Responsive segmented selector built from accessible FluentButton items with explicit opaque background.
/// </summary>
public sealed class FluentSegmentedSelector : FlowLayoutPanel
{
    private readonly List<(string Key, FluentButton Button)> _items = new();
    private ThemePalette _palette = ThemePalette.Dark;
    private string? _selectedKey;

    public event EventHandler<string>? SelectionChanged;

    public FluentSegmentedSelector()
    {
        FlowDirection = FlowDirection.LeftToRight;
        WrapContents = true;
        AutoSize = true;
        AutoSizeMode = AutoSizeMode.GrowAndShrink;
        Margin = new Padding(0, 4, 0, 8);
    }

    public string? SelectedKey => _selectedKey;

    public void SetOptions(IEnumerable<(string Key, string Label)> options)
    {
        SuspendLayout();
        foreach (var (_, btn) in _items)
        {
            Controls.Remove(btn);
            btn.Dispose();
        }
        _items.Clear();

        foreach (var (key, label) in options)
        {
            string capturedKey = key;
            var btn = new FluentButton
            {
                Text = label,
                AccessibleName = label,
                Kind = FluentButtonKind.Secondary,
                CornerRadius = 9f,
                Font = UiTypography.Create(9.25f, FontStyle.Regular),
                AutoSize = true,
                MinimumSize = new Size(88, 36),
                Padding = new Padding(8, 0, 8, 0),
                Margin = new Padding(0, 0, 8, 8)
            };
            btn.Click += (_, _) => SelectKey(capturedKey, raiseEvent: true);
            btn.ApplyTheme(_palette);
            _items.Add((capturedKey, btn));
            Controls.Add(btn);
        }

        UpdateSelectionVisuals();
        ResumeLayout(true);
    }

    public void UpdateLabels(Func<string, string> labelResolver)
    {
        foreach (var (key, btn) in _items)
        {
            string label = labelResolver(key);
            btn.Text = label;
            btn.AccessibleName = label;
        }
    }

    public void SelectKey(string key, bool raiseEvent = false)
    {
        if (string.Equals(_selectedKey, key, StringComparison.Ordinal))
        {
            return;
        }
        _selectedKey = key;
        UpdateSelectionVisuals();
        if (raiseEvent)
        {
            SelectionChanged?.Invoke(this, key);
        }
    }

    public void ApplyTheme(ThemePalette palette)
    {
        _palette = palette;
        BackColor = palette.CardBackground;
        foreach (var (_, btn) in _items)
        {
            btn.ApplyTheme(palette);
        }
        UpdateSelectionVisuals();
    }

    private void UpdateSelectionVisuals()
    {
        foreach (var (key, btn) in _items)
        {
            btn.IsSelected = string.Equals(key, _selectedKey, StringComparison.Ordinal);
        }
    }
}
