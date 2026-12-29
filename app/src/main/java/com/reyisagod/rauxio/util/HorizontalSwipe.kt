package com.reyisagod.rauxio.util

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs

/** Reports sideways swipes while leaving taps and long presses alone. */
@SuppressLint("ClickableViewAccessibility")
fun View.onHorizontalSwipe(onLeft: () -> Unit = {}, onRight: () -> Unit = {}) {
    var startX = 0f
    var startY = 0f
    val slop = ViewConfiguration.get(context).scaledTouchSlop
    val distance = 64 * resources.displayMetrics.density
    setOnTouchListener { view, event ->
        val dx = event.rawX - startX
        val dy = event.rawY - startY
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.rawX
                startY = event.rawY
                false
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs(dx) > slop) view.cancelLongPress()
                false
            }
            MotionEvent.ACTION_UP -> {
                val swiped = abs(dx) > distance && abs(dx) > abs(dy) * 1.5f
                if (swiped) {
                    view.isPressed = false
                    view.cancelLongPress()
                    if (dx < 0) onLeft() else onRight()
                }
                swiped
            }
            else -> false
        }
    }
}
