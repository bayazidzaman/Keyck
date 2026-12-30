package com.keyck.android.backend;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.graphics.Path;
import android.os.Build;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ViewConfiguration;

/**
 * Root-free InputBackend powered by KeyckAccessibilityService.
 * - Exact edge crossing and cursor position are preserved by SessionManager + CursorOverlay.
 * - Hover is a no-op (not possible without root/shell).
 * - Right-click defaults to Long-press (dynamic ViewConfiguration timeout, fallback 550 ms),
 *   toggleable to Back. Middle-click defaults to no-op, toggleable to Home / Recents.
 * - Scroll defaults to 180 px over 90 ms (tunable in Settings) with ACTION_SCROLL fallback.
 * - Keyboard uses Step 0-verified ACTION_SET_TEXT + ACTION_SET_SELECTION + ACTION_IME_ENTER
 *   (no clipboard paste toast, no custom IME).
 */
public final class AccessibilityInputBackend implements InputBackend {
    private static final long TAP_DURATION_MS = 35L;
    private static final long DRAG_SEGMENT_MS = 40L;
    private static final long SCROLL_DURATION_MS = 90L;

    private final Context context;
    private final long longPressMs;

    private GestureDescription.StrokeDescription activeDragStroke;
    private float dragLastX;
    private float dragLastY;
    private long lastDragDispatchMs;
    private boolean dragging;

    public AccessibilityInputBackend(Context context) {
        this.context = context.getApplicationContext();
        int sysLongPress = ViewConfiguration.getLongPressTimeout();
        this.longPressMs = (sysLongPress >= 250 && sysLongPress <= 1500) ? sysLongPress : 550L;
    }

    private KeyckAccessibilityService svc() {
        return KeyckAccessibilityService.getInstance();
    }

    @Override
    public boolean connect() {
        return svc() != null;
    }

    @Override
    public boolean isReady() {
        return svc() != null;
    }

    @Override
    public void wakeScreen() {
        // Non-root Accessibility cannot reliably wake a deep-sleeping screen without extra wake locks.
    }

    @Override
    public void injectMouseMove(float x, float y, int buttonState) {
        if (!dragging || (buttonState & MotionEvent.BUTTON_PRIMARY) == 0) {
            return; // Hover is a no-op; CursorOverlay moves directly via SessionManager
        }
        long now = SystemClock.uptimeMillis();
        if (now - lastDragDispatchMs < DRAG_SEGMENT_MS) {
            return; // Throttle so Android doesn't drop/cancel chained drag strokes
        }
        dispatchDragStep(x, y, true);
        lastDragDispatchMs = now;
    }

    @Override
    public void injectMouseButton(float x, float y, int button, boolean down, int buttonState) {
        KeyckAccessibilityService s = svc();
        if (s == null) return;

        if (button == MotionEvent.BUTTON_PRIMARY) {
            if (down) {
                s.resetTextShadow();
                dragging = true;
                dragLastX = x;
                dragLastY = y;
                lastDragDispatchMs = SystemClock.uptimeMillis();
                activeDragStroke = null;
            } else if (dragging) {
                dragging = false;
                if (activeDragStroke != null) {
                    dispatchDragStep(x, y, false);
                } else {
                    dispatchTap(s, x, y, TAP_DURATION_MS);
                }
                activeDragStroke = null;
            }
            return;
        }

        if (button == MotionEvent.BUTTON_SECONDARY && down) {
            String mode = BackendSelector.getRightClickMode(context);
            if ("back".equals(mode)) {
                s.performGlobal(AccessibilityService.GLOBAL_ACTION_BACK);
            } else {
                dispatchTap(s, x, y, longPressMs);
            }
            return;
        }

        if (button == MotionEvent.BUTTON_TERTIARY && down) {
            String mode = BackendSelector.getMiddleClickMode(context);
            if ("home".equals(mode)) {
                s.performGlobal(AccessibilityService.GLOBAL_ACTION_HOME);
            } else if ("recents".equals(mode)) {
                s.performGlobal(AccessibilityService.GLOBAL_ACTION_RECENTS);
            }
            return;
        }

        if (button == MotionEvent.BUTTON_BACK && down) {
            s.performGlobal(AccessibilityService.GLOBAL_ACTION_BACK);
        }
    }

    private void dispatchTap(KeyckAccessibilityService s, float x, float y, long durationMs) {
        Path p = new Path();
        p.moveTo(x, y);
        GestureDescription g = new GestureDescription.Builder()
            .addStroke(new GestureDescription.StrokeDescription(p, 0, durationMs))
            .build();
        s.dispatch(g);
    }

