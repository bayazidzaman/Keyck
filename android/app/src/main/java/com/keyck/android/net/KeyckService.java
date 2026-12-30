package com.keyck.android.net;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import com.keyck.android.backend.BackendSelector;
import com.keyck.android.backend.InputBackend;
import com.keyck.android.core.ClipboardSyncManager;
import com.keyck.android.core.ProtocolCodec;
import com.keyck.android.core.SessionManager;
import com.keyck.android.overlay.CursorOverlay;
import com.keyck.android.overlay.EdgePulseOverlay;
import com.keyck.android.security.CertStore;
import com.keyck.android.ui.ClipboardReadActivity;
import com.keyck.android.ui.MainActivity;
import com.keyck.android.ui.PairPromptActivity;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Foreground service hosting Keyck's mutual-pinned TLS 1.3 server + mDNS advertiser.
 * - Security checks happen ONCE at TLS handshake / pairing time.
 * - Zero overhead in the per-mouse-move path.
 * - Forgiving 2000 ms silence watchdog in SessionManager.
 */
public final class KeyckService extends Service {
    private static final String TAG = "KeyckService";
    private static final String CHANNEL_ID = "keyck_service";
    private static final int NOTIF_ID = 1001;

    private static final int TYPE_PAIR_REQUEST   = 0x03;
    private static final int TYPE_PAIR_RESPONSE  = 0x04;
    private static final int TYPE_PAIR_QR_COMMIT = 0x05;

    public static final String PREFS_NAME = "keyck_prefs";
    public static final String KEY_PORT = "listen_port";
    public static final String KEY_SPEED = "cursor_speed";
    public static final int DEFAULT_PORT = 24810;

    public static final String ACTION_STATUS = "com.keyck.android.STATUS";
    public static final String EXTRA_STATUS = "status";
    public static final String ACTION_USER_STOP = "com.keyck.android.ACTION_USER_STOP";

    public static volatile String currentStatus = "Stopped";
    public static volatile boolean isRunning = false;
    private volatile boolean userStopped = false;

    private static volatile KeyckService instance;
    private static volatile CountDownLatch pendingAllowLatch;
    private static final AtomicBoolean pendingAllowResult = new AtomicBoolean(false);
    private static final Object PROMPT_LOCK = new Object();

    public static void setPendingQrOnService(String pcFp, byte[] secret16, long expiresUnix) {
        KeyckService svc = instance;
        if (svc != null && svc.certStore != null) {
            svc.certStore.setPendingQr(pcFp, secret16, expiresUnix);
            svc.updateStatus("QR scanned — waiting for PC...");
        }
    }

    public static void unpairOnService() {
        final KeyckService svc = instance;
        if (svc != null && svc.certStore != null) {
            svc.certStore.unpair();
            if (svc.mdns != null) svc.mdns.updatePaired(false);
            final Socket cs = svc.clientSocket;
            svc.clientSocket = null;
            svc.clientOut = null;
            if (cs != null) {
                new Thread(new Runnable() {
                    @Override public void run() {
                        try { cs.close(); } catch (IOException ignored) {}
                    }
                }, "KeyckClose").start();
            }
            if (svc.sessionManager != null) svc.sessionManager.onDisconnect();
            svc.updateStatus("Unpaired — scan QR or await PC request");
        }
    }

    public static void completePendingAllowDeny(boolean allow) {
        pendingAllowResult.set(allow);
        CountDownLatch latch = pendingAllowLatch;
        if (latch != null) latch.countDown();
    }

    public static void reloadBackendOnService() {
        KeyckService svc = instance;
        if (svc == null) return;
        InputBackend next = BackendSelector.createActiveBackend(svc);
        next.connect();
        svc.swapBackend(next);
    }

    public static boolean sendPhoneClipboardNow(boolean force) {
        KeyckService svc = instance;
        if (svc == null || svc.clipboardSync == null || svc.clientOut == null) return false;
        final byte[] utf8 = svc.clipboardSync.readChangedForPc(force);
        if (utf8 == null || utf8.length == 0) return false;
        new Thread(new Runnable() {
            @Override
            public void run() {
                svc.sendClipboardSet(utf8);
            }
        }, "KeyckClipSend").start();
        return true;
    }

