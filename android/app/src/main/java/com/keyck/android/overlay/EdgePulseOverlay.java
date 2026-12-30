package com.keyck.android.overlay;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

import com.keyck.android.core.ProtocolCodec;

/**
 * Minimal, non-touchable translucent bar along the phone's return edge.
 * Provides subtle visual feedback during upper-middle edge push (blue) or
 * Double-Bump #1 registration (green). Leaves CursorOverlay completely untouched.
 */
public final class EdgePulseOverlay {
    private static final int THICKNESS_PX = 14;
    private static final int LENGTH_PX = 260;

    private final Context context;
    private final WindowManager wm;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private View view;
    private boolean attached = false;

    private final Runnable autoHide = new Runnable() {
        @Override
        public void run() {
            hide();
        }
    };

    public EdgePulseOverlay(Context context) {
        this.context = context.getApplicationContext();
        this.wm = (WindowManager) this.context.getSystemService(Context.WINDOW_SERVICE);
    }

    public void showStage(final int edge, final float anchorX, final float anchorY, final int screenW, final int screenH, final int stage) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                mainHandler.removeCallbacks(autoHide);
                if (stage <= 0) {
                    hideOnMain();
                    return;
                }
                if (!Settings.canDrawOverlays(context)) return;

                if (view == null) {
                    view = new View(context);
                }
                view.setBackgroundColor(stage >= 2
                    ? Color.argb(215, 124, 232, 164)
                    : Color.argb(145, 91, 168, 255));

                int w, h, x, y;
                if (edge == ProtocolCodec.EDGE_LEFT || edge == ProtocolCodec.EDGE_RIGHT) {
                    w = THICKNESS_PX;
                    h = LENGTH_PX;
                    x = (edge == ProtocolCodec.EDGE_LEFT) ? 0 : Math.max(0, screenW - THICKNESS_PX);
                    y = Math.max(0, Math.min(screenH - h, Math.round(anchorY - h / 2f)));
                } else {
                    w = LENGTH_PX;
                    h = THICKNESS_PX;
                    x = Math.max(0, Math.min(screenW - w, Math.round(anchorX - w / 2f)));
                    y = (edge == ProtocolCodec.EDGE_TOP) ? 0 : Math.max(0, screenH - THICKNESS_PX);
                }

                int type = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;

                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    w, h, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
                );
                lp.gravity = Gravity.TOP | Gravity.START;
                lp.alpha = stage >= 2 ? 0.78f : 0.62f; // Stay below Android's 0.8 touch-obscuring threshold
                lp.x = x;
                lp.y = y;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    lp.setFitInsetsTypes(0);
                }

                try {
                    if (!attached) {
                        wm.addView(view, lp);
                        attached = true;
                    } else {
                        wm.updateViewLayout(view, lp);
                    }
                    mainHandler.postDelayed(autoHide, stage >= 2 ? 650L : 320L);
                } catch (Throwable ignored) {}
            }
        });
    }

    public void hide() {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                mainHandler.removeCallbacks(autoHide);
                hideOnMain();
            }
        });
    }

    private void hideOnMain() {
        if (attached && view != null) {
            try { wm.removeView(view); } catch (Throwable ignored) {}
            attached = false;
        }
    }

    public void destroy() {
        hide();
    }
}
