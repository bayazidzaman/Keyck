package com.keyck.android.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.keyck.android.net.KeyckService

/**
 * Invisible, zero-animation, 1x1-pixel translucent helper Activity launched strictly
 * on RETURN_PC (never while actively using the phone, never in a loop).
 * Grants brief foreground window focus required by Android 10-15 to read the
 * system clipboard without root, sends changed non-sensitive text to PC, and
 * finishes immediately (with a hard 350 ms self-close safety timer).
 */
class ClipboardReadActivity : Activity() {
    companion object {
        private const val TAG = "KeyckClipRead"
        private const val SAFETY_FINISH_MS = 450L
    }

    private val handler = Handler(Looper.getMainLooper())
    private var handled = false
    private val safetyClose = Runnable {
        android.util.Log.w(TAG, "Safety timeout — closing without focus")
        finishSilently()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)

        // Real 1x1 transparent content view ensures WindowManager allocates a focusable Surface.
        setContentView(View(this).apply { setBackgroundColor(Color.TRANSPARENT) })

        window.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setWindowAnimations(0)
            setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED or
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            )
            clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            addFlags(
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            )
            val lp = attributes
            lp.width = 1
            lp.height = 1
            lp.gravity = Gravity.TOP or Gravity.START
            lp.x = 0
            lp.y = 0
            // 0.01f (with fully transparent background) is visually invisible yet guarantees
            // WindowManager treats the window as visible/focusable on HyperOS / Android 15.
            lp.alpha = 0.01f
            lp.dimAmount = 0f
            attributes = lp
        }

        // Never risk holding focus if the OS delays or drops focus callback
        handler.postDelayed(safetyClose, SAFETY_FINISH_MS)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !handled) {
            handled = true
            tryReadWithMicroRetry(0)
        }
    }

    /**
     * HyperOS sometimes propagates window focus to ClipboardService a few ms after
     * onWindowFocusChanged(true), especially from heavy apps (e.g. Xiaomi Notes).
     * Close immediately on success; retry briefly up to 2 times if null.
     */
    private fun tryReadWithMicroRetry(attempt: Int) {
        if (isFinishing || isDestroyed) return
        val sent = KeyckService.sendPhoneClipboardNow(false)
        if (sent) {
            Log.i(TAG, "Focus gained — clipboard sent=true (attempt=$attempt)")
            finishSilently()
            return
        }
        val nextDelay = when (attempt) {
            0 -> 45L
            1 -> 95L
            else -> -1L
        }
        if (nextDelay > 0L) {
            handler.postDelayed({ tryReadWithMicroRetry(attempt + 1) }, nextDelay)
        } else {
            Log.i(TAG, "Focus gained — clipboard sent=false after retries")
            finishSilently()
        }
    }

    private fun finishSilently() {
        handler.removeCallbacks(safetyClose)
        if (!isFinishing && !isDestroyed) {
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(safetyClose)
        super.onDestroy()
    }
}
