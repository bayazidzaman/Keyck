package com.keyck.android.core;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Text-only clipboard sync helper (max 64 KB UTF-8, SHA-256 loop guard,
 * EXTRA_IS_SENSITIVE exclusion on Android 13+).
 *
 * Step 0 verified on Android 15 / HyperOS 2.0:
 * - PC -> Phone setPrimaryClip works reliably in background.
 * - Background clipboard READ is blocked by Android 15 even for uid=0/2000;
 *   Phone -> PC reads cleanly whenever Keyck has focus (or user taps Send).
 */
public final class ClipboardSyncManager {
    private static final String TAG = "KeyckClip";

    private final Context context;
    private final ClipboardManager cm;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();

    private String lastRemoteHash = "";
    private String lastSentHash = "";

    public ClipboardSyncManager(Context context) {
        this.context = context.getApplicationContext();
        this.cm = (ClipboardManager) this.context.getSystemService(Context.CLIPBOARD_SERVICE);
    }

    public void applyFromPc(final byte[] utf8Bytes) {
        if (cm == null || utf8Bytes == null || utf8Bytes.length == 0
                || utf8Bytes.length > ProtocolCodec.MAX_CLIPBOARD_UTF8_BYTES) {
            return;
        }
        final String hash = sha256Hex(utf8Bytes);
        synchronized (lock) {
            if (hash.equals(lastRemoteHash)) {
                return; // Loop guard
            }
            lastRemoteHash = hash;
            lastSentHash = hash;
        }
        final String text = new String(utf8Bytes, StandardCharsets.UTF_8);
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    ClipData clip = ClipData.newPlainText("Keyck", text);
                    cm.setPrimaryClip(clip);
                } catch (Throwable t) {
                    Log.w(TAG, "setPrimaryClip failed: " + t.getMessage());
                }
            }
        });
    }

    /**
     * Reads current clipboard text if permitted by Android (e.g., while focused),
     * not sensitive, within 64 KB UTF-8, and changed since last sync.
     * Returns null if empty, blocked, sensitive, oversized, or unchanged.
     */
    public byte[] readChangedForPc(boolean forceEvenIfSameSent) {
        if (cm == null) return null;
        try {
            ClipData clip = cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) {
                Log.d(TAG, "readChangedForPc: clip empty/null (blocked or empty)");
                return null;
            }

            ClipDescription desc = clip.getDescription();
            String mime0 = (desc != null && desc.getMimeTypeCount() > 0) ? desc.getMimeType(0) : "none";
            if (desc != null && isSensitive(desc)) {
                Log.i(TAG, "readChangedForPc: skipped sensitive clip mime0=" + mime0);
                return null;
            }

            CharSequence cs = extractBestText(clip);
            if (cs == null || cs.length() == 0) {
                Log.i(TAG, "readChangedForPc: no text extracted items=" + clip.getItemCount() + " mime0=" + mime0);
                return null;
            }

            byte[] utf8 = cs.toString().getBytes(StandardCharsets.UTF_8);
            if (utf8.length > ProtocolCodec.MAX_CLIPBOARD_UTF8_BYTES) {
                Log.w(TAG, "Clipboard text exceeds 64 KB cap — skipped");
                return null;
            }

            String hash = sha256Hex(utf8);
            synchronized (lock) {
                if (hash.equals(lastRemoteHash)) {
                    Log.d(TAG, "readChangedForPc: skipped echo (matches lastRemoteHash) len=" + utf8.length);
                    return null;
                }
                if (!forceEvenIfSameSent && hash.equals(lastSentHash)) {
                    Log.d(TAG, "readChangedForPc: skipped unchanged (matches lastSentHash) len=" + utf8.length);
                    return null;
                }
                lastSentHash = hash;
            }
            Log.i(TAG, "readChangedForPc: READY len=" + utf8.length + " items=" + clip.getItemCount() + " mime0=" + mime0);
            return utf8;
        } catch (Throwable t) {
            Log.w(TAG, "readChangedForPc error: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            return null;
        }
    }

    /** Extracts text from any ClipData item (plain text, HTML fallback, then coerceToText). */
    private CharSequence extractBestText(ClipData clip) {
        int count = clip.getItemCount();
        for (int i = 0; i < count; i++) {
            ClipData.Item item = clip.getItemAt(i);
            if (item == null) continue;
            CharSequence t = item.getText();
            if (t != null && t.length() > 0) return t;
        }
        for (int i = 0; i < count; i++) {
            ClipData.Item item = clip.getItemAt(i);
            if (item == null) continue;
            String html = item.getHtmlText();
            if (html != null && !html.isEmpty()) {
                CharSequence plain = android.text.Html.fromHtml(html, android.text.Html.FROM_HTML_MODE_COMPACT);
                if (plain != null && plain.length() > 0) return plain.toString().trim();
            }
        }
        for (int i = 0; i < count; i++) {
            ClipData.Item item = clip.getItemAt(i);
            if (item == null) continue;
            try {
                CharSequence c = item.coerceToText(context);
                if (c != null && c.length() > 0) return c;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static boolean isSensitive(ClipDescription desc) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            PersistableBundle extras = desc.getExtras();
            if (extras != null && extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false)) {
                return true;
            }
        }
        return false;
    }

    private static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest(data);
            char[] hex = "0123456789ABCDEF".toCharArray();
            char[] out = new char[dig.length * 2];
            for (int i = 0; i < dig.length; i++) {
                int v = dig[i] & 0xFF;
                out[i * 2] = hex[v >>> 4];
                out[i * 2 + 1] = hex[v & 0x0F];
            }
            return new String(out);
        } catch (Throwable t) {
            return String.valueOf(data.length);
        }
    }
}
