# Keyck — Binary Protocol Specification (v1)

All multi-byte integers are **little-endian**.

## Packet Frame (10-byte header)

| Offset | Size | Field | Description |
|---|---|---|---|
| 0 | 2 | `Magic` | `0x4B`, `0x43` (`"KC"`) |
| 2 | 1 | `Version` | `0x01` |
| 3 | 1 | `Type` | Message type ID |
| 4 | 4 | `Seq` | Monotonic `uint32` sequence number |
| 8 | 2 | `Length` | Payload length in bytes (`uint16`) |
| 10 | `Length` | `Payload` | Message-specific body (`<= 4096` for control/input, `<= 65535` for `CLIPBOARD_SET`) |

## Message Types

| ID | Name | Direction | Payload |
|---|---|---|---|
| `0x01` | `HELLO` | PC → Phone | `tokenLen(1B)` `tokenUtf8` `nameLen(1B)` `nameUtf8` (legacy token field empty when mutually TLS-pinned) |
| `0x02` | `HELLO_ACK` | Phone → PC | `accepted(1B)` `width(uint16)` `height(uint16)` `rotation(1B)` |
| `0x03` | `PAIR_REQUEST` | PC → Phone | `idLen(1B)` `idUtf8` `nameLen(1B)` `nameUtf8` `pcFp(32B)` *(Allow/Deny fallback)* |
| `0x04` | `PAIR_RESPONSE` | Phone → PC | `allowed(1B)` `idLen(1B)` `idUtf8` `nameLen(1B)` `nameUtf8` `phoneFp(32B)` |
| `0x05` | `PAIR_QR_COMMIT` | PC → Phone | `secret(16B)` `idLen(1B)` `idUtf8` `nameLen(1B)` `nameUtf8` `pcFp(32B)` *(single-use QR)* |
| `0x10` | `ENTER_PHONE` | PC → Phone | `pcExitEdge(1B: 0=L,1=R,2=T,3=B)` `normPos(uint16: 0..65535)` `[optional edgeThresholdPx(uint16: 0=zero, 1..149=push+dwell, 150=double-bump)]` `[optional speedX100(uint16)]` |
| `0x11` | `RETURN_PC` | Phone → PC | `phoneExitEdge(1B)` `normPos(uint16: 0..65535)` |
| `0x20` | `MOUSE_MOVE` | PC → Phone | `dx(int16)` `dy(int16)` |
| `0x21` | `MOUSE_BUTTON` | PC → Phone | `button(1B: 1=L,2=R,3=M,4=Back,5=Fwd)` `action(1B: 0=Up,1=Down)` |
| `0x22` | `MOUSE_SCROLL` | PC → Phone | `vScroll(int16, x100 units)` `hScroll(int16, x100 units)` |
| `0x30` | `KEY_EVENT` | PC → Phone | `androidKeyCode(uint16)` `action(1B: 0=Up,1=Down,2=Repeat)` `modifiers(1B: bit0=Shift,bit1=Ctrl,bit2=Alt,bit3=Meta)` |
| `0x31` | `UNICODE_TEXT` | PC → Phone | *(Reserved)* |
| `0x40` | `HEARTBEAT` | PC → Phone | `timestampMs(uint32)` `[optional pcThinksActive(1B: 0/1)]` |
| `0x41` | `HEARTBEAT_ACK` | Phone → PC | `timestampMs(uint32)` |
| `0x42` | `RELEASE_ALL` | PC → Phone | *(empty)* |
| `0x50` | `DISPLAY_INFO` | Phone → PC | `width(uint16)` `height(uint16)` `rotation(1B)` |
| `0x60` | `CLIPBOARD_SET` | Bidirectional | `utf8Len(int32 LE, <= 65531)` `utf8Bytes` *(sent on low-priority queue; never blocks input)* |
| `0x61` | `CLIPBOARD_TOGGLE` | PC → Phone | `enabled(1B: 0=off, 1=on)` *(controls universal root-free clipboard sync)* |

## Watchdog & Security Notes

- **Transport:** Mutual-pinned TLS 1.3 (TLS 1.2 fallback) with ECDSA P-256 certificates verified once at handshake.
- **Zero per-move auth overhead:** No crypto or auth logic runs per mouse move beyond the encrypted TLS stream.
- **Heartbeat:** PC sends `HEARTBEAT` every `250 ms` (with 5th byte `pcThinksActive`). Phone replies with `HEARTBEAT_ACK`.
- **Desync self-heal:** If PC reports `PhoneActive` while phone is inactive for `2` consecutive heartbeats (`500 ms`), phone sends `RETURN_PC` using the last crossing edge and height.
- **Stuck-key safety:** Phone releases all held keys/buttons after `2000 ms` of silence. PC returns control to Windows immediately on TCP close or after `3000 ms` of silence.

## Root Daemon Local Socket Protocol (`@keyck_input_daemon`)

Peer UID is checked **once** at connect time via `SO_PEERCRED` (`LocalSocket.getPeerCredentials().getUid()`), accepting only:
- Dynamically resolved `com.keyck.android` UID
- UID `0` (root)
- UID `2000` (shell, dev/testing)

Fixed compact binary commands (no framing overhead):
- `0x01` `MOVE`: `float x (4B)`, `float y (4B)`, `int buttonState (4B)` (13 B)
- `0x02` `BUTTON`: `float x (4B)`, `float y (4B)`, `byte button`, `byte down`, `int buttonState (4B)` (15 B)
- `0x03` `SCROLL`: `float x (4B)`, `float y (4B)`, `float vScroll (4B)`, `float hScroll (4B)` (17 B)
- `0x04` `KEY`: `int keyCode (4B)`, `byte action`, `int metaState (4B)` (10 B)
- `0x05` `RELEASE_ALL` (1 B)
- `0x06` `WAKE` (1 B)
- `0x07` `PING` → replies `0x07` (1 B)
