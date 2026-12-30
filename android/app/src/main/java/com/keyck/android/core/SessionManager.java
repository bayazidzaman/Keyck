package com.keyck.android.core;

import android.content.Context;
import android.graphics.Point;
import android.os.Build;
import android.os.SystemClock;
import android.view.Display;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.view.KeyEvent;

import com.keyck.android.backend.InputBackend;
import com.keyck.android.overlay.CursorOverlay;

/**
 * Single owner of the phone cursor's (x, y) coordinates.
 * Both CursorOverlay and InputBackend receive the exact same (x, y),
 * so the drawn arrow and injected click point can never drift apart.
 */
public final class SessionManager {
    public interface ReturnListener {
        void onReturnToPc(int exitEdge, int normPos);
    }

    public interface EdgeFeedbackListener {
        void onEdgeFeedback(int edge, float x, float y, int screenW, int screenH, int stage);
    }

    public static final long SILENCE_RELEASE_MS = 2000L; // Amendment 2: forgiving 2s watchdog
    public static final float DOUBLE_BUMP_THRESHOLD = 150f;
    private static final float BUMP_PUSH_PX = 45f;
    private static final float BUMP_RELEASE_AWAY_PX = 35f;
    private static final long DOUBLE_BUMP_WINDOW_MS = 650L;
    private static final long SECOND_BUMP_MIN_AFTER_RELEASE_MS = 70L;

    private final Context context;
    private final WindowManager wm;
    private final InputBackend backend;
    private final CursorOverlay overlay;
    private final ReturnListener returnListener;
    private volatile EdgeFeedbackListener feedbackListener;

    private volatile boolean phoneActive = false;
    private float x = 0f;
    private float y = 0f;
    private int screenW = 1080;
    private int screenH = 2400;
    private int rotation = 0;

    private int returnEdge = ProtocolCodec.EDGE_LEFT;
    private float returnPushAccum = 0f;
    private long returnPushStartMs = 0L;
    private long lastPushMs = 0L;
    private int bumpStage = 0; // 0=idle, 1=bump1_held, 2=bump1_released
    private long bump1Ms = 0L;
    private long releaseMs = 0L;
    private float releaseAccum = 0f;
    private float returnThresholdPx = 40f;
    private float returnSpeedScale = 1.0f;
    private float cursorSpeed = 1.0f;

    private int buttonState = 0;
    private volatile long lastPacketMs = 0L;
    private volatile boolean releasedForSilence = false;

    public SessionManager(Context context, InputBackend backend, CursorOverlay overlay, ReturnListener listener) {
        this.context = context.getApplicationContext();
        this.wm = (WindowManager) this.context.getSystemService(Context.WINDOW_SERVICE);
        this.backend = backend;
        this.overlay = overlay;
        this.returnListener = listener;
        refreshDisplaySize();
    }

    public void setCursorSpeed(float speed) {
        this.cursorSpeed = Math.max(0.25f, Math.min(4.0f, speed));
    }

    public void setEdgeFeedbackListener(EdgeFeedbackListener listener) {
        this.feedbackListener = listener;
    }

    public void setReturnThresholdPx(float px) {
        this.returnThresholdPx = Math.max(0f, Math.min(DOUBLE_BUMP_THRESHOLD, px));
    }

    /** Matches phone edge resistance to PC physical hand movement by removing MouseSpeed scaling. */
    public void setReturnSpeedScale(float pcMouseSpeed) {
        this.returnSpeedScale = Math.max(0.5f, Math.min(6.0f, pcMouseSpeed * 1.15f));
    }

