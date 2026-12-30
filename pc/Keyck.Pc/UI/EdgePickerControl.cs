using System.Drawing.Drawing2D;
using Keyck.Protocol;

namespace Keyck.Pc.UI;

/// <summary>
/// Interactive visual Monitor ↔ Phone placement control.
/// Click any of the 4 phone slots (Left, Right, Top, Bottom) around the monitor.
/// </summary>
internal sealed class EdgePickerControl : Control
{
    public event Action<ScreenEdge>? EdgeChanged;

    private ScreenEdge _selected = ScreenEdge.Right;
    private ScreenEdge? _hovered;

    private readonly Dictionary<ScreenEdge, Rectangle> _slotRects = new();
    private Rectangle _monitorRect;

    public ScreenEdge SelectedEdge
    {
        get => _selected;
        set
        {
            if (_selected == value) return;
            _selected = value;
            Invalidate();
        }
    }

    public EdgePickerControl()
    {
        DoubleBuffered = true;
        SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.UserPaint | ControlStyles.OptimizedDoubleBuffer, true);
        Cursor = Cursors.Hand;
        Height = 166;
        BackColor = Color.FromArgb(23, 28, 38);
    }

    private void ComputeLayout()
    {
        int cx = Width / 2;
        int cy = Height / 2;

        int monW = Math.Min(156, Math.Max(110, Width / 3));
        int monH = 66;
        _monitorRect = new Rectangle(cx - monW / 2, cy - monH / 2, monW, monH);

        int gap = 12;
        int sidePhoneW = 30;
        int sidePhoneH = 56;
        int horizPhoneW = 62;
        int horizPhoneH = 26;

        _slotRects[ScreenEdge.Left] = new Rectangle(_monitorRect.Left - gap - sidePhoneW, cy - sidePhoneH / 2, sidePhoneW, sidePhoneH);
        _slotRects[ScreenEdge.Right] = new Rectangle(_monitorRect.Right + gap, cy - sidePhoneH / 2, sidePhoneW, sidePhoneH);
        _slotRects[ScreenEdge.Top] = new Rectangle(cx - horizPhoneW / 2, _monitorRect.Top - gap - horizPhoneH, horizPhoneW, horizPhoneH);
        _slotRects[ScreenEdge.Bottom] = new Rectangle(cx - horizPhoneW / 2, _monitorRect.Bottom + gap, horizPhoneW, horizPhoneH);
    }

    protected override void OnResize(EventArgs e)
    {
        base.OnResize(e);
        ComputeLayout();
        Invalidate();
    }

    protected override void OnMouseMove(MouseEventArgs e)
    {
        base.OnMouseMove(e);
        ScreenEdge? hit = HitTest(e.Location);
        if (hit != _hovered)
        {
            _hovered = hit;
            Cursor = hit.HasValue ? Cursors.Hand : Cursors.Default;
            Invalidate();
        }
    }

    protected override void OnMouseLeave(EventArgs e)
    {
        base.OnMouseLeave(e);
        _hovered = null;
        Invalidate();
    }

    protected override void OnMouseClick(MouseEventArgs e)
    {
        base.OnMouseClick(e);
        ScreenEdge? hit = HitTest(e.Location);
        if (hit.HasValue && hit.Value != _selected)
        {
            _selected = hit.Value;
            Invalidate();
            EdgeChanged?.Invoke(_selected);
        }
    }

    private ScreenEdge? HitTest(Point pt)
    {
        foreach (var kv in _slotRects)
        {
            if (Rectangle.Inflate(kv.Value, 6, 6).Contains(pt))
                return kv.Key;
        }
        return null;
    }

    protected override void OnPaint(PaintEventArgs e)
    {
        ComputeLayout();
        var g = e.Graphics;
        g.SmoothingMode = SmoothingMode.AntiAlias;
        g.Clear(BackColor);

        // Draw monitor in center
        using (var path = RoundRect(_monitorRect, 10))
        using (var fill = new SolidBrush(Color.FromArgb(36, 45, 62)))
        using (var border = new Pen(Color.FromArgb(91, 168, 255), 1.8f))
        {
            g.FillPath(fill, path);
            g.DrawPath(border, path);
        }
        using (var font = new Font("Segoe UI", 9f, FontStyle.Bold))
        using (var textBrush = new SolidBrush(Color.FromArgb(225, 234, 248)))
        {
            var sf = new StringFormat { Alignment = StringAlignment.Center, LineAlignment = StringAlignment.Center };
            g.DrawString("PC Monitor", font, textBrush, _monitorRect, sf);
        }

        // Draw 4 clickable phone slots
        foreach (var kv in _slotRects)
        {
            bool active = kv.Key == _selected;
            bool hover = kv.Key == _hovered;
            var r = kv.Value;

            Color bg = active
                ? Color.FromArgb(40, 124, 232, 164)
                : hover ? Color.FromArgb(46, 56, 74) : Color.FromArgb(30, 36, 48);
            Color stroke = active
                ? Color.FromArgb(124, 232, 164)
                : hover ? Color.FromArgb(140, 165, 200) : Color.FromArgb(62, 74, 96);

            using (var path = RoundRect(r, 7))
            using (var fill = new SolidBrush(bg))
            using (var pen = new Pen(stroke, active ? 2.2f : 1.2f))
            {
                g.FillPath(fill, path);
                g.DrawPath(pen, path);
            }

            if (active)
            {
                DrawCrossingIndicator(g, kv.Key, r);
            }

            // Tiny label on the outside edge of the slot
            string lbl = kv.Key.ToString();
            using var lfont = new Font("Segoe UI", 7.8f, active ? FontStyle.Bold : FontStyle.Regular);
            using var lb = new SolidBrush(active ? Color.FromArgb(124, 232, 164) : Color.FromArgb(135, 150, 172));
            var sf = new StringFormat { Alignment = StringAlignment.Center, LineAlignment = StringAlignment.Center };
            Rectangle lr = kv.Key switch
            {
                ScreenEdge.Left => new Rectangle(r.Left - 52, r.Top, 48, r.Height),
                ScreenEdge.Right => new Rectangle(r.Right + 4, r.Top, 48, r.Height),
                ScreenEdge.Top => new Rectangle(r.Left - 20, r.Top - 18, r.Width + 40, 16),
                _ => new Rectangle(r.Left - 20, r.Bottom + 2, r.Width + 40, 16)
            };
            g.DrawString(lbl, lfont, lb, lr, sf);
        }
    }

    private void DrawCrossingIndicator(Graphics g, ScreenEdge edge, Rectangle phone)
    {
        using var pen = new Pen(Color.FromArgb(124, 232, 164), 2.2f);
        PointF p1, p2;
        switch (edge)
        {
            case ScreenEdge.Right:
                p1 = new PointF(_monitorRect.Right - 1, _monitorRect.Top + _monitorRect.Height / 2f);
                p2 = new PointF(phone.Left + 1, phone.Top + phone.Height / 2f);
                break;
            case ScreenEdge.Left:
                p1 = new PointF(_monitorRect.Left + 1, _monitorRect.Top + _monitorRect.Height / 2f);
                p2 = new PointF(phone.Right - 1, phone.Top + phone.Height / 2f);
                break;
            case ScreenEdge.Top:
                p1 = new PointF(_monitorRect.Left + _monitorRect.Width / 2f, _monitorRect.Top + 1);
                p2 = new PointF(phone.Left + phone.Width / 2f, phone.Bottom - 1);
                break;
            default:
                p1 = new PointF(_monitorRect.Left + _monitorRect.Width / 2f, _monitorRect.Bottom - 1);
                p2 = new PointF(phone.Left + phone.Width / 2f, phone.Top + 1);
                break;
        }
        g.DrawLine(pen, p1, p2);
    }

    private static GraphicsPath RoundRect(Rectangle rect, int radius)
    {
        int d = radius * 2;
        var path = new GraphicsPath();
        path.AddArc(rect.X, rect.Y, d, d, 180, 90);
        path.AddArc(rect.Right - d, rect.Y, d, d, 270, 90);
        path.AddArc(rect.Right - d, rect.Bottom - d, d, d, 0, 90);
        path.AddArc(rect.X, rect.Bottom - d, d, d, 90, 90);
        path.CloseFigure();
        return path;
    }
}
