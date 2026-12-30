package com.keyck.daemon;

import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Wraps Android's InputManagerGlobal / InputManager.injectInputEvent with
 * reusable PointerProperties/PointerCoords to avoid per-move allocations.
 */
public final class InputInjector {
    private static final int INJECT_INPUT_EVENT_MODE_ASYNC = 0;

    private Object inputManager;
    private Method injectMethod;
    private Method setActionButtonMethod;
    private Object powerManager;
    private Method isInteractiveMethod;

    // Reusable buffers (single-threaded daemon loop)
    private final MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[1];
    private final MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[1];

    private long downTime = 0;
    private float lastX = 0f;
    private float lastY = 0f;
    private int heldButtons = 0;
    private final Set<Integer> heldKeys = new HashSet<>();
    private final Map<Integer, Long> keyDownTimes = new HashMap<>();

    public InputInjector() {
        props[0] = new MotionEvent.PointerProperties();
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;
        coords[0] = new MotionEvent.PointerCoords();
        coords[0].size = 1.0f;

        try {
            setActionButtonMethod = MotionEvent.class.getMethod("setActionButton", int.class);
        } catch (Throwable ignored) {
        }
    }

    public boolean init() {
        String[] candidates = new String[] {
            "android.hardware.input.InputManagerGlobal",
            "android.hardware.input.InputManager"
        };
        for (String clsName : candidates) {
            try {
                Class<?> cls = Class.forName(clsName);
                Method getInstance = cls.getDeclaredMethod("getInstance");
                Object inst = getInstance.invoke(null);
                if (inst == null) {
                    continue;
                }
                Method inject = cls.getMethod("injectInputEvent", InputEvent.class, int.class);
                inputManager = inst;
                injectMethod = inject;
                System.out.println("KeyckDaemon: using " + clsName + " (SDK " + Build.VERSION.SDK_INT + ")");
                initPowerManager();
                return true;
            } catch (Throwable t) {
                System.err.println("KeyckDaemon: failed " + clsName + ": " + t.getMessage());
            }
        }
        return false;
    }

