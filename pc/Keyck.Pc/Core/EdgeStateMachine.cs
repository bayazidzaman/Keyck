using System.Runtime.InteropServices;
using Keyck.Pc.Config;
using Keyck.Pc.Hooks;
using Keyck.Protocol;

namespace Keyck.Pc.Core;

public enum ControlState
{
    Disconnected,
    PcActive,
    PhoneActive
}

/// <summary>
/// Manages PC/Phone control state, configurable edge crossing with push threshold,
/// proportional normalized entry/exit mapping, and re-entry cooldown.
/// Uses physical monitor bounds (Per-Monitor DPI Aware V2).
/// </summary>
public sealed class EdgeStateMachine
{
    public const int DoubleBumpThreshold = 150;
    private const int BumpPushPx = 45;
    private const int BumpReleaseAwayPx = 35;
    private const long DoubleBumpWindowMs = 650;
    private const long SecondBumpMinAfterReleaseMs = 70;

    public event Action<ScreenEdge, ushort, int, int>? EnteredPhone;
    public event Action<int, int>? ReturnedToPc;
    public event Action<ControlState>? StateChanged;
    /// <summary>stage: 0=hidden, 1=push/dwell glow, 2=double-bump #1 armed</summary>
    public event Action<ScreenEdge, int, int, Rectangle, int>? EdgeFeedbackChanged;

    private readonly AppConfig _config;
    private ControlState _state = ControlState.Disconnected;
    private bool _hasPrevPos = false;
    private int _prevX;
    private int _prevY;
    private int _pushAccum;
    private long _pushStartTick;
    private long _lastPushTick;
    private int _bumpStage; // 0=idle, 1=bump1_held, 2=bump1_released
    private long _bump1Tick;
    private long _releaseTick;
    private int _releaseAccum;
    private long _cooldownUntilTick;
    private int _parkCenterX;
    private int _parkCenterY;
    private int _lastExitX;
    private int _lastExitY;
    private NativeMethods.RECT _activeMonitorBounds;

    public EdgeStateMachine(AppConfig config)
    {
        _config = config;
        RefreshPrimaryMonitor();
    }

    public ControlState State => _state;
    public int ParkCenterX => _parkCenterX;
    public int ParkCenterY => _parkCenterY;

    public void RefreshPrimaryMonitor()
    {
        var pt = new NativeMethods.POINT { X = 0, Y = 0 };
        if (NativeMethods.GetCursorPos(out var cur))
            pt = cur;

        var hMon = NativeMethods.MonitorFromPoint(pt, NativeMethods.MONITOR_DEFAULTTONEAREST);
        var mi = new NativeMethods.MONITORINFO { cbSize = Marshal.SizeOf<NativeMethods.MONITORINFO>() };
        if (NativeMethods.GetMonitorInfo(hMon, ref mi))
        {
            _activeMonitorBounds = mi.rcMonitor;
            _parkCenterX = (mi.rcMonitor.Left + mi.rcMonitor.Right) / 2;
            _parkCenterY = (mi.rcMonitor.Top + mi.rcMonitor.Bottom) / 2;
        }
        else
        {
            var b = Screen.PrimaryScreen?.Bounds ?? new Rectangle(0, 0, 1920, 1080);
            _activeMonitorBounds = new NativeMethods.RECT { Left = b.Left, Top = b.Top, Right = b.Right, Bottom = b.Bottom };
            _parkCenterX = (b.Left + b.Right) / 2;
            _parkCenterY = (b.Top + b.Bottom) / 2;
        }
    }

    public void SetConnected(bool connected)
    {
        if (!connected)
        {
            ResetResistance(0, 0);
            SetState(ControlState.Disconnected);
        }
        else if (_state == ControlState.Disconnected)
        {
            ResetResistance(0, 0);
            SetState(ControlState.PcActive);
        }
    }

    private void SetState(ControlState next)
    {
        if (_state == next) return;
        _state = next;
        StateChanged?.Invoke(next);
    }

