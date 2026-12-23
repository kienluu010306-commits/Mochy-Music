package com.mochyy.mochymusic.floating

import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs

/** Keep the two-second hold independent of the system's much shorter long-press timeout. */
internal class IslandGestures(
    private val pill: View,
    private val switchGif: () -> Unit,
    private val skip: (next: Boolean) -> Unit,
    private val minimize: () -> Unit,
) : View.OnTouchListener {
    private val slop = ViewConfiguration.get(pill.context).scaledTouchSlop
    private val swipe = 32f * pill.resources.displayMetrics.density
    private var x = 0f
    private var y = 0f
    private var held = false
    private val hold = Runnable {
        if (pill.isAttachedToWindow) {
            held = true
            minimize()
        }
    }
    private val taps = GestureDetector(pill.context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean =
            !held && pill.isAttachedToWindow && pill.performClick()

        override fun onDoubleTap(e: MotionEvent): Boolean {
            cancel()
            switchGif()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (e1 == null || held) return false
            val dx = e2.x - e1.x
            if (abs(dx) < swipe || abs(dx) < abs(e2.y - e1.y) * 1.5f) return false
            skip(dx < 0)
            return true
        }
    }).apply { setIsLongpressEnabled(false) }

    fun cancel() {
        pill.removeCallbacks(hold)
    }

    override fun onTouch(v: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x = event.x
                y = event.y
                held = false
                cancel()
                pill.postDelayed(hold, 2_000L)
            }
            MotionEvent.ACTION_MOVE -> if (abs(event.x - x) > slop || abs(event.y - y) > slop) cancel()
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> cancel()
        }
        taps.onTouchEvent(event)
        return true
    }
}
