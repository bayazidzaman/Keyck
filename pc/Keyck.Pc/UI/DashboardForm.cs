using System.Drawing.Drawing2D;
using Keyck.Pc.Config;
using Keyck.Pc.Core;
using Keyck.Pc.Net;
using Keyck.Protocol;

namespace Keyck.Pc.UI;

internal sealed class DashboardForm : Form
{
    private readonly AppConfig _config;
    private readonly TlsTransportClient _client;
    private readonly Action _openPairing;

    private readonly Label _statusDot;
    private readonly Label _statusText;
    private readonly Label _deviceText;
    private readonly Button _connectBtn;
    private readonly Button _pairBtn;
    private readonly Button _unpairBtn;
    private readonly int _connInnerW;
    private readonly EdgePickerControl _edgePicker;

    private readonly Label _speedVal;
    private readonly Label _accelVal;
    private readonly Label _thresholdVal;
    private readonly TrackBar _accelSlider;
    private readonly TextBox _manualIpBox;
    private readonly NumericUpDown _portBox;

    private static readonly Color BgCanvas = Color.FromArgb(15, 18, 24);
    private static readonly Color BgCard = Color.FromArgb(23, 28, 38);
    private static readonly Color TextPrimary = Color.FromArgb(236, 241, 248);
    private static readonly Color TextMuted = Color.FromArgb(152, 165, 186);
    private static readonly Color AccentGreen = Color.FromArgb(124, 232, 164);
    private static readonly Color AccentBlue = Color.FromArgb(91, 168, 255);
    private static readonly Color AccentAmber = Color.FromArgb(255, 184, 108);

