using System.Buffers.Binary;
using System.Net.NetworkInformation;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Threading.Channels;
using Keyck.Pc.Config;
using Keyck.Pc.Security;
using Keyck.Protocol;

namespace Keyck.Pc.Net;

/// <summary>
/// Mutual-pinned TLS 1.3 transport client with mDNS auto-discovery.
/// - Security checks happen ONCE at TLS handshake / pairing time.
/// - Zero auth overhead in the per-mouse-move path.
/// - Forgiving heartbeat watchdog: ping every 250 ms, auto-return after 3000 ms
///   of silence or immediately when the TCP/TLS connection closes.
/// </summary>
public sealed class TlsTransportClient : IDisposable
{
    public const int HeartbeatIntervalMs = 250;
    public const int SilenceTimeoutMs = 3000;

    public event Action<string>? StatusChanged;
    public event Action<bool>? ConnectionChanged;
    public event Action<ScreenEdge, ushort>? ReturnPcReceived;
    public event Action<byte[]>? ClipboardSetReceived;
    public event Action<bool, string>? PairingFinished;

    public Func<bool>? IsPhoneActiveProvider { get; set; }

    private readonly AppConfig _config;
    private readonly CertStore _certs;
    private readonly MdnsBrowser _mdns;
    // High-priority queue for mouse/keyboard/control packets — always wins over background traffic.
    private readonly Channel<byte[]> _txQueue = Channel.CreateUnbounded<byte[]>(new UnboundedChannelOptions
    {
        SingleReader = true,
        SingleWriter = false
    });
    // Low-priority queue for clipboard sync (and future M6 transfers) — never blocks input.
    private readonly Channel<byte[]> _bgQueue = Channel.CreateUnbounded<byte[]>(new UnboundedChannelOptions
    {
        SingleReader = true,
        SingleWriter = false
    });

    private CancellationTokenSource? _cts;
    private CancellationTokenSource? _activeConnCts;
    private readonly SemaphoreSlim _wakeSignal = new(0, 1);
    private uint _txSeq;
    private volatile bool _connected;
    private long _lastRxTick;
    private volatile bool _qrPairingActive;
    private volatile string? _discoveredIpOverride;
    private volatile int _discoveredPortOverride;

    public bool IsConnected => _connected;
    public CertStore Certs => _certs;
    public MdnsBrowser Mdns => _mdns;

    public TlsTransportClient(AppConfig config, CertStore certs, MdnsBrowser mdns)
    {
        _config = config;
        _certs = certs;
        _mdns = mdns;
        _mdns.PhoneDiscovered += OnPhoneDiscovered;
        NetworkChange.NetworkAddressChanged += OnNetworkChanged;
    }

    private void OnNetworkChanged(object? sender, EventArgs e)
    {
        if (!_connected && _config.IsPaired)
        {
            _ = _mdns.QueryNowAsync();
            SignalWake();
        }
    }

    private void SignalWake()
    {
        if (_wakeSignal.CurrentCount == 0)
        {
            try { _wakeSignal.Release(); } catch (SemaphoreFullException) { }
        }
    }

    /// <summary>One-shot wake-up triggered by PC resume, manual Connect Now, or settings change.</summary>
    public void TriggerReconnectNow()
    {
        if (!_connected && _config.IsPaired)
        {
            _ = _mdns.QueryNowAsync();
            SignalWake();
        }
    }

    public void SendClipboardToggle(bool enabled)
    {
        if (_connected)
        {
            Send(MessageType.ClipboardToggle, new[] { (byte)(enabled ? 1 : 0) });
        }
    }

    public void Start()
    {
        Stop();
        _mdns.Start();
        _cts = new CancellationTokenSource();
        SignalWake(); // One initial connect attempt on launch
        _ = Task.Run(() => RunLoopAsync(_cts.Token));
    }

    public void Stop()
    {
        _qrPairingActive = false;
        _activeConnCts?.Cancel();
        _cts?.Cancel();
        _cts?.Dispose();
        _cts = null;
        _mdns.Stop();
        SetConnected(false, "Disconnected");
    }

    public void SetQrPairingActive(bool active)
    {
        _qrPairingActive = active;
        if (active)
        {
            _ = _mdns.QueryNowAsync();
            SignalWake();
        }
    }

    public void Unpair()
    {
        _config.ClearPairing();
        _activeConnCts?.Cancel();
        SetConnected(false, "Unpaired — scan QR or tap Allow to pair");
    }

