using System.Diagnostics;
using System.Runtime.InteropServices;
using Keyck.Pc.Core;
using Keyck.Protocol;
using ProtoMouseButtons = Keyck.Protocol.MouseButtons;

namespace Keyck.Pc.Hooks;

/// <summary>
/// Combines WH_MOUSE_LL (edge detection & event swallowing),
/// WM_INPUT Raw Input (true relative deltas — Amendment 3), and
/// WH_KEYBOARD_LL (keyboard forwarding + Ctrl+Alt+Home emergency return).
/// </summary>
public sealed class HookManager : IDisposable
{
    public event Action<short, short>? MouseMoveDelta;
    public event Action<byte, bool>? MouseButtonEvent;
    public event Action<short, short>? MouseScrollEvent;
    public event Action<ushort, byte, byte>? KeyEvent;
    public event Action? EmergencyReturnTriggered;

    private readonly EdgeStateMachine _stateMachine;
    private readonly Config.AppConfig _config;
    private readonly RawInputWindow _rawInput;
    private readonly NativeMethods.LowLevelProc _mouseProc;
    private readonly NativeMethods.LowLevelProc _keyboardProc;

    private IntPtr _mouseHook = IntPtr.Zero;
    private IntPtr _keyboardHook = IntPtr.Zero;
    private int _lastPcX;
    private int _lastPcY;
    private bool _hasLastPc;
    private double _fracDx;
    private double _fracDy;

    private bool _shiftDown;
    private bool _ctrlDown;
    private bool _altDown;
    private bool _metaDown;
    private readonly HashSet<int> _heldKeys = new();

    public HookManager(EdgeStateMachine stateMachine, Config.AppConfig config)
    {
        _stateMachine = stateMachine;
        _config = config;
        _rawInput = new RawInputWindow();
        _rawInput.RawMouseDelta += OnRawMouseDelta;

        _mouseProc = MouseHookCallback;
        _keyboardProc = KeyboardHookCallback;

        _stateMachine.EnteredPhone += OnEnteredPhone;
        _stateMachine.ReturnedToPc += OnReturnedToPc;
        _stateMachine.StateChanged += OnStateChanged;
    }

    public void Install()
    {
        using var curProc = Process.GetCurrentProcess();
        using var curMod = curProc.MainModule!;
        var hMod = NativeMethods.GetModuleHandle(curMod.ModuleName);

        _mouseHook = NativeMethods.SetWindowsHookEx(NativeMethods.WH_MOUSE_LL, _mouseProc, hMod, 0);
        _keyboardHook = NativeMethods.SetWindowsHookEx(NativeMethods.WH_KEYBOARD_LL, _keyboardProc, hMod, 0);
    }

    private void OnEnteredPhone(ScreenEdge edge, ushort normPos, int parkX, int parkY)
    {
        ParkAndClipCursor(parkX, parkY);
    }

    private void OnReturnedToPc(int rx, int ry)
    {
        ReleaseCursorAndMove(rx, ry);
        ClearModifierTracking();
    }

    private void OnStateChanged(ControlState state)
    {
        if (state != ControlState.PhoneActive)
        {
            NativeMethods.ClipCursor(IntPtr.Zero);
            ClearModifierTracking();
        }
    }

    private static void ParkAndClipCursor(int x, int y)
    {
        // Do NOT install a 1x1 ClipCursor lock: WH_MOUSE_LL already swallows all
        // mouse movement/clicks while PhoneActive, and WM_INPUT supplies raw deltas.
        // Skipping ClipCursor(1x1) ensures a hard kill / power loss can never leave
        // win32k's cursor frozen at screen center.
        NativeMethods.ClipCursor(IntPtr.Zero);
        NativeMethods.SetCursorPos(x, y);
    }

    private static void ReleaseCursorAndMove(int x, int y)
    {
        NativeMethods.ClipCursor(IntPtr.Zero);
        NativeMethods.SetCursorPos(x, y);
    }

    private void ClearModifierTracking()
    {
        _shiftDown = _ctrlDown = _altDown = _metaDown = false;
        _heldKeys.Clear();
    }

