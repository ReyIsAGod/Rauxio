package com.reyisagod.rauxio.util

import android.graphics.LinearGradient
import android.graphics.Shader
import android.widget.TextView

/** Paints the title of the playing item with the Gold theme's gradient, or clears it again. */
fun TextView.setGoldTitle(active: Boolean) {
    paint.shader =
        if (active && GoldGradient.isGoldTheme(context)) {
            // A fixed span, as list rows may not have been given their new text yet.
            val span = 220 * resources.displayMetrics.density
            LinearGradient(
                0f, 0f, span, 0f, GoldGradient.COLORS, GoldGradient.POSITIONS,
                Shader.TileMode.MIRROR)
        } else {
            null
        }
    invalidate()
}
