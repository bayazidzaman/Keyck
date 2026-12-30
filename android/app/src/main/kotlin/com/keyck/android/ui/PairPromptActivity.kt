package com.keyck.android.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.keyck.android.net.KeyckService

class PairPromptActivity : Activity() {
    companion object {
        const val EXTRA_PC_NAME = "pc_name"
        const val EXTRA_PC_FP_SHORT = "pc_fp_short"
    }

    private val handler = Handler(Looper.getMainLooper())
    private var secondsLeft = 30
    private var answered = false
    private lateinit var countdownView: TextView

    private val tick = object : Runnable {
        override fun run() {
            if (answered) return
            secondsLeft--
            if (secondsLeft <= 0) {
                answer(false)
                return
            }
            countdownView.text = "Auto-denying in ${secondsLeft}s"
            handler.postDelayed(this, 1000)
        }
    }

    private fun answer(allow: Boolean) {
        if (answered) return
        answered = true
        handler.removeCallbacks(tick)
        KeyckService.completePendingAllowDeny(allow)
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.hide()
        val pcName = intent.getStringExtra(EXTRA_PC_NAME)?.ifEmpty { "Windows PC" } ?: "Windows PC"
        val fpShort = intent.getStringExtra(EXTRA_PC_FP_SHORT) ?: ""

        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(UiTheme.BG_CANVAS)
            val p = UiTheme.dp(this@PairPromptActivity, 22)
            setPadding(p, p, p, p)
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = UiTheme.roundedCard(this@PairPromptActivity, UiTheme.BG_CARD, UiTheme.BORDER_CARD, 18)
            val p = UiTheme.dp(this@PairPromptActivity, 24)
            setPadding(p, p, p, p)
        }

        card.addView(TextView(this).apply {
            text = "Pair with $pcName?"
            setTextColor(UiTheme.TEXT_PRIMARY)
            textSize = 21f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        })

        card.addView(TextView(this).apply {
            text = "Allow this PC to control this phone's mouse and keyboard.\nID: $fpShort"
            setTextColor(UiTheme.TEXT_MUTED)
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, UiTheme.dp(this@PairPromptActivity, 12), 0, UiTheme.dp(this@PairPromptActivity, 10))
        })

        countdownView = TextView(this).apply {
            text = "Auto-denying in 30s"
            setTextColor(UiTheme.ACCENT_AMBER)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, UiTheme.dp(this@PairPromptActivity, 18))
        }
        card.addView(countdownView)

        card.addView(Button(this).apply {
            text = "Allow & Pair"
            isAllCaps = false
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            background = UiTheme.roundedButton(this@PairPromptActivity, UiTheme.ACCENT_GREEN_BG)
            setOnClickListener { answer(true) }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        card.addView(Button(this).apply {
            text = "Deny"
            isAllCaps = false
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            background = UiTheme.roundedButton(this@PairPromptActivity, UiTheme.ACCENT_RED_BG)
            setOnClickListener { answer(false) }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiTheme.dp(this@PairPromptActivity, 10)
        })

        outer.addView(card, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        setContentView(outer)
        handler.postDelayed(tick, 1000)
    }

    override fun onDestroy() {
        if (!answered) answer(false)
        handler.removeCallbacks(tick)
        super.onDestroy()
    }
}