    private void dispatchDragStep(float x, float y, boolean willContinue) {
        KeyckAccessibilityService s = svc();
        if (s == null) return;
        Path p = new Path();
        p.moveTo(dragLastX, dragLastY);
        p.lineTo(x, y);
        GestureDescription.StrokeDescription stroke;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (activeDragStroke != null) {
                stroke = activeDragStroke.continueStroke(p, 0, DRAG_SEGMENT_MS, willContinue);
            } else {
                stroke = new GestureDescription.StrokeDescription(p, 0, DRAG_SEGMENT_MS, willContinue);
            }
            activeDragStroke = willContinue ? stroke : null;
        } else {
            stroke = new GestureDescription.StrokeDescription(p, 0, DRAG_SEGMENT_MS);
            activeDragStroke = null;
        }
        dragLastX = x;
        dragLastY = y;
        s.dispatch(new GestureDescription.Builder().addStroke(stroke).build());
    }

    @Override
    public void injectMouseScroll(float x, float y, float vScroll, float hScroll) {
        KeyckAccessibilityService s = svc();
        if (s == null) return;
        int dist = BackendSelector.getScrollDistancePx(context);

        if (Math.abs(vScroll) >= 0.05f) {
            // Positive vScroll = scroll up (swipe finger down), negative = scroll down (swipe finger up)
            float dy = (vScroll > 0f) ? dist : -dist;
            Path p = new Path();
            p.moveTo(x, y);
            p.lineTo(x, Math.max(10f, y + dy));
            boolean ok = s.dispatch(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, SCROLL_DURATION_MS))
                .build());
            if (!ok) {
                s.scrollFallback(vScroll < 0f);
            }
        } else if (Math.abs(hScroll) >= 0.05f) {
            float dx = (hScroll > 0f) ? dist : -dist;
            Path p = new Path();
            p.moveTo(x, y);
            p.lineTo(Math.max(10f, x + dx), y);
            s.dispatch(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, SCROLL_DURATION_MS))
                .build());
        }
    }

    @Override
    public void injectKey(int androidKeyCode, int action, int metaState) {
        if (action == 0) return; // Act on DOWN / REPEAT only
        KeyckAccessibilityService s = svc();
        if (s == null) return;

        boolean ctrl = (metaState & KeyEvent.META_CTRL_ON) != 0;
        boolean shift = (metaState & KeyEvent.META_SHIFT_ON) != 0;
        boolean alt = (metaState & KeyEvent.META_ALT_ON) != 0;

        if (ctrl && androidKeyCode == KeyEvent.KEYCODE_A) {
            s.selectAll();
            return;
        }
        if (ctrl && androidKeyCode == KeyEvent.KEYCODE_C) {
            s.copySelection();
            return;
        }
        if (ctrl && androidKeyCode == KeyEvent.KEYCODE_X) {
            s.cutSelection();
            return;
        }
        if (ctrl && androidKeyCode == KeyEvent.KEYCODE_V) {
            s.pasteAtCursor();
            return;
        }
        if (alt && androidKeyCode == KeyEvent.KEYCODE_TAB) {
            s.performGlobal(AccessibilityService.GLOBAL_ACTION_RECENTS);
            return;
        }

        switch (androidKeyCode) {
            case KeyEvent.KEYCODE_DEL:
                s.deleteAtCursor(false);
                return;
            case KeyEvent.KEYCODE_FORWARD_DEL:
                s.deleteAtCursor(true);
                return;
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                s.performEnter();
                return;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                s.moveCursor(-1);
                return;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                s.moveCursor(1);
                return;
            case KeyEvent.KEYCODE_MOVE_HOME:
                s.moveCursor(Integer.MIN_VALUE);
                return;
            case KeyEvent.KEYCODE_MOVE_END:
                s.moveCursor(Integer.MAX_VALUE);
                return;
            case KeyEvent.KEYCODE_ESCAPE:
                s.performGlobal(AccessibilityService.GLOBAL_ACTION_BACK);
                return;
            case KeyEvent.KEYCODE_HOME:
            case KeyEvent.KEYCODE_META_LEFT:
            case KeyEvent.KEYCODE_META_RIGHT:
                s.performGlobal(AccessibilityService.GLOBAL_ACTION_HOME);
                return;
            case KeyEvent.KEYCODE_APP_SWITCH:
                s.performGlobal(AccessibilityService.GLOBAL_ACTION_RECENTS);
                return;
            default:
                break;
        }

        if (ctrl || alt) return; // Other shortcuts are unsupported in Standard mode

        String ch = keyCodeToChar(androidKeyCode, shift);
        if (ch != null) {
            s.insertTextAtCursor(ch);
        }
    }

    private static String keyCodeToChar(int keyCode, boolean shift) {
        if (keyCode >= KeyEvent.KEYCODE_A && keyCode <= KeyEvent.KEYCODE_Z) {
            char c = (char) ('a' + (keyCode - KeyEvent.KEYCODE_A));
            return String.valueOf(shift ? Character.toUpperCase(c) : c);
        }
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
            if (!shift) return String.valueOf((char) ('0' + (keyCode - KeyEvent.KEYCODE_0)));
            String shifted = ")!@#$%^&*(";
            return String.valueOf(shifted.charAt(keyCode - KeyEvent.KEYCODE_0));
        }
        switch (keyCode) {
            case KeyEvent.KEYCODE_SPACE: return " ";
            case KeyEvent.KEYCODE_TAB: return "\t";
            case KeyEvent.KEYCODE_MINUS: return shift ? "_" : "-";
            case KeyEvent.KEYCODE_EQUALS: return shift ? "+" : "=";
            case KeyEvent.KEYCODE_LEFT_BRACKET: return shift ? "{" : "[";
            case KeyEvent.KEYCODE_RIGHT_BRACKET: return shift ? "}" : "]";
            case KeyEvent.KEYCODE_BACKSLASH: return shift ? "|" : "\\";
            case KeyEvent.KEYCODE_SEMICOLON: return shift ? ":" : ";";
            case KeyEvent.KEYCODE_APOSTROPHE: return shift ? "\"" : "'";
            case KeyEvent.KEYCODE_GRAVE: return shift ? "~" : "`";
            case KeyEvent.KEYCODE_COMMA: return shift ? "<" : ",";
            case KeyEvent.KEYCODE_PERIOD: return shift ? ">" : ".";
            case KeyEvent.KEYCODE_SLASH: return shift ? "?" : "/";
            default: return null;
        }
    }

    @Override
    public void releaseAll() {
        if (dragging && activeDragStroke != null) {
            dispatchDragStep(dragLastX, dragLastY, false);
        }
        dragging = false;
        activeDragStroke = null;
    }

    @Override
    public void disconnect() {
        releaseAll();
    }
}
