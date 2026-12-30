package com.keyck.android.overlay;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

import com.keyck.android.backend.KeyckAccessibilityService;

/**
 * Hardware-accelerated cursor arrow overlay.
 * - Uses TYPE_ACCESSIBILITY_OVERLAY when KeyckAccessibilityService is active so the
 *   cursor stays visible above the notification shade, quick settings, and lock screen
 *   with zero extra CPU/battery cost (identical in both Full and Standard modes).
 * - Gracefully falls back to TYPE_APPLICATION_OVERLAY if Accessibility is turned off.
 * - Uses FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE + alpha=0.7f so clicks pass through
 *   cleanly without triggering Android's obscured-window security block.
 *
 * Does NOT own position — simply renders the exact (x, y) pushed by SessionManager.
 */
public final class CursorOverlay {
    private static final String TAG = "KeyckCursorOverlay";

    private final Context context;
    private final WindowManager appWm;
    private WindowManager activeWm;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final CursorView view;
    private final WindowManager.LayoutParams lp;

    private boolean added = false;
    private boolean usingA11yOverlay = false;
    private volatile boolean visible = false;
    private volatile int pendingX = 0;
    private volatile int pendingY = 0;
    private volatile boolean updateQueued = false;

    private final Runnable applyPosRunnable = new Runnable() {
        @Override
        public void run() {
            updateQueued = false;
            if (!added || !visible || activeWm == null) return;
            lp.x = pendingX;
            lp.y = pendingY;
            try {
                activeWm.updateViewLayout(view, lp);
            } catch (Throwable t) {
                Log.w(TAG, "updateViewLayout failed (" + t.getMessage() + "), re-attaching");
                detachOnMain();
                attachOnMain();
            }
        }
    };

    public CursorOverlay(Context context) {
        this.context = context.getApplicationContext();
        this.appWm = (WindowManager) this.context.getSystemService(Context.WINDOW_SERVICE);
        this.activeWm = this.appWm;
        this.view = new CursorView(this.context);

        float density = this.context.getResources().getDisplayMetrics().density;
        int size = Math.round(28 * density);

        @SuppressWarnings("deprecation")
        int flags = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
            | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED;

        lp = new WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        );
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 0;
        lp.y = 0;
        // Keep explicitly below Android 12-15's 0.8 obscuring opacity threshold
        lp.alpha = 0.7f;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            // Ensure overlay (x, y) uses true full-screen coords matching injectInputEvent (no status-bar offset)
            lp.setFitInsetsTypes(0);
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
    }

    private void attachOnMain() {
        KeyckAccessibilityService a11y = KeyckAccessibilityService.getInstance();
        boolean wantA11y = (a11y != null);
        if (added && wantA11y != usingA11yOverlay) {
            detachOnMain();
        }
        if (added) {
            view.setVisibility(View.VISIBLE);
            lp.x = pendingX;
            lp.y = pendingY;
            try {
                activeWm.updateViewLayout(view, lp);
                return;
            } catch (Throwable t) {
                detachOnMain();
            }
        }

        if (wantA11y) {
            WindowManager a11yWm = (WindowManager) a11y.getSystemService(Context.WINDOW_SERVICE);
            if (a11yWm != null) {
                lp.type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
                lp.x = pendingX;
                lp.y = pendingY;
                try {
                    view.setVisibility(View.VISIBLE);
                    a11yWm.addView(view, lp);
                    activeWm = a11yWm;
                    usingA11yOverlay = true;
                    added = true;
                    Log.i(TAG, "Attached cursor on TYPE_ACCESSIBILITY_OVERLAY (above shade & lock screen)");
                    return;
                } catch (Throwable t) {
                    Log.w(TAG, "TYPE_ACCESSIBILITY_OVERLAY failed (" + t.getMessage() + "), falling back");
                }
            }
        }

        if (!Settings.canDrawOverlays(context)) {
            Log.w(TAG, "Cannot draw overlays: permission not granted");
            return;
        }
        lp.type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        lp.x = pendingX;
        lp.y = pendingY;
        try {
            view.setVisibility(View.VISIBLE);
            appWm.addView(view, lp);
            activeWm = appWm;
            usingA11yOverlay = false;
            added = true;
            Log.i(TAG, "Attached cursor on TYPE_APPLICATION_OVERLAY (fallback)");
        } catch (Throwable t) {
            Log.e(TAG, "addView failed: " + t.getMessage());
        }
    }

    private void detachOnMain() {
        if (added && activeWm != null) {
            try {
                activeWm.removeView(view);
            } catch (Throwable ignored) {}
        }
        added = false;
        usingA11yOverlay = false;
    }

    public void showAt(final float x, final float y) {
        pendingX = Math.round(x);
        pendingY = Math.round(y);
        visible = true;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                attachOnMain();
            }
        });
    }

    public void updatePosition(float x, float y) {
        pendingX = Math.round(x);
        pendingY = Math.round(y);
        if (!visible) return;
        if (!updateQueued) {
            updateQueued = true;
            mainHandler.post(applyPosRunnable);
        }
    }

    public void hide() {
        visible = false;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (added) {
                    view.setVisibility(View.GONE);
                }
            }
        });
    }

    public void destroy() {
        visible = false;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                detachOnMain();
            }
        });
    }

    private static final class CursorView extends View {
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path arrowPath = new Path();

        CursorView(Context context) {
            super(context);
            float d = context.getResources().getDisplayMetrics().density;

            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(0xFF141414);

            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setColor(Color.WHITE);
            strokePaint.setStrokeWidth(Math.max(1.5f, 1.8f * d));
            strokePaint.setStrokeJoin(Paint.Join.ROUND);

            // Classic pointer arrow with tip exactly at (0, 0)
            arrowPath.moveTo(1f, 1f);
            arrowPath.lineTo(1f, 20f * d);
            arrowPath.lineTo(6.2f * d, 15.2f * d);
            arrowPath.lineTo(10.0f * d, 22.8f * d);
            arrowPath.lineTo(13.2f * d, 21.2f * d);
            arrowPath.lineTo(9.4f * d, 13.7f * d);
            arrowPath.lineTo(15.5f * d, 13.5f * d);
            arrowPath.close();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.drawPath(arrowPath, fillPaint);
            canvas.drawPath(arrowPath, strokePaint);
        }
    }
}
