package com.keyck.android.backend;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;

/**
 * Picks between Keyck's two input modes:
 *   1. Full (Root)         — RootInputBackend
 *   2. Standard (No Root)  — AccessibilityInputBackend
 * Auto-detect order: Root -> Accessibility -> needs setup.
 */
public final class BackendSelector {
    private static final String PREFS = "keyck_mode_prefs";
    private static final String K_MODE = "mode_override"; // auto | root | accessibility
    private static final String K_RCLICK = "std_right_click"; // long_press | back
    private static final String K_MCLICK = "std_middle_click"; // off | home | recents
    private static final String K_SCROLL_PX = "std_scroll_px";

    public static final String OVERRIDE_AUTO = "auto";
    public static final String OVERRIDE_ROOT = "root";
    public static final String OVERRIDE_ACCESSIBILITY = "accessibility";

    public enum ResolvedMode {
        FULL_ROOT,
        STANDARD_ACCESSIBILITY,
        NEEDS_SETUP
    }

    private BackendSelector() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String getModeOverride(Context ctx) {
        return prefs(ctx).getString(K_MODE, OVERRIDE_AUTO);
    }

    public static void setModeOverride(Context ctx, String override) {
        prefs(ctx).edit().putString(K_MODE, override).apply();
    }

    public static String getRightClickMode(Context ctx) {
        return prefs(ctx).getString(K_RCLICK, "long_press");
    }

    public static void setRightClickMode(Context ctx, String mode) {
        prefs(ctx).edit().putString(K_RCLICK, mode).apply();
    }

    public static String getMiddleClickMode(Context ctx) {
        return prefs(ctx).getString(K_MCLICK, "off");
    }

    public static void setMiddleClickMode(Context ctx, String mode) {
        prefs(ctx).edit().putString(K_MCLICK, mode).apply();
    }

    public static int getScrollDistancePx(Context ctx) {
        return Math.max(60, Math.min(500, prefs(ctx).getInt(K_SCROLL_PX, 180)));
    }

    public static void setScrollDistancePx(Context ctx, int px) {
        prefs(ctx).edit().putInt(K_SCROLL_PX, Math.max(60, Math.min(500, px))).apply();
    }

    public static boolean isRootDaemonAlive() {
        LocalSocket s = null;
        try {
            s = new LocalSocket();
            s.connect(new LocalSocketAddress("keyck_input_daemon", LocalSocketAddress.Namespace.ABSTRACT));
            s.getOutputStream().write(0x07);
            s.getOutputStream().flush();
            return s.getInputStream().read() == 0x07;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (s != null) { try { s.close(); } catch (Throwable ignored) {} }
        }
    }

    public static ResolvedMode resolveMode(Context ctx, boolean rootAlive) {
        String ov = getModeOverride(ctx);
        boolean a11yAlive = KeyckAccessibilityService.isConnected();

        if (OVERRIDE_ROOT.equals(ov)) {
            return rootAlive ? ResolvedMode.FULL_ROOT : ResolvedMode.NEEDS_SETUP;
        }
        if (OVERRIDE_ACCESSIBILITY.equals(ov)) {
            return a11yAlive ? ResolvedMode.STANDARD_ACCESSIBILITY : ResolvedMode.NEEDS_SETUP;
        }
        // Auto-detect order: Root -> Accessibility -> needs setup
        if (rootAlive) return ResolvedMode.FULL_ROOT;
        if (a11yAlive) return ResolvedMode.STANDARD_ACCESSIBILITY;
        return ResolvedMode.NEEDS_SETUP;
    }

    public static InputBackend createActiveBackend(Context ctx) {
        String ov = getModeOverride(ctx);
        if (OVERRIDE_ACCESSIBILITY.equals(ov)) {
            return new AccessibilityInputBackend(ctx);
        }
        if (OVERRIDE_ROOT.equals(ov)) {
            return new RootInputBackend();
        }
        if (isRootDaemonAlive()) {
            return new RootInputBackend();
        }
        if (KeyckAccessibilityService.isConnected()) {
            return new AccessibilityInputBackend(ctx);
        }
        // Fallback so once root daemon starts later, RootInputBackend auto-connects seamlessly
        return new RootInputBackend();
    }
}
