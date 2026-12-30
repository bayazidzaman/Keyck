using System.Buffers.Binary;
using System.Text;

namespace Keyck.Protocol;

public readonly record struct Packet(MessageType Type, uint Seq, byte[] Payload);

public static class PacketCodec
{
    public const byte Magic0 = 0x4B; // 'K'
    public const byte Magic1 = 0x43; // 'C'
    public const byte Version = 0x01;
    public const int HeaderSize = 10;
    public const int MaxControlPayload = 4096;
    public const int MaxFramePayload = 65535;
    public const int MaxClipboardUtf8Bytes = MaxFramePayload - 4;

    public static byte[] Encode(MessageType type, uint seq, ReadOnlySpan<byte> payload)
    {
        var frame = new byte[HeaderSize + payload.Length];
        frame[0] = Magic0;
        frame[1] = Magic1;
        frame[2] = Version;
        frame[3] = (byte)type;
        BinaryPrimitives.WriteUInt32LittleEndian(frame.AsSpan(4, 4), seq);
        BinaryPrimitives.WriteUInt16LittleEndian(frame.AsSpan(8, 2), (ushort)payload.Length);
        payload.CopyTo(frame.AsSpan(HeaderSize));
        return frame;
    }

    public static async Task<Packet?> ReadAsync(Stream stream, CancellationToken ct)
    {
        var header = new byte[HeaderSize];
        if (!await ReadExactlyAsync(stream, header, ct).ConfigureAwait(false))
            return null;

        if (header[0] != Magic0 || header[1] != Magic1)
            throw new InvalidDataException("Invalid Keyck packet magic");
        if (header[2] != Version)
            throw new InvalidDataException($"Unsupported Keyck protocol version {header[2]}");

        var type = (MessageType)header[3];
        var seq = BinaryPrimitives.ReadUInt32LittleEndian(header.AsSpan(4, 4));
        var len = BinaryPrimitives.ReadUInt16LittleEndian(header.AsSpan(8, 2));
        int maxAllowed = type == MessageType.ClipboardSet ? MaxFramePayload : MaxControlPayload;
        if (len > maxAllowed)
            throw new InvalidDataException($"Packet too large: {len} for {type}");

        var payload = len == 0 ? Array.Empty<byte>() : new byte[len];
        if (len > 0 && !await ReadExactlyAsync(stream, payload, ct).ConfigureAwait(false))
            return null;

        return new Packet(type, seq, payload);
    }

    private static async Task<bool> ReadExactlyAsync(Stream stream, byte[] buffer, CancellationToken ct)
    {
        int offset = 0;
        while (offset < buffer.Length)
        {
            int n = await stream.ReadAsync(buffer.AsMemory(offset, buffer.Length - offset), ct).ConfigureAwait(false);
            if (n <= 0) return false;
            offset += n;
        }
        return true;
    }

    public static byte[] BuildHello(string token, string deviceName)
    {
        var tokBytes = Encoding.UTF8.GetBytes(token ?? "");
        var nameBytes = Encoding.UTF8.GetBytes(deviceName ?? Environment.MachineName);
        if (tokBytes.Length > 255) tokBytes = tokBytes[..255];
        if (nameBytes.Length > 255) nameBytes = nameBytes[..255];

        var buf = new byte[2 + tokBytes.Length + nameBytes.Length];
        buf[0] = (byte)tokBytes.Length;
        tokBytes.CopyTo(buf, 1);
        buf[1 + tokBytes.Length] = (byte)nameBytes.Length;
        nameBytes.CopyTo(buf, 2 + tokBytes.Length);
        return buf;
    }

    public static byte[] BuildEnterPhone(ScreenEdge pcExitEdge, ushort normPos, ushort edgeThresholdPx = 0, ushort speedX100 = 100)
    {
        var buf = new byte[7];
        buf[0] = (byte)pcExitEdge;
        BinaryPrimitives.WriteUInt16LittleEndian(buf.AsSpan(1, 2), normPos);
        BinaryPrimitives.WriteUInt16LittleEndian(buf.AsSpan(3, 2), edgeThresholdPx);
        BinaryPrimitives.WriteUInt16LittleEndian(buf.AsSpan(5, 2), speedX100);
        return buf;
    }

