using Keyck.Pc.Config;
using Keyck.Pc.Core;
using Keyck.Pc.Hooks;
using Keyck.Pc.Net;
using Keyck.Pc.Security;
using Keyck.Protocol;
using Microsoft.Win32;

namespace Keyck.Pc.UI;

internal sealed class TrayController : ApplicationContext
{
    private readonly AppConfig _config;
    private readonly CertStore _certs;
    private readonly MdnsBrowser _mdns;
    private readonly EdgeStateMachine _stateMachine;
    private readonly HookManager _hooks;
    private readonly TlsTransportClient _client;
    private readonly SynchronizationContext _uiCtx;
    private readonly NotifyIcon _tray;
    private readonly ToolStripMenuItem _statusItem;
    private DashboardForm? _dashboardForm;
    private PairingForm? _pairingForm;
    private readonly EdgeGlowIndicator _edgeGlow;
    private readonly ClipboardSyncManager _clipboardSync;
    private string _lastStatus = "Starting...";

    private readonly Icon _iconDisconnected;
    private readonly Icon _iconPcActive;
    private readonly Icon _iconPhoneActive;
    private readonly Icon? _appIcon;

    public TrayController(bool startMinimized)
    {
        _uiCtx = SynchronizationContext.Current ?? new WindowsFormsSynchronizationContext();
        _config = AppConfig.Load();
        _certs = new CertStore();
        _mdns = new MdnsBrowser();
        _stateMachine = new EdgeStateMachine(_config);
        _edgeGlow = new EdgeGlowIndicator();
        _clipboardSync = new ClipboardSyncManager();
        _hooks = new HookManager(_stateMachine, _config);
        _client = new TlsTransportClient(_config, _certs, _mdns)
        {
            IsPhoneActiveProvider = () => _stateMachine.State == ControlState.PhoneActive
        };

        // Apply Start with Windows default (ON unless user explicitly turns it off)
        AutoStartManager.Apply(_config.StartWithWindows);

        _appIcon = LoadAppIcon();
        _iconDisconnected = MakeTrayIcon(_appIcon, Color.FromArgb(148, 163, 184));
        _iconPcActive = MakeTrayIcon(_appIcon, Color.FromArgb(91, 168, 255));
        _iconPhoneActive = MakeTrayIcon(_appIcon, Color.FromArgb(124, 232, 164));

        _statusItem = new ToolStripMenuItem("Status: Starting...") { Enabled = false };
        var menu = new ContextMenuStrip();
        menu.Items.Add(_statusItem);
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add("Open Keyck Dashboard", null, (_, _) => ShowDashboard());
        menu.Items.Add("Connect now", null, (_, _) => _client.TriggerReconnectNow());
        menu.Items.Add("Pair Phone (QR Code)...", null, (_, _) => ShowPairing());
        menu.Items.Add("Return to PC (Ctrl+Alt+Home)", null, (_, _) => ForceReturnToPc());
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add("Exit", null, (_, _) => ExitThread());

        _tray = new NotifyIcon
        {
            Text = "Keyck — Starting",
            Icon = _iconDisconnected,
            ContextMenuStrip = menu,
            Visible = true
        };
        _tray.DoubleClick += (_, _) => ShowDashboard();

        WireEvents();
        _hooks.Install();
        _client.Start();

        SystemEvents.SessionSwitch += OnSessionSwitch;
        SystemEvents.SessionEnding += OnSessionEnding;
        SystemEvents.PowerModeChanged += OnPowerModeChanged;

        if (!_config.IsPaired)
        {
            ShowPairing();
        }
        else if (!startMinimized)
        {
            ShowDashboard();
        }
    }