    /// <summary>
    /// Processes a PC cursor position from WH_MOUSE_LL when PcActive.
    /// Returns true if crossing into PhoneActive triggered.
    /// </summary>
    public bool ProcessPcMove(int x, int y, int rawDx, int rawDy)
    {
        if (_state != ControlState.PcActive)
            return false;

        long now = Environment.TickCount64;
        if (now < _cooldownUntilTick)
        {
            _prevX = x;
            _prevY = y;
            _hasPrevPos = true;
            _pushAccum = 0;
            return false;
        }

        if (!_hasPrevPos)
        {
            _prevX = x;
            _prevY = y;
            _hasPrevPos = true;
        }

        // Track the monitor the cursor is currently on
        var hMon = NativeMethods.MonitorFromPoint(new NativeMethods.POINT { X = x, Y = y }, NativeMethods.MONITOR_DEFAULTTONEAREST);
        var mi = new NativeMethods.MONITORINFO { cbSize = Marshal.SizeOf<NativeMethods.MONITORINFO>() };
        if (NativeMethods.GetMonitorInfo(hMon, ref mi))
        {
            _activeMonitorBounds = mi.rcMonitor;
            _parkCenterX = (mi.rcMonitor.Left + mi.rcMonitor.Right) / 2;
            _parkCenterY = (mi.rcMonitor.Top + mi.rcMonitor.Bottom) / 2;
        }

        var b = _activeMonitorBounds;
        bool atEdge = _config.Edge switch
        {
            ScreenEdge.Right => x >= b.Right - 2,
            ScreenEdge.Left => x <= b.Left + 1,
            ScreenEdge.Bottom => y >= b.Bottom - 2,
            ScreenEdge.Top => y <= b.Top + 1,
            _ => false
        };

        int pushDelta = _config.Edge switch
        {
            ScreenEdge.Right => rawDx > 0 ? rawDx : 0,
            ScreenEdge.Left => rawDx < 0 ? -rawDx : 0,
            ScreenEdge.Bottom => rawDy > 0 ? rawDy : 0,
            ScreenEdge.Top => rawDy < 0 ? -rawDy : 0,
            _ => 0
        };

        if (atEdge && pushDelta > 0)
        {
            int threshold = Math.Clamp(_config.EdgePushThresholdPx, 0, DoubleBumpThreshold);
            bool ready = false;
            var monRect = new Rectangle(b.Left, b.Top, b.Right - b.Left, b.Bottom - b.Top);

            if (threshold == 0)
            {
                // Zone 1: True zero resistance — instant native crossing
                ready = true;
            }
            else if (threshold >= DoubleBumpThreshold)
            {
                // Zone 3: Double-bump only — sustained pushing NEVER crosses
                if (_bumpStage == 0)
                {
                    if (_pushAccum == 0 || now - _lastPushTick > 250)
                        _pushAccum = 0;
                    _pushAccum += pushDelta;
                    _lastPushTick = now;
                    if (_pushAccum >= BumpPushPx)
                    {
                        _bumpStage = 1;
                        _bump1Tick = now;
                        _releaseAccum = 0;
                        _pushAccum = 0;
                        EdgeFeedbackChanged?.Invoke(_config.Edge, x, y, monRect, 2);
                    }
                }
                else if (_bumpStage == 1)
                {
                    // Stay locked in BUMP1_HELD while pushing/holding at edge
                    _releaseAccum = 0;
                    _lastPushTick = now;
                }
                else if (_bumpStage == 2)
                {
                    if (now - _bump1Tick > DoubleBumpWindowMs)
                    {
                        // Window expired — treat this as fresh Bump 1 instead of crossing
                        _bumpStage = 1;
                        _bump1Tick = now;
                        _releaseAccum = 0;
                        _pushAccum = 0;
                        EdgeFeedbackChanged?.Invoke(_config.Edge, x, y, monRect, 2);
                    }
                    else if (now - _releaseTick >= SecondBumpMinAfterReleaseMs)
                    {
                        _pushAccum += pushDelta;
                        _lastPushTick = now;
                        if (_pushAccum >= BumpPushPx)
                        {
                            ready = true;
                        }
                    }
                }
            }
            else
            {
                // Zone 2: Push distance threshold + short sustained dwell
                if (_bumpStage != 0)
                {
                    _bumpStage = 0;
                    _releaseAccum = 0;
                }
                if (_pushAccum == 0 || now - _lastPushTick > 250)
                {
                    _pushAccum = 0;
                    _pushStartTick = now;
                }
                _pushAccum += pushDelta;
                _lastPushTick = now;
                long dwellMs = Math.Clamp(115L + (long)Math.Round(threshold * 1.15), 115L, 250L);
                if (threshold >= 60)
                {
                    EdgeFeedbackChanged?.Invoke(_config.Edge, x, y, monRect, 1);
                }
                ready = _pushAccum >= threshold && (now - _pushStartTick) >= dwellMs;
            }

            if (ready)
            {
                double norm = _config.Edge is ScreenEdge.Left or ScreenEdge.Right
                    ? (y - b.Top) / (double)Math.Max(1, b.Bottom - b.Top - 1)
                    : (x - b.Left) / (double)Math.Max(1, b.Right - b.Left - 1);
                ushort normU16 = (ushort)Math.Clamp((int)Math.Round(norm * 65535.0), 0, 65535);

                _lastExitX = _config.Edge switch
                {
                    ScreenEdge.Right => b.Right - 6,
                    ScreenEdge.Left => b.Left + 6,
                    _ => Math.Clamp(x, b.Left + 6, b.Right - 6)
                };
                _lastExitY = _config.Edge switch
                {
                    ScreenEdge.Bottom => b.Bottom - 6,
                    ScreenEdge.Top => b.Top + 6,
                    _ => Math.Clamp(y, b.Top + 6, b.Bottom - 6)
                };

                ResetResistance(x, y);
                SetState(ControlState.PhoneActive);
                // Park at the crossing edge itself (never jump to screen center!)
                EnteredPhone?.Invoke(_config.Edge, normU16, _lastExitX, _lastExitY);
                return true;
            }
        }
        else if (!atEdge)
        {
            int threshold = Math.Clamp(_config.EdgePushThresholdPx, 0, DoubleBumpThreshold);
            if (threshold >= DoubleBumpThreshold && _bumpStage > 0)
            {
                int awayPx = _config.Edge switch
                {
                    ScreenEdge.Right => b.Right - 1 - x,
                    ScreenEdge.Left => x - b.Left,
                    ScreenEdge.Bottom => b.Bottom - 1 - y,
                    ScreenEdge.Top => y - b.Top,
                    _ => 0
                };
                int inwardDelta = _config.Edge switch
                {
                    ScreenEdge.Right => rawDx < 0 ? -rawDx : 0,
                    ScreenEdge.Left => rawDx > 0 ? rawDx : 0,
                    ScreenEdge.Bottom => rawDy < 0 ? -rawDy : 0,
                    ScreenEdge.Top => rawDy > 0 ? rawDy : 0,
                    _ => 0
                };
                if (inwardDelta > 0) _releaseAccum += inwardDelta;

                if (_bumpStage == 1 && (awayPx >= BumpReleaseAwayPx || _releaseAccum >= BumpReleaseAwayPx))
                {
                    if (now - _bump1Tick <= DoubleBumpWindowMs)
                    {
                        _bumpStage = 2;
                        _releaseTick = now;
                        _pushAccum = 0;
                    }
                    else
                    {
                        ResetResistance(x, y);
                    }
                }
                else if (_bumpStage == 2 && now - _bump1Tick > DoubleBumpWindowMs)
                {
                    ResetResistance(x, y);
                }
                _pushAccum = 0;
            }
            else
            {
                if (_pushAccum != 0 || _bumpStage != 0)
                    ResetResistance(x, y);
            }
        }

        _prevX = x;
        _prevY = y;
        return false;
    }

