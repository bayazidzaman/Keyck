package com.keyck.android.backend;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * Lightweight AccessibilityService powering Keyck Standard Mode (root-free).
 * Minimal event filter keeps battery impact near zero.
 *
 * Step 0 verified (Redmi Note 12, Android 15 / HyperOS 2.0):
 * - ACTION_SET_TEXT, ACTION_SET_SELECTION (Left/Right arrows), Backspace, and
 *   ACTION_IME_ENTER all PASS cleanly with zero toast in Settings Search and Chrome.
 * - ACTION_PASTE shows Android 15's "pasted from your clipboard" toast and is
 *   intentionally NOT used.
 */
public class KeyckAccessibilityService extends AccessibilityService {
    private static final String TAG = "KeyckA11y";
    private static final long SHADOW_IDLE_MS = 500L;
    private static final long SELECTION_RETRY_DELAY_MS = 25L;

    private static volatile KeyckAccessibilityService instance;
    private volatile AccessibilityNodeInfo lastFocusedEditable;
    private long lastWatchdogCheckMs = 0L;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Object textLock = new Object();
    private String lastNodeKey;
    private String lastText;
    private int lastCursor = -1;
    private long lastEditTimeMs;
    private Runnable pendingSelectionRetry;

    public static KeyckAccessibilityService getInstance() {
        return instance;
    }

    public static boolean isConnected() {
        return instance != null;
    }

