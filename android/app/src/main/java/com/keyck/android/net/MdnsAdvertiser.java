package com.keyck.android.net;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.util.Log;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;

/**
 * Advertises _keyck._tcp. over mDNS via Android NsdManager (+ MulticastLock),
 * plus a single-shot UDP wake-up beacon (port 24811) on startup and Wi-Fi join.
 * Zero polling loop; carries only short cert fingerprint prefix, phone ID, port,
 * and paired flag (PC still enforces full pinned TLS certificate verification).
 */
public final class MdnsAdvertiser {
    private static final String TAG = "KeyckMdns";
    private static final String SERVICE_TYPE = "_keyck._tcp.";
    public static final int BEACON_PORT = 24811;

    private final Context context;
    private final NsdManager nsd;
    private final WifiManager.MulticastLock multicastLock;
    private final ConnectivityManager cm;
    private NsdManager.RegistrationListener activeListener;
    private ConnectivityManager.NetworkCallback netCallback;

    private int port = 24810;
    private String phoneId = "";
    private String fpShort = "";
    private boolean paired = false;
    private volatile boolean started = false;

    public MdnsAdvertiser(Context context) {
        this.context = context.getApplicationContext();
        this.nsd = (NsdManager) this.context.getSystemService(Context.NSD_SERVICE);
        WifiManager wm = (WifiManager) this.context.getSystemService(Context.WIFI_SERVICE);
        this.multicastLock = (wm != null) ? wm.createMulticastLock("keyck_mdns_lock") : null;
        if (this.multicastLock != null) this.multicastLock.setReferenceCounted(false);
        this.cm = (ConnectivityManager) this.context.getSystemService(Context.CONNECTIVITY_SERVICE);
    }

    public synchronized void start(int port, String phoneId, String fpShort, boolean paired) {
        this.port = port;
        this.phoneId = phoneId;
        this.fpShort = fpShort;
        this.paired = paired;
        this.started = true;

        try {
            if (multicastLock != null && !multicastLock.isHeld()) {
                multicastLock.acquire();
            }
        } catch (Throwable ignored) {
        }

        registerInternal();
        sendSingleBeacon();
        watchNetwork();
    }

    public synchronized void updatePaired(boolean paired) {
        if (this.paired == paired) return;
        this.paired = paired;
        if (started) {
            registerInternal();
            sendSingleBeacon();
        }
    }

    /** Sends ONE tiny UDP broadcast wake-up hint (no loop, TLS pin unchanged). */
    public void sendSingleBeacon() {
        final int p = this.port;
        final String fp = this.fpShort;
        final String id = this.phoneId;
        final boolean isPaired = this.paired;
        new Thread(new Runnable() {
            @Override
            public void run() {
                DatagramSocket s = null;
                try {
                    s = new DatagramSocket();
                    s.setBroadcast(true);
                    String msg = "KEYCK1|" + p + "|" + fp + "|" + id + "|" + (isPaired ? "1" : "0");
                    byte[] data = msg.getBytes(StandardCharsets.UTF_8);
                    DatagramPacket pkt = new DatagramPacket(
                        data, data.length, InetAddress.getByName("255.255.255.255"), BEACON_PORT
                    );
                    s.send(pkt);
                    Log.d(TAG, "Sent single UDP beacon on port " + BEACON_PORT);
                } catch (Throwable t) {
                    Log.w(TAG, "UDP beacon skipped: " + t.getMessage());
                } finally {
                    if (s != null) s.close();
                }
            }
        }, "KeyckBeacon").start();
    }

    private void registerInternal() {
        unregisterOnly();
        try {
            String model = (Build.MODEL != null && !Build.MODEL.isEmpty())
                ? Build.MODEL.replaceAll("[^A-Za-z0-9_-]", "-")
                : "Android";
            NsdServiceInfo info = new NsdServiceInfo();
            info.setServiceName("Keyck-" + model + "-" + phoneId.substring(0, Math.min(4, phoneId.length())));
            info.setServiceType(SERVICE_TYPE);
            info.setPort(port);
            info.setAttribute("fp", fpShort);
            info.setAttribute("id", phoneId);
            info.setAttribute("paired", paired ? "1" : "0");

            final NsdManager.RegistrationListener listener = new NsdManager.RegistrationListener() {
                @Override
                public void onRegistrationFailed(NsdServiceInfo si, int errorCode) {
                    Log.w(TAG, "mDNS registration failed: " + errorCode);
                }
                @Override
                public void onUnregistrationFailed(NsdServiceInfo si, int errorCode) {}
                @Override
                public void onServiceRegistered(NsdServiceInfo si) {
                    Log.i(TAG, "mDNS advertised: " + si.getServiceName() + " paired=" + paired);
                }
                @Override
                public void onServiceUnregistered(NsdServiceInfo si) {}
            };
            activeListener = listener;
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener);
        } catch (Throwable t) {
            Log.w(TAG, "registerInternal error: " + t.getMessage());
        }
    }

    private void watchNetwork() {
        if (cm == null || netCallback != null) return;
        try {
            NetworkRequest req = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build();
            netCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    if (started) {
                        registerInternal();
                        sendSingleBeacon();
                    }
                }
            };
            cm.registerNetworkCallback(req, netCallback);
        } catch (Throwable ignored) {
        }
    }

    private void unregisterOnly() {
        if (activeListener != null && nsd != null) {
            try {
                nsd.unregisterService(activeListener);
            } catch (Throwable ignored) {
            }
            activeListener = null;
        }
    }

    public synchronized void stop() {
        started = false;
        unregisterOnly();
        if (cm != null && netCallback != null) {
            try { cm.unregisterNetworkCallback(netCallback); } catch (Throwable ignored) {}
            netCallback = null;
        }
        try {
            if (multicastLock != null && multicastLock.isHeld()) multicastLock.release();
        } catch (Throwable ignored) {
        }
    }
}