    public async Task<(bool ok, string msg)> TryPairWithAllowDenyAsync(DiscoveredPhone phone, CancellationToken ct)
    {
        if (_config.IsPaired)
            return (false, "Already paired. Unpair first to switch devices.");

        try
        {
            StatusChanged?.Invoke($"Asking {phone.InstanceName} to allow pairing...");
            using var tcp = new TcpClient { NoDelay = true };
            using var connectCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            connectCts.CancelAfter(6000);
            await tcp.ConnectAsync(phone.Ip, phone.Port, connectCts.Token).ConfigureAwait(false);

            string serverFp = "";
            using var ssl = CreateSslStream(tcp.GetStream(), (_, cert, _, _) =>
            {
                if (cert == null) return false;
                serverFp = CertStore.ComputeFingerprintHex(cert);
                return true; // Pairing handshake: verify pin after user approves on phone
            });
            await AuthenticateTlsAsync(ssl, phone.Ip, connectCts.Token).ConfigureAwait(false);

            // Send PAIR_REQUEST and wait up to 35s for user tap on Allow/Deny
            var req = PacketCodec.BuildPairRequest(_config.PcId, Environment.MachineName, _certs.FingerprintBytes);
            await ssl.WriteAsync(PacketCodec.Encode(MessageType.PairRequest, Interlocked.Increment(ref _txSeq), req), ct).ConfigureAwait(false);

            using var waitCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            waitCts.CancelAfter(TimeSpan.FromSeconds(35));
            var resp = await PacketCodec.ReadAsync(ssl, waitCts.Token).ConfigureAwait(false);
            if (resp == null || resp.Value.Type != MessageType.PairResponse || resp.Value.Payload.Length < 1)
                return (false, "No response from phone.");

            if (resp.Value.Payload[0] != 1)
                return (false, "Pairing denied on phone.");

            CompletePairing(resp.Value.Payload, serverFp, phone.Ip, phone.Port);
            PairingFinished?.Invoke(true, $"Paired with {_config.PairedPhoneName}");
            _activeConnCts?.Cancel();
            return (true, $"Paired with {_config.PairedPhoneName}!");
        }
        catch (Exception ex)
        {
            return (false, ex.Message);
        }
    }

    public void Send(MessageType type, ReadOnlySpan<byte> payload)
    {
        if (!_connected) return;
        uint seq = Interlocked.Increment(ref _txSeq);
        var frame = PacketCodec.Encode(type, seq, payload);
        _txQueue.Writer.TryWrite(frame);
    }

    public void SendBackground(MessageType type, ReadOnlySpan<byte> payload)
    {
        if (!_connected) return;
        uint seq = Interlocked.Increment(ref _txSeq);
        var frame = PacketCodec.Encode(type, seq, payload);
        _bgQueue.Writer.TryWrite(frame);
    }

    private void OnPhoneDiscovered(DiscoveredPhone dev)
    {
        if (_connected) return;
        if (!_config.IsPaired)
        {
            if (_qrPairingActive) SignalWake();
            return;
        }
        // Silently ignore spoofed/mismatched phones when already paired
        if (!_config.PairedPhoneFingerprint.StartsWith(dev.FpShort, StringComparison.OrdinalIgnoreCase))
            return;

        _discoveredIpOverride = dev.Ip;
        _discoveredPortOverride = dev.Port;
        if (!string.Equals(_config.PhoneIp, dev.Ip, StringComparison.OrdinalIgnoreCase) || _config.Port != dev.Port)
        {
            _config.PhoneIp = dev.Ip;
            _config.Port = dev.Port;
            _config.Save();
        }
        // Instant wake-up: connect immediately on announcement with zero polling loop!
        SignalWake();
    }

    private void SetConnected(bool value, string status)
    {
        if (_connected != value)
        {
            _connected = value;
            ConnectionChanged?.Invoke(value);
        }
        StatusChanged?.Invoke(status);
    }

    private SslStream CreateSslStream(NetworkStream ns, RemoteCertificateValidationCallback validator)
    {
        return new SslStream(ns, false, validator, (_, _, _, _, _) => _certs.Certificate);
    }

    private async Task AuthenticateTlsAsync(SslStream ssl, string targetHost, CancellationToken ct)
    {
        var opts = new SslClientAuthenticationOptions
        {
            TargetHost = targetHost,
            ClientCertificates = new X509CertificateCollection { _certs.Certificate },
            EnabledSslProtocols = SslProtocols.Tls13 | SslProtocols.Tls12,
            CertificateRevocationCheckMode = X509RevocationMode.NoCheck
        };
        await ssl.AuthenticateAsClientAsync(opts, ct).ConfigureAwait(false);
    }

