package com.mochyy.mochymusic.floating

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import com.mochyy.mochymusic.car.CarLyricsSource
import com.mochyy.mochymusic.models.MediaMetadata
import com.mochyy.mochymusic.playback.MusicService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

/** A separate touch-through window lets long lines extend past the pill without widening its hit area. */
internal class IslandLyricLine(
    context: Context,
    private val wm: WindowManager,
    private val params: WindowManager.LayoutParams,
) {
    private val density = context.resources.displayMetrics.density
    private fun dp(n: Int) = (density * n).toInt()
    private val label = TextView(context).apply {
        setSingleLine(true)
        ellipsize = TextUtils.TruncateAt.MARQUEE
        marqueeRepeatLimit = 1
        setTextColor(Color.WHITE)
        textSize = 12f
        gravity = Gravity.CENTER
        setPadding(dp(12), 0, dp(12), 0)
        background = GradientDrawable().apply {
            setColor(0xE6000000.toInt())
            cornerRadius = dp(16).toFloat()
        }
    }
    private var job: Job? = null

    init {
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        params.height = dp(28)
    }

    fun position(pill: WindowManager.LayoutParams) {
        val x = pill.x
        val y = pill.y + pill.height + dp(3)
        val width = minOf(dp(272), label.resources.displayMetrics.widthPixels - dp(32)).coerceAtLeast(1)
        if (params.x == x && params.y == y && params.width == width) return
        params.x = x
        params.y = y
        params.width = width
        if (label.parent != null) runCatching { wm.updateViewLayout(label, params) }
    }

    fun follow(scope: CoroutineScope, music: MusicService, song: MediaMetadata) {
        stop()
        job = scope.launch {
            try {
                val lines = withContext(Dispatchers.IO) {
                    CarLyricsSource(music.database, music.lyricsHelper).load(song)
                }?.takeIf { it.synced } ?: return@launch
                var displayed = -1
                while (isActive) {
                    // Media3 requires reading these on the player's application looper.
                    val player = music.player
                    if (!player.isPlaying || player.currentMediaItem?.mediaId != song.id) {
                        hide()
                        displayed = -1
                        delay(250)
                        continue
                    }
                    val position = player.currentPosition
                    val index = lines.lineAt(position)
                    val current = if (index < 0 || lines.isBreak(index, position)) -1 else index
                    if (displayed != current) {
                        displayed = current
                        val line = lines.lines.getOrNull(current)?.text?.trim()
                        if (line.isNullOrEmpty()) hide() else show(line)
                    }
                    delay(lines.nextChangeInMs(position, player.playbackParameters.speed, maxMs = 700L))
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                hide()
                Timber.tag("DynamicAnime").w(error, "Lyrics unavailable")
            }
        }
    }

    private fun show(line: String) {
        if (label.parent == null) wm.addView(label, params)
        label.animate().cancel()
        label.isSelected = false
        label.text = line
        label.isSelected = true
        label.alpha = 0.55f
        label.animate().alpha(1f).setDuration(150).start()
    }

    private fun hide() {
        label.animate().cancel()
        label.isSelected = false
        if (label.parent != null) runCatching { wm.removeViewImmediate(label) }
    }

    fun stop() {
        job?.cancel()
        job = null
        hide()
    }
}
