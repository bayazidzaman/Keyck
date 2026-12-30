using Keyck.Protocol;

namespace Keyck.Pc.UI;

/// <summary>
/// Minimal, click-through, non-activating translucent bar along the crossing edge.
/// Gives subtle visual feedback during upper-middle edge push (blue) or when
/// Double-Bump #1 is registered (green) — zero popups, zero sound, zero focus stealing.
/// </summary>
internal sealed class EdgeGlowIndicator : Form
{
    private const int BarThickness = 8;
    private const int BarLength = 200;
    private const int WS_EX_LAYERED = 0x00080000;
    private const int WS_EX_TRANSPARENT = 0x00000020;
    private const int WS_EX_NOACTIVATE = 0x08000000;
    private const int WS_EX_TOOLWINDOW = 0x00000080;

    private static readonly Color PushColor = Color.FromArgb(91, 168, 255);
    private static readonly Color BumpColor = Color.FromArgb(124, 232, 164);

    private readonly System.Windows.Forms.Timer _hideTimer;

    public EdgeGlowIndicator()
    {
        FormBorderStyle = FormBorderStyle.None;
        ShowInTaskbar = false;
        TopMost = true;
        StartPosition = FormStartPosition.Manual;
        BackColor = PushColor;
        Opacity = 0.75;
        Size = new Size(BarThickness, BarLength);

        _hideTimer = new System.Windows.Forms.Timer { Interval = 650 };
        _hideTimer.Tick += (_, _) => HideGlow();
    }

    protected override bool ShowWithoutActivation => true;

    protected override CreateParams CreateParams
    {
        get
        {
            var cp = base.CreateParams;
            cp.ExStyle |= WS_EX_LAYERED | WS_EX_TRANSPARENT | WS_EX_NOACTIVATE | WS_EX_TOOLWINDOW;
            return cp;
        }
    }

    public void ShowStage(ScreenEdge edge, int anchorX, int anchorY, Rectangle monitorBounds, int stage)
    {
        if (IsDisposed) return;
        if (stage <= 0)
        {
            HideGlow();
            return;
        }

        BackColor = stage >= 2 ? BumpColor : PushColor;
        Opacity = stage >= 2 ? 0.90 : 0.60;

        int x, y, w, h;
        if (edge is ScreenEdge.Left or ScreenEdge.Right)
        {
            w = BarThickness;
            h = BarLength;
            x = edge == ScreenEdge.Left ? monitorBounds.Left : monitorBounds.Right - BarThickness;
            y = Math.Clamp(anchorY - h / 2, monitorBounds.Top, monitorBounds.Bottom - h);
        }
        else
        {
            w = BarLength;
            h = BarThickness;
            x = Math.Clamp(anchorX - w / 2, monitorBounds.Left, monitorBounds.Right - w);
            y = edge == ScreenEdge.Top ? monitorBounds.Top : monitorBounds.Bottom - BarThickness;
        }

        SetBounds(x, y, w, h);
        if (!Visible) Show();
        _hideTimer.Stop();
        _hideTimer.Interval = stage >= 2 ? 650 : 320;
        _hideTimer.Start();
    }

    public void HideGlow()
    {
        if (IsDisposed) return;
        _hideTimer.Stop();
        if (Visible) Hide();
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing)
        {
            _hideTimer.Stop();
            _hideTimer.Dispose();
        }
        base.Dispose(disposing);
    }
}