    public synchronized void refreshDisplaySize() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowMetrics metrics = wm.getMaximumWindowMetrics();
                screenW = metrics.getBounds().width();
                screenH = metrics.getBounds().height();
            } else {
                Point p = new Point();
                wm.getDefaultDisplay().getRealSize(p);
                screenW = p.x;
                screenH = p.y;
            }
            Display d = wm.getDefaultDisplay();
            rotation = (d != null) ? d.getRotation() : 0;
        } catch (Throwable ignored) {
        }
    }

    public int getScreenWidth() { return screenW; }
    public int getScreenHeight() { return screenH; }
    public int getRotation() { return rotation; }
    public boolean isPhoneActive() { return phoneActive; }

    public void markPacketReceived() {
        lastPacketMs = SystemClock.uptimeMillis();
        releasedForSilence = false;
    }

    public synchronized void checkWatchdog() {
        if (!phoneActive || releasedForSilence) return;
        long elapsed = SystemClock.uptimeMillis() - lastPacketMs;
        if (elapsed >= SILENCE_RELEASE_MS) {
            releasedForSilence = true;
            buttonState = 0;
            backend.releaseAll();
        }
    }

    public synchronized void onEnterPhone(int pcExitEdge, int normPos) {
        refreshDisplaySize();
        markPacketReceived();

        float norm = Math.max(0f, Math.min(1f, normPos / 65535f));
        resetResistance();
        lastPushMs = 0L;
        buttonState = 0;

        switch (pcExitEdge) {
            case ProtocolCodec.EDGE_RIGHT:
                returnEdge = ProtocolCodec.EDGE_LEFT;
                x = 2f;
                y = norm * (screenH - 1);
                break;
            case ProtocolCodec.EDGE_LEFT:
                returnEdge = ProtocolCodec.EDGE_RIGHT;
                x = screenW - 3f;
                y = norm * (screenH - 1);
                break;
            case ProtocolCodec.EDGE_BOTTOM:
                returnEdge = ProtocolCodec.EDGE_TOP;
                x = norm * (screenW - 1);
                y = 2f;
                break;
            case ProtocolCodec.EDGE_TOP:
            default:
                returnEdge = ProtocolCodec.EDGE_BOTTOM;
                x = norm * (screenW - 1);
                y = screenH - 3f;
                break;
        }

        phoneActive = true;
        backend.connect();
        backend.wakeScreen();
        overlay.showAt(x, y);
        backend.injectMouseMove(x, y, 0);
    }

    public synchronized void onMouseMove(int rawDx, int rawDy) {
        if (!phoneActive) return;
        markPacketReceived();

        float dx = rawDx * cursorSpeed;
        float dy = rawDy * cursorSpeed;
        float nx = x + dx;
        float ny = y + dy;

        long now = SystemClock.uptimeMillis();

        // Only trigger return edge if no mouse button is held (don't abort mid-drag)
        if (buttonState == 0) {
            boolean atReturnEdge =
                (returnEdge == ProtocolCodec.EDGE_LEFT && nx <= 1f) ||
                (returnEdge == ProtocolCodec.EDGE_RIGHT && nx >= screenW - 2f) ||
                (returnEdge == ProtocolCodec.EDGE_TOP && ny <= 1f) ||
                (returnEdge == ProtocolCodec.EDGE_BOTTOM && ny >= screenH - 2f);

            float excess = 0f;
            if (returnEdge == ProtocolCodec.EDGE_LEFT && nx <= 0f && dx < 0f) {
                excess = -nx;
            } else if (returnEdge == ProtocolCodec.EDGE_RIGHT && nx >= screenW - 1 && dx > 0f) {
                excess = nx - (screenW - 1);
            } else if (returnEdge == ProtocolCodec.EDGE_TOP && ny <= 0f && dy < 0f) {
                excess = -ny;
            } else if (returnEdge == ProtocolCodec.EDGE_BOTTOM && ny >= screenH - 1 && dy > 0f) {
                excess = ny - (screenH - 1);
            }

            if (excess > 0f) {
                float scaledExcess = excess / Math.max(0.5f, returnSpeedScale * cursorSpeed);
                boolean ready = false;
                if (returnThresholdPx <= 0f) {
                    // Zone 1: True zero resistance — instant native crossing
                    ready = true;
                } else if (returnThresholdPx >= DOUBLE_BUMP_THRESHOLD) {
                    // Zone 3: Double-bump only — sustained pushing NEVER crosses
                    if (bumpStage == 0) {
                        if (returnPushAccum == 0f || now - lastPushMs > 250L) {
                            returnPushAccum = 0f;
                        }
                        returnPushAccum += scaledExcess;
                        lastPushMs = now;
                        if (returnPushAccum >= BUMP_PUSH_PX) {
                            bumpStage = 1;
                            bump1Ms = now;
                            releaseAccum = 0f;
                            returnPushAccum = 0f;
                            notifyFeedback(2);
                        }
                    } else if (bumpStage == 1) {
                        // Stay locked in BUMP1_HELD while pushing/holding at edge
                        releaseAccum = 0f;
                        lastPushMs = now;
                    } else if (bumpStage == 2) {
                        if (now - bump1Ms > DOUBLE_BUMP_WINDOW_MS) {
                            // Window expired — treat as fresh Bump 1
                            bumpStage = 1;
                            bump1Ms = now;
                            releaseAccum = 0f;
                            returnPushAccum = 0f;
                            notifyFeedback(2);
                        } else if (now - releaseMs >= SECOND_BUMP_MIN_AFTER_RELEASE_MS) {
                            returnPushAccum += scaledExcess;
                            lastPushMs = now;
                            if (returnPushAccum >= BUMP_PUSH_PX) {
                                ready = true;
                            }
                        }
                    }
                } else {
                    // Zone 2: Push distance threshold + short sustained dwell
                    if (bumpStage != 0) {
                        bumpStage = 0;
                        releaseAccum = 0f;
                    }
                    if (returnPushAccum == 0f || now - lastPushMs > 250L) {
                        returnPushAccum = 0f;
                        returnPushStartMs = now;
                    }
                    returnPushAccum += scaledExcess;
                    lastPushMs = now;
                    long dwellMs = Math.min(250L, Math.max(115L, Math.round(115.0 + returnThresholdPx * 1.15)));
                    if (returnThresholdPx >= 60f) {
                        notifyFeedback(1);
                    }
                    ready = returnPushAccum >= returnThresholdPx && (now - returnPushStartMs) >= dwellMs;
                }

                if (ready) {
                    int exitNorm;
                    if (returnEdge == ProtocolCodec.EDGE_LEFT || returnEdge == ProtocolCodec.EDGE_RIGHT) {
                        exitNorm = Math.round(Math.max(0f, Math.min(1f, y / Math.max(1f, screenH - 1))) * 65535f);
                    } else {
                        exitNorm = Math.round(Math.max(0f, Math.min(1f, x / Math.max(1f, screenW - 1))) * 65535f);
                    }
                    int edgeOut = returnEdge;
                    exitPhoneInternal();
                    returnListener.onReturnToPc(edgeOut, exitNorm);
                    return;
                }
            } else if (!atReturnEdge) {
                if (returnThresholdPx >= DOUBLE_BUMP_THRESHOLD && bumpStage > 0) {
                    float scale = Math.max(0.5f, returnSpeedScale * cursorSpeed);
                    float awayPx;
                    float inwardDelta;
                    if (returnEdge == ProtocolCodec.EDGE_LEFT) {
                        awayPx = nx / scale;
                        inwardDelta = dx > 0f ? dx / scale : 0f;
                    } else if (returnEdge == ProtocolCodec.EDGE_RIGHT) {
                        awayPx = ((screenW - 1f) - nx) / scale;
                        inwardDelta = dx < 0f ? -dx / scale : 0f;
                    } else if (returnEdge == ProtocolCodec.EDGE_TOP) {
                        awayPx = ny / scale;
                        inwardDelta = dy > 0f ? dy / scale : 0f;
                    } else {
                        awayPx = ((screenH - 1f) - ny) / scale;
                        inwardDelta = dy < 0f ? -dy / scale : 0f;
                    }
                    if (inwardDelta > 0f) releaseAccum += inwardDelta;

                    if (bumpStage == 1 && (awayPx >= BUMP_RELEASE_AWAY_PX || releaseAccum >= BUMP_RELEASE_AWAY_PX)) {
                        if (now - bump1Ms <= DOUBLE_BUMP_WINDOW_MS) {
                            bumpStage = 2;
                            releaseMs = now;
                            returnPushAccum = 0f;
                        } else {
                            resetResistance();
                        }
                    } else if (bumpStage == 2 && now - bump1Ms > DOUBLE_BUMP_WINDOW_MS) {
                        resetResistance();
                    }
                    returnPushAccum = 0f;
                } else if (returnPushAccum != 0f || bumpStage != 0) {
                    resetResistance();
                }
            }
        }

        x = Math.max(0f, Math.min(screenW - 1f, nx));
        y = Math.max(0f, Math.min(screenH - 1f, ny));

        // Single source of truth: push exact same (x, y) to both overlay and backend
        overlay.updatePosition(x, y);
        backend.injectMouseMove(x, y, buttonState);
    }

    private static int mapButton(int protoButton) {
        switch (protoButton) {
            case 1: return MotionEvent.BUTTON_PRIMARY;
            case 2: return MotionEvent.BUTTON_SECONDARY;
            case 3: return MotionEvent.BUTTON_TERTIARY;
            case 4: return MotionEvent.BUTTON_BACK;
            case 5: return MotionEvent.BUTTON_FORWARD;
            default: return 0;
        }
    }

    public synchronized void onMouseButton(int protoButton, boolean down) {
        if (!phoneActive) return;
        markPacketReceived();
        int androidBtn = mapButton(protoButton);
        if (androidBtn == 0) return;

        if (down) {
            buttonState |= androidBtn;
        } else {
            buttonState &= ~androidBtn;
        }
        backend.injectMouseButton(x, y, androidBtn, down, buttonState);
    }

    public synchronized void onMouseScroll(int vScrollX100, int hScrollX100) {
        if (!phoneActive) return;
        markPacketReceived();
        float v = vScrollX100 / 100f;
        float h = hScrollX100 / 100f;
        backend.injectMouseScroll(x, y, v, h);
    }

    private static int mapMeta(int modMask) {
        int meta = 0;
        if ((modMask & 0x01) != 0) meta |= KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON;
        if ((modMask & 0x02) != 0) meta |= KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
        if ((modMask & 0x04) != 0) meta |= KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON;
        if ((modMask & 0x08) != 0) meta |= KeyEvent.META_META_ON | KeyEvent.META_META_LEFT_ON;
        return meta;
    }

    public synchronized void onKeyEvent(int keyCode, int action, int modMask) {
        if (!phoneActive) return;
        markPacketReceived();
        backend.injectKey(keyCode, action, mapMeta(modMask));
    }

    public synchronized void onReleaseAll() {
        exitPhoneInternal();
    }

    private void notifyFeedback(int stage) {
        EdgeFeedbackListener l = feedbackListener;
        if (l != null) {
            l.onEdgeFeedback(returnEdge, x, y, screenW, screenH, stage);
        }
    }

    private void resetResistance() {
        returnPushAccum = 0f;
        returnPushStartMs = 0L;
        bumpStage = 0;
        bump1Ms = 0L;
        releaseMs = 0L;
        releaseAccum = 0f;
        notifyFeedback(0);
    }

    private void exitPhoneInternal() {
        phoneActive = false;
        buttonState = 0;
        resetResistance();
        backend.releaseAll();
        overlay.hide();
    }

    public synchronized void onDisconnect() {
        exitPhoneInternal();
    }
}
