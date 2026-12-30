using System.Runtime.InteropServices;

namespace Keyck.Pc.Hooks;

/// <summary>
/// Safely hides the Windows system cursor while PhoneActive using a 1x1 blank cursor
/// and restores the user's own saved cursor scheme via SPI_SETCURSORS.
/// Always called unconditionally on startup as a failsafe against hard crashes/power loss.
/// </summary>
internal static class CursorHider
{
    private const uint SPI_SETCURSORS = 0x0057;

    // Standard Windows cursor IDs to blank while PhoneActive
    private static readonly uint[] CursorIds =
    {
        32512, // OCR_NORMAL
        32513, // OCR_IBEAM
        32514, // OCR_WAIT
        32515, // OCR_CROSS
        32516, // OCR_UP
        32642, // OCR_SIZENWSE
        32643, // OCR_SIZENESW
        32644, // OCR_SIZEWE
        32645, // OCR_SIZENS
        32646, // OCR_SIZEALL
        32648, // OCR_NO
        32649, // OCR_HAND
        32650  // OCR_APPSTARTING
    };

    private static readonly object Lock = new();
    private static bool _hidden;

    [DllImport("user32.dll", SetLastError = true)]
    private static extern IntPtr CreateCursor(
        IntPtr hInst, int xHotSpot, int yHotSpot, int nWidth, int nHeight,
        byte[] pvANDPlane, byte[] pvXORPlane);

    [DllImport("user32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool SetSystemCursor(IntPtr hcur, uint id);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern IntPtr CopyIcon(IntPtr hIcon);

    [DllImport("user32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool DestroyCursor(IntPtr hCursor);

    [DllImport("user32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool SystemParametersInfo(uint uiAction, uint uiParam, IntPtr pvParam, uint fWinIni);

    private static IntPtr CreateBlankCursor()
    {
        // 32x32 1bpp fully transparent mask (AND=0xFF, XOR=0x00)
        byte[] andMask = new byte[128];
        Array.Fill(andMask, (byte)0xFF);
        byte[] xorMask = new byte[128];
        return CreateCursor(IntPtr.Zero, 0, 0, 32, 32, andMask, xorMask);
    }

    public static void Hide()
    {
        lock (Lock)
        {
            if (_hidden) return;
            IntPtr blank = CreateBlankCursor();
            if (blank == IntPtr.Zero) return;
            try
            {
                foreach (uint id in CursorIds)
                {
                    // SetSystemCursor destroys the handle passed to it, so pass a copy each time
                    IntPtr copy = CopyIcon(blank);
                    if (copy != IntPtr.Zero)
                    {
                        SetSystemCursor(copy, id);
                    }
                }
                _hidden = true;
            }
            finally
            {
                DestroyCursor(blank);
            }
        }
    }

    public static void Restore(bool force = false)
    {
        lock (Lock)
        {
            if (!_hidden && !force) return;
            // Restores the user's configured Windows cursor scheme (including custom themes)
            SystemParametersInfo(SPI_SETCURSORS, 0, IntPtr.Zero, 0);
            _hidden = false;
        }
    }

    /// <summary>
    /// Full desktop cursor recovery: clears any stale clip rect, restores the user's
    /// saved cursor scheme, and nudges SetCursorPos once to re-sync win32k pointer state.
    /// </summary>
    public static void ForceRecoverDesktopCursor(bool nudgePosition = false)
    {
        NativeMethods.ClipCursor(IntPtr.Zero);
        Restore(force: true);
        if (nudgePosition && NativeMethods.GetCursorPos(out var pt))
        {
            NativeMethods.SetCursorPos(pt.X + 1, pt.Y);
            NativeMethods.SetCursorPos(pt.X, pt.Y);
        }
    }
}