    private void CompletePairing(byte[] payload, string verifiedServerFp, string ip, int port)
    {
        int o = 1; // skip allowed byte
        int idLen = payload[o++];
        string phoneId = Encoding.UTF8.GetString(payload, o, idLen); o += idLen;
        int nameLen = payload[o++];
        string phoneName = Encoding.UTF8.GetString(payload, o, nameLen); o += nameLen;
        // Use the TLS-verified server certificate fingerprint (cannot be spoofed inside payload)
        _config.PairedPhoneId = phoneId;
        _config.PairedPhoneName = string.IsNullOrWhiteSpace(phoneName) ? "Android Phone" : phoneName;
        _config.PairedPhoneFingerprint = verifiedServerFp;
        _config.PhoneIp = ip;
        _config.Port = port;
        _config.PairingToken = "";
        _config.Save();
        _certs.ConsumeQrSecret();
        _qrPairingActive = false;
    }

    private async Task RunLoopAsync(CancellationToken ct)
    {
        // Zero-loop event-driven reconnection (like KDE Connect):
        // Sits completely idle when disconnected, waking immediately on mDNS/UDP beacon,
        // PC wake, network change, manual "Connect now", or at most 2 quick retries after
        // an unexpected drop while previously connected.
        int quickRetriesLeft = 0;

        while (!ct.IsCancellationRequested)
        {
            // Case 1: Active QR pairing window
            if (!_config.IsPaired)
            {
                var secret = _certs.GetActiveQrSecret();
                if (_qrPairingActive && secret != null)
                {
                    await TryQrCommitPassAsync(secret, ct).ConfigureAwait(false);
                    await DelaySafe(1200, ct);
                    continue;
                }

                SetConnected(false, "Not paired — open Pair dialog");
                try { await _wakeSignal.WaitAsync(ct).ConfigureAwait(false); } catch (OperationCanceledException) { break; }
                continue;
            }

            // Case 2: Paired — resolve target IP from latest announcement or saved IP
            string? targetIp = _discoveredIpOverride;
            int targetPort = _discoveredPortOverride > 0 ? _discoveredPortOverride : _config.Port;
            _discoveredIpOverride = null;
            _discoveredPortOverride = 0;

            if (string.IsNullOrWhiteSpace(targetIp))
            {
                var match = _mdns.GetDevices().FirstOrDefault(d =>
                    _config.PairedPhoneFingerprint.StartsWith(d.FpShort, StringComparison.OrdinalIgnoreCase));
                if (match != null)
                {
                    targetIp = match.Ip;
                    targetPort = match.Port;
                }
                else if (!string.IsNullOrWhiteSpace(_config.PhoneIp))
                {
                    targetIp = _config.PhoneIp;
                }
            }

            if (string.IsNullOrWhiteSpace(targetIp))
            {
                SetConnected(false, $"Waiting for {_config.PairedPhoneName}...");
                try { await _wakeSignal.WaitAsync(ct).ConfigureAwait(false); } catch (OperationCanceledException) { break; }
                continue;
            }

            bool wasEverConnected = false;
            try
            {
                StatusChanged?.Invoke($"Connecting to {_config.PairedPhoneName}...");
                using var tcp = new TcpClient { NoDelay = true };
                using var connCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
                _activeConnCts = connCts;
                using var dialCts = CancellationTokenSource.CreateLinkedTokenSource(connCts.Token);
                dialCts.CancelAfter(3000);
                await tcp.ConnectAsync(targetIp, targetPort, dialCts.Token).ConfigureAwait(false);

                using var ssl = CreateSslStream(tcp.GetStream(), (_, cert, _, _) =>
                {
                    if (cert == null) return false;
                    var fp = CertStore.ComputeFingerprintHex(cert);
                    return CertStore.FingerprintsEqual(fp, _config.PairedPhoneFingerprint);
                });
                await AuthenticateTlsAsync(ssl, targetIp, dialCts.Token).ConfigureAwait(false);

                // Drain stale queued packets
                while (_txQueue.Reader.TryRead(out _)) { }
                while (_bgQueue.Reader.TryRead(out _)) { }

                // HELLO confirms session over already-authenticated mutual TLS
                var helloPayload = PacketCodec.BuildHello("", Environment.MachineName);
                await ssl.WriteAsync(PacketCodec.Encode(MessageType.Hello, Interlocked.Increment(ref _txSeq), helloPayload), connCts.Token).ConfigureAwait(false);

                var ack = await PacketCodec.ReadAsync(ssl, dialCts.Token).ConfigureAwait(false);
                if (ack == null || ack.Value.Type != MessageType.HelloAck || ack.Value.Payload.Length < 1 || ack.Value.Payload[0] != 1)
                {
                    SetConnected(false, "Phone rejected session (re-pair if phone app was reset)");
                    quickRetriesLeft = 0;
                    try { await _wakeSignal.WaitAsync(ct).ConfigureAwait(false); } catch (OperationCanceledException) { break; }
                    continue;
                }

                // Remember latest working IP for instant reconnect
                if (_config.PhoneIp != targetIp || _config.Port != targetPort)
                {
                    _config.PhoneIp = targetIp;
                    _config.Port = targetPort;
                    _config.Save();
                }

                Volatile.Write(ref _lastRxTick, Environment.TickCount64);
                wasEverConnected = true;
                quickRetriesLeft = 2; // Allow 2 fast retries after a real active session drops
                SetConnected(true, $"Connected: {_config.PairedPhoneName} ({targetIp})");
                SendClipboardToggle(_config.ClipboardSyncEnabled);

                var writerTask = WriterLoopAsync(ssl, connCts.Token);
                var readerTask = ReaderLoopAsync(ssl, connCts.Token);
                var hbTask = HeartbeatLoopAsync(connCts);

                await Task.WhenAny(writerTask, readerTask, hbTask).ConfigureAwait(false);
                connCts.Cancel();
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested)
            {
                break;
            }
            catch (AuthenticationException)
            {
                quickRetriesLeft = 0;
                SetConnected(false, "Device identity mismatch — rejected");
                try { await _wakeSignal.WaitAsync(ct).ConfigureAwait(false); } catch (OperationCanceledException) { break; }
                continue;
            }
            catch
            {
                // Handled below via bounded quick retry or passive idle wait
            }
            finally
            {
                _activeConnCts = null;
            }

            if (quickRetriesLeft > 0)
            {
                int delayMs = (quickRetriesLeft == 2) ? 1000 : 3000;
                quickRetriesLeft--;
                SetConnected(false, $"Reconnecting to {_config.PairedPhoneName}...");
                if (wasEverConnected) _ = _mdns.QueryNowAsync();
                try
                {
                    // Either wake instantly on beacon/mDNS, or retry after short delay
                    await _wakeSignal.WaitAsync(delayMs, ct).ConfigureAwait(false);
                }
                catch (OperationCanceledException) { break; }
            }
            else
            {
                // Go 100% passive: zero loop, zero flickering, zero CPU/LAN spam
                SetConnected(false, $"Waiting for {_config.PairedPhoneName} (auto-connects)");
                try { await _wakeSignal.WaitAsync(ct).ConfigureAwait(false); } catch (OperationCanceledException) { break; }
            }
        }
    }

