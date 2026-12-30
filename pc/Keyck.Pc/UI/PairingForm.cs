using Keyck.Pc.Config;
using Keyck.Pc.Net;
using Keyck.Pc.Security;
using QRCoder;

namespace Keyck.Pc.UI;

internal sealed class PairingForm : Form
{
    private readonly AppConfig _config;
    private readonly TlsTransportClient _client;
    private readonly PictureBox _qrBox;
    private readonly Label _statusLabel;
    private readonly Label _timerLabel;
    private readonly Button _allowDenyBtn;
    private readonly Panel _manualPanel;
    private readonly TextBox _manualIpBox;
    private readonly System.Windows.Forms.Timer _countdownTimer;
    private long _expiresUnix;
    private bool _disposed;

    public PairingForm(AppConfig config, TlsTransportClient client)
    {
        _config = config;
        _client = client;

        Text = "Pair Phone — Keyck";
        Icon = TrayController.LoadAppIcon();
        FormBorderStyle = FormBorderStyle.FixedDialog;
        MaximizeBox = false;
        MinimizeBox = false;
        StartPosition = FormStartPosition.CenterScreen;
        Width = 400;
        Height = 560;
        BackColor = Color.FromArgb(18, 22, 29);
        ForeColor = Color.White;

        var title = new Label
        {
            Text = "Scan with Keyck on your phone",
            Font = new Font("Segoe UI", 13f, FontStyle.Bold),
            ForeColor = Color.White,
            TextAlign = ContentAlignment.MiddleCenter,
            Dock = DockStyle.Top,
            Height = 42
        };

        _qrBox = new PictureBox
        {
            SizeMode = PictureBoxSizeMode.Zoom,
            BackColor = Color.White,
            Width = 260,
            Height = 260,
            Left = 62,
            Top = 52
        };

        _timerLabel = new Label
        {
            Text = "",
            ForeColor = Color.FromArgb(160, 185, 215),
            TextAlign = ContentAlignment.MiddleCenter,
            Width = 360,
            Left = 12,
            Top = 320,
            Height = 22
        };

        _statusLabel = new Label
        {
            Text = "Open Keyck → Scan QR Code",
            ForeColor = Color.FromArgb(124, 232, 164),
            TextAlign = ContentAlignment.MiddleCenter,
            Width = 360,
            Left = 12,
            Top = 344,
            Height = 28
        };

        _allowDenyBtn = new Button
        {
            Text = "No camera? Pair with Allow / Deny on phone",
            BackColor = Color.FromArgb(43, 52, 69),
            ForeColor = Color.White,
            FlatStyle = FlatStyle.Flat,
            Width = 320,
            Height = 36,
            Left = 32,
            Top = 380
        };
        _allowDenyBtn.Click += async (_, _) => await TryAllowDenyFallbackAsync();

        var refreshBtn = new Button
        {
            Text = "New QR Code",
            BackColor = Color.FromArgb(43, 52, 69),
            ForeColor = Color.White,
            FlatStyle = FlatStyle.Flat,
            Width = 150,
            Height = 32,
            Left = 32,
            Top = 424
        };
        refreshBtn.Click += (_, _) => GenerateNewQr();

        var manualToggle = new LinkLabel
        {
            Text = "Network can't find phone?",
            LinkColor = Color.FromArgb(150, 180, 220),
            Left = 196,
            Top = 432,
            AutoSize = true
        };

        _manualPanel = new Panel
        {
            Left = 32,
            Top = 464,
            Width = 320,
            Height = 40,
            Visible = false
        };
        _manualIpBox = new TextBox
        {
            PlaceholderText = "Phone IP (last resort only)",
            Text = _config.PhoneIp,
            Width = 210,
            Top = 6,
            Left = 0
        };
        var setIpBtn = new Button
        {
            Text = "Use IP",
            Width = 100,
            Height = 28,
            Left = 220,
            Top = 4,
            BackColor = Color.FromArgb(30, 127, 79),
            ForeColor = Color.White,
            FlatStyle = FlatStyle.Flat
        };
        setIpBtn.Click += (_, _) =>
        {
            _config.PhoneIp = _manualIpBox.Text.Trim();
            _config.Save();
            _statusLabel.Text = $"Using fallback IP {_config.PhoneIp}...";
        };
        _manualPanel.Controls.Add(_manualIpBox);
        _manualPanel.Controls.Add(setIpBtn);
        manualToggle.LinkClicked += (_, _) => _manualPanel.Visible = !_manualPanel.Visible;

        Controls.AddRange(new Control[]
        {
            title, _qrBox, _timerLabel, _statusLabel, _allowDenyBtn, refreshBtn, manualToggle, _manualPanel
        });

        _client.PairingFinished += OnPairingFinished;
        _countdownTimer = new System.Windows.Forms.Timer { Interval = 1000 };
        _countdownTimer.Tick += OnTick;

        GenerateNewQr();
        _client.SetQrPairingActive(true);
        _countdownTimer.Start();
    }

