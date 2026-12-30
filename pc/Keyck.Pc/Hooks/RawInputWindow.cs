using System.Runtime.InteropServices;

namespace Keyck.Pc.Hooks;

/// <summary>
/// Hidden message-only window receiving WM_INPUT Raw Input relative mouse deltas.
/// Amendment 3: Used while PhoneActive so fast mouse flicks never lose movement
/// against the clipped/parked Windows cursor.
/// </summary>
internal sealed class RawInputWindow : NativeWindow, IDisposable
{
    public event Action<int, int>? RawMouseDelta;

    private readonly uint _headerSize = (uint)Marshal.SizeOf<NativeMethods.RAWINPUTHEADER>();
    private IntPtr _buffer = Marshal.AllocHGlobal(64);
    private int _bufferSize = 64;

    public RawInputWindow()
    {
        var cp = new CreateParams
        {
            Caption = "KeyckRawInputSink",
            Parent = new IntPtr(-3) // HWND_MESSAGE
        };
        CreateHandle(cp);

        var rid = new[]
        {
            new NativeMethods.RAWINPUTDEVICE
            {
                usUsagePage = 0x01, // Generic Desktop Controls
                usUsage = 0x02,     // Mouse
                dwFlags = NativeMethods.RIDEV_INPUTSINK,
                hwndTarget = Handle
            }
        };
        NativeMethods.RegisterRawInputDevices(rid, 1, (uint)Marshal.SizeOf<NativeMethods.RAWINPUTDEVICE>());
    }

    protected override void WndProc(ref Message m)
    {
        if (m.Msg == NativeMethods.WM_INPUT)
        {
            uint size = 0;
            NativeMethods.GetRawInputData(m.LParam, NativeMethods.RID_INPUT, IntPtr.Zero, ref size, _headerSize);
            if (size > 0)
            {
                if (size > _bufferSize)
                {
                    Marshal.FreeHGlobal(_buffer);
                    _bufferSize = (int)size;
                    _buffer = Marshal.AllocHGlobal(_bufferSize);
                }

                if (NativeMethods.GetRawInputData(m.LParam, NativeMethods.RID_INPUT, _buffer, ref size, _headerSize) == size)
                {
                    var header = Marshal.PtrToStructure<NativeMethods.RAWINPUTHEADER>(_buffer);
                    if (header.dwType == NativeMethods.RIM_TYPEMOUSE)
                    {
                        var mouse = Marshal.PtrToStructure<NativeMethods.RAWMOUSE>(IntPtr.Add(_buffer, (int)_headerSize));
                        // Relative movement only (ignores absolute touch/tablet devices)
                        if ((mouse.usFlags & NativeMethods.MOUSE_MOVE_ABSOLUTE) == 0)
                        {
                            int dx = mouse.lLastX;
                            int dy = mouse.lLastY;
                            if (dx != 0 || dy != 0)
                            {
                                RawMouseDelta?.Invoke(dx, dy);
                            }
                        }
                    }
                }
            }
        }
        base.WndProc(ref m);
    }

    public void Dispose()
    {
        DestroyHandle();
        if (_buffer != IntPtr.Zero)
        {
            Marshal.FreeHGlobal(_buffer);
            _buffer = IntPtr.Zero;
        }
    }
}
