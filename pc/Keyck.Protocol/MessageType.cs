namespace Keyck.Protocol;

public enum MessageType : byte
{
    Hello = 0x01,
    HelloAck = 0x02,
    PairRequest = 0x03,
    PairResponse = 0x04,
    PairQrCommit = 0x05,
    EnterPhone = 0x10,
    ReturnPc = 0x11,
    MouseMove = 0x20,
    MouseButton = 0x21,
    MouseScroll = 0x22,
    KeyEvent = 0x30,
    UnicodeText = 0x31,
    Heartbeat = 0x40,
    HeartbeatAck = 0x41,
    ReleaseAll = 0x42,
    DisplayInfo = 0x50,
    ClipboardSet = 0x60,
    ClipboardToggle = 0x61
}

public enum ScreenEdge : byte
{
    Left = 0,
    Right = 1,
    Top = 2,
    Bottom = 3
}

public static class MouseButtons
{
    public const byte Left = 1;
    public const byte Right = 2;
    public const byte Middle = 3;
    public const byte Back = 4;
    public const byte Forward = 5;
}

public static class ModifierFlags
{
    public const byte Shift = 0x01;
    public const byte Ctrl = 0x02;
    public const byte Alt = 0x04;
    public const byte Meta = 0x08;
}
