// DynamicAnimeService.kt

package com.mochyy.mochymusic.floating

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.FrameLayout
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import coil3.asDrawable
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.size.Scale
import com.mochyy.mochymusic.MainActivity
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.constants.DynamicAnimeEnabledKey
import com.mochyy.mochymusic.constants.DynamicAnimeCurrentIndexKey
import com.mochyy.mochymusic.constants.DynamicAnimeOffsetYKey
import com.mochyy.mochymusic.utils.PreferencesCache
import com.mochyy.mochymusic.utils.dataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import java.io.IOException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import timber.log.Timber

// Foreground service drawing a top-center Dynamic Island pill with a user-chosen animated anime GIF
// while Mochy runs in the background and music is playing.
class DynamicAnimeService : Service() {

    private data class AnimeSettings(
        val enabled: Boolean,
        val gifUri: String?,
        val offsetYDp: Int,
    )

    private data class DisplayState(
        val settings: AnimeSettings,
        val playing: Boolean,
        val appVisible: Boolean,
        val screenOn: Boolean,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val windowManager by lazy { getSystemService(WindowManager::class.java) }
    private val powerManager by lazy { getSystemService(PowerManager::class.java) }

    private val appVisible = MutableStateFlow(true)
    private val screenOn = MutableStateFlow(true)

    private var overlayView: View? = null
    private var gifView: ImageView? = null
    private var outgoingGifView: ImageView? = null
    private var loadingUri: String? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var loadedUri: String? = null
    private var currentDrawable: Drawable? = null

    private var watchJob: Job? = null
    private var loadJob: Job? = null
    private var screenReceiverRegistered = false
    private var lifecycleObserverRegistered = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> screenOn.value = false
                Intent.ACTION_SCREEN_ON -> screenOn.value = true
            }
        }
    }

    private val visibilityObserver = LifecycleEventObserver { _, _ ->
        appVisible.value = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        screenOn.value = powerManager?.isInteractive != false
        appVisible.value = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

        if (!screenReceiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            ContextCompat.registerReceiver(
                this,
                screenReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            screenReceiverRegistered = true
        }
        if (!lifecycleObserverRegistered) {
            ProcessLifecycleOwner.get().lifecycle.addObserver(visibilityObserver)
            lifecycleObserverRegistered = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always satisfy the Android O+ startForegroundService contract before stopping or returning.
        val startedForeground = startAsForeground()
        if (intent?.action == ActionStop || !startedForeground) {
            removeOverlay()
            stopForegroundAndSelf()
            return START_NOT_STICKY
        }
        startWatching()
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!isMusicPlaying.value) {
            removeOverlay()
            stopForegroundAndSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        watchJob?.cancel()
        watchJob = null
        removeOverlay()
        if (screenReceiverRegistered) {
            runCatching { unregisterReceiver(screenReceiver) }
            screenReceiverRegistered = false
        }
        if (lifecycleObserverRegistered) {
            ProcessLifecycleOwner.get().lifecycle.removeObserver(visibilityObserver)
            lifecycleObserverRegistered = false
        }
        scope.cancel()
        super.onDestroy()
    }

    private fun startAsForeground(): Boolean {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            0
        }
        return runCatching {
            ServiceCompat.startForeground(this, NotificationId, buildNotification(), type)
        }.onFailure {
            Timber.tag(LogTag).w(it, "Could not start DynamicAnimeService in foreground")
        }.isSuccess
    }

    private fun stopForegroundAndSelf() {
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun startWatching() {
        if (watchJob != null) return
        watchJob = scope.launch {
            val settingsFlow = dataStore.data
                .map { prefs ->
                    val gifs = prefs.dynamicAnimeGifs()
                    AnimeSettings(
                        enabled = prefs[DynamicAnimeEnabledKey] ?: false,
                        gifUri = gifs.getOrNull(prefs.dynamicAnimeIndex(gifs)),
                        offsetYDp = (prefs[DynamicAnimeOffsetYKey] ?: DefaultOffsetYDp).coerceIn(MinOffsetYDp, MaxOffsetYDp),
                    )
                }
                .distinctUntilChanged()

            combine(settingsFlow, isMusicPlaying, appVisible, screenOn) { settings, playing, visible, interactive ->
                DisplayState(settings, playing, visible, interactive)
            }.distinctUntilChanged().collect { state ->
                if (!state.settings.enabled) {
                    removeOverlay()
                    stopForegroundAndSelf()
                    return@collect
                }
                val shouldShow = state.playing && !state.appVisible && state.screenOn && Settings.canDrawOverlays(this@DynamicAnimeService)
                if (shouldShow) {
                    showOrUpdateOverlay(state.settings.gifUri, state.settings.offsetYDp)
                } else {
                    hideOverlay()
                }
            }
        }
    }

    private fun showOrUpdateOverlay(gifUri: String?, offsetYDp: Int) {
        val wm = windowManager ?: return
        val yPx = dp(offsetYDp)
        val params = layoutParams ?: buildLayoutParams(yPx).also { layoutParams = it }
        val view = overlayView ?: buildOverlayView().also { overlayView = it }

        if (view.parent == null) {
            params.y = yPx
            val added = runCatching { wm.addView(view, params) }
                .onFailure { Timber.tag(LogTag).w(it, "Failed to add Dynamic Island overlay view") }
                .isSuccess
            if (!added) return
        } else if (params.y != yPx) {
            params.y = yPx
            runCatching { wm.updateViewLayout(view, params) }
        }

        when {
            gifUri != null && gifUri == loadingUri -> return
            gifUri == null -> {
                cancelGifLoad()
                finishGifTransition()
                stopAnimation()
                currentDrawable = null
                loadedUri = null
                showFallbackIcon()
            }
            gifUri == loadedUri -> {
                cancelGifLoad()
                (currentDrawable as? Animatable)?.start()
            }
            else -> loadGif(gifUri)
        }
    }

    // Stops GIF animation and detaches the pill while keeping the decoded drawable cached for quick resume.
    private fun hideOverlay() {
        cancelGifLoad()
        finishGifTransition()
        stopAnimation()
        val view = overlayView ?: return
        if (view.parent != null) {
            runCatching { windowManager?.removeView(view) }
        }
    }

    private fun removeOverlay() {
        hideOverlay()
        currentDrawable = null
        loadedUri = null
        overlayView = null
        gifView = null
        outgoingGifView = null
        layoutParams = null
    }

    private fun stopAnimation() {
        (currentDrawable as? Animatable)?.stop()
    }

    private fun cancelGifLoad() {
        loadJob?.cancel()
        loadJob = null
        loadingUri = null
    }

    private fun finishGifTransition() {
        gifView?.apply {
            animate().cancel()
            alpha = 1f
            scaleX = 1f
            scaleY = 1f
        }
        outgoingGifView?.setImageDrawable(null)
    }

    private fun loadGif(uriString: String) {
        cancelGifLoad()
        loadingUri = uriString
        loadJob = scope.launch {
            val request = ImageRequest.Builder(this@DynamicAnimeService)
                .data(uriString.toUri())
                .size(dp(PillWidthDp), dp(PillHeightDp))
                .scale(Scale.FILL)
                .crossfade(false)
                .allowHardware(false)
                .build()
            val result = imageLoader.execute(request)
            ensureActive()
            loadingUri = null
            if (result is SuccessResult) {
                val drawable = result.image.asDrawable(resources)
                val image = gifView ?: return@launch
                finishGifTransition()
                stopAnimation()
                // Detach first so the old drawable keeps its new ImageView callback.
                image.setImageDrawable(null)
                outgoingGifView?.setImageDrawable(currentDrawable)
                val animateSwap = currentDrawable != null
                currentDrawable = drawable
                loadedUri = uriString
                image.clearColorFilter()
                image.scaleType = ImageView.ScaleType.CENTER_CROP
                image.setPadding(0, 0, 0, 0)
                if (animateSwap) {
                    image.alpha = 0f
                    image.scaleX = 1.025f
                    image.scaleY = 1.025f
                }
                image.setImageDrawable(drawable)
                (drawable as? Animatable)?.start()
                if (animateSwap) {
                    image.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(150)
                        .withEndAction { outgoingGifView?.setImageDrawable(null) }
                        .start()
                }
            } else {
                Timber.tag(LogTag).w("Could not load Dynamic Island GIF")
            }
        }
    }

    private fun selectNextGif() {
        scope.launch {
            try {
                dataStore.edit { prefs ->
                    val gifs = prefs.dynamicAnimeGifs()
                    if (gifs.size >= 2) {
                        prefs[DynamicAnimeCurrentIndexKey] = (prefs.dynamicAnimeIndex(gifs) + 1) % gifs.size
                    }
                }
            } catch (error: IOException) {
                Timber.tag(LogTag).w(error, "Could not save Dynamic Island GIF index")
            }
        }
    }

    private fun showFallbackIcon() {
        val image = gifView ?: return
        val iconPad = dp(6)
        image.setPadding(iconPad, iconPad, iconPad, iconPad)
        image.scaleType = ImageView.ScaleType.FIT_CENTER
        image.setImageResource(R.drawable.music_note)
        image.setColorFilter(Color.WHITE)
    }

    private fun buildLayoutParams(yPx: Int): WindowManager.LayoutParams {
        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        return WindowManager.LayoutParams(
            dp(PillWidthDp),
            dp(PillHeightDp),
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = yPx
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun buildOverlayView(): View {
        val pillHeight = dp(PillHeightDp)
        val pillWidth = dp(PillWidthDp)
        val pill = FrameLayout(this).apply {
            minimumWidth = pillWidth
            minimumHeight = pillHeight
            background = GradientDrawable().apply {
                cornerRadius = pillHeight / 2f
                setColor(Color.BLACK)
            }
            clipToOutline = true
            elevation = dp(6).toFloat()
            contentDescription = getString(R.string.dynamic_anime_title)
            setOnClickListener { openApp() }
        }
        val taps = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean = pill.performClick()

            override fun onDoubleTap(e: MotionEvent): Boolean {
                selectNextGif()
                return true
            }
        })
        pill.setOnTouchListener { _, event ->
            taps.onTouchEvent(event)
            true
        }

        repeat(2) { layer ->
            val image = ImageView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                scaleType = ImageView.ScaleType.CENTER_CROP
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            if (layer == 0) outgoingGifView = image else gifView = image
            pill.addView(image)
        }

        pill.addView(ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(dp(12), dp(12), Gravity.END or Gravity.CENTER_VERTICAL)
                .apply { marginEnd = dp(8) }
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageResource(R.drawable.mochy_notification)
            setColorFilter(Color.WHITE)
            alpha = 0.55f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        showFallbackIcon()
        return pill
    }

    private fun openApp() {
        val open = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        runCatching { startActivity(open) }
    }

    private fun buildNotification(): Notification {
        val manager = NotificationManagerCompat.from(this)
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(ChannelId, NotificationManagerCompat.IMPORTANCE_MIN)
                .setName(getString(R.string.dynamic_anime_channel))
                .setShowBadge(false)
                .build(),
        )
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, ChannelId)
            .setSmallIcon(R.drawable.mochy_notification)
            .setContentTitle(getString(R.string.dynamic_anime_notif_title))
            .setContentText(getString(R.string.dynamic_anime_notif_text))
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val LogTag = "DynamicAnime"
        private const val ChannelId = "dynamic_anime_island"
        private const val NotificationId = 4_722
        private const val ActionStop = "com.mochyy.mochymusic.floating.DYNAMIC_ANIME_STOP"

        const val MinOffsetYDp = 0
        const val MaxOffsetYDp = 80
        const val DefaultOffsetYDp = 8

        private const val PillWidthDp = 136
        private const val PillHeightDp = 48

        val isMusicPlaying = MutableStateFlow(false)

        fun start(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            val intent = Intent(context, DynamicAnimeService::class.java)
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { Timber.tag(LogTag).w(it, "DynamicAnimeService start refused") }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, DynamicAnimeService::class.java)) }
        }

        fun onPlaybackChanged(context: Context, playing: Boolean) {
            isMusicPlaying.value = playing
            if (!playing) return
            if (!Settings.canDrawOverlays(context)) return
            val enabled = PreferencesCache.current(context.dataStore)[DynamicAnimeEnabledKey] ?: false
            if (enabled) start(context)
        }

        fun onMusicServiceDestroyed() {
            isMusicPlaying.value = false
        }
    }
}