    public AccessibilityNodeInfo findFocusedEditable() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null) {
            AccessibilityNodeInfo focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (focused != null && focused.isEditable()) return focused;
        }
        AccessibilityNodeInfo cached = lastFocusedEditable;
        if (cached != null) {
            try {
                if (cached.refresh() && cached.isEditable()) return cached;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    public boolean dispatch(GestureDescription gesture) {
        try {
            return dispatchGesture(gesture, null, null);
        } catch (Throwable t) {
            Log.w(TAG, "dispatchGesture failed: " + t.getMessage());
            return false;
        }
    }

    public boolean performGlobal(int action) {
        try {
            return performGlobalAction(action);
        } catch (Throwable t) {
            return false;
        }
    }

    public void resetTextShadow() {
        synchronized (textLock) {
            lastNodeKey = null;
            lastText = null;
            lastCursor = -1;
            lastEditTimeMs = 0L;
            if (pendingSelectionRetry != null) {
                mainHandler.removeCallbacks(pendingSelectionRetry);
                pendingSelectionRetry = null;
            }
        }
    }

    private static String buildNodeKey(AccessibilityNodeInfo node) {
        CharSequence viewId = node.getViewIdResourceName();
        CharSequence cls = node.getClassName();
        return node.getWindowId() + "|"
            + (viewId != null ? viewId : "") + "|"
            + (cls != null ? cls : "") + "|"
            + node.hashCode();
    }

    private void applySelectionWithRetry(final AccessibilityNodeInfo node, final String nodeKey, final int targetCursor) {
        if (pendingSelectionRetry != null) {
            mainHandler.removeCallbacks(pendingSelectionRetry);
            pendingSelectionRetry = null;
        }
        try { node.refresh(); } catch (Throwable ignored) {}
        setSelection(node, targetCursor, targetCursor);

        Runnable retry = new Runnable() {
            @Override
            public void run() {
                synchronized (textLock) {
                    if (pendingSelectionRetry == this) {
                        pendingSelectionRetry = null;
                    }
                    if (!nodeKey.equals(lastNodeKey) || lastCursor != targetCursor) {
                        return;
                    }
                }
                AccessibilityNodeInfo cur = findFocusedEditable();
                if (cur == null || !nodeKey.equals(buildNodeKey(cur))) {
                    return;
                }
                try { cur.refresh(); } catch (Throwable ignored) {}
                int selStart = cur.getTextSelectionStart();
                int selEnd = cur.getTextSelectionEnd();
                if (selStart != targetCursor || selEnd != targetCursor) {
                    setSelection(cur, targetCursor, targetCursor);
                }
            }
        };
        pendingSelectionRetry = retry;
        mainHandler.postDelayed(retry, SELECTION_RETRY_DELAY_MS);
    }

    public boolean insertTextAtCursor(String insert) {
        AccessibilityNodeInfo node = findFocusedEditable();
        if (node == null || insert == null || insert.isEmpty()) return false;

        synchronized (textLock) {
            String nodeKey = buildNodeKey(node);
            long now = SystemClock.uptimeMillis();
            boolean useShadow = nodeKey.equals(lastNodeKey)
                && lastText != null
                && lastCursor >= 0
                && (now - lastEditTimeMs) <= SHADOW_IDLE_MS;

            String curStr;
            int start;
            int end;
            if (useShadow) {
                curStr = lastText;
                start = Math.min(lastCursor, curStr.length());
                end = start;
            } else {
                try { node.refresh(); } catch (Throwable ignored) {}
                CharSequence cur = node.getText();
                boolean isHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText();
                curStr = (!isHint && cur != null) ? cur.toString() : "";
                start = node.getTextSelectionStart();
                end = node.getTextSelectionEnd();
            }

            String next;
            int newCursor;
            if (start >= 0 && end >= start && end <= curStr.length()) {
                next = curStr.substring(0, start) + insert + curStr.substring(end);
                newCursor = start + insert.length();
            } else {
                next = curStr + insert;
                newCursor = next.length();
            }
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, next);
            boolean ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
            if (ok) {
                lastNodeKey = nodeKey;
                lastText = next;
                lastCursor = newCursor;
                lastEditTimeMs = SystemClock.uptimeMillis();
                applySelectionWithRetry(node, nodeKey, newCursor);
            }
            return ok;
        }
    }

    public boolean deleteAtCursor(boolean forward) {
        AccessibilityNodeInfo node = findFocusedEditable();
        if (node == null) return false;

        synchronized (textLock) {
            String nodeKey = buildNodeKey(node);
            long now = SystemClock.uptimeMillis();
            boolean useShadow = nodeKey.equals(lastNodeKey)
                && lastText != null
                && lastCursor >= 0
                && (now - lastEditTimeMs) <= SHADOW_IDLE_MS;

            String curStr;
            int start;
            int end;
            if (useShadow) {
                curStr = lastText;
                start = Math.min(lastCursor, curStr.length());
                end = start;
            } else {
                try { node.refresh(); } catch (Throwable ignored) {}
                CharSequence cur = node.getText();
                boolean isHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText();
                curStr = (!isHint && cur != null) ? cur.toString() : "";
                start = node.getTextSelectionStart();
                end = node.getTextSelectionEnd();
            }
            if (curStr.isEmpty()) return false;

            String next;
            int newCursor;
            if (start >= 0 && end > start && end <= curStr.length()) {
                next = curStr.substring(0, start) + curStr.substring(end);
                newCursor = start;
            } else if (!forward) {
                if (start > 0 && start <= curStr.length()) {
                    next = curStr.substring(0, start - 1) + curStr.substring(start);
                    newCursor = start - 1;
                } else if (start == 0) {
                    return false;
                } else {
                    next = curStr.substring(0, curStr.length() - 1);
                    newCursor = next.length();
                }
            } else {
                if (start >= 0 && start < curStr.length()) {
                    next = curStr.substring(0, start) + curStr.substring(start + 1);
                    newCursor = start;
                } else {
                    return false;
                }
            }
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, next);
            boolean ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
            if (ok) {
                lastNodeKey = nodeKey;
                lastText = next;
                lastCursor = newCursor;
                lastEditTimeMs = SystemClock.uptimeMillis();
                applySelectionWithRetry(node, nodeKey, newCursor);
            }
            return ok;
        }
    }

    public boolean moveCursor(int delta) {
        resetTextShadow();
        AccessibilityNodeInfo node = findFocusedEditable();
        if (node == null) return false;
        CharSequence cur = node.getText();
        boolean isHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText();
        String curStr = (!isHint && cur != null) ? cur.toString() : "";
        int pos = node.getTextSelectionStart();
        int target = (delta == Integer.MIN_VALUE) ? 0
            : (delta == Integer.MAX_VALUE) ? curStr.length()
            : Math.max(0, Math.min(curStr.length(), (pos >= 0 ? pos : curStr.length()) + delta));
        return setSelection(node, target, target);
    }

    public boolean selectAll() {
        resetTextShadow();
        AccessibilityNodeInfo node = findFocusedEditable();
        if (node == null) return false;
        CharSequence cur = node.getText();
        boolean isHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText();
        String curStr = (!isHint && cur != null) ? cur.toString() : "";
        return setSelection(node, 0, curStr.length());
    }

    public boolean copySelection() {
        AccessibilityNodeInfo node = findFocusedEditable();
        if (node == null) return false;
        return node.performAction(AccessibilityNodeInfo.ACTION_COPY);
    }

    public boolean cutSelection() {
        resetTextShadow();
        AccessibilityNodeInfo node = findFocusedEditable();
        if (node == null) return false;
        return node.performAction(AccessibilityNodeInfo.ACTION_CUT);
    }

    public boolean pasteAtCursor() {
        resetTextShadow();
        AccessibilityNodeInfo node = findFocusedEditable();
        if (node == null) return false;
        return node.performAction(AccessibilityNodeInfo.ACTION_PASTE);
    }

    public boolean performEnter() {
        resetTextShadow();
        AccessibilityNodeInfo node = findFocusedEditable();
        if (node == null) return false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
        }
        return insertTextAtCursor("\n");
    }

    public boolean scrollFallback(boolean down) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        AccessibilityNodeInfo scrollable = findScrollable(root);
        if (scrollable == null) return false;
        return scrollable.performAction(down
            ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
    }

    private AccessibilityNodeInfo findScrollable(AccessibilityNodeInfo node) {
        if (node == null) return null;
        if (node.isScrollable()) return node;
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo found = findScrollable(node.getChild(i));
            if (found != null) return found;
        }
        return null;
    }

    private static boolean setSelection(AccessibilityNodeInfo node, int start, int end) {
        Bundle sel = new Bundle();
        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start);
        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end);
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel);
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        Log.i(TAG, "KeyckAccessibilityService connected");
        // Non-root watchdog: revive KeyckService whenever Accessibility reconnects
        if (!com.keyck.android.net.KeyckService.isRunning) {
            com.keyck.android.net.ServiceRestartReceiver.startKeyckServiceSafely(this);
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastWatchdogCheckMs >= 10_000L) {
            lastWatchdogCheckMs = now;
            if (!com.keyck.android.net.KeyckService.isRunning) {
                com.keyck.android.net.ServiceRestartReceiver.startKeyckServiceSafely(this);
            }
        }
        if (event.getEventType() == AccessibilityEvent.TYPE_VIEW_FOCUSED) {
            resetTextShadow();
            AccessibilityNodeInfo src = event.getSource();
            if (src != null && src.isEditable()) {
                lastFocusedEditable = src;
            }
        }
    }

    @Override
    public void onInterrupt() {}

    @Override
    public boolean onUnbind(Intent intent) {
        resetTextShadow();
        instance = null;
        lastFocusedEditable = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        resetTextShadow();
        instance = null;
        lastFocusedEditable = null;
        super.onDestroy();
    }
}