    private void WireEvents()
    {
        _client.StatusChanged += status => _uiCtx.Post(_ =>
        {
            _lastStatus = status;
            _statusItem.Text = $"Status: {status}";
            _tray.Text = Truncate($"Keyck — {status}", 63);
            _dashboardForm?.UpdateStatus(status, _stateMachine.State);
        }, null);

        _client.ConnectionChanged += connected => _uiCtx.Post(_ =>
        {
            _stateMachine.SetConnected(connected);
            if (!connected)
            {
                CursorHider.Restore();
            }
        }, null);

        _client.ReturnPcReceived += (edge, normPos) => _uiCtx.Post(_ =>
        {
            // Move cursor to the exact return edge FIRST, then reveal it (zero flash at wrong spot)
            _stateMachine.ReturnToPc(normPos);
            CursorHider.Restore();
        }, null);

        _client.ClipboardSetReceived += utf8Bytes =>
        {
            if (_config.ClipboardSyncEnabled)
            {
                _clipboardSync.ApplyFromPhone(utf8Bytes);
            }
        };

        _stateMachine.EnteredPhone += (edge, normPos, _, _) =>
        {
            _uiCtx.Post(_ => _edgeGlow.HideGlow(), null);
            if (_config.HidePcCursorWhenRemote)
            {
                CursorHider.Hide();
            }
            ushort thresh = (ushort)Math.Clamp(_config.EdgePushThresholdPx, 0, EdgeStateMachine.DoubleBumpThreshold);
            ushort speedX100 = (ushort)Math.Clamp((int)Math.Round(_config.MouseSpeed * 100.0), 25, 500);
            _client.Send(MessageType.EnterPhone, PacketCodec.BuildEnterPhone(edge, normPos, thresh, speedX100));

            // Option B clipboard sync: push PC -> Phone on crossing if changed (low-priority queue)
            if (_config.ClipboardSyncEnabled)
            {
                var pending = _clipboardSync.ConsumePendingForPhone();
                if (pending != null)
                {
                    _client.SendBackground(MessageType.ClipboardSet, PacketCodec.BuildClipboardSet(pending));
                }
            }
        };

        _stateMachine.EdgeFeedbackChanged += (edge, ax, ay, bounds, stage) =>
            _uiCtx.Post(_ => _edgeGlow.ShowStage(edge, ax, ay, bounds, stage), null);

        _stateMachine.ReturnedToPc += (_, _) =>
        {
            CursorHider.Restore();
        };

        _stateMachine.StateChanged += state => _uiCtx.Post(_ =>
        {
            _tray.Icon = state switch
            {
                ControlState.PhoneActive => _iconPhoneActive,
                ControlState.PcActive => _iconPcActive,
                _ => _iconDisconnected
            };
            _dashboardForm?.UpdateStatus(_lastStatus, state);
            if (state == ControlState.Disconnected)
            {
                CursorHider.Restore();
            }
        }, null);

        _hooks.MouseMoveDelta += (dx, dy) =>
        {
            _client.Send(MessageType.MouseMove, PacketCodec.BuildMouseMove(dx, dy));
        };

        _hooks.MouseButtonEvent += (btn, down) =>
        {
            _client.Send(MessageType.MouseButton, PacketCodec.BuildMouseButton(btn, down));
        };

        _hooks.MouseScrollEvent += (v, h) =>
        {
            _client.Send(MessageType.MouseScroll, PacketCodec.BuildMouseScroll(v, h));
        };

        _hooks.KeyEvent += (keyCode, action, mods) =>
        {
            _client.Send(MessageType.KeyEvent, PacketCodec.BuildKeyEvent(keyCode, action, mods));
        };

        _hooks.EmergencyReturnTriggered += () => _uiCtx.Post(_ => ForceReturnToPc(), null);
    }

    private void ForceReturnToPc()
    {
        if (_stateMachine.State == ControlState.PhoneActive)
        {
            _client.Send(MessageType.ReleaseAll, ReadOnlySpan<byte>.Empty);
            _stateMachine.ForceReturnToPc();
        }
        CursorHider.ForceRecoverDesktopCursor(nudgePosition: false);
    }

    private void ShowPairing()
    {
        if (_pairingForm != null && !_pairingForm.IsDisposed)
        {
            _pairingForm.BringToFront();
            _pairingForm.Activate();
            return;
        }
        _pairingForm = new PairingForm(_config, _client);
        _pairingForm.Show();
    }

