using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using Keyck.Protocol;

namespace Keyck.Pc.Core;

/// <summary>
/// Text-only clipboard sync (Option B timing: PC -> Phone on EnterPhone if changed).
/// - Zero polling: uses AddClipboardFormatListener on a hidden message-only window.
/// - Loop prevention: SHA-256 hash comparison on both sides prevents echo ping-pong.
/// - Privacy: skips password-manager/sensitive formats and enforces the 64 KB UTF-8 cap.
/// - Never delays or touches mouse/keyboard input paths.
/// </summary>
internal sealed class ClipboardSyncManager : IDisposable
{
    private const int WM_CLIPBOARDUPDATE = 0x031D;
    private static readonly IntPtr HWND_MESSAGE = new(-3);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool AddClipboardFormatListener(IntPtr hwnd);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool RemoveClipboardFormatListener(IntPtr hwnd);

    [DllImport("user32.dll")]
    private static extern uint RegisterClipboardFormatW([MarshalAs(UnmanagedType.LPWStr)] string format);

    [DllImport("user32.dll")]
    private static extern bool IsClipboardFormatAvailable(uint format);

    [DllImport("user32.dll")]
    private static extern bool OpenClipboard(IntPtr hWndNewOwner);

    [DllImport("user32.dll")]
    private static extern bool CloseClipboard();

    [DllImport("user32.dll")]
    private static extern IntPtr GetClipboardData(uint uFormat);

    [DllImport("kernel32.dll")]
    private static extern IntPtr GlobalLock(IntPtr hMem);

    [DllImport("kernel32.dll")]
    private static extern bool GlobalUnlock(IntPtr hMem);

    private const uint CF_UNICODETEXT = 13;

    private readonly ListenerWindow _window;
    private readonly uint _fmtExcludeMonitor;
    private readonly uint _fmtCanIncludeHistory;
    private readonly object _lock = new();

    private string _lastLocalHash = "";
    private string _lastSentHash = "";
    private string _lastRemoteHash = "";
    private byte[]? _pendingUtf8;
    private bool _disposed;

    public ClipboardSyncManager()
    {
        _fmtExcludeMonitor = RegisterClipboardFormatW("ExcludeClipboardContentFromMonitorProcessing");
        _fmtCanIncludeHistory = RegisterClipboardFormatW("CanIncludeInClipboardHistory");
        _window = new ListenerWindow(OnClipboardUpdated);
        AddClipboardFormatListener(_window.Handle);
        // Capture current clipboard state on startup so we don't push stale pre-launch content unexpectedly
        OnClipboardUpdated();
    }

    private void OnClipboardUpdated()
    {
        if (_disposed) return;
        try
        {
            if (IsSensitiveClipboard())
            {
                lock (_lock)
                {
                    _pendingUtf8 = null;
                }
                return;
            }
            if (!Clipboard.ContainsText(TextDataFormat.UnicodeText))
                return;

            string text = Clipboard.GetText(TextDataFormat.UnicodeText);
            if (string.IsNullOrEmpty(text)) return;

            byte[] utf8 = Encoding.UTF8.GetBytes(text);
            if (utf8.Length > PacketCodec.MaxClipboardUtf8Bytes)
            {
                lock (_lock) { _pendingUtf8 = null; }
                return;
            }

            string hash = ComputeSha256Hex(utf8);
            lock (_lock)
            {
                _lastLocalHash = hash;
                if (hash == _lastRemoteHash || hash == _lastSentHash)
                {
                    _pendingUtf8 = null;
                    return;
                }
                _pendingUtf8 = utf8;
            }
        }
        catch
        {
            // Clipboard temporarily locked by another app; ignore cleanly
        }
    }

    private bool IsSensitiveClipboard()
    {
        try
        {
            if (_fmtExcludeMonitor != 0 && IsClipboardFormatAvailable(_fmtExcludeMonitor))
                return true;

            if (_fmtCanIncludeHistory != 0 && IsClipboardFormatAvailable(_fmtCanIncludeHistory))
            {
                if (OpenClipboard(_window.Handle))
                {
                    try
                    {
                        IntPtr hData = GetClipboardData(_fmtCanIncludeHistory);
                        if (hData != IntPtr.Zero)
                        {
                            IntPtr ptr = GlobalLock(hData);
                            if (ptr != IntPtr.Zero)
                            {
                                try
                                {
                                    int val = Marshal.ReadInt32(ptr);
                                    if (val == 0) return true;
                                }
                                finally
                                {
                                    GlobalUnlock(hData);
                                }
                            }
                        }
                    }
                    finally
                    {
                        CloseClipboard();
                    }
                }
            }
        }
        catch
        {
        }
        return false;
    }

    /// <summary>
    /// Returns pending changed UTF-8 clipboard text to push to Phone on EnterPhone, or null.
    /// Marks it sent immediately so the same text is never re-sent.
    /// </summary>
    public byte[]? ConsumePendingForPhone()
    {
        lock (_lock)
        {
            if (_pendingUtf8 == null) return null;
            byte[] data = _pendingUtf8;
            _pendingUtf8 = null;
            _lastSentHash = ComputeSha256Hex(data);
            return data;
        }
    }

    /// <summary>
    /// Applies text received from the phone safely on the UI/STA thread.
    /// Uses SHA-256 loop guard so writing never bounces back to the phone.
    /// </summary>
    public void ApplyFromPhone(byte[] utf8Bytes)
    {
        if (_disposed || utf8Bytes.Length == 0 || utf8Bytes.Length > PacketCodec.MaxClipboardUtf8Bytes)
            return;

        string hash = ComputeSha256Hex(utf8Bytes);
        lock (_lock)
        {
            if (hash == _lastLocalHash || hash == _lastRemoteHash)
                return;
            _lastRemoteHash = hash;
            _lastSentHash = hash;
            _pendingUtf8 = null;
        }

        string text = Encoding.UTF8.GetString(utf8Bytes);
        var sta = new Thread(() =>
        {
            try
            {
                Clipboard.SetText(text, TextDataFormat.UnicodeText);
                lock (_lock) { _lastLocalHash = hash; }
            }
            catch
            {
                // Ignore if clipboard temporarily locked
            }
        });
        sta.SetApartmentState(ApartmentState.STA);
        sta.IsBackground = true;
        sta.Start();
    }

    private static string ComputeSha256Hex(byte[] data)
    {
        Span<byte> digest = stackalloc byte[32];
        SHA256.HashData(data, digest);
        return Convert.ToHexString(digest);
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        try { RemoveClipboardFormatListener(_window.Handle); } catch { }
        _window.DestroyHandle();
    }

    private sealed class ListenerWindow : NativeWindow
    {
        private readonly Action _onUpdate;

        public ListenerWindow(Action onUpdate)
        {
            _onUpdate = onUpdate;
            var cp = new CreateParams
            {
                Caption = "KeyckClipboardListener",
                Parent = HWND_MESSAGE
            };
            CreateHandle(cp);
        }

        protected override void WndProc(ref Message m)
        {
            if (m.Msg == WM_CLIPBOARDUPDATE)
            {
                _onUpdate();
            }
            base.WndProc(ref m);
        }
    }
}
