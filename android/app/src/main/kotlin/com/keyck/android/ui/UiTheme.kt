package com.keyck.android.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable

internal object UiTheme {
    const val BG_CANVAS = 0xFF0F1218.toInt()
    const val BG_CARD = 0xFF171C26.toInt()
    const val BG_CARD_ALT = 0xFF1D2432.toInt()
    const val BORDER_CARD = 0xFF2A3242.toInt()

    const val TEXT_PRIMARY = 0xFFECF1F8.toInt()
    const val TEXT_MUTED = 0xFF98A5BA.toInt()

    const val ACCENT_GREEN = 0xFF7CE8A4.toInt()
    const val ACCENT_GREEN_BG = 0xFF1E7F4F.toInt()
    const val ACCENT_GREEN_PILL = 0xFF193225.toInt()

    const val ACCENT_BLUE = 0xFF5BA8FF.toInt()
    const val ACCENT_BLUE_BG = 0xFF26496E.toInt()

    const val ACCENT_AMBER = 0xFFFFB86C.toInt()
    const val ACCENT_AMBER_PILL = 0xFF332619.toInt()

    const val ACCENT_RED_BG = 0xFF732A2E.toInt()
    const val ACCENT_NEUTRAL_BG = 0xFF262F3F.toInt()
    const val ACCENT_PURPLE_BG = 0xFF372F4D.toInt()

    fun dp(ctx: Context, v: Int): Int =
        Math.round(v * ctx.resources.displayMetrics.density)

    fun dpF(ctx: Context, v: Float): Float =
        v * ctx.resources.displayMetrics.density

    fun roundedCard(ctx: Context, bg: Int = BG_CARD, border: Int = BORDER_CARD, radiusDp: Int = 14): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpF(ctx, radiusDp.toFloat())
            setColor(bg)
            setStroke(dp(ctx, 1), border)
        }

    fun roundedButton(ctx: Context, bg: Int, radiusDp: Int = 10): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpF(ctx, radiusDp.toFloat())
            setColor(bg)
        }

    fun pill(ctx: Context, bg: Int, border: Int = Color.TRANSPARENT): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpF(ctx, 99f)
            setColor(bg)
            if (border != Color.TRANSPARENT) {
                setStroke(dp(ctx, 1), border)
            }
        }
}