    public DashboardForm(AppConfig config, TlsTransportClient client, EdgeStateMachine stateMachine,
        Action openPairing, string initialStatus, ControlState initialState)
    {
        _config = config;
        _client = client;
        _openPairing = openPairing;

        Text = "Keyck";
        Icon = TrayController.LoadAppIcon();
        FormBorderStyle = FormBorderStyle.FixedSingle;
        MaximizeBox = false;
        StartPosition = FormStartPosition.CenterScreen;
        BackColor = BgCanvas;
        ForeColor = TextPrimary;
        ClientSize = new Size(820, 466);
        Font = new Font("Segoe UI", 9.5f);

        var root = new Panel
        {
            Dock = DockStyle.Fill,
            AutoScroll = false,
            BackColor = BgCanvas
        };

        int marginX = 20;
        int colGap = 18;
        int colW = 381; // 20 + 381 + 18 + 381 + 20 = 820
        int rightX = marginX + colW + colGap;

        // Title bar (full width)
        var title = new Label
        {
            Text = "Keyck",
            Font = new Font("Segoe UI", 20f, FontStyle.Bold),
            ForeColor = TextPrimary,
            AutoSize = true,
            Location = new Point(marginX, 12)
        };
        var subtitle = new Label
        {
            Text = "Wireless PC ↔ Android mouse & keyboard",
            UseMnemonic = false,
            Font = new Font("Segoe UI", 9f),
            ForeColor = TextMuted,
            AutoSize = true,
            Location = new Point(marginX + 102, 24)
        };
        var tlsBadge = new Label
        {
            Text = "TLS 1.3",
            Font = new Font("Segoe UI", 8f, FontStyle.Bold),
            ForeColor = AccentGreen,
            BackColor = Color.FromArgb(26, 48, 38),
            AutoSize = false,
            Size = new Size(62, 24),
            TextAlign = ContentAlignment.MiddleCenter,
            Location = new Point(ClientSize.Width - marginX - 62, 20)
        };
        root.Controls.AddRange(new Control[] { title, subtitle, tlsBadge });

        int topRowY = 64;

        // --- LEFT CARD 1: Connection & Pairing ---
        var connCard = MakeCard(marginX, topRowY, colW, 118);
        _statusDot = new Label
        {
            Text = "●",
            Font = new Font("Segoe UI", 12f),
            AutoSize = true,
            Location = new Point(14, 14)
        };
        _statusText = new Label
        {
            Font = new Font("Segoe UI", 10f, FontStyle.Bold),
            ForeColor = TextPrimary,
            AutoSize = false,
            Size = new Size(colW - 52, 22),
            Location = new Point(36, 16)
        };
        _deviceText = new Label
        {
            Font = new Font("Segoe UI", 9f),
            ForeColor = TextMuted,
            AutoSize = false,
            Size = new Size(colW - 36, 20),
            Location = new Point(18, 42)
        };
        _connInnerW = colW - 36;
        _connectBtn = MakeButton("Connect now", Color.FromArgb(43, 86, 140), 18, 72, _connInnerW, 32);
        _connectBtn.Click += (_, _) => _client.TriggerReconnectNow();
        _pairBtn = MakeButton("Pair Phone (QR)", Color.FromArgb(30, 127, 79), 18, 72, _connInnerW, 32);
        _pairBtn.Click += (_, _) => _openPairing();
        _unpairBtn = MakeButton("Unpair", Color.FromArgb(115, 42, 46), 18, 72, _connInnerW, 32);
        _unpairBtn.Click += (_, _) =>
        {
            var confirm = MessageBox.Show(
                "Unpair this phone? You will need to scan a QR code to connect again.",
                "Unpair Phone",
                MessageBoxButtons.YesNo,
                MessageBoxIcon.Warning);
            if (confirm != DialogResult.Yes) return;
            _client.Unpair();
            RefreshPairingButtons();
        };
        connCard.Controls.AddRange(new Control[] { _statusDot, _statusText, _deviceText, _connectBtn, _pairBtn, _unpairBtn });
        root.Controls.Add(connCard);

        // --- LEFT CARD 2: Visual Monitor ↔ Phone Edge Picker ---
        var edgeCard = MakeCard(marginX, topRowY + 132, colW, 214);
        var edgeTitle = new Label
        {
            Text = "Phone position (click a side)",
            Font = new Font("Segoe UI", 9.5f, FontStyle.Bold),
            ForeColor = TextPrimary,
            AutoSize = true,
            Location = new Point(16, 12)
        };
        _edgePicker = new EdgePickerControl
        {
            Location = new Point(10, 34),
            Size = new Size(colW - 20, 170),
            SelectedEdge = config.Edge
        };
        _edgePicker.EdgeChanged += edge =>
        {
            _config.Edge = edge;
            _config.Save();
        };
        edgeCard.Controls.AddRange(new Control[] { edgeTitle, _edgePicker });
        root.Controls.Add(edgeCard);

        // --- RIGHT CARD 3: Mouse Feel (Live sliders, no wheel-hover changes!) ---
        var feelCard = MakeCard(rightX, topRowY, colW, 224);
        var feelTitle = new Label
        {
            Text = "Mouse feel (changes apply live)",
            Font = new Font("Segoe UI", 9.5f, FontStyle.Bold),
            ForeColor = TextPrimary,
            AutoSize = true,
            Location = new Point(16, 12)
        };
        feelCard.Controls.Add(feelTitle);

        // Speed slider (0.5x .. 5.0x)
        int speedTick = (int)Math.Round(Math.Clamp(config.MouseSpeed, 0.5, 5.0) * 10);
        var speedLbl = MakeRowLabel("Mouse speed", 16, 38);
        _speedVal = MakeValueLabel($"{speedTick / 10.0:0.0}x", colW - 96, 38);
        var speedSlider = new NoWheelTrackBar
        {
            Minimum = 5, Maximum = 50, TickFrequency = 5, Value = speedTick,
            AutoSize = false, Size = new Size(colW - 32, 26), Location = new Point(14, 58),
            BackColor = BgCard
        };
        speedSlider.Scroll += (_, _) =>
        {
            double v = speedSlider.Value / 10.0;
            _speedVal.Text = $"{v:0.0}x";
            _config.MouseSpeed = v;
            _config.Save();
        };

        // Acceleration toggle + curve slider
        var accelCheck = new CheckBox
        {
            Text = "Pointer acceleration (like Windows)",
            Checked = config.MouseAccelEnabled,
            AutoSize = true,
            ForeColor = TextPrimary,
            Location = new Point(16, 90)
        };
        int accelTick = (int)Math.Round(Math.Clamp(config.MouseAccelStrength, 0.0, 1.0) * 100);
        _accelVal = MakeValueLabel(config.MouseAccelEnabled ? $"{accelTick / 100.0:0.00}" : "Off", colW - 96, 91);
        _accelSlider = new NoWheelTrackBar
        {
            Minimum = 0, Maximum = 100, TickFrequency = 10, Value = accelTick,
            Enabled = config.MouseAccelEnabled,
            AutoSize = false, Size = new Size(colW - 32, 26), Location = new Point(14, 112),
            BackColor = BgCard
        };
        accelCheck.CheckedChanged += (_, _) =>
        {
            _config.MouseAccelEnabled = accelCheck.Checked;
            _accelSlider.Enabled = accelCheck.Checked;
            _accelVal.Text = accelCheck.Checked ? $"{_accelSlider.Value / 100.0:0.00}" : "Off";
            _config.Save();
        };
        _accelSlider.Scroll += (_, _) =>
        {
            double v = _accelSlider.Value / 100.0;
            _accelVal.Text = $"{v:0.00}";
            _config.MouseAccelStrength = v;
            _config.Save();
        };

        // Non-linear symmetric edge resistance slider (0=Zero, 1..99=Push+Dwell, 100=Double-Bump)
        int sliderPos = ThresholdToSlider(config.EdgePushThresholdPx);
        var threshLbl = MakeRowLabel("Edge resistance (both sides)", 16, 146);
        _thresholdVal = MakeValueLabel(FormatResistance(config.EdgePushThresholdPx), colW - 156, 146, 140);
        var threshSlider = new NoWheelTrackBar
        {
            Minimum = 0, Maximum = 100, TickFrequency = 10, Value = sliderPos,
            AutoSize = false, Size = new Size(colW - 32, 26), Location = new Point(14, 168),
            BackColor = BgCard
        };
        var threshHint = new Label
        {
            Text = "0 = instant  ·  Middle = push + hold  ·  Max = double-bump",
            Font = new Font("Segoe UI", 8f),
            ForeColor = TextMuted,
            AutoSize = true,
            Location = new Point(16, 198)
        };
        threshSlider.Scroll += (_, _) =>
        {
            int px = SliderToThreshold(threshSlider.Value);
            _thresholdVal.Text = FormatResistance(px);
            _config.EdgePushThresholdPx = px;
            _config.Save();
        };

        feelCard.Controls.AddRange(new Control[]
        {
            speedLbl, _speedVal, speedSlider,
            accelCheck, _accelVal, _accelSlider,
            threshLbl, _thresholdVal, threshSlider, threshHint
        });
        root.Controls.Add(feelCard);

        // --- RIGHT CARD 4: System & Comfort ---
        var sysCard = MakeCard(rightX, topRowY + 236, colW, 110);
        var autoStartCheck = new CheckBox
        {
            Text = "Start Keyck automatically with Windows",
            Checked = config.StartWithWindows,
            AutoSize = true,
            ForeColor = TextPrimary,
            Location = new Point(16, 11)
        };
        autoStartCheck.CheckedChanged += (_, _) =>
        {
            _config.StartWithWindows = autoStartCheck.Checked;
            _config.Save();
            AutoStartManager.Apply(autoStartCheck.Checked);
        };

        var hideCursorCheck = new CheckBox
        {
            Text = "Hide PC cursor while controlling phone",
            Checked = config.HidePcCursorWhenRemote,
            AutoSize = true,
            ForeColor = TextPrimary,
            Location = new Point(16, 35)
        };
        hideCursorCheck.CheckedChanged += (_, _) =>
        {
            _config.HidePcCursorWhenRemote = hideCursorCheck.Checked;
            _config.Save();
        };

        var clipSyncCheck = new CheckBox
        {
            Text = "Sync clipboard between PC and phone",
            Checked = config.ClipboardSyncEnabled,
            AutoSize = true,
            ForeColor = TextPrimary,
            Location = new Point(16, 59)
        };
        clipSyncCheck.CheckedChanged += (_, _) =>
        {
            _config.ClipboardSyncEnabled = clipSyncCheck.Checked;
            _config.Save();
            _client.SendClipboardToggle(clipSyncCheck.Checked);
        };

        var hintLbl = new Label
        {
            Text = "Emergency return anytime:  Ctrl + Alt + Home",
            Font = new Font("Segoe UI", 8.5f),
            ForeColor = AccentBlue,
            AutoSize = true,
            Location = new Point(18, 86)
        };
        sysCard.Controls.AddRange(new Control[] { autoStartCheck, hideCursorCheck, clipSyncCheck, hintLbl });
        root.Controls.Add(sysCard);

        // --- Bottom strip: Hidden last-resort manual IP fallback (no scrollbar) ---
        int bottomY = topRowY + 362;
        var advLink = new LinkLabel
        {
            Text = "Network can't find phone? Manual IP fallback",
            LinkColor = TextMuted,
            ActiveLinkColor = AccentBlue,
            AutoSize = true,
            Location = new Point(marginX + 2, bottomY)
        };
        var advPanel = new Panel
        {
            Location = new Point(rightX, bottomY - 7),
            Size = new Size(colW, 34),
            Visible = false,
            BackColor = BgCanvas
        };
        _manualIpBox = new TextBox
        {
            Text = config.PhoneIp,
            PlaceholderText = "Phone IP",
            Width = 190,
            Location = new Point(0, 5)
        };
        _portBox = new NumericUpDown
        {
            Minimum = 1, Maximum = 65535,
            Value = Math.Clamp(config.Port, 1, 65535),
            Width = 76,
            Location = new Point(198, 5)
        };
        var applyIpBtn = MakeButton("Use IP", Color.FromArgb(43, 52, 69), 282, 3, 98, 27);
        applyIpBtn.Click += (_, _) =>
        {
            _config.PhoneIp = _manualIpBox.Text.Trim();
            _config.Port = (int)_portBox.Value;
            _config.Save();
            _client.Start();
        };
        advPanel.Controls.AddRange(new Control[] { _manualIpBox, _portBox, applyIpBtn });
        advLink.LinkClicked += (_, _) => advPanel.Visible = !advPanel.Visible;
        root.Controls.AddRange(new Control[] { advLink, advPanel });

        Controls.Add(root);

        UpdateStatus(initialStatus, initialState);
        RefreshPairingButtons();
    }

