package com.keyck.android.core;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Keyck v1 little-endian binary protocol codec (matches docs/protocol.md).
 */
public final class ProtocolCodec {
    public static final byte MAGIC_0 = 0x4B; // 'K'
    public static final byte MAGIC_1 = 0x43; // 'C'
    public static final byte VERSION = 0x01;
    public static final int HEADER_SIZE = 10;

    public static final int TYPE_HELLO         = 0x01;
    public static final int TYPE_HELLO_ACK     = 0x02;
    public static final int TYPE_ENTER_PHONE   = 0x10;
    public static final int TYPE_RETURN_PC     = 0x11;
    public static final int TYPE_MOUSE_MOVE    = 0x20;
    public static final int TYPE_MOUSE_BUTTON  = 0x21;
    public static final int TYPE_MOUSE_SCROLL  = 0x22;
    public static final int TYPE_KEY_EVENT     = 0x30;
    public static final int TYPE_UNICODE_TEXT  = 0x31;
    public static final int TYPE_HEARTBEAT     = 0x40;
    public static final int TYPE_HEARTBEAT_ACK = 0x41;
    public static final int TYPE_RELEASE_ALL   = 0x42;
    public static final int TYPE_DISPLAY_INFO     = 0x50;
    public static final int TYPE_CLIPBOARD_SET    = 0x60;
    public static final int TYPE_CLIPBOARD_TOGGLE = 0x61;

    public static final int MAX_CONTROL_PAYLOAD = 4096;
    public static final int MAX_FRAME_PAYLOAD = 65535;
    public static final int MAX_CLIPBOARD_UTF8_BYTES = MAX_FRAME_PAYLOAD - 4;

    public static final int EDGE_LEFT   = 0;
    public static final int EDGE_RIGHT  = 1;
    public static final int EDGE_TOP    = 2;
    public static final int EDGE_BOTTOM = 3;

    public static final class Packet {
        public int type;
        public long seq;
        public byte[] payload = new byte[0];
        public int length;
    }

    private ProtocolCodec() {}

    private static void readFully(InputStream in, byte[] dst, int off, int len) throws IOException {
        int total = 0;
        while (total < len) {
            int n = in.read(dst, off + total, len - total);
            if (n < 0) throw new EOFException();
            total += n;
        }
    }

    public static boolean readPacket(InputStream in, byte[] headerBuf, Packet out) throws IOException {
        readFully(in, headerBuf, 0, HEADER_SIZE);
        if (headerBuf[0] != MAGIC_0 || headerBuf[1] != MAGIC_1) {
            throw new IOException("Invalid packet magic");
        }
        if (headerBuf[2] != VERSION) {
            throw new IOException("Unsupported protocol version: " + (headerBuf[2] & 0xFF));
        }
        out.type = headerBuf[3] & 0xFF;
        out.seq = ((long) (headerBuf[4] & 0xFF))
            | ((long) (headerBuf[5] & 0xFF) << 8)
            | ((long) (headerBuf[6] & 0xFF) << 16)
            | ((long) (headerBuf[7] & 0xFF) << 24);
        int len = (headerBuf[8] & 0xFF) | ((headerBuf[9] & 0xFF) << 8);
        int maxAllowed = (out.type == TYPE_CLIPBOARD_SET) ? MAX_FRAME_PAYLOAD : MAX_CONTROL_PAYLOAD;
        if (len > maxAllowed) {
            throw new IOException("Packet too large: " + len);
        }
        if (out.payload.length < len) {
            out.payload = new byte[len];
        }
        out.length = len;
        if (len > 0) {
            readFully(in, out.payload, 0, len);
        }
        return true;
    }

    public static void writePacket(OutputStream out, int type, long seq, byte[] payload, int length) throws IOException {
        byte[] frame = new byte[HEADER_SIZE + length];
        frame[0] = MAGIC_0;
        frame[1] = MAGIC_1;
        frame[2] = VERSION;
        frame[3] = (byte) type;
        frame[4] = (byte) (seq & 0xFF);
        frame[5] = (byte) ((seq >>> 8) & 0xFF);
        frame[6] = (byte) ((seq >>> 16) & 0xFF);
        frame[7] = (byte) ((seq >>> 24) & 0xFF);
        frame[8] = (byte) (length & 0xFF);
        frame[9] = (byte) ((length >>> 8) & 0xFF);
        if (length > 0 && payload != null) {
            System.arraycopy(payload, 0, frame, HEADER_SIZE, length);
        }
        out.write(frame);
        out.flush();
    }

    public static ByteBuffer wrapLE(byte[] buf, int len) {
        return ByteBuffer.wrap(buf, 0, len).order(ByteOrder.LITTLE_ENDIAN);
    }
}