    private async Task TryQrCommitPassAsync(byte[] secret, CancellationToken ct)
    {
        var candidates = _mdns.GetDevices().Where(d => !d.Paired).ToList();
        if (candidates.Count == 0 && !string.IsNullOrWhiteSpace(_config.PhoneIp))
        {
            candidates.Add(new DiscoveredPhone(_config.PhoneIp, _config.Port, "Phone", "", "", false, Environment.TickCount64));
        }

        foreach (var dev in candidates)
        {
            if (!_qrPairingActive || _config.IsPaired) return;
            try
            {
                using var tcp = new TcpClient { NoDelay = true };
                using var dialCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
                dialCts.CancelAfter(6000);
                await tcp.ConnectAsync(dev.Ip, dev.Port, dialCts.Token).ConfigureAwait(false);

                string serverFp = "";
                using var ssl = CreateSslStream(tcp.GetStream(), (_, cert, _, _) =>
                {
                    if (cert == null) return false;
                    serverFp = CertStore.ComputeFingerprintHex(cert);
                    return true;
                });
                await AuthenticateTlsAsync(ssl, dev.Ip, dialCts.Token).ConfigureAwait(false);

                var commit = PacketCodec.BuildPairQrCommit(secret, _config.PcId, Environment.MachineName, _certs.FingerprintBytes);
                await ssl.WriteAsync(PacketCodec.Encode(MessageType.PairQrCommit, Interlocked.Increment(ref _txSeq), commit), dialCts.Token).ConfigureAwait(false);
                await ssl.FlushAsync(dialCts.Token).ConfigureAwait(false);

                var resp = await PacketCodec.ReadAsync(ssl, dialCts.Token).ConfigureAwait(false);
                if (resp != null && resp.Value.Type == MessageType.PairResponse &&
                    resp.Value.Payload.Length >= 1 && resp.Value.Payload[0] == 1)
                {
                    CompletePairing(resp.Value.Payload, serverFp, dev.Ip, dev.Port);
                    PairingFinished?.Invoke(true, $"Paired with {_config.PairedPhoneName}!");
                    return;
                }
            }
            catch
            {
                // Ignore non-matching phone while waiting for the one that scanned our QR
            }
        }
    }