    public static byte[] BuildMouseMove(short dx, short dy)
    {
        var buf = new byte[4];
        BinaryPrimitives.WriteInt16LittleEndian(buf.AsSpan(0, 2), dx);
        BinaryPrimitives.WriteInt16LittleEndian(buf.AsSpan(2, 2), dy);
        return buf;
    }

    public static byte[] BuildMouseButton(byte button, bool down)
        => new[] { button, (byte)(down ? 1 : 0) };

    public static byte[] BuildMouseScroll(short vScrollX100, short hScrollX100)
    {
        var buf = new byte[4];
        BinaryPrimitives.WriteInt16LittleEndian(buf.AsSpan(0, 2), vScrollX100);
        BinaryPrimitives.WriteInt16LittleEndian(buf.AsSpan(2, 2), hScrollX100);
        return buf;
    }

    public static byte[] BuildKeyEvent(ushort androidKeyCode, byte action, byte modifiers)
    {
        var buf = new byte[4];
        BinaryPrimitives.WriteUInt16LittleEndian(buf.AsSpan(0, 2), androidKeyCode);
        buf[2] = action;
        buf[3] = modifiers;
        return buf;
    }

    public static byte[] BuildHeartbeat(uint timestampMs, bool phoneActive = false)
    {
        var buf = new byte[5];
        BinaryPrimitives.WriteUInt32LittleEndian(buf.AsSpan(0, 4), timestampMs);
        buf[4] = (byte)(phoneActive ? 1 : 0);
        return buf;
    }

    public static byte[] BuildClipboardSet(ReadOnlySpan<byte> utf8Bytes)
    {
        if (utf8Bytes.Length > MaxClipboardUtf8Bytes)
            throw new ArgumentOutOfRangeException(nameof(utf8Bytes), "Clipboard payload exceeds 64 KB cap.");
        var buf = new byte[4 + utf8Bytes.Length];
        BinaryPrimitives.WriteInt32LittleEndian(buf.AsSpan(0, 4), utf8Bytes.Length);
        utf8Bytes.CopyTo(buf.AsSpan(4));
        return buf;
    }

    public static byte[] BuildPairRequest(string pcId, string pcName, ReadOnlySpan<byte> pcFpBytes)
    {
        var idBytes = Encoding.UTF8.GetBytes(pcId ?? "");
        var nameBytes = Encoding.UTF8.GetBytes(pcName ?? Environment.MachineName);
        if (idBytes.Length > 128) idBytes = idBytes[..128];
        if (nameBytes.Length > 128) nameBytes = nameBytes[..128];

        var buf = new byte[2 + idBytes.Length + nameBytes.Length + 32];
        int o = 0;
        buf[o++] = (byte)idBytes.Length;
        idBytes.CopyTo(buf.AsSpan(o)); o += idBytes.Length;
        buf[o++] = (byte)nameBytes.Length;
        nameBytes.CopyTo(buf.AsSpan(o)); o += nameBytes.Length;
        pcFpBytes[..Math.Min(32, pcFpBytes.Length)].CopyTo(buf.AsSpan(o));
        return buf;
    }

    public static byte[] BuildPairQrCommit(ReadOnlySpan<byte> secret16, string pcId, string pcName, ReadOnlySpan<byte> pcFpBytes)
    {
        var idBytes = Encoding.UTF8.GetBytes(pcId ?? "");
        var nameBytes = Encoding.UTF8.GetBytes(pcName ?? Environment.MachineName);
        if (idBytes.Length > 128) idBytes = idBytes[..128];
        if (nameBytes.Length > 128) nameBytes = nameBytes[..128];

        var buf = new byte[16 + 2 + idBytes.Length + nameBytes.Length + 32];
        int o = 0;
        secret16[..Math.Min(16, secret16.Length)].CopyTo(buf.AsSpan(o)); o += 16;
        buf[o++] = (byte)idBytes.Length;
        idBytes.CopyTo(buf.AsSpan(o)); o += idBytes.Length;
        buf[o++] = (byte)nameBytes.Length;
        nameBytes.CopyTo(buf.AsSpan(o)); o += nameBytes.Length;
        pcFpBytes[..Math.Min(32, pcFpBytes.Length)].CopyTo(buf.AsSpan(o));
        return buf;
    }
}
