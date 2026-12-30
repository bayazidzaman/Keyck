package com.keyck.android.security;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.math.BigInteger;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import javax.security.auth.x500.X500Principal;

/**
 * Manages the phone's permanent ECDSA P-256 certificate in AndroidKeyStore,
 * permanent pinned PC identity, single-use short-lived QR pairing state,
 * and anti-spam cooldown for Allow/Deny requests.
 */
public final class CertStore {
    private static final String KEYSTORE_PROVIDER = "AndroidKeyStore";
    private static final String OLD_KEY_ALIAS = "keyck_device_cert";
    private static final String KEY_ALIAS = "keyck_device_cert_v2";
    private static final String PREFS = "keyck_pairing";

    private static final String K_PHONE_ID = "phone_id";
    private static final String K_PC_ID = "paired_pc_id";
    private static final String K_PC_NAME = "paired_pc_name";
    private static final String K_PC_FP = "paired_pc_fp";

    public static final long ALLOW_DENY_COOLDOWN_MS = 60_000L;

    private final SharedPreferences prefs;
    private final String phoneId;
    private final X509Certificate certificate;
    private final PrivateKey privateKey;
    private final String fingerprintHex;

    // Single-use short-lived QR session scanned by camera
    private volatile String pendingQrPcFp = null;
    private volatile byte[] pendingQrSecret = null;
    private volatile long pendingQrExpiresMs = 0L;

    // Anti-spam cooldown per unknown PC fingerprint
    private final ConcurrentHashMap<String, Long> denyCooldowns = new ConcurrentHashMap<>();

