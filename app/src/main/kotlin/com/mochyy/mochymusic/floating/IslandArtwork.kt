package com.mochyy.mochymusic.floating

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.size.Scale
import coil3.toBitmap
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.ui.theme.ArtworkPaletteRepository
import com.mochyy.mochymusic.ui.utils.resize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

// Two inset strokes keep the halo within the pill's existing camera cutout bounds.
internal class IslandGlow(context: Context, private val tintWave: (Int) -> Unit) : View(context) {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val unit = resources.displayMetrics.density
    private var tint = Color.WHITE
    private var transition: ValueAnimator? = null

    fun colorTo(color: Int, animate: Boolean) {
        stop()
        if (!animate || tint == color) {
            applyTint(color)
            return
        }
        transition = ValueAnimator.ofArgb(tint, color).apply {
            duration = 320
            addUpdateListener { applyTint(it.animatedValue as Int) }
            start()
        }
    }

    private fun applyTint(color: Int) {
        tint = color
        tintWave(color)
        invalidate()
    }

    fun stop() {
        transition?.cancel()
        transition = null
    }

    override fun onDraw(canvas: Canvas) {
        stroke.color = tint
        drawRing(canvas, 3f * unit, 44)
        drawRing(canvas, unit, 165)
    }

    private fun drawRing(canvas: Canvas, thickness: Float, opacity: Int) {
        val inset = thickness / 2f
        val radius = height / 2f - inset
        stroke.strokeWidth = thickness
        stroke.alpha = opacity
        canvas.drawRoundRect(inset, inset, width - inset, height - inset, radius, radius, stroke)
    }
}

private val islandColors = LruCache<String, Int>(96)

internal suspend fun showIslandCover(image: ImageView, glow: IslandGlow, url: String?, animate: Boolean) {
    image.setImageResource(R.drawable.music_note)
    image.setColorFilter(Color.WHITE)
    if (url.isNullOrBlank()) {
        glow.colorTo(Color.WHITE, animate)
        return
    }
    val app = image.context.applicationContext
    val size = (image.resources.displayMetrics.density * 40).toInt()
    val cover = withContext(Dispatchers.IO) {
        val request = ImageRequest.Builder(app)
            .data(url.resize(size, size)).size(size, size).scale(Scale.FILL)
            .allowHardware(false).crossfade(false).build()
        app.imageLoader.execute(request).image?.toBitmap()
    }
    if (cover == null) {
        glow.colorTo(Color.WHITE, animate)
        return
    }
    image.clearColorFilter()
    image.setImageBitmap(cover)
    val color = withContext(Dispatchers.Default) {
        islandColors.get(url) ?: run {
            // Reuse the player's palette, or sample the small bitmap we just decoded.
            val raw = ArtworkPaletteRepository.cached(url)?.dominantColor?.toArgb() ?: run {
                val palette = Palette.from(cover).resizeBitmapArea(64 * 64).maximumColorCount(12).generate()
                palette.getVibrantColor(palette.getDominantColor(Color.WHITE))
            }
            val readable = if (ColorUtils.calculateLuminance(raw) < 0.24) {
                ColorUtils.blendARGB(raw, Color.WHITE, 0.46f)
            } else raw
            islandColors.put(url, readable)
            readable
        }
    }
    coroutineContext.ensureActive()
    glow.colorTo(color, animate)
}