    private static int SliderToThreshold(int s)
    {
        if (s <= 0) return 0;
        if (s >= 100) return EdgeStateMachine.DoubleBumpThreshold;
        double t = s / 99.0;
        return Math.Clamp((int)Math.Round(1 + 148.0 * t * t), 1, EdgeStateMachine.DoubleBumpThreshold - 1);
    }

    private static int ThresholdToSlider(int px)
    {
        if (px <= 0) return 0;
        if (px >= EdgeStateMachine.DoubleBumpThreshold) return 100;
        double t = Math.Sqrt((px - 1) / 148.0);
        return Math.Clamp((int)Math.Round(99.0 * t), 1, 99);
    }

    private static string FormatResistance(int px)
    {
        if (px <= 0) return "Zero (instant)";
        if (px >= EdgeStateMachine.DoubleBumpThreshold) return "Max (double-bump)";
        if (px < 25) return $"Light · {px} px";
        if (px < 75) return $"Medium · {px} px";
        return $"Strong · {px} px";
    }

    private sealed class NoWheelTrackBar : TrackBar
    {
        protected override void WndProc(ref Message m)
        {
            const int WM_MOUSEWHEEL = 0x020A;
            const int WM_MOUSEHWHEEL = 0x020E;
            if (m.Msg is WM_MOUSEWHEEL or WM_MOUSEHWHEEL)
                return; // Hovering + scrolling mouse wheel must never change slider value
            base.WndProc(ref m);
        }
    }