    public void ReturnToPc(ushort normPos)
    {
        if (_state != ControlState.PhoneActive) return;

        var b = _activeMonitorBounds;
        double norm = normPos / 65535.0;
        int rx, ry;
        switch (_config.Edge)
        {
            case ScreenEdge.Right:
                rx = b.Right - 6;
                ry = b.Top + (int)Math.Round(norm * Math.Max(1, b.Bottom - b.Top - 1));
                break;
            case ScreenEdge.Left:
                rx = b.Left + 6;
                ry = b.Top + (int)Math.Round(norm * Math.Max(1, b.Bottom - b.Top - 1));
                break;
            case ScreenEdge.Bottom:
                rx = b.Left + (int)Math.Round(norm * Math.Max(1, b.Right - b.Left - 1));
                ry = b.Bottom - 6;
                break;
            default:
                rx = b.Left + (int)Math.Round(norm * Math.Max(1, b.Right - b.Left - 1));
                ry = b.Top + 6;
                break;
        }

        _cooldownUntilTick = Environment.TickCount64 + 300;
        ResetResistance(rx, ry);
        SetState(ControlState.PcActive);
        ReturnedToPc?.Invoke(rx, ry);
    }

    public void ForceReturnToPc()
    {
        if (_state != ControlState.PhoneActive) return;
        _cooldownUntilTick = Environment.TickCount64 + 300;
        int rx = _lastExitX != 0 || _lastExitY != 0 ? _lastExitX : _parkCenterX;
        int ry = _lastExitX != 0 || _lastExitY != 0 ? _lastExitY : _parkCenterY;
        ResetResistance(rx, ry);
        SetState(ControlState.PcActive);
        ReturnedToPc?.Invoke(rx, ry);
    }

    private void ResetResistance(int x, int y)
    {
        _pushAccum = 0;
        _pushStartTick = 0;
        _bumpStage = 0;
        _bump1Tick = 0;
        _releaseTick = 0;
        _releaseAccum = 0;
        var b = _activeMonitorBounds;
        EdgeFeedbackChanged?.Invoke(_config.Edge, x, y, new Rectangle(b.Left, b.Top, b.Right - b.Left, b.Bottom - b.Top), 0);
    }
}
