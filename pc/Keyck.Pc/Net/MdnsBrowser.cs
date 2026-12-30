using System.Net;
using System.Net.Sockets;
using System.Text;

namespace Keyck.Pc.Net;

public sealed record DiscoveredPhone(
    string Ip,
    int Port,
    string InstanceName,
    string PhoneId,
    string FpShort,
    bool Paired,
    long SeenTick
);

/// <summary>
/// Lightweight pure-C# mDNS browser for _keyck._tcp.local (224.0.0.251:5353).
/// Zero external dependencies; clean open-source footprint.
/// </summary>
public sealed class MdnsBrowser : IDisposable
{
    public const string ServiceType = "_keyck._tcp.local";
    public const int BeaconPort = 24811;
    private static readonly IPAddress MdnsAddr = IPAddress.Parse("224.0.0.251");
    private const int MdnsPort = 5353;

    public event Action<DiscoveredPhone>? PhoneDiscovered;

    private readonly object _lock = new();
    private readonly Dictionary<string, DiscoveredPhone> _devices = new(StringComparer.OrdinalIgnoreCase);
    private CancellationTokenSource? _cts;
    private UdpClient? _udp;
    private UdpClient? _beaconUdp;

    public void Start()
    {
        Stop();
        _cts = new CancellationTokenSource();
        _ = Task.Run(() => RunMdnsAsync(_cts.Token));
        _ = Task.Run(() => RunBeaconListenerAsync(_cts.Token));
    }

    public void Stop()
    {
        _cts?.Cancel();
        _cts?.Dispose();
        _cts = null;
        try { _udp?.Close(); _udp?.Dispose(); } catch { }
        try { _beaconUdp?.Close(); _beaconUdp?.Dispose(); } catch { }
        _udp = null;
        _beaconUdp = null;
    }

    public IReadOnlyList<DiscoveredPhone> GetDevices()
    {
        lock (_lock)
        {
            long cutoff = Environment.TickCount64 - 30_000;
            return _devices.Values.Where(d => d.SeenTick >= cutoff).ToList();
        }
    }

    public async Task QueryNowAsync()
    {
        var u = _udp;
        if (u == null) return;
        try
        {
            var pkt = BuildPtrQuery(ServiceType);
            await u.SendAsync(pkt, pkt.Length, new IPEndPoint(MdnsAddr, MdnsPort)).ConfigureAwait(false);
        }
        catch { }
    }

    private async Task RunMdnsAsync(CancellationToken ct)
    {
        // Zero polling loop: send one initial query, then listen passively for announcements.
        while (!ct.IsCancellationRequested)
        {
            try
            {
                _udp = new UdpClient(AddressFamily.InterNetwork);
                _udp.Client.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
                _udp.Client.Bind(new IPEndPoint(IPAddress.Any, MdnsPort));
                _udp.JoinMulticastGroup(MdnsAddr);

                _ = QueryNowAsync();
                await ReceiveLoopAsync(_udp, ct).ConfigureAwait(false);
            }
            catch (OperationCanceledException)
            {
                break;
            }
            catch
            {
                try { _udp?.Dispose(); } catch { }
                _udp = null;
                try { await Task.Delay(5000, ct).ConfigureAwait(false); } catch { break; }
            }
        }
    }