    public void UpdateStatus(string status, ControlState state)
    {
        if (IsDisposed) return;
        _statusText.Text = status;
        _statusDot.ForeColor = state switch
        {
            ControlState.PhoneActive => AccentGreen,
            ControlState.PcActive => AccentBlue,
            _ => AccentAmber
        };
        RefreshPairingButtons();
    }

    private void RefreshPairingButtons()
    {
        if (IsDisposed) return;
        if (!_config.IsPaired)
        {
            _deviceText.Text = "Not paired yet — click Pair Phone to scan QR once";
            _pairBtn.Location = new Point(18, 72);
            _pairBtn.Size = new Size(_connInnerW, 32);
            _pairBtn.Visible = true;
            _connectBtn.Visible = false;
            _unpairBtn.Visible = false;
        }
        else if (_client.IsConnected)
        {
            _deviceText.Text = $"Paired phone: {_config.PairedPhoneName} (connected)";
            _pairBtn.Visible = false;
            _connectBtn.Visible = false;
            _unpairBtn.Location = new Point(18, 72);
            _unpairBtn.Size = new Size(_connInnerW, 32);
            _unpairBtn.Visible = true;
        }
        else
        {
            _deviceText.Text = $"Paired phone: {_config.PairedPhoneName} (auto-connects on Wi-Fi)";
            int halfW = (_connInnerW - 10) / 2;
            _pairBtn.Visible = false;
            _connectBtn.Location = new Point(18, 72);
            _connectBtn.Size = new Size(halfW, 32);
            _connectBtn.Visible = true;
            _unpairBtn.Location = new Point(18 + halfW + 10, 72);
            _unpairBtn.Size = new Size(halfW, 32);
            _unpairBtn.Visible = true;
        }
    }

