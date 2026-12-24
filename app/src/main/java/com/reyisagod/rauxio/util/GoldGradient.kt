package com.reyisagod.rauxio.util

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import com.reyisagod.rauxio.R

/** TachiPi gold gradient (design-language.md SS2.2), shared by gold-theme accents. */
object GoldGradient {
    val COLORS =
        intArrayOf(
            0xFFF9E79F.toInt(),
            0xFFF1D27A.toInt(),
            0xFFD4AF37.toInt(),
            0xFFB8860B.toInt(),
            0xFFF3D67B.toInt(),
        )
    val POSITIONS = floatArrayOf(0f, 0.3f, 0.55f, 0.78f, 1f)

    fun isGoldTheme(context: Context): Boolean =
        context.obtainStyledAttributes(intArrayOf(R.attr.goldTheme)).use {
            it.getBoolean(0, false)
        }

    fun shader(width: Float, height: Float = 0f, startX: Float = 0f): LinearGradient =
        LinearGradient(
            startX,
            0f,
            startX + width,
            height,
            COLORS,
            POSITIONS,
            Shader.TileMode.CLAMP,
        )

    /**
     * A pill/rect drawable filled with the gold gradient (e.g. slider thumb), reporting the
     * requested intrinsic size so drawables consumers (Slider) size it correctly.
     */
    fun drawable(cornerRadius: Float, intrinsicWidth: Int, intrinsicHeight: Int): GradientDrawable =
        object :
            GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                COLORS,
            ) {
            override fun getIntrinsicWidth(): Int = intrinsicWidth

            override fun getIntrinsicHeight(): Int = intrinsicHeight
        }.apply {
            shape = GradientDrawable.RECTANGLE
            this.cornerRadius = cornerRadius
            gradientType = GradientDrawable.LINEAR_GRADIENT
        }
}

/**
 * Gold-gradient fill clipped to a played fraction of its bounds, spanning the full width (so
 * the gradient is continuous across the bar). Used as the foreground of the mini-player
 * progress bars (local and Discover).
 */
class GoldProgressDrawable : Drawable() {
    var fraction: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
        }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var shaderWidth = -1f

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty || fraction <= 0f) return
        if (shaderWidth != b.width().toFloat()) {
            shaderWidth = b.width().toFloat()
            paint.shader = GoldGradient.shader(shaderWidth, b.height().toFloat())
        }
        rect.set(b.left.toFloat(), b.top.toFloat(), b.left + b.width() * fraction, b.bottom.toFloat())
        val radius = b.height() / 2f
        canvas.drawRoundRect(rect, radius, radius, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.OPAQUE
}
