using Keyck.Pc.Hooks;
using Keyck.Pc.UI;

namespace Keyck.Pc;

internal static class Program
{
    [STAThread]
    static void Main(string[] args)
    {
        // Safety net (Muse condition + freeze incident fix): always clear any stale clip rect,
        // restore user's cursor scheme, and re-sync win32k pointer state unconditionally on startup.
        CursorHider.ForceRecoverDesktopCursor(nudgePosition: true);
        AppDomain.CurrentDomain.ProcessExit += (_, _) => CursorHider.ForceRecoverDesktopCursor(nudgePosition: false);
        AppDomain.CurrentDomain.UnhandledException += (_, _) => CursorHider.ForceRecoverDesktopCursor(nudgePosition: false);

        // Per-Monitor DPI Aware V2 so WH_MOUSE_LL and MONITORINFO match physical pixels
        NativeMethods.SetProcessDpiAwarenessContext(NativeMethods.DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);

        ApplicationConfiguration.Initialize();
        using var singleInstance = new Mutex(true, "KeyckPcSingleInstance", out bool isFirst);
        if (!isFirst)
        {
            return;
        }

        bool startMinimized = args.Any(a => string.Equals(a, "--minimized", StringComparison.OrdinalIgnoreCase));
        Application.Run(new TrayController(startMinimized));
    }
}