    private void ShowDashboard()
    {
        if (_dashboardForm != null && !_dashboardForm.IsDisposed)
        {
            _dashboardForm.UpdateStatus(_lastStatus, _stateMachine.State);
            _dashboardForm.BringToFront();
            _dashboardForm.Activate();
            return;
        }
        _dashboardForm = new DashboardForm(_config, _client, _stateMachine, ShowPairing, _lastStatus, _stateMachine.State);
        _dashboardForm.Show();
    }

    private void OnSessionSwitch(object sender, SessionSwitchEventArgs e)
    {
        if (e.Reason is SessionSwitchReason.SessionLock or SessionSwitchReason.SessionLogoff)
        {
            CursorHider.ForceRecoverDesktopCursor(nudgePosition: false);
            _uiCtx.Post(_ => ForceReturnToPc(), null);
        }
    }

    private void OnSessionEnding(object sender, SessionEndingEventArgs e)
    {
        CursorHider.ForceRecoverDesktopCursor(nudgePosition: false);
        ForceReturnToPc();
    }

    private void OnPowerModeChanged(object sender, PowerModeChangedEventArgs e)
    {
        if (e.Mode == PowerModes.Suspend)
        {
            CursorHider.ForceRecoverDesktopCursor(nudgePosition: false);
            _uiCtx.Post(_ => ForceReturnToPc(), null);
        }
        else if (e.Mode == PowerModes.Resume)
        {
            _client.TriggerReconnectNow();
        }
    }

    private static string Truncate(string s, int max) => s.Length <= max ? s : s[..max];

    internal static Icon? LoadAppIcon()
    {
        try
        {
            using var stream = typeof(TrayController).Assembly.GetManifestResourceStream("Keyck.icon.ico");
            if (stream != null)
            {
                return new Icon(stream);
            }
        }
        catch { }
        try
        {
            var exe = Environment.ProcessPath;
            if (!string.IsNullOrEmpty(exe))
                return Icon.ExtractAssociatedIcon(exe);
        }
        catch { }
        return null;
    }

    private static Icon MakeTrayIcon(Icon? baseIcon, Color statusColor)
    {
        using var bmp = new Bitmap(32, 32);
        using (var g = Graphics.FromImage(bmp))
        {
            g.SmoothingMode = System.Drawing.Drawing2D.SmoothingMode.AntiAlias;
            g.InterpolationMode = System.Drawing.Drawing2D.InterpolationMode.HighQualityBicubic;
            g.Clear(Color.Transparent);
            if (baseIcon != null)
            {
                using var sized = new Icon(baseIcon, new Size(32, 32));
                g.DrawIcon(sized, new Rectangle(0, 0, 32, 32));
            }
            else
            {
                using var bg = new SolidBrush(Color.FromArgb(24, 28, 36));
                g.FillEllipse(bg, 1, 1, 30, 30);
            }
            // Crisp corner status dot so Keyck logo + live state are both visible at 16x16
            using var ring = new SolidBrush(Color.FromArgb(15, 18, 24));
            g.FillEllipse(ring, 19, 19, 13, 13);
            using var fg = new SolidBrush(statusColor);
            g.FillEllipse(fg, 21, 21, 9, 9);
        }
        return Icon.FromHandle(bmp.GetHicon());
    }

    protected override void ExitThreadCore()
    {
        SystemEvents.SessionSwitch -= OnSessionSwitch;
        SystemEvents.SessionEnding -= OnSessionEnding;
        SystemEvents.PowerModeChanged -= OnPowerModeChanged;
        ForceReturnToPc();
        CursorHider.ForceRecoverDesktopCursor(nudgePosition: false);
        _tray.Visible = false;
        _tray.Dispose();
        _iconDisconnected.Dispose();
        _iconPcActive.Dispose();
        _iconPhoneActive.Dispose();
        _appIcon?.Dispose();
        _edgeGlow.Dispose();
        _clipboardSync.Dispose();
        _hooks.Dispose();
        _client.Dispose();
        base.ExitThreadCore();
    }
}
