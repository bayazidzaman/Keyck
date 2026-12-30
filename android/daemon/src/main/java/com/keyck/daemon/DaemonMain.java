package com.keyck.daemon;

import android.net.Credentials;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.system.Os;
import android.system.StructStat;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;

/**
 * Keyck privileged input daemon (runs via app_process as root UID 0).
 *
 * Security (Amendment 1):
 *   Listens on abstract Unix socket @keyck_input_daemon and verifies the
 *   connecting peer's UID once at connect time using SO_PEERCRED
 *   (LocalSocket.getPeerCredentials().getUid()). Accepts only the dynamically
 *   resolved com.keyck.android UID, root (0), or shell (2000) for development.
 *   Zero auth overhead per input event.
 */
public final class DaemonMain {
    private static final String SOCKET_NAME = "keyck_input_daemon";
    private static final String APP_DATA_DIR = "/data/data/com.keyck.android";
    private static final int UID_ROOT = 0;
    private static final int UID_SHELL = 2000;

    private static final int CMD_MOVE = 0x01;
    private static final int CMD_BUTTON = 0x02;
    private static final int CMD_SCROLL = 0x03;
    private static final int CMD_KEY = 0x04;
    private static final int CMD_RELEASE_ALL = 0x05;
    private static final int CMD_WAKE = 0x06;
    private static final int CMD_PING = 0x07;

    private static int cachedAppUid = -1;

    private static int resolveAppUid() {
        try {
            StructStat st = Os.stat(APP_DATA_DIR);
            if (st != null && st.st_uid >= 10000) {
                cachedAppUid = st.st_uid;
                return cachedAppUid;
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static boolean isAuthorizedPeer(int peerUid) {
        if (peerUid == UID_ROOT || peerUid == UID_SHELL) {
            return true;
        }
        if (cachedAppUid >= 10000 && peerUid == cachedAppUid) {
            return true;
        }
        // Re-resolve in case com.keyck.android was reinstalled with a new UID
        int freshUid = resolveAppUid();
        return freshUid >= 10000 && peerUid == freshUid;
    }

    private static final Object CLIENT_LOCK = new Object();
    private static volatile LocalSocket activeClient = null;

    private static void handleClient(final LocalSocket client, final InputInjector injector) {
        try {
            Credentials creds = client.getPeerCredentials();
            int peerUid = (creds != null) ? creds.getUid() : -1;
            if (!isAuthorizedPeer(peerUid)) {
                System.err.println("KeyckDaemon: REJECTED unauthorized peer uid=" + peerUid);
                client.close();
                return;
            }
            System.out.println("KeyckDaemon: accepted peer uid=" + peerUid);

            client.setReceiveBufferSize(65536);
            DataInputStream in = new DataInputStream(new BufferedInputStream(client.getInputStream(), 4096));
            OutputStream out = client.getOutputStream();

            boolean claimedActive = false;
            while (true) {
                int cmd = in.read();
                if (cmd < 0) {
                    break;
                }
                // Ping never kicks an existing active session
                if (cmd == CMD_PING) {
                    out.write(CMD_PING);
                    out.flush();
                    continue;
                }
                if (!claimedActive) {
                    claimedActive = true;
                    synchronized (CLIENT_LOCK) {
                        LocalSocket prev = activeClient;
                        activeClient = client;
                        if (prev != null && prev != client) {
                            try { prev.close(); } catch (IOException ignored) {}
                        }
                    }
                }
                switch (cmd) {
                    case CMD_MOVE: {
                        float x = in.readFloat();
                        float y = in.readFloat();
                        int buttonState = in.readInt();
                        injector.move(x, y, buttonState);
                        break;
                    }
                    case CMD_BUTTON: {
                        float x = in.readFloat();
                        float y = in.readFloat();
                        int button = in.readUnsignedByte();
                        boolean down = in.readUnsignedByte() != 0;
                        int buttonState = in.readInt();
                        injector.button(x, y, button, down, buttonState);
                        break;
                    }
                    case CMD_SCROLL: {
                        float x = in.readFloat();
                        float y = in.readFloat();
                        float vScroll = in.readFloat();
                        float hScroll = in.readFloat();
                        injector.scroll(x, y, vScroll, hScroll);
                        break;
                    }
                    case CMD_KEY: {
                        int keyCode = in.readInt();
                        int action = in.readUnsignedByte();
                        int metaState = in.readInt();
                        injector.key(keyCode, action, metaState);
                        break;
                    }
                    case CMD_RELEASE_ALL: {
                        injector.releaseAll();
                        break;
                    }
                    case CMD_WAKE: {
                        injector.wakeScreen();
                        break;
                    }
                    case CMD_PING: {
                        out.write(CMD_PING);
                        out.flush();
                        break;
                    }
                    default:
                        System.err.println("KeyckDaemon: unknown cmd 0x" + Integer.toHexString(cmd));
                        return;
                }
            }
        } catch (EOFException ignored) {
        } catch (IOException e) {
            System.err.println("KeyckDaemon: client io error: " + e.getMessage());
        } finally {
            boolean isCurrent;
            synchronized (CLIENT_LOCK) {
                isCurrent = (activeClient == client);
                if (isCurrent) {
                    activeClient = null;
                }
            }
            if (isCurrent) {
                injector.releaseAll();
            }
            try {
                client.close();
            } catch (IOException ignored) {
            }
            System.out.println("KeyckDaemon: client disconnected (current=" + isCurrent + ")");
        }
    }

    public static void main(String[] args) {
        final InputInjector injector = new InputInjector();
        if (!injector.init()) {
            System.err.println("KeyckDaemon: FATAL - could not initialize InputManager");
            System.exit(1);
        }

        resolveAppUid();
        System.out.println("KeyckDaemon: resolved app uid=" + cachedAppUid + ", listening on @" + SOCKET_NAME);

        LocalServerSocket server = null;
        try {
            server = new LocalServerSocket(SOCKET_NAME);
            while (true) {
                final LocalSocket client = server.accept();
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        handleClient(client, injector);
                    }
                }, "KeyckDaemonClient");
                t.setDaemon(true);
                t.start();
            }
        } catch (IOException e) {
            System.err.println("KeyckDaemon: server error: " + e.getMessage());
            System.exit(2);
        } finally {
            if (server != null) {
                try { server.close(); } catch (IOException ignored) {}
            }
        }
    }
}