    private void sendClipboardSet(byte[] utf8) {
        if (utf8 == null || utf8.length == 0 || utf8.length > ProtocolCodec.MAX_CLIPBOARD_UTF8_BYTES) return;
        ByteBuffer b = ByteBuffer.allocate(4 + utf8.length).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(utf8.length);
        b.put(utf8);
        sendPacket(ProtocolCodec.TYPE_CLIPBOARD_SET, b.array(), b.capacity());
    }

    private void swapBackend(InputBackend next) {
        InputBackend prev = this.backend;
        SessionManager prevSm = this.sessionManager;
        boolean wasActive = (prevSm != null && prevSm.isPhoneActive());
        this.backend = next;
        if (prevSm != null) {
            prevSm.onDisconnect();
        }
        if (wasActive) {
            // Never leave PC trapped in PhoneActive when switching modes or restarting daemon
            sendReturnPc(lastEnterExitEdge, lastEnterNormPos, false);
        }
        if (prev != null && prev != next) {
            prev.disconnect();
        }
        SessionManager nextSm = new SessionManager(this, next, overlay, new SessionManager.ReturnListener() {
            @Override
            public void onReturnToPc(int exitEdge, int normPos) {
                sendReturnPc(exitEdge, normPos, true);
            }
        });
        nextSm.setEdgeFeedbackListener(edgeFeedbackListener);
        this.sessionManager = nextSm;
    }

    private final SessionManager.EdgeFeedbackListener edgeFeedbackListener =
        new SessionManager.EdgeFeedbackListener() {
            @Override
            public void onEdgeFeedback(int edge, float x, float y, int screenW, int screenH, int stage) {
                if (edgePulse != null) {
                    edgePulse.showStage(edge, x, y, screenW, screenH, stage);
                }
            }
        };

    private CertStore certStore;
    private MdnsAdvertiser mdns;
    private volatile InputBackend backend;
    private CursorOverlay overlay;
    private EdgePulseOverlay edgePulse;
    private ClipboardSyncManager clipboardSync;
    private volatile boolean clipboardSyncEnabled = true;
    private volatile SessionManager sessionManager;
    private SSLServerSocket serverSocket;
    private volatile Socket clientSocket;
    private volatile OutputStream clientOut;
    private final Object sendLock = new Object();
    private final AtomicLong txSeq = new AtomicLong(1);
    private Thread acceptThread;
    private ScheduledExecutorService watchdogExecutor;
    private volatile java.util.concurrent.ScheduledFuture<?> watchdogTask;
    private volatile int lastEnterExitEdge = ProtocolCodec.EDGE_LEFT;
    private volatile int lastEnterNormPos = 32768;