    private static Panel MakeCard(int x, int y, int w, int h)
    {
        var p = new Panel
        {
            Location = new Point(x, y),
            Size = new Size(w, h),
            BackColor = BgCard
        };
        p.Paint += (_, e) =>
        {
            e.Graphics.SmoothingMode = SmoothingMode.AntiAlias;
            using var pen = new Pen(Color.FromArgb(42, 50, 66), 1f);
            e.Graphics.DrawRectangle(pen, 0, 0, p.Width - 1, p.Height - 1);
        };
        return p;
    }

    private static Button MakeButton(string text, Color bg, int x, int y, int w, int h)
    {
        var b = new Button
        {
            Text = text,
            BackColor = bg,
            ForeColor = Color.White,
            FlatStyle = FlatStyle.Flat,
            Font = new Font("Segoe UI", 9f, FontStyle.Bold),
            Location = new Point(x, y),
            Size = new Size(w, h),
            Cursor = Cursors.Hand
        };
        b.FlatAppearance.BorderSize = 0;
        return b;
    }

    private static Label MakeRowLabel(string text, int x, int y) => new()
    {
        Text = text,
        ForeColor = TextPrimary,
        Font = new Font("Segoe UI", 9f),
        AutoSize = true,
        Location = new Point(x, y)
    };

    private static Label MakeValueLabel(string text, int x, int y, int width = 80) => new()
    {
        Text = text,
        ForeColor = AccentGreen,
        Font = new Font("Segoe UI", 9f, FontStyle.Bold),
        TextAlign = ContentAlignment.MiddleRight,
        AutoSize = false,
        Size = new Size(width, 18),
        Location = new Point(x, y)
    };
}
