package com.mochyy.mochymusic.ui.utils

import android.os.Build
import android.os.SystemClock
import android.view.Display
import android.view.View
import android.view.ViewGroup
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalView
import androidx.navigation.NavController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mochyy.mochymusic.constants.EnableHighRefreshRateKey
import com.mochyy.mochymusic.utils.rememberPreference
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop

// Keep the window and the Android 15 frame vote on the same physical resolution.
internal fun Display.preferredMode(highRefresh: Boolean): Display.Mode? {
    val current = mode
    val compatible = supportedModes.filter {
        it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight
    }
    return if (highRefresh) compatible.maxByOrNull { it.refreshRate }
    else compatible.minByOrNull { kotlin.math.abs(it.refreshRate - 60f) }
}

@Composable
internal fun Modifier.highRefreshDuringMotion(navController: NavController, enabled: Boolean): Modifier {
    if (!enabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return this
    val view = LocalView.current
    val motion = remember(view) { MotionWindow(view) }
    DisposableEffect(motion) {
        onDispose { view.removeCallbacks(motion) }
    }
    LaunchedEffect(navController, motion) {
        // Skip the initial destination. Allow the 200 ms tab animation one extra frame.
        navController.currentBackStackEntryFlow.drop(1).collect { motion.extend(220L) }
    }
    HighRefreshWhile { motion.active }
    return nestedScroll(motion)
}

// Observe actual scroll deltas, including flings. Keep one timer per burst, not one per frame.
private class MotionWindow(private val view: View) : NestedScrollConnection, Runnable {
    var active by mutableStateOf(false)
        private set
    private var untilMs = 0L

    fun extend(durationMs: Long) {
        untilMs = maxOf(untilMs, SystemClock.uptimeMillis() + durationMs)
        if (!active) {
            active = true
            view.postDelayed(this, durationMs)
        }
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (consumed != Offset.Zero) extend(80L)
        return Offset.Zero
    }

    override fun run() {
        val remaining = untilMs - SystemClock.uptimeMillis()
        if (remaining > 0) view.postDelayed(this, remaining) else active = false
    }
}

// asks android 15+ for the top refresh rate while active() holds; there a screen moving with no finger on it falls to 60hz (docs/notes/performance.md)
@Composable
fun HighRefreshWhile(active: () -> Boolean) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
    val (enabled) = rememberPreference(EnableHighRefreshRateKey, defaultValue = true)
    if (!enabled) return
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentActive by rememberUpdatedState(active)
    LaunchedEffect(view, lifecycle) {
        val voter = HighRateVoter.of(view) ?: return@LaunchedEffect
        var holding = false
        try {
            // only while the app is on screen: hidden, the tick woke the app every frame for as long as the player stayed open
            combine(snapshotFlow { currentActive() }, lifecycle.currentStateFlow) { wanted, state ->
                wanted && state.isAtLeast(Lifecycle.State.STARTED)
            }.collect { on ->
                if (on == holding) return@collect
                holding = on
                if (on) voter.acquire() else voter.release()
            }
        } finally {
            if (holding) voter.release()
        }
    }
}

// an invisible pixel that votes for the high rate each frame it's redrawn, the way compose votes for a layout that moved
@RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
private class HighRateVoter(root: ViewGroup) {
    private val pixel = VoterPixel(root.context, this).apply {
        // the screen's own top rate: the "high" category is only 90 on some 120 hz phones (redmi note 13 pro), and 90 on a 120 hz panel judders
        requestedFrameRate = root.display?.preferredMode(highRefresh = true)?.refreshRate
            ?.takeIf { it > 0f } ?: View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private var requests = 0
    private var ticking = false

    // a view only votes when it's drawn again, so it's dirtied on every frame while someone wants it
    private val tick = object : Runnable {
        override fun run() {
            if (requests == 0) {
                ticking = false
                return
            }
            pixel.invalidate()
            pixel.postOnAnimation(this)
        }
    }

    init {
        root.addView(pixel, ViewGroup.LayoutParams(1, 1))
    }

    fun acquire() {
        requests++
        if (!ticking) {
            ticking = true
            pixel.postOnAnimation(tick)
        }
    }

    fun release() {
        requests = (requests - 1).coerceAtLeast(0)
    }

    companion object {
        // one pixel per window, found on the window itself: a static map of them kept every closed window, and the whole app in it, alive
        fun of(view: View): HighRateVoter? {
            val content = view.rootView.findViewById<ViewGroup>(android.R.id.content) ?: return null
            for (i in 0 until content.childCount) {
                (content.getChildAt(i) as? VoterPixel)?.let { return it.voter }
            }
            return HighRateVoter(content)
        }
    }
}

// the voter's pixel, holding its voter so the two live and go with their window
@RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
private class VoterPixel(context: android.content.Context, val voter: HighRateVoter) : View(context)