    private void GenerateNewQr()
    {
        var (json, exp) = _client.Certs.CreateNewQrSession(_config.PcId, _config.Port);
        _expiresUnix = exp;
        using var gen = new QRCodeGenerator();
        using var data = gen.CreateQrCode(json, QRCodeGenerator.ECCLevel.M);
        using var code = new QRCode(data);
        var old = _qrBox.Image;
        _qrBox.Image = code.GetGraphic(8);
        old?.Dispose();
        UpdateCountdownText();
    }

    private void OnTick(object? sender, EventArgs e)
    {
        long left = _expiresUnix - DateTimeOffset.UtcNow.ToUnixTimeSeconds();
        if (left <= 0)
        {
            // Expired QR regenerates cleanly
            GenerateNewQr();
            _statusLabel.Text = "QR refreshed — scan new code";
            return;
        }
        UpdateCountdownText();
    }

    private void UpdateCountdownText()
    {
        long left = Math.Max(0, _expiresUnix - DateTimeOffset.UtcNow.ToUnixTimeSeconds());
        _timerLabel.Text = $"Single-use QR refreshes in {left}s";
    }

    private async Task TryAllowDenyFallbackAsync()
    {
        _allowDenyBtn.Enabled = false;
        _statusLabel.Text = "Searching for phone on Wi-Fi...";
        await _client.Mdns.QueryNowAsync();
        await Task.Delay(1200);

        var phone = _client.Mdns.GetDevices().FirstOrDefault(d => !d.Paired);
        if (phone == null && !string.IsNullOrWhiteSpace(_config.PhoneIp))
        {
            phone = new DiscoveredPhone(_config.PhoneIp, _config.Port, "Phone", "", "", false, Environment.TickCount64);
        }

        if (phone == null)
        {
            _statusLabel.Text = "No unpaired phone found. Open Keyck on phone.";
            _allowDenyBtn.Enabled = true;
            return;
        }

        _statusLabel.Text = $"Tap Allow on {phone.InstanceName}...";
        var (ok, msg) = await _client.TryPairWithAllowDenyAsync(phone, CancellationToken.None);
        if (!ok && !_disposed)
        {
            _statusLabel.Text = msg;
            _allowDenyBtn.Enabled = true;
        }
    }

    private void OnPairingFinished(bool ok, string msg)
    {
        if (_disposed || !IsHandleCreated) return;
        BeginInvoke(() =>
        {
            _statusLabel.Text = msg;
            if (ok)
            {
                _countdownTimer.Stop();
                Close();
            }
        });
    }

    protected override void OnFormClosed(FormClosedEventArgs e)
    {
        _disposed = true;
        _countdownTimer.Stop();
        _countdownTimer.Dispose();
        _client.PairingFinished -= OnPairingFinished;
        _client.SetQrPairingActive(false);
        _qrBox.Image?.Dispose();
        base.OnFormClosed(e);
    }
}