    private byte CurrentModMask()
    {
        byte m = 0;
        if (_shiftDown || NativeMethods.IsKeyDown(0x10)) m |= ModifierFlags.Shift;
        if (_ctrlDown || NativeMethods.IsKeyDown(NativeMethods.VK_CONTROL)) m |= ModifierFlags.Ctrl;
        if (_altDown || NativeMethods.IsKeyDown(NativeMethods.VK_MENU)) m |= ModifierFlags.Alt;
        if (_metaDown || NativeMethods.IsKeyDown(0x5B) || NativeMethods.IsKeyDown(0x5C)) m |= ModifierFlags.Meta;
        return m;
    }

    private void OnRawMouseDelta(int dx, int dy)
    {
        if (_stateMachine.State == ControlState.PhoneActive)
        {
            double speed = Math.Clamp(_config.MouseSpeed, 0.25, 5.0);
            double factor = speed;

            if (_config.MouseAccelEnabled && _config.MouseAccelStrength > 0.001)
            {
                double accel = Math.Clamp(_config.MouseAccelStrength, 0.0, 1.0);
                double mag = Math.Sqrt(dx * dx + dy * dy);
                // Smooth Windows-like knee: accurate at slow speeds, faster on sweeps
                double curve;
                if (mag <= 1.5)
                {
                    curve = 0.85;
                }
                else
                {
                    double ramp = Math.Pow((mag - 1.5) / 10.0, 0.75);
                    curve = 0.85 + Math.Min(1.75, accel * 1.45 * ramp);
                }
                factor = speed * curve;
            }

            double totalX = dx * factor + _fracDx;
            double totalY = dy * factor + _fracDy;
            int sendX = (int)Math.Truncate(totalX);
            int sendY = (int)Math.Truncate(totalY);
            _fracDx = totalX - sendX;
            _fracDy = totalY - sendY;

            if (sendX != 0 || sendY != 0)
            {
                short sx = (short)Math.Clamp(sendX, short.MinValue, short.MaxValue);
                short sy = (short)Math.Clamp(sendY, short.MinValue, short.MaxValue);
                MouseMoveDelta?.Invoke(sx, sy);
            }
        }
        else if (_stateMachine.State == ControlState.PcActive && _hasLastPc)
        {
            _fracDx = 0;
            _fracDy = 0;
            // Uses true raw delta so pushing against the monitor edge still registers!
            _stateMachine.ProcessPcMove(_lastPcX, _lastPcY, dx, dy);
        }
    }

    private IntPtr MouseHookCallback(int nCode, IntPtr wParam, IntPtr lParam)
    {
        if (nCode >= 0)
        {
            int msg = wParam.ToInt32();
            var info = Marshal.PtrToStructure<NativeMethods.MSLLHOOKSTRUCT>(lParam);

            if (_stateMachine.State == ControlState.PhoneActive)
            {
                // Swallow all mouse input; movement deltas come from WM_INPUT (RawInputWindow)
                switch (msg)
                {
                    case NativeMethods.WM_MOUSEMOVE:
                        return (IntPtr)1;
                    case NativeMethods.WM_LBUTTONDOWN:
                        MouseButtonEvent?.Invoke(ProtoMouseButtons.Left, true);
                        return (IntPtr)1;
                    case NativeMethods.WM_LBUTTONUP:
                        MouseButtonEvent?.Invoke(ProtoMouseButtons.Left, false);
                        return (IntPtr)1;
                    case NativeMethods.WM_RBUTTONDOWN:
                        MouseButtonEvent?.Invoke(ProtoMouseButtons.Right, true);
                        return (IntPtr)1;
                    case NativeMethods.WM_RBUTTONUP:
                        MouseButtonEvent?.Invoke(ProtoMouseButtons.Right, false);
                        return (IntPtr)1;
                    case NativeMethods.WM_MBUTTONDOWN:
                        MouseButtonEvent?.Invoke(ProtoMouseButtons.Middle, true);
                        return (IntPtr)1;
                    case NativeMethods.WM_MBUTTONUP:
                        MouseButtonEvent?.Invoke(ProtoMouseButtons.Middle, false);
                        return (IntPtr)1;
                    case NativeMethods.WM_XBUTTONDOWN:
                    case NativeMethods.WM_XBUTTONUP:
                    {
                        short xbtn = (short)((info.mouseData >> 16) & 0xFFFF);
                        byte b = xbtn == 1 ? ProtoMouseButtons.Back : ProtoMouseButtons.Forward;
                        MouseButtonEvent?.Invoke(b, msg == NativeMethods.WM_XBUTTONDOWN);
                        return (IntPtr)1;
                    }
                    case NativeMethods.WM_MOUSEWHEEL:
                    {
                        short wheel = (short)((info.mouseData >> 16) & 0xFFFF);
                        short scaled = (short)Math.Clamp((int)Math.Round(wheel / 120.0 * 150.0), short.MinValue, short.MaxValue);
                        MouseScrollEvent?.Invoke(scaled, 0);
                        return (IntPtr)1;
                    }
                    case NativeMethods.WM_MOUSEHWHEEL:
                    {
                        short wheel = (short)((info.mouseData >> 16) & 0xFFFF);
                        short scaled = (short)Math.Clamp((int)Math.Round(wheel / 120.0 * 150.0), short.MinValue, short.MaxValue);
                        MouseScrollEvent?.Invoke(0, scaled);
                        return (IntPtr)1;
                    }
                }
            }
            else if (msg == NativeMethods.WM_MOUSEMOVE)
            {
                _lastPcX = info.pt.X;
                _lastPcY = info.pt.Y;
                _hasLastPc = true;
            }
        }
        return NativeMethods.CallNextHookEx(_mouseHook, nCode, wParam, lParam);
    }

