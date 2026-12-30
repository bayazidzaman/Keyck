package com.keyck.android.backend;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Connects to the privileged Keyck root daemon over @keyck_input_daemon.
 * Uses a single reusable byte buffer and synchronized writes so per-move
 * latency stays minimal with zero GC pressure.
 */
public final class RootInputBackend implements InputBackend {
    private static final String TAG = "KeyckRootBackend";
    private static final String SOCKET_NAME = "keyck_input_daemon";

    private static final byte CMD_MOVE = 0x01;
    private static final byte CMD_BUTTON = 0x02;
    private static final byte CMD_SCROLL = 0x03;
    private static final byte CMD_KEY = 0x04;
    private static final byte CMD_RELEASE_ALL = 0x05;
    private static final byte CMD_WAKE = 0x06;
    private static final byte CMD_PING = 0x07;

    private final Object lock = new Object();
    private final byte[] buf = new byte[20];
    private LocalSocket socket;
    private OutputStream out;
    private InputStream in;
    private volatile boolean ready = false;
    private long lastReconnectAttemptMs = 0L;

    private static void putFloatBE(byte[] b, int off, float v) {
        int bits = Float.floatToIntBits(v);
        b[off]     = (byte) (bits >>> 24);
        b[off + 1] = (byte) (bits >>> 16);
        b[off + 2] = (byte) (bits >>> 8);
        b[off + 3] = (byte) bits;
    }

    private static void putIntBE(byte[] b, int off, int v) {
        b[off]     = (byte) (v >>> 24);
        b[off + 1] = (byte) (v >>> 16);
        b[off + 2] = (byte) (v >>> 8);
        b[off + 3] = (byte) v;
    }

    @Override
    public boolean connect() {
        synchronized (lock) {
            if (ready && socket != null && socket.isConnected()) {
                return true;
            }
            closeLocked();
            try {
                LocalSocket s = new LocalSocket();
                s.connect(new LocalSocketAddress(SOCKET_NAME, LocalSocketAddress.Namespace.ABSTRACT));
                s.setSendBufferSize(65536);
                OutputStream o = s.getOutputStream();
                InputStream i = s.getInputStream();

                // Verify daemon accepted our peer UID (Amendment 1)
                o.write(CMD_PING);
                o.flush();
                int reply = i.read();
                if (reply != CMD_PING) {
                    s.close();
                    Log.e(TAG, "Daemon rejected handshake or wrong reply: " + reply);
                    return false;
                }

                socket = s;
                out = o;
                in = i;
                ready = true;
                Log.i(TAG, "Connected to @" + SOCKET_NAME);
                return true;
            } catch (IOException e) {
                Log.w(TAG, "Failed to connect to daemon: " + e.getMessage());
                closeLocked();
                return false;
            }
        }
    }

    @Override
    public boolean isReady() {
        return ready;
    }

    private void sendLocked(int len) {
        if (!ready || out == null) {
            long now = android.os.SystemClock.uptimeMillis();
            if (now - lastReconnectAttemptMs < 300L) return;
            lastReconnectAttemptMs = now;
            if (!connect()) return;
        }
        try {
            out.write(buf, 0, len);
            out.flush();
        } catch (IOException e) {
            Log.w(TAG, "Daemon write failed (" + e.getMessage() + "), reconnecting once...");
            closeLocked();
            lastReconnectAttemptMs = android.os.SystemClock.uptimeMillis();
            if (connect() && out != null) {
                try {
                    out.write(buf, 0, len);
                    out.flush();
                } catch (IOException e2) {
                    closeLocked();
                }
            }
        }
    }

    @Override
    public void wakeScreen() {
        synchronized (lock) {
            buf[0] = CMD_WAKE;
            sendLocked(1);
        }
    }

    @Override
    public void injectMouseMove(float x, float y, int buttonState) {
        synchronized (lock) {
            buf[0] = CMD_MOVE;
            putFloatBE(buf, 1, x);
            putFloatBE(buf, 5, y);
            putIntBE(buf, 9, buttonState);
            sendLocked(13);
        }
    }

    @Override
    public void injectMouseButton(float x, float y, int button, boolean down, int buttonState) {
        synchronized (lock) {
            buf[0] = CMD_BUTTON;
            putFloatBE(buf, 1, x);
            putFloatBE(buf, 5, y);
            buf[9] = (byte) button;
            buf[10] = (byte) (down ? 1 : 0);
            putIntBE(buf, 11, buttonState);
            sendLocked(15);
        }
    }

    @Override
    public void injectMouseScroll(float x, float y, float vScroll, float hScroll) {
        synchronized (lock) {
            buf[0] = CMD_SCROLL;
            putFloatBE(buf, 1, x);
            putFloatBE(buf, 5, y);
            putFloatBE(buf, 9, vScroll);
            putFloatBE(buf, 13, hScroll);
            sendLocked(17);
        }
    }

    @Override
    public void injectKey(int androidKeyCode, int action, int metaState) {
        synchronized (lock) {
            buf[0] = CMD_KEY;
            putIntBE(buf, 1, androidKeyCode);
            buf[5] = (byte) action;
            putIntBE(buf, 6, metaState);
            sendLocked(10);
        }
    }

    @Override
    public void releaseAll() {
        synchronized (lock) {
            if (!ready) return;
            buf[0] = CMD_RELEASE_ALL;
            sendLocked(1);
        }
    }

    private void closeLocked() {
        ready = false;
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
        socket = null;
        out = null;
        in = null;
    }

    @Override
    public void disconnect() {
        synchronized (lock) {
            closeLocked();
        }
    }
}