    private void updateStatus(String status) {
        currentStatus = status;
        Intent i = new Intent(ACTION_STATUS);
        i.setPackage(getPackageName());
        i.putExtra(EXTRA_STATUS, status);
        sendBroadcast(i);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        createNotificationChannel();
        certStore = new CertStore(this);
        mdns = new MdnsAdvertiser(this);
        backend = BackendSelector.createActiveBackend(this);
        overlay = new CursorOverlay(this);
        edgePulse = new EdgePulseOverlay(this);
        clipboardSync = new ClipboardSyncManager(this);
        sessionManager = new SessionManager(this, backend, overlay, new SessionManager.ReturnListener() {
            @Override
            public void onReturnToPc(int exitEdge, int normPos) {
                sendReturnPc(exitEdge, normPos, true);
            }
        });
        sessionManager.setEdgeFeedbackListener(edgeFeedbackListener);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_USER_STOP.equals(intent.getAction())) {
            userStopped = true;
            stopSelf();
            return START_NOT_STICKY;
        }
        userStopped = false;
        KeepAliveJobService.schedule(this);
        if (!isRunning) {
            isRunning = true;
            Notification n = buildNotification("Keyck ready on Wi-Fi");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIF_ID, n);
            }
            startServer();
        }
        return START_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Keep Keyck alive even after user swipes the app away from Recents
        if (!userStopped) {
            Log.i(TAG, "Task removed from Recents — scheduling fast restart");
            KeepAliveJobService.schedule(getApplicationContext());
            ServiceRestartReceiver.scheduleRestart(getApplicationContext(), 600L);
        }
        super.onTaskRemoved(rootIntent);
    }

    private SSLServerSocketFactory createTlsServerFactory() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, null);

        // We authenticate the client certificate by SHA-256 fingerprint pin in handleClient()
        TrustManager[] trustAllForPinning = new TrustManager[] {
            new X509TrustManager() {
                @Override public void checkClientTrusted(X509Certificate[] chain, String authType) {}
                @Override public void checkServerTrusted(X509Certificate[] chain, String authType) {}
                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }
        };

        SSLContext sslCtx = SSLContext.getInstance("TLS");
        sslCtx.init(kmf.getKeyManagers(), trustAllForPinning, null);
        return sslCtx.getServerSocketFactory();
    }

    private void startServer() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        final int port = prefs.getInt(KEY_PORT, DEFAULT_PORT);
        sessionManager.setCursorSpeed(prefs.getFloat(KEY_SPEED, 1.0f));
        backend.connect();

        watchdogExecutor = Executors.newSingleThreadScheduledExecutor();

        mdns.start(port, certStore.getPhoneId(), certStore.getFingerprintShort(), certStore.isPaired());

        acceptThread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    SSLServerSocketFactory factory = createTlsServerFactory();
                    serverSocket = (SSLServerSocket) factory.createServerSocket(port);
                    serverSocket.setReuseAddress(true);
                    serverSocket.setNeedClientAuth(true); // Mutual TLS cert required

                    String[] supported = serverSocket.getSupportedProtocols();
                    java.util.List<String> enabled = new java.util.ArrayList<>();
                    for (String p : supported) {
                        if ("TLSv1.3".equals(p) || "TLSv1.2".equals(p)) enabled.add(p);
                    }
                    if (!enabled.isEmpty()) {
                        serverSocket.setEnabledProtocols(enabled.toArray(new String[0]));
                    }

                    updateStatus(certStore.isPaired()
                        ? "Ready — waiting for " + certStore.getPairedPcName()
                        : "Ready — scan PC QR code to pair");

                    while (isRunning) {
                        final SSLSocket s = (SSLSocket) serverSocket.accept();
                        Thread ct = new Thread(new Runnable() {
                            @Override
                            public void run() {
                                handleClient(s);
                            }
                        }, "KeyckTlsClient");
                        ct.setDaemon(true);
                        ct.start();
                    }
                } catch (Exception e) {
                    if (isRunning) {
                        Log.e(TAG, "TLS server error: " + e.getMessage());
                        updateStatus("Server error: " + e.getMessage());
                    }
                }
            }
        }, "KeyckAccept");
        acceptThread.start();
    }

    private byte[] buildPairResponse(boolean allowed) {
        String id = certStore.getPhoneId();
        String name = (Build.MODEL != null && !Build.MODEL.isEmpty()) ? Build.MODEL : "Android Phone";
        byte[] idB = id.getBytes(StandardCharsets.UTF_8);
        byte[] nameB = name.getBytes(StandardCharsets.UTF_8);
        byte[] fpB = CertStore.fromHex(certStore.getFingerprintHex());

        ByteBuffer b = ByteBuffer.allocate(1 + 2 + idB.length + nameB.length + 32).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte) (allowed ? 1 : 0));
        b.put((byte) idB.length);
        b.put(idB);
        b.put((byte) nameB.length);
        b.put(nameB);
        b.put(fpB, 0, Math.min(32, fpB.length));
        return b.array();
    }

    private boolean showAllowDenyPrompt(String pcName, String pcFpHex) {
        synchronized (PROMPT_LOCK) {
            if (certStore.isPaired() || certStore.isPromptCooldownActive(pcFpHex)) {
                return false;
            }
            certStore.recordPromptShown(pcFpHex);
            pendingAllowResult.set(false);
            CountDownLatch latch = new CountDownLatch(1);
            pendingAllowLatch = latch;

            Intent i = new Intent(this, PairPromptActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            i.putExtra(PairPromptActivity.EXTRA_PC_NAME, pcName);
            i.putExtra(PairPromptActivity.EXTRA_PC_FP_SHORT, pcFpHex.substring(0, 12));
            startActivity(i);

            try {
                latch.await(32, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            } finally {
                pendingAllowLatch = null;
            }
            return pendingAllowResult.get();
        }
    }

    private void handleClient(SSLSocket s) {
        try {
            s.setTcpNoDelay(true);
            s.setSoTimeout(6000);
            s.startHandshake();

            SSLSession tlsSession = s.getSession();
            Certificate[] peerCerts = tlsSession.getPeerCertificates();
            if (peerCerts == null || peerCerts.length == 0 || !(peerCerts[0] instanceof X509Certificate)) {
                s.close();
                return;
            }
            String clientFp = CertStore.computeFingerprintHex((X509Certificate) peerCerts[0]);

            InputStream in = new BufferedInputStream(s.getInputStream(), 8192);
            OutputStream out = s.getOutputStream();
            byte[] headerBuf = new byte[ProtocolCodec.HEADER_SIZE];
            ProtocolCodec.Packet pkt = new ProtocolCodec.Packet();

            // Read first application packet (HELLO, PAIR_QR_COMMIT, or PAIR_REQUEST)
            ProtocolCodec.readPacket(in, headerBuf, pkt);

            if (pkt.type == TYPE_PAIR_QR_COMMIT) {
                // QR pairing path: single-use, short-lived secret + exact TLS client cert pin
                if (certStore.isPaired() || pkt.length < 18) {
                    byte[] rej = buildPairResponse(false);
                    ProtocolCodec.writePacket(out, TYPE_PAIR_RESPONSE, txSeq.getAndIncrement(), rej, rej.length);
                    s.close();
                    return;
                }
                ByteBuffer b = ProtocolCodec.wrapLE(pkt.payload, pkt.length);
                byte[] secret = new byte[16];
                b.get(secret);
                int idLen = b.get() & 0xFF;
                byte[] idB = new byte[idLen];
                b.get(idB);
                int nameLen = b.get() & 0xFF;
                byte[] nameB = new byte[nameLen];
                b.get(nameB);
                String pcId = new String(idB, StandardCharsets.UTF_8);
                String pcName = new String(nameB, StandardCharsets.UTF_8);

                boolean ok = certStore.verifyAndConsumePendingQr(clientFp, secret);
                if (!ok) {
                    byte[] rej = buildPairResponse(false);
                    ProtocolCodec.writePacket(out, TYPE_PAIR_RESPONSE, txSeq.getAndIncrement(), rej, rej.length);
                    s.close();
                    return;
                }

                certStore.pinPc(pcId, pcName, clientFp);
                mdns.updatePaired(true);
                byte[] acc = buildPairResponse(true);
                try {
                    ProtocolCodec.writePacket(out, TYPE_PAIR_RESPONSE, txSeq.getAndIncrement(), acc, acc.length);
                    out.flush();
                    // Wait briefly for peer to read PAIR_RESPONSE and close TLS cleanly (prevents half-paired state)
                    try {
                        s.setSoTimeout(1500);
                        in.read();
                    } catch (Throwable ignored) {}
                } catch (IOException sendErr) {
                    certStore.unpair();
                    mdns.updatePaired(false);
                    throw sendErr;
                }
                updateStatus("Paired with " + pcName + "!");
                Log.i(TAG, "QR paired permanently with " + pcName);
                s.close();
                return;
            }

            if (pkt.type == TYPE_PAIR_REQUEST) {
                // Fallback Allow/Deny path: silently reject if already paired or in cooldown
                if (certStore.isPaired() || pkt.length < 2) {
                    byte[] rej = buildPairResponse(false);
                    ProtocolCodec.writePacket(out, TYPE_PAIR_RESPONSE, txSeq.getAndIncrement(), rej, rej.length);
                    s.close();
                    return;
                }
                ByteBuffer b = ProtocolCodec.wrapLE(pkt.payload, pkt.length);
                int idLen = b.get() & 0xFF;
                byte[] idB = new byte[idLen];
                b.get(idB);
                int nameLen = b.get() & 0xFF;
                byte[] nameB = new byte[nameLen];
                b.get(nameB);
                String pcId = new String(idB, StandardCharsets.UTF_8);
                String pcName = new String(nameB, StandardCharsets.UTF_8);

                s.setSoTimeout(40_000);
                boolean allowed = showAllowDenyPrompt(pcName, clientFp);
                if (!allowed || certStore.isPaired()) {
                    byte[] rej = buildPairResponse(false);
                    ProtocolCodec.writePacket(out, TYPE_PAIR_RESPONSE, txSeq.getAndIncrement(), rej, rej.length);
                    s.close();
                    return;
                }

                certStore.pinPc(pcId, pcName, clientFp);
                mdns.updatePaired(true);
                byte[] acc = buildPairResponse(true);
                try {
                    ProtocolCodec.writePacket(out, TYPE_PAIR_RESPONSE, txSeq.getAndIncrement(), acc, acc.length);
                    out.flush();
                    try {
                        s.setSoTimeout(1500);
                        in.read();
                    } catch (Throwable ignored) {}
                } catch (IOException sendErr) {
                    certStore.unpair();
                    mdns.updatePaired(false);
                    throw sendErr;
                }
                updateStatus("Paired with " + pcName + "!");
                Log.i(TAG, "Allow/Deny paired permanently with " + pcName);
                s.close();
                return;
            }

            // Normal session path: MUST match permanently pinned PC certificate fingerprint
            if (pkt.type != ProtocolCodec.TYPE_HELLO || !certStore.matchesPinnedPc(clientFp)) {
                Log.w(TAG, "Rejected unpinned TLS client fp=" + clientFp.substring(0, 12));
                s.close();
                return;
            }

            s.setSoTimeout(0);
            sessionManager.refreshDisplaySize();
            ByteBuffer ack = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN);
            ack.put((byte) 1);
            ack.putShort((short) sessionManager.getScreenWidth());
            ack.putShort((short) sessionManager.getScreenHeight());
            ack.put((byte) sessionManager.getRotation());
            ProtocolCodec.writePacket(out, ProtocolCodec.TYPE_HELLO_ACK, txSeq.getAndIncrement(), ack.array(), 6);

            // Replace any stale previous PC connection cleanly
            Socket prev = clientSocket;
            clientSocket = s;
            clientOut = out;
            if (prev != null && prev != s) {
                try { prev.close(); } catch (IOException ignored) {}
            }

            boolean daemonOk = backend.connect();
            startWatchdogIfNeeded();
            updateStatus("Connected: " + certStore.getPairedPcName() + (daemonOk ? " (TLS Ready)" : " (Daemon OFF!)"));
            Log.i(TAG, "Mutual-TLS PC connected: " + certStore.getPairedPcName());
            int desyncCount = 0;

            while (isRunning) {
                ProtocolCodec.readPacket(in, headerBuf, pkt);
                switch (pkt.type) {
                    case ProtocolCodec.TYPE_ENTER_PHONE: {
                        desyncCount = 0;
                        int exitEdge = ProtocolCodec.EDGE_LEFT;
                        int normPos = 32768;
                        int threshPx = -1;
                        int speedX100 = 100;
                        if (pkt.length >= 3) {
                            ByteBuffer b = ProtocolCodec.wrapLE(pkt.payload, pkt.length);
                            exitEdge = b.get() & 0xFF;
                            normPos = b.getShort() & 0xFFFF;
                            if (pkt.length >= 5) {
                                threshPx = b.getShort() & 0xFFFF;
                            }
                            if (pkt.length >= 7) {
                                speedX100 = b.getShort() & 0xFFFF;
                            }
                        }
                        lastEnterExitEdge = exitEdge;
                        lastEnterNormPos = normPos;
                        if (!android.provider.Settings.canDrawOverlays(this)
                                && !com.keyck.android.backend.KeyckAccessibilityService.isConnected()) {
                            // Never trap PC cursor if neither overlay nor Accessibility overlay is available
                            sendReturnPc(exitEdge, normPos, false);
                            break;
                        }
                        if (pkt.length >= 3) {
                            wakePhoneScreen();
                            if (threshPx >= 0) {
                                sessionManager.setReturnThresholdPx(threshPx);
                            }
                            sessionManager.setReturnSpeedScale(speedX100 / 100f);
                            if (!backend.isReady()) backend.connect();
                            sessionManager.onEnterPhone(exitEdge, normPos);
                        }
                        break;
                    }
                    case ProtocolCodec.TYPE_MOUSE_MOVE: {
                        if (pkt.length >= 4) {
                            ByteBuffer b = ProtocolCodec.wrapLE(pkt.payload, pkt.length);
                            sessionManager.onMouseMove(b.getShort(), b.getShort());
                        }
                        break;
                    }
                    case ProtocolCodec.TYPE_MOUSE_BUTTON: {
                        if (pkt.length >= 2) {
                            sessionManager.onMouseButton(pkt.payload[0] & 0xFF, pkt.payload[1] != 0);
                        }
                        break;
                    }
                    case ProtocolCodec.TYPE_MOUSE_SCROLL: {
                        if (pkt.length >= 4) {
                            ByteBuffer b = ProtocolCodec.wrapLE(pkt.payload, pkt.length);
                            sessionManager.onMouseScroll(b.getShort(), b.getShort());
                        }
                        break;
                    }
                    case ProtocolCodec.TYPE_KEY_EVENT: {
                        if (pkt.length >= 4) {
                            ByteBuffer b = ProtocolCodec.wrapLE(pkt.payload, pkt.length);
                            sessionManager.onKeyEvent(b.getShort() & 0xFFFF, b.get() & 0xFF, b.get() & 0xFF);
                        }
                        break;
                    }
                    case ProtocolCodec.TYPE_HEARTBEAT: {
                        sessionManager.markPacketReceived();
                        sendPacket(ProtocolCodec.TYPE_HEARTBEAT_ACK, pkt.payload, Math.min(pkt.length, 4));
                        // Self-heal PC<->Phone desync: if PC thinks PhoneActive while phone is inactive
                        // for 2 consecutive heartbeats (500 ms), immediately return control to PC.
                        if (pkt.length >= 5 && pkt.payload[4] == 1 && !sessionManager.isPhoneActive()) {
                            desyncCount++;
                            if (desyncCount >= 2) {
                                desyncCount = 0;
                                Log.w(TAG, "Detected PC/Phone state desync — sending RETURN_PC to free PC mouse");
                                sendReturnPc(lastEnterExitEdge, lastEnterNormPos, false);
                            }
                        } else {
                            desyncCount = 0;
                        }
                        break;
                    }
                    case ProtocolCodec.TYPE_RELEASE_ALL: {
                        sessionManager.onReleaseAll();
                        break;
                    }
                    case ProtocolCodec.TYPE_CLIPBOARD_SET: {
                        if (clipboardSyncEnabled && pkt.length >= 4 && clipboardSync != null) {
                            ByteBuffer b = ProtocolCodec.wrapLE(pkt.payload, pkt.length);
                            int textLen = b.getInt();
                            if (textLen > 0 && textLen <= ProtocolCodec.MAX_CLIPBOARD_UTF8_BYTES
                                    && 4 + textLen <= pkt.length) {
                                byte[] textBytes = new byte[textLen];
                                System.arraycopy(pkt.payload, 4, textBytes, 0, textLen);
                                clipboardSync.applyFromPc(textBytes);
                            }
                        }
                        break;
                    }
                    case ProtocolCodec.TYPE_CLIPBOARD_TOGGLE: {
                        if (pkt.length >= 1) {
                            clipboardSyncEnabled = pkt.payload[0] != 0;
                        }
                        break;
                    }
                    default:
                        break;
                }
            }
        } catch (IOException e) {
            Log.i(TAG, "Client closed: " + e.getMessage());
        } finally {
            if (clientSocket == s) {
                stopWatchdog();
                sessionManager.onDisconnect();
                clientOut = null;
                clientSocket = null;
                if (isRunning) {
                    updateStatus(certStore.isPaired()
                        ? "Disconnected — waiting for " + certStore.getPairedPcName()
                        : "Ready — scan PC QR code to pair");
                }
            }
            try { s.close(); } catch (IOException ignored) {}
        }
    }

    @SuppressWarnings("deprecation")
    private void wakePhoneScreen() {
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null && !pm.isInteractive()) {
                android.os.PowerManager.WakeLock wl = pm.newWakeLock(
                    android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                        | android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP
                        | android.os.PowerManager.ON_AFTER_RELEASE,
                    "Keyck:ScreenWake"
                );
                wl.acquire(1000L);
            }
        } catch (Throwable t) {
            Log.w(TAG, "wakePhoneScreen failed: " + t.getMessage());
        }
    }

    private void startWatchdogIfNeeded() {
        stopWatchdog();
        ScheduledExecutorService ex = watchdogExecutor;
        if (ex == null || ex.isShutdown()) return;
        // Zero idle ticks: watchdog only runs while a PC is actively connected.
        watchdogTask = ex.scheduleAtFixedRate(new Runnable() {
            @Override
            public void run() {
                SessionManager sm = sessionManager;
                if (sm != null && sm.isPhoneActive()) sm.checkWatchdog();
            }
        }, 250, 250, TimeUnit.MILLISECONDS);
    }

    private void stopWatchdog() {
        java.util.concurrent.ScheduledFuture<?> f = watchdogTask;
        if (f != null) {
            f.cancel(false);
            watchdogTask = null;
        }
    }

    private void sendPacket(int type, byte[] payload, int len) {
        synchronized (sendLock) {
            OutputStream o = clientOut;
            if (o == null) return;
            try {
                ProtocolCodec.writePacket(o, type, txSeq.getAndIncrement(), payload, len);
            } catch (IOException e) {
                Log.w(TAG, "Send failed: " + e.getMessage());
            }
        }
    }

    private volatile long lastClipProbeMs = 0L;

    private void sendReturnPc(int exitEdge, int normPos, boolean syncClipboard) {
        ByteBuffer b = ByteBuffer.allocate(3).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte) exitEdge);
        b.putShort((short) normPos);
        sendPacket(ProtocolCodec.TYPE_RETURN_PC, b.array(), 3);
        if (!syncClipboard || !clipboardSyncEnabled) return;
        // Universal root-free clipboard sync (identical on rooted and unrooted phones):
        // return control to PC immediately, then read changed text via invisible 1x1 focus Activity.
        long now = android.os.SystemClock.uptimeMillis();
        if (clipboardSync != null && clientOut != null && now - lastClipProbeMs >= 500L) {
            lastClipProbeMs = now;
            // Fast path if OS happens to permit direct read
            byte[] direct = clipboardSync.readChangedForPc(false);
            if (direct != null && direct.length > 0) {
                sendClipboardSet(direct);
            } else {
                try {
                    Intent ci = new Intent(this, ClipboardReadActivity.class);
                    ci.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_NO_ANIMATION
                        | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                        | Intent.FLAG_ACTIVITY_NO_HISTORY);
                    startActivity(ci);
                } catch (Throwable t) {
                    Log.w(TAG, "ClipboardReadActivity launch failed: " + t.getMessage());
                }
            }
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "Keyck Background Service", NotificationManager.IMPORTANCE_LOW
            );
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            ? new Notification.Builder(this, CHANNEL_ID)
            : new Notification.Builder(this);
        return b.setContentTitle("Keyck")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(pi)
            .setOngoing(true)
            .build();
    }

    @Override
    public void onDestroy() {
        isRunning = false;
        instance = null;
        if (mdns != null) mdns.stop();
        if (watchdogExecutor != null) watchdogExecutor.shutdownNow();
        if (sessionManager != null) sessionManager.onDisconnect();

        // Closing SSLSocket sends TLS close_notify (network I/O) — must NOT run on main thread
        final SSLServerSocket sss = serverSocket;
        final Socket cs = clientSocket;
        serverSocket = null;
        clientSocket = null;
        clientOut = null;
        if (sss != null || cs != null) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    if (sss != null) { try { sss.close(); } catch (IOException ignored) {} }
                    if (cs != null) { try { cs.close(); } catch (IOException ignored) {} }
                }
            }, "KeyckShutdown").start();
        }
        if (overlay != null) overlay.destroy();
        if (edgePulse != null) edgePulse.destroy();
        if (backend != null) backend.disconnect();
        updateStatus("Stopped");
        if (!userStopped) {
            // Unexpected OEM/system kill — schedule automatic revival
            KeepAliveJobService.schedule(getApplicationContext());
            ServiceRestartReceiver.scheduleRestart(getApplicationContext(), 1000L);
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