    private async Task RunBeaconListenerAsync(CancellationToken ct)
    {
        // Passive listener for single-shot UDP wake-up hints from the phone (port 24811).
        while (!ct.IsCancellationRequested)
        {
            try
            {
                _beaconUdp = new UdpClient(AddressFamily.InterNetwork);
                _beaconUdp.Client.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
                _beaconUdp.Client.Bind(new IPEndPoint(IPAddress.Any, BeaconPort));

                while (!ct.IsCancellationRequested)
                {
                    var res = await _beaconUdp.ReceiveAsync(ct).ConfigureAwait(false);
                    var text = Encoding.UTF8.GetString(res.Buffer);
                    if (!text.StartsWith("KEYCK1|", StringComparison.Ordinal)) continue;
                    var parts = text.Split('|');
                    if (parts.Length < 5) continue;
                    if (!int.TryParse(parts[1], out int port) || port <= 0 || port > 65535) continue;
                    string fpShort = parts[2].Trim().ToLowerInvariant();
                    string phoneId = parts[3].Trim();
                    bool paired = parts[4].Trim() == "1";
                    if (string.IsNullOrEmpty(fpShort)) continue;

                    var dev = new DiscoveredPhone(
                        res.RemoteEndPoint.Address.ToString(),
                        port,
                        "Keyck Phone",
                        phoneId,
                        fpShort,
                        paired,
                        Environment.TickCount64
                    );
                    lock (_lock)
                    {
                        _devices[fpShort] = dev;
                    }
                    PhoneDiscovered?.Invoke(dev);
                }
            }
            catch (OperationCanceledException)
            {
                break;
            }
            catch
            {
                try { _beaconUdp?.Dispose(); } catch { }
                _beaconUdp = null;
                try { await Task.Delay(5000, ct).ConfigureAwait(false); } catch { break; }
            }
        }
    }