    private void initPowerManager() {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method getService = sm.getMethod("getService", String.class);
            IBinder binder = (IBinder) getService.invoke(null, "power");
            if (binder == null) return;
            Class<?> stub = Class.forName("android.os.IPowerManager$Stub");
            Method asInterface = stub.getMethod("asInterface", IBinder.class);
            powerManager = asInterface.invoke(null, binder);
            if (powerManager != null) {
                isInteractiveMethod = powerManager.getClass().getMethod("isInteractive");
            }
        } catch (Throwable ignored) {
        }
    }

    private void injectAsync(InputEvent event) {
        try {
            injectMethod.invoke(inputManager, event, INJECT_INPUT_EVENT_MODE_ASYNC);
        } catch (Throwable t) {
            System.err.println("KeyckDaemon: inject error: " + t.getMessage());
        }
    }

    private MotionEvent obtainMouse(long dt, long et, int action, float x, float y,
                                    int buttonState, int actionButton,
                                    float vScroll, float hScroll) {
        coords[0].clear();
        coords[0].x = x;
        coords[0].y = y;
        coords[0].size = 1.0f;
        coords[0].pressure = (buttonState != 0) ? 1.0f : 0.0f;
        if (action == MotionEvent.ACTION_SCROLL) {
            coords[0].setAxisValue(MotionEvent.AXIS_VSCROLL, vScroll);
            coords[0].setAxisValue(MotionEvent.AXIS_HSCROLL, hScroll);
        }

        MotionEvent ev = MotionEvent.obtain(
            dt, et, action,
            1, props, coords,
            0, buttonState,
            1.0f, 1.0f,
            0, 0,
            InputDevice.SOURCE_MOUSE, 0
        );
        if (actionButton != 0 && setActionButtonMethod != null) {
            try {
                setActionButtonMethod.invoke(ev, actionButton);
            } catch (Throwable ignored) {
            }
        }
        return ev;
    }

    public void move(float x, float y, int buttonState) {
        lastX = x;
        lastY = y;
        long now = SystemClock.uptimeMillis();
        int action = (buttonState != 0) ? MotionEvent.ACTION_MOVE : MotionEvent.ACTION_HOVER_MOVE;
        long dt = (buttonState != 0) ? downTime : now;
        MotionEvent ev = obtainMouse(dt, now, action, x, y, buttonState, 0, 0f, 0f);
        injectAsync(ev);
        ev.recycle();
    }

    public void button(float x, float y, int button, boolean down, int newButtonState) {
        lastX = x;
        lastY = y;
        long now = SystemClock.uptimeMillis();
        int prevButtons = heldButtons;
        heldButtons = newButtonState;

        if (down) {
            if (prevButtons == 0) {
                downTime = now;
                MotionEvent downEv = obtainMouse(downTime, now, MotionEvent.ACTION_DOWN, x, y, newButtonState, 0, 0f, 0f);
                injectAsync(downEv);
                downEv.recycle();
            }
            MotionEvent bp = obtainMouse(downTime, now, MotionEvent.ACTION_BUTTON_PRESS, x, y, newButtonState, button, 0f, 0f);
            injectAsync(bp);
            bp.recycle();
        } else {
            MotionEvent br = obtainMouse(downTime, now, MotionEvent.ACTION_BUTTON_RELEASE, x, y, newButtonState, button, 0f, 0f);
            injectAsync(br);
            br.recycle();
            if (newButtonState == 0) {
                MotionEvent upEv = obtainMouse(downTime, now, MotionEvent.ACTION_UP, x, y, 0, 0, 0f, 0f);
                injectAsync(upEv);
                upEv.recycle();
            }
        }
    }

    public void scroll(float x, float y, float vScroll, float hScroll) {
        lastX = x;
        lastY = y;
        long now = SystemClock.uptimeMillis();
        MotionEvent ev = obtainMouse(now, now, MotionEvent.ACTION_SCROLL, x, y, heldButtons, 0, vScroll, hScroll);
        injectAsync(ev);
        ev.recycle();
    }

    public void key(int keyCode, int action, int metaState) {
        if (keyCode <= 0) return;
        long now = SystemClock.uptimeMillis();
        int keyAction = (action == 0) ? KeyEvent.ACTION_UP : KeyEvent.ACTION_DOWN;
        int repeat = (action == 2) ? 1 : 0;

        long dt;
        if (keyAction == KeyEvent.ACTION_DOWN && repeat == 0) {
            heldKeys.add(keyCode);
            keyDownTimes.put(keyCode, now);
            dt = now;
        } else if (keyAction == KeyEvent.ACTION_DOWN) {
            heldKeys.add(keyCode);
            Long stored = keyDownTimes.get(keyCode);
            dt = (stored != null) ? stored : now;
        } else {
            heldKeys.remove(keyCode);
            Long stored = keyDownTimes.remove(keyCode);
            dt = (stored != null) ? stored : now;
        }

        // Also infer modifier bits if Ctrl/Shift/Alt/Meta is currently held in daemon state
        int effectiveMeta = metaState;
        if (heldKeys.contains(KeyEvent.KEYCODE_CTRL_LEFT)) {
            effectiveMeta |= KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
        }
        if (heldKeys.contains(KeyEvent.KEYCODE_CTRL_RIGHT)) {
            effectiveMeta |= KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_RIGHT_ON;
        }
        if (heldKeys.contains(KeyEvent.KEYCODE_SHIFT_LEFT)) {
            effectiveMeta |= KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON;
        }
        if (heldKeys.contains(KeyEvent.KEYCODE_SHIFT_RIGHT)) {
            effectiveMeta |= KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_RIGHT_ON;
        }
        if (heldKeys.contains(KeyEvent.KEYCODE_ALT_LEFT)) {
            effectiveMeta |= KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON;
        }
        if (heldKeys.contains(KeyEvent.KEYCODE_ALT_RIGHT)) {
            effectiveMeta |= KeyEvent.META_ALT_ON | KeyEvent.META_ALT_RIGHT_ON;
        }

        KeyEvent ev = new KeyEvent(
            dt, now, keyAction, keyCode, repeat, effectiveMeta,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD
        );
        injectAsync(ev);
    }

    public void releaseAll() {
        if (heldButtons != 0) {
            long now = SystemClock.uptimeMillis();
            int[] buttons = new int[] {
                MotionEvent.BUTTON_PRIMARY,
                MotionEvent.BUTTON_SECONDARY,
                MotionEvent.BUTTON_TERTIARY,
                MotionEvent.BUTTON_BACK,
                MotionEvent.BUTTON_FORWARD
            };
            int remaining = heldButtons;
            for (int b : buttons) {
                if ((remaining & b) != 0) {
                    remaining &= ~b;
                    MotionEvent br = obtainMouse(downTime, now, MotionEvent.ACTION_BUTTON_RELEASE, lastX, lastY, remaining, b, 0f, 0f);
                    injectAsync(br);
                    br.recycle();
                }
            }
            MotionEvent upEv = obtainMouse(downTime, now, MotionEvent.ACTION_UP, lastX, lastY, 0, 0, 0f, 0f);
            injectAsync(upEv);
            upEv.recycle();
            heldButtons = 0;
        }

        if (!heldKeys.isEmpty()) {
            long now = SystemClock.uptimeMillis();
            Integer[] snapshot = heldKeys.toArray(new Integer[0]);
            heldKeys.clear();
            keyDownTimes.clear();
            for (int k : snapshot) {
                KeyEvent up = new KeyEvent(
                    now, now, KeyEvent.ACTION_UP, k, 0, 0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD
                );
                injectAsync(up);
            }
        }
    }

    public void wakeScreen() {
        boolean interactive = false;
        if (powerManager != null && isInteractiveMethod != null) {
            try {
                interactive = Boolean.TRUE.equals(isInteractiveMethod.invoke(powerManager));
            } catch (Throwable ignored) {
            }
        }
        if (interactive) return;

        long now = SystemClock.uptimeMillis();
        // Prefer direct IPowerManager.wakeUp() (reliable even from deep sleep on Android 15 / HyperOS)
        if (powerManager != null) {
            for (Method m : powerManager.getClass().getMethods()) {
                if (!m.getName().equals("wakeUp")) continue;
                Class<?>[] pt = m.getParameterTypes();
                try {
                    if (pt.length == 4) {
                        // wakeUp(long time, int reason, String details, String opPackageName)
                        m.invoke(powerManager, now, 0, "keyck_enter_phone", "android");
                        return;
                    } else if (pt.length == 3) {
                        // wakeUp(long time, String reason, String opPackageName)
                        m.invoke(powerManager, now, "keyck_enter_phone", "android");
                        return;
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        KeyEvent d = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_WAKEUP, 0, 0,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD);
        KeyEvent u = new KeyEvent(now, now + 20, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_WAKEUP, 0, 0,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD);
        injectAsync(d);
        injectAsync(u);
    }
}