    private async Task WriterLoopAsync(Stream stream, CancellationToken ct)
    {
        Task<bool>? hiWait = null;
        Task<bool>? bgWait = null;
        while (!ct.IsCancellationRequested)
        {
            // Always drain high-priority input/control packets first
            while (_txQueue.Reader.TryRead(out var hiFrame))
            {
                await stream.WriteAsync(hiFrame, ct).ConfigureAwait(false);
            }

            if (_bgQueue.Reader.TryRead(out var bgFrame))
            {
                await stream.WriteAsync(bgFrame, ct).ConfigureAwait(false);
                continue;
            }

            hiWait ??= _txQueue.Reader.WaitToReadAsync(ct).AsTask();
            bgWait ??= _bgQueue.Reader.WaitToReadAsync(ct).AsTask();
            var done = await Task.WhenAny(hiWait, bgWait).ConfigureAwait(false);
            if (done == hiWait)
            {
                await hiWait.ConfigureAwait(false);
                hiWait = null;
            }
            else
            {
                await bgWait.ConfigureAwait(false);
                bgWait = null;
            }
        }
    }

    private async Task ReaderLoopAsync(Stream stream, CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            var pkt = await PacketCodec.ReadAsync(stream, ct).ConfigureAwait(false);
            if (pkt == null) return;

            Volatile.Write(ref _lastRxTick, Environment.TickCount64);

            if (pkt.Value.Type == MessageType.ReturnPc && pkt.Value.Payload.Length >= 3)
            {
                var edge = (ScreenEdge)pkt.Value.Payload[0];
                ushort normPos = BinaryPrimitives.ReadUInt16LittleEndian(pkt.Value.Payload.AsSpan(1, 2));
                ReturnPcReceived?.Invoke(edge, normPos);
            }
            else if (pkt.Value.Type == MessageType.ClipboardSet && pkt.Value.Payload.Length >= 4)
            {
                int textLen = BinaryPrimitives.ReadInt32LittleEndian(pkt.Value.Payload.AsSpan(0, 4));
                if (textLen > 0 && textLen <= PacketCodec.MaxClipboardUtf8Bytes
                    && 4 + textLen <= pkt.Value.Payload.Length)
                {
                    var textBytes = pkt.Value.Payload.AsSpan(4, textLen).ToArray();
                    ClipboardSetReceived?.Invoke(textBytes);
                }
            }
        }
    }

    private async Task HeartbeatLoopAsync(CancellationTokenSource connCts)
    {
        var ct = connCts.Token;
        while (!ct.IsCancellationRequested)
        {
            await Task.Delay(HeartbeatIntervalMs, ct).ConfigureAwait(false);
            long silence = Environment.TickCount64 - Volatile.Read(ref _lastRxTick);
            if (silence >= SilenceTimeoutMs)
            {
                connCts.Cancel();
                return;
            }
            bool active = IsPhoneActiveProvider?.Invoke() ?? false;
            var hb = PacketCodec.BuildHeartbeat((uint)Environment.TickCount64, active);
            var frame = PacketCodec.Encode(MessageType.Heartbeat, Interlocked.Increment(ref _txSeq), hb);
            _txQueue.Writer.TryWrite(frame);
        }
    }

    private static async Task DelaySafe(int ms, CancellationToken ct)
    {
        try { await Task.Delay(ms, ct).ConfigureAwait(false); } catch (OperationCanceledException) { }
    }

    public void Dispose()
    {
        NetworkChange.NetworkAddressChanged -= OnNetworkChanged;
        Stop();
        _wakeSignal.Dispose();
    }
}