    private async Task ReceiveLoopAsync(UdpClient udp, CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            var res = await udp.ReceiveAsync(ct).ConfigureAwait(false);
            ParseResponse(res.Buffer, res.RemoteEndPoint.Address.ToString());
        }
    }

    private static byte[] BuildPtrQuery(string serviceName)
    {
        using var ms = new MemoryStream();
        // DNS Header: ID=0, Flags=0, QDCOUNT=1
        ms.Write(new byte[] { 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0 });
        foreach (var label in serviceName.Split('.'))
        {
            var bytes = Encoding.UTF8.GetBytes(label);
            ms.WriteByte((byte)bytes.Length);
            ms.Write(bytes);
        }
        ms.WriteByte(0); // root label
        ms.Write(new byte[] { 0, 12, 0, 1 }); // QTYPE=PTR(12), QCLASS=IN(1)
        return ms.ToArray();
    }

    private void ParseResponse(byte[] msg, string senderIp)
    {
        if (msg.Length < 12) return;
        int flags = (msg[2] << 8) | msg[3];
        if ((flags & 0x8000) == 0) return; // Ignore queries

        int qdCount = (msg[4] << 8) | msg[5];
        int anCount = (msg[6] << 8) | msg[7];
        int nsCount = (msg[8] << 8) | msg[9];
        int arCount = (msg[10] << 8) | msg[11];
        int totalRr = anCount + nsCount + arCount;

        int pos = 12;
        for (int i = 0; i < qdCount; i++)
        {
            if (!SkipName(msg, ref pos) || pos + 4 > msg.Length) return;
            pos += 4;
        }

        var ptrMatches = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var srvs = new Dictionary<string, (string host, int port)>(StringComparer.OrdinalIgnoreCase);
        var txts = new Dictionary<string, Dictionary<string, string>>(StringComparer.OrdinalIgnoreCase);
        var ipv4s = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);

        for (int i = 0; i < totalRr; i++)
        {
            if (!ReadName(msg, ref pos, out var name) || pos + 10 > msg.Length) return;
            int rtype = (msg[pos] << 8) | msg[pos + 1];
            int rdLen = (msg[pos + 8] << 8) | msg[pos + 9];
            pos += 10;
            if (pos + rdLen > msg.Length) return;
            int rStart = pos;

            switch (rtype)
            {
                case 12: // PTR
                {
                    int p = rStart;
                    if (ReadName(msg, ref p, out var target) &&
                        name.Equals(ServiceType, StringComparison.OrdinalIgnoreCase))
                    {
                        ptrMatches.Add(target);
                    }
                    break;
                }
                case 33: // SRV
                {
                    if (rdLen >= 6)
                    {
                        int port = (msg[rStart + 4] << 8) | msg[rStart + 5];
                        int p = rStart + 6;
                        if (ReadName(msg, ref p, out var host))
                        {
                            srvs[name] = (host, port);
                        }
                    }
                    break;
                }
                case 16: // TXT
                {
                    var dict = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
                    int p = rStart;
                    int end = rStart + rdLen;
                    while (p < end)
                    {
                        int len = msg[p++];
                        if (p + len > end) break;
                        var kv = Encoding.UTF8.GetString(msg, p, len);
                        p += len;
                        int eq = kv.IndexOf('=');
                        if (eq > 0)
                            dict[kv[..eq]] = kv[(eq + 1)..];
                    }
                    txts[name] = dict;
                    break;
                }
                case 1: // A (IPv4)
                {
                    if (rdLen == 4)
                    {
                        var ip = $"{msg[rStart]}.{msg[rStart + 1]}.{msg[rStart + 2]}.{msg[rStart + 3]}";
                        ipv4s[name] = ip;
                    }
                    break;
                }
            }

            pos = rStart + rdLen;
        }

        // Emit any Keyck service instance found in this packet
        foreach (var inst in ptrMatches.Concat(srvs.Keys).Distinct(StringComparer.OrdinalIgnoreCase))
        {
            if (!inst.Contains("._keyck._tcp.local", StringComparison.OrdinalIgnoreCase)) continue;
            if (!srvs.TryGetValue(inst, out var srv)) continue;

            string ip = ipv4s.TryGetValue(srv.host, out var aIp) ? aIp : senderIp;
            string fpShort = "";
            string phoneId = "";
            bool paired = false;
            if (txts.TryGetValue(inst, out var txt))
            {
                txt.TryGetValue("fp", out fpShort!);
                txt.TryGetValue("id", out phoneId!);
                if (txt.TryGetValue("paired", out var pVal))
                    paired = pVal == "1" || pVal.Equals("true", StringComparison.OrdinalIgnoreCase);
            }
            if (string.IsNullOrEmpty(fpShort)) continue;

            var friendly = inst.Split("._keyck._tcp.local", StringSplitOptions.RemoveEmptyEntries)[0];
            var dev = new DiscoveredPhone(ip, srv.port, friendly, phoneId ?? "", fpShort.ToLowerInvariant(), paired, Environment.TickCount64);
            lock (_lock)
            {
                _devices[fpShort.ToLowerInvariant()] = dev;
            }
            PhoneDiscovered?.Invoke(dev);
        }
    }

    private static bool SkipName(byte[] msg, ref int pos)
    {
        while (pos < msg.Length)
        {
            byte len = msg[pos];
            if (len == 0) { pos++; return true; }
            if ((len & 0xC0) == 0xC0) { pos += 2; return pos <= msg.Length; }
            pos += 1 + len;
        }
        return false;
    }

    private static bool ReadName(byte[] msg, ref int pos, out string name)
    {
        var sb = new StringBuilder();
        int cur = pos;
        bool jumped = false;
        int safety = 0;

        while (cur < msg.Length && safety++ < 64)
        {
            byte len = msg[cur];
            if (len == 0)
            {
                if (!jumped) pos = cur + 1;
                name = sb.ToString();
                return true;
            }
            if ((len & 0xC0) == 0xC0)
            {
                if (cur + 1 >= msg.Length) { name = ""; return false; }
                if (!jumped) pos = cur + 2;
                cur = ((len & 0x3F) << 8) | msg[cur + 1];
                jumped = true;
                continue;
            }
            cur++;
            if (cur + len > msg.Length) { name = ""; return false; }
            if (sb.Length > 0) sb.Append('.');
            sb.Append(Encoding.UTF8.GetString(msg, cur, len));
            cur += len;
        }

        name = "";
        return false;
    }

    public void Dispose() => Stop();
}
