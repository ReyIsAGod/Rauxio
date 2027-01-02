/*
 * Copyright (c) 2026 Rauxio Project
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.reyisagod.rauxio.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.widget.ImageView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.preference.PreferenceManager
import com.reyisagod.rauxio.R

/** Poweramp-style artwork that melts into the player instead of sitting in a box. */
object BlendedArt {
    fun isEnabled(context: Context) =
        PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(context.getString(R.string.set_key_blended_cover), false)

    /** Puts a soft copy of the artwork behind everything in a player. */
    fun addBackdrop(root: ConstraintLayout): ImageView {
        val view = Backdrop(root.context)
        val parent = ConstraintLayout.LayoutParams.PARENT_ID
        root.addView(
            view,
            0,
            ConstraintLayout.LayoutParams(0, 0).apply {
                topToTop = parent
                bottomToBottom = parent
                startToStart = parent
                endToEnd = parent
            })
        return view
    }

    /** Scaling a tiny copy back up blurs it, on every Android version and at little cost. */
    fun soften(bitmap: Bitmap): Bitmap {
        val middle = Bitmap.createScaledBitmap(bitmap, 96, 96, true)
        return Bitmap.createScaledBitmap(middle, 24, 24, true)
    }

    @SuppressLint("AppCompatCustomView")
    private class Backdrop(context: Context) : ImageView(context) {
        private val fade = EdgeFade(left = 0f, top = 0f, right = 0f, bottom = 0.6f)

        init {
            scaleType = ScaleType.CENTER_CROP
            alpha = 0.55f
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        override fun onDraw(canvas: Canvas) {
            fade.draw(canvas, width, height) { super.onDraw(canvas) }
        }
    }

    /** Artwork whose edges fade out. */
    @SuppressLint("AppCompatCustomView")
    class FadingImageView(context: Context) : ImageView(context) {
        private val fade = EdgeFade()

        override fun onDraw(canvas: Canvas) {
            fade.draw(canvas, width, height) { super.onDraw(canvas) }
        }
    }
}

/** Draws something with its edges faded out, each by a fraction of the width or height. */
class EdgeFade(
    private val left: Float = 0.14f,
    private val top: Float = 0.14f,
    private val right: Float = 0.14f,
    private val bottom: Float = 0.14f
) {
    private val paint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) }
    private var shaders = emptyList<Pair<FloatArray, Shader>>()
    private var size = 0 to 0

    fun draw(canvas: Canvas, width: Int, height: Int, content: () -> Unit) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (size != width to height) {
            size = width to height
            shaders = buildList {
                fun edge(area: FloatArray, x0: Float, y0: Float, x1: Float, y1: Float) {
                    add(
                        area to
                            LinearGradient(
                                x0, y0, x1, y1, Color.BLACK, Color.TRANSPARENT,
                                Shader.TileMode.CLAMP))
                }
                if (left > 0) edge(floatArrayOf(0f, 0f, w * left, h), 0f, 0f, w * left, 0f)
                if (top > 0) edge(floatArrayOf(0f, 0f, w, h * top), 0f, 0f, 0f, h * top)
                if (right > 0) {
                    edge(floatArrayOf(w * (1 - right), 0f, w, h), w, 0f, w * (1 - right), 0f)
                }
                if (bottom > 0) {
                    edge(floatArrayOf(0f, h * (1 - bottom), w, h), 0f, h, 0f, h * (1 - bottom))
                }
            }
        }
        val layer = canvas.saveLayer(0f, 0f, w, h, null)
        content()
        for ((area, shader) in shaders) {
            paint.shader = shader
            canvas.drawRect(area[0], area[1], area[2], area[3], paint)
        }
        canvas.restoreToCount(layer)
    }
}