    private IntPtr KeyboardHookCallback(int nCode, IntPtr wParam, IntPtr lParam)
    {
        if (nCode >= 0)
        {
            int msg = wParam.ToInt32();
            bool isDown = msg is NativeMethods.WM_KEYDOWN or NativeMethods.WM_SYSKEYDOWN;
            bool isUp = msg is NativeMethods.WM_KEYUP or NativeMethods.WM_SYSKEYUP;
            var kb = Marshal.PtrToStructure<NativeMethods.KBDLLHOOKSTRUCT>(lParam);
            int vk = (int)kb.vkCode;

            // Always check emergency return hotkey FIRST: Ctrl + Alt + Home
            if (isDown && vk == NativeMethods.VK_HOME)
            {
                bool ctrl = _ctrlDown || NativeMethods.IsKeyDown(NativeMethods.VK_CONTROL);
                bool alt = _altDown || NativeMethods.IsKeyDown(NativeMethods.VK_MENU);
                if (ctrl && alt && _stateMachine.State == ControlState.PhoneActive)
                {
                    EmergencyReturnTriggered?.Invoke();
                    return (IntPtr)1;
                }
            }

            if (_stateMachine.State == ControlState.PhoneActive)
            {
                UpdateModifiers(vk, isDown);
                ushort androidKey = KeyCodeMap.FromVirtualKey(vk);
                if (androidKey != 0)
                {
                    byte action;
                    if (isUp)
                    {
                        _heldKeys.Remove(vk);
                        action = 0; // UP
                    }
                    else
                    {
                        action = _heldKeys.Contains(vk) ? (byte)2 : (byte)1; // REPEAT : DOWN
                        _heldKeys.Add(vk);
                    }
                    KeyEvent?.Invoke(androidKey, action, CurrentModMask());
                }
                // Swallow key so nothing types or triggers Alt+Tab/Win on Windows
                return (IntPtr)1;
            }
        }
        return NativeMethods.CallNextHookEx(_keyboardHook, nCode, wParam, lParam);
    }

    private void UpdateModifiers(int vk, bool down)
    {
        switch (vk)
        {
            case 0xA0: case 0xA1: case 0x10: _shiftDown = down; break;
            case 0xA2: case 0xA3: case 0x11: _ctrlDown = down; break;
            case 0xA4: case 0xA5: case 0x12: _altDown = down; break;
            case 0x5B: case 0x5C: _metaDown = down; break;
        }
    }

    public void Dispose()
    {
        CursorHider.ForceRecoverDesktopCursor(nudgePosition: false);
        if (_mouseHook != IntPtr.Zero)
        {
            NativeMethods.UnhookWindowsHookEx(_mouseHook);
            _mouseHook = IntPtr.Zero;
        }
        if (_keyboardHook != IntPtr.Zero)
        {
            NativeMethods.UnhookWindowsHookEx(_keyboardHook);
            _keyboardHook = IntPtr.Zero;
        }
        _rawInput.Dispose();
    }
}