    public CertStore(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String id = prefs.getString(K_PHONE_ID, null);
        if (id == null || id.isEmpty()) {
            id = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            prefs.edit().putString(K_PHONE_ID, id).apply();
        }
        this.phoneId = id;

        try {
            KeyStore ks = KeyStore.getInstance(KEYSTORE_PROVIDER);
            ks.load(null);
            if (ks.containsAlias(OLD_KEY_ALIAS)) {
                try { ks.deleteEntry(OLD_KEY_ALIAS); } catch (Throwable ignored) {}
            }
            if (!ks.containsAlias(KEY_ALIAS)) {
                Calendar start = Calendar.getInstance();
                start.add(Calendar.DAY_OF_YEAR, -1);
                Calendar end = Calendar.getInstance();
                end.add(Calendar.YEAR, 20);

                // DIGEST_NONE is REQUIRED by Conscrypt TLS engine when signing ECDSA handshake digests
                KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY
                )
                    .setAlgorithmParameterSpec(new java.security.spec.ECGenParameterSpec("secp256r1"))
                    .setDigests(
                        KeyProperties.DIGEST_NONE,
                        KeyProperties.DIGEST_SHA256,
                        KeyProperties.DIGEST_SHA384,
                        KeyProperties.DIGEST_SHA512
                    )
                    .setCertificateSubject(new X500Principal("CN=Keyck-Phone-" + id))
                    .setCertificateSerialNumber(BigInteger.valueOf(System.currentTimeMillis()))
                    .setCertificateNotBefore(start.getTime())
                    .setCertificateNotAfter(new Date(end.getTimeInMillis()))
                    .build();

                KeyPairGenerator kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE_PROVIDER);
                kpg.initialize(spec);
                kpg.generateKeyPair();
            }
            Certificate c = ks.getCertificate(KEY_ALIAS);
            this.certificate = (X509Certificate) c;
            this.privateKey = (PrivateKey) ks.getKey(KEY_ALIAS, null);
            this.fingerprintHex = computeFingerprintHex(this.certificate);
        } catch (Exception e) {
            throw new RuntimeException("Failed to initialize Keyck device certificate", e);
        }
    }

    public String getPhoneId() { return phoneId; }
    public X509Certificate getCertificate() { return certificate; }
    public PrivateKey getPrivateKey() { return privateKey; }
    public String getFingerprintHex() { return fingerprintHex; }
    public String getFingerprintShort() { return fingerprintHex.substring(0, 16); }

    public boolean isPaired() {
        String fp = getPairedPcFingerprint();
        return fp != null && !fp.isEmpty();
    }

    public String getPairedPcFingerprint() { return prefs.getString(K_PC_FP, ""); }
    public String getPairedPcName() { return prefs.getString(K_PC_NAME, ""); }
    public String getPairedPcId() { return prefs.getString(K_PC_ID, ""); }

    public void pinPc(String pcId, String pcName, String pcFpHex) {
        clearPendingQr();
        prefs.edit()
            .putString(K_PC_ID, pcId != null ? pcId : "")
            .putString(K_PC_NAME, (pcName != null && !pcName.isEmpty()) ? pcName : "Windows PC")
            .putString(K_PC_FP, pcFpHex.toLowerCase(Locale.US))
            .apply();
    }

    public void unpair() {
        clearPendingQr();
        prefs.edit().remove(K_PC_ID).remove(K_PC_NAME).remove(K_PC_FP).apply();
    }

    public boolean matchesPinnedPc(String candidateFpHex) {
        String pinned = getPairedPcFingerprint();
        if (pinned == null || pinned.isEmpty() || candidateFpHex == null) return false;
        return constantTimeEquals(pinned.toLowerCase(Locale.US), candidateFpHex.toLowerCase(Locale.US));
    }

    public synchronized void setPendingQr(String pcFpHex, byte[] secret16, long expiresAtUnixSec) {
        this.pendingQrPcFp = pcFpHex.toLowerCase(Locale.US);
        this.pendingQrSecret = secret16.clone();
        this.pendingQrExpiresMs = expiresAtUnixSec * 1000L;
    }

    public synchronized boolean verifyAndConsumePendingQr(String clientCertFpHex, byte[] providedSecret) {
        if (isPaired()) return false; // Never overwrite existing pairing
        if (pendingQrPcFp == null || pendingQrSecret == null) return false;
        if (System.currentTimeMillis() > pendingQrExpiresMs) {
            clearPendingQr();
            return false;
        }
        boolean fpOk = constantTimeEquals(pendingQrPcFp, clientCertFpHex.toLowerCase(Locale.US));
        boolean secOk = MessageDigest.isEqual(pendingQrSecret, providedSecret);
        if (fpOk && secOk) {
            // Single-use: consume immediately so a photographed/reused QR cannot pair twice
            clearPendingQr();
            return true;
        }
        return false;
    }

    public synchronized void clearPendingQr() {
        pendingQrPcFp = null;
        if (pendingQrSecret != null) {
            java.util.Arrays.fill(pendingQrSecret, (byte) 0);
            pendingQrSecret = null;
        }
        pendingQrExpiresMs = 0L;
    }

    public boolean isPromptCooldownActive(String pcFpHex) {
        Long until = denyCooldowns.get(pcFpHex.toLowerCase(Locale.US));
        return until != null && System.currentTimeMillis() < until;
    }

    public void recordPromptShown(String pcFpHex) {
        denyCooldowns.put(pcFpHex.toLowerCase(Locale.US), System.currentTimeMillis() + ALLOW_DENY_COOLDOWN_MS);
    }

    public static String computeFingerprintHex(X509Certificate cert) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return toHex(md.digest(cert.getEncoded()));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        return MessageDigest.isEqual(
            a.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
            b.getBytes(java.nio.charset.StandardCharsets.US_ASCII)
        );
    }

    public static String toHex(byte[] bytes) {
        char[] hex = new char[bytes.length * 2];
        final char[] digits = "0123456789abcdef".toCharArray();
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            hex[i * 2] = digits[v >>> 4];
            hex[i * 2 + 1] = digits[v & 0x0F];
        }
        return new String(hex);
    }

    public static byte[] fromHex(String hex) {
        int len = hex.length();
        byte[] out = new byte[len / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) ((Character.digit(hex.charAt(i * 2), 16) << 4)
                + Character.digit(hex.charAt(i * 2 + 1), 16));
        }
        return out;
    }
}
