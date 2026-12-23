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
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.FrameLayout
import androidx.compose.runtime.snapshotFlow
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
import com.mochyy.mochymusic.constants.DynamicAnimeAutoPositionKey
import com.mochyy.mochymusic.constants.DynamicAnimeEnabledKey
import com.mochyy.mochymusic.constants.DynamicAnimeCurrentIndexKey
import com.mochyy.mochymusic.constants.DynamicAnimeHeightKey
import com.mochyy.mochymusic.constants.DynamicAnimeLyricsKey
import com.mochyy.mochymusic.constants.DynamicAnimeWidthKey
import com.mochyy.mochymusic.constants.DynamicAnimeOffsetYKey
import com.mochyy.mochymusic.models.MediaMetadata
import com.mochyy.mochymusic.playback.MusicService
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
import java.time.Duration
import java.time.ZonedDateTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import kotlin.math.sin

// Foreground service drawing a top-center Dynamic Island pill with a user-chosen animated anime GIF
// while Mochy runs in the background and music is playing.
class DynamicAnimeService : Service() {

    private data class AnimeSettings(
        val enabled: Boolean,
        val lyrics: Boolean,
        val widthDp: Int,
        val heightDp: Int,
        val offsetYDp: Int?,
    )

    private data class Track(val song: MediaMetadata?, val playlistId: String?, val mood: String? = null)
    private data class Playback(val playing: Boolean, val show: Boolean)
    private data class Content(val track: Track, val rules: IslandGifRules, val uri: String?)

    private data class DisplayState(
        val content: Content,
        val minimized: Boolean,
        val settings: AnimeSettings,
        val playing: Boolean,
        val show: Boolean,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val windowManager by lazy { getSystemService(WindowManager::class.java) }
    private val powerManager by lazy { getSystemService(PowerManager::class.java) }

    private val appVisible = MutableStateFlow(true)
    private val screenOn = MutableStateFlow(true)

    private var overlayView: View? = null
    private var coverView: ImageView? = null
    private var waveView: PlaybackWave? = null
    private var coverJob: Job? = null
    private var glow: IslandGlow? = null
    private var gestures: IslandGestures? = null
    private var lyricLine: IslandLyricLine? = null
    private var indicator: View? = null
    private val minimized = MutableStateFlow(false)
    private val manual = MutableStateFlow<String?>(null)
    private val night = MutableStateFlow(ZonedDateTime.now().isIslandNight())
    private var boundaryJob: Job? = null
    private var activeDisplay: DisplayState? = null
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
                Intent.ACTION_SCREEN_OFF -> {
                    screenOn.value = false
                    hideOverlay()
                }
                Intent.ACTION_SCREEN_ON -> {
                    updateClock()
                    screenOn.value = true
                }
                Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> updateClock()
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
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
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
        if (intent?.action == ActionRestore) minimized.value = false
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

    // No periodic time checks. Only a visible scheduled pill needs a wake-up at 06:00 or 22:00.
    private fun updateClock() {
        boundaryJob?.cancel()
        boundaryJob = null
        val now = ZonedDateTime.now()
        night.value = now.isIslandNight()
        if (activeDisplay?.content?.rules?.scheduled != true || minimized.value) return
        boundaryJob = scope.launch {
            delay(Duration.between(now, now.nextIslandChange()).toMillis().coerceAtLeast(1L))
            updateClock()
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun startWatching() {
        if (watchJob != null) return
        watchJob = scope.launch {
            // Observe pending slider values immediately, without waiting for disk writes.
            withContext(Dispatchers.IO) { PreferencesCache.current(dataStore) }
            val settingsFlow = snapshotFlow { PreferencesCache.snapshot.value }
                .map { prefs ->
                    AnimeSettings(
                        enabled = prefs[DynamicAnimeEnabledKey] ?: false,
                        lyrics = prefs[DynamicAnimeLyricsKey] == true,
                        widthDp = (prefs[DynamicAnimeWidthKey] ?: PillWidthDp).coerceIn(WidthRange),
                        heightDp = (prefs[DynamicAnimeHeightKey] ?: PillHeightDp).coerceIn(HeightRange),
                        offsetYDp = if (prefs[DynamicAnimeAutoPositionKey] != false) null else
                            (prefs[DynamicAnimeOffsetYKey] ?: DefaultOffsetYDp).coerceIn(MinOffsetYDp, MaxOffsetYDp),
                    )
                }
                .distinctUntilChanged()

            val track = music.flatMapLatest { service ->
                if (service == null) flowOf(Track(null, null))
                else combine(service.currentMediaMetadata, service.activePlaylistIdState, service.geminiMood.current) { song, playlist, mood ->
                    Track(song, playlist, mood?.takeIf { it.first == song?.id }?.second)
                }
            }.distinctUntilChanged()
            val rules = dataStore.data.map { it.islandRules() }.distinctUntilChanged().flowOn(Dispatchers.Default)
            var previousTrack: Track? = null
            var previousNight = night.value
            var previousRules: IslandGifRules? = null
            val content = combine(track, rules, night, manual) { current, policy, dark, overrideUri ->
                // A double tap overrides even a pin, but only until the next track, schedule or rule change.
                val changed = previousTrack?.song?.id != current.song?.id ||
                    previousTrack?.playlistId != current.playlistId ||
                    (policy.scheduled && previousNight != dark) ||
                    previousRules?.copy(index = policy.index) != policy
                previousTrack = current
                previousNight = dark
                previousRules = policy
                if (changed) manual.value = null
                Content(current, policy, policy.pick(current.song?.id, current.playlistId, dark, overrideUri.takeUnless { changed }, current.mood))
            }.distinctUntilChanged()
            val playback = combine(appVisible, screenOn, preview, isMusicPlaying) { foreground, interactive, previewing, playing ->
                Playback(playing, interactive && (if (foreground) previewing else playing))
            }
            combine(settingsFlow, content, playback, minimized) { settings, media, current, small ->
                DisplayState(media, small, settings, current.playing, current.show)
            }.distinctUntilChanged().collect { state ->
                if (!state.settings.enabled) {
                    removeOverlay()
                    stopForegroundAndSelf()
                    return@collect
                }
                if (state.show && screenOn.value && Settings.canDrawOverlays(this@DynamicAnimeService)) {
                    showOrUpdateOverlay(state)
                } else {
                    hideOverlay()
                }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val view = overlayView ?: return
        val params = layoutParams ?: return
        val state = activeDisplay ?: return
        positionOverlay(view, params, state.settings)
        if (state.minimized) showIndicator(params) else lyricLine?.position(params)
    }

    private fun positionOverlay(view: View, params: WindowManager.LayoutParams, settings: AnimeSettings) {
        val wm = windowManager ?: return
        val manualOffsetDp = settings.offsetYDp
        val width = dp(settings.widthDp)
        val height = dp(settings.heightDp)
        val resized = width != params.width || height != params.height
        if (resized) {
            params.width = width
            params.height = height
            (view.background as GradientDrawable).cornerRadius = height / 2f
            view.invalidateOutline()
            val coverSize = minOf(height * 7 / 10, width / 3)
            coverView?.layoutParams = FrameLayout.LayoutParams(coverSize, coverSize, Gravity.START or Gravity.CENTER_VERTICAL)
                .apply { marginStart = height * 3 / 20 }
            waveView?.layoutParams = FrameLayout.LayoutParams(height * 11 / 20, height / 2, Gravity.END or Gravity.CENTER_VERTICAL)
                .apply { marginEnd = height * 9 / 40 }
        }
        val oldX = params.x
        val oldY = params.y
        params.x = 0
        params.y = dp(manualOffsetDp ?: DefaultOffsetYDp)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = wm.currentWindowMetrics
            val insets = metrics.windowInsets
            val camera = insets.displayCutout?.boundingRectTop
            if (camera != null && !camera.isEmpty) {
                params.x = camera.centerX() - metrics.bounds.centerX()
                if (manualOffsetDp == null) {
                    params.y = (camera.centerY() - params.height / 2).coerceAtLeast(0)
                }
            } else if (manualOffsetDp == null) {
                val barHeight = insets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.statusBars()).top
                if (barHeight > 0) params.y = ((barHeight - params.height) / 2).coerceAtLeast(0)
            }
        }
        if (view.parent != null && (resized || params.x != oldX || params.y != oldY)) {
            runCatching { wm.updateViewLayout(view, params) }
                .onFailure { Timber.tag(LogTag).w(it, "Could not reposition Dynamic Island") }
        }
    }

    private fun showOrUpdateOverlay(state: DisplayState) {
        val wm = windowManager ?: return
        val settings = state.settings
        val playing = state.playing
        val gifUri = state.content.uri
        val params = layoutParams ?: buildLayoutParams().also { layoutParams = it }
        val view = overlayView ?: buildOverlayView().also { overlayView = it }
        val previous = activeDisplay
        if (previous?.settings != settings) positionOverlay(view, params, settings)
        if (state.minimized) {
            if (previous?.minimized != true) hideOverlay()
            activeDisplay = state
            showIndicator(params)
            return
        }
        hideIndicator()
        if (view.parent == null) {
            val added = runCatching { wm.addView(view, params) }
                .onFailure { Timber.tag(LogTag).w(it, "Failed to add Dynamic Island overlay view") }
                .isSuccess
            if (!added) return
        }
        activeDisplay = state
        val resumed = previous == null || previous.minimized || previous.playing != playing
        if (resumed || previous?.content?.rules?.scheduled != state.content.rules.scheduled) updateClock()
        val song = state.content.track.song
        val changedSong = previous?.content?.track?.song?.id != song?.id
        if (playing) waveView?.start() else {
            waveView?.stop()
            finishGifTransition()
            stopAnimation()
            glow?.stop()
        }

        if (resumed || previous?.content?.track?.song?.thumbnailUrl != song?.thumbnailUrl) {
            coverJob?.cancel()
            val image = coverView ?: return
            val border = glow ?: return
            coverJob = scope.launch {
                try {
                    showIslandCover(image, border, song?.thumbnailUrl, playing)
                } catch (cancel: kotlinx.coroutines.CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    border.colorTo(Color.WHITE, false)
                    Timber.tag(LogTag).w(error, "Could not load Dynamic Island artwork")
                }
            }
        }
        if (playing && settings.lyrics && song != null) {
            val service = music.value
            if (service != null) {
                val line = lyricLine ?: IslandLyricLine(this, wm, buildLayoutParams()).also { lyricLine = it }
                line.position(params)
                if (resumed || changedSong || previous?.settings?.lyrics != true) line.follow(scope, service, song)
            }
        } else lyricLine?.stop()

        // A slider change only resizes the view; the GIF decoder is kept.
        if (!resumed && previous?.content?.uri == gifUri) return
        when {
            gifUri != null && gifUri == loadingUri -> return
            gifUri == null -> {
                cancelGifLoad()
                finishGifTransition()
                stopAnimation()
                currentDrawable = null
                loadedUri = null
                gifView?.setImageDrawable(null)
            }
            gifUri == loadedUri -> {
                cancelGifLoad()
                val animation = currentDrawable as? Animatable
                if (playing && animation?.isRunning == false) animation.start()
            }
            else -> loadGif(gifUri)
        }
    }

    // Stops GIF animation and detaches the pill while keeping the decoded drawable cached for quick resume.
    private fun hideOverlay() {
        activeDisplay = null
        boundaryJob?.cancel()
        boundaryJob = null
        hideIndicator()
        gestures?.cancel()
        lyricLine?.stop()
        glow?.stop()
        waveView?.stop()
        coverJob?.cancel()
        coverJob = null
        coverView?.setImageDrawable(null)
        cancelGifLoad()
        finishGifTransition()
        stopAnimation()
        val view = overlayView ?: return
        if (view.parent != null) {
            runCatching { windowManager?.removeViewImmediate(view) }
        }
    }

    private fun removeOverlay() {
        hideOverlay()
        currentDrawable = null
        loadedUri = null
        overlayView = null
        coverView = null
        waveView = null
        gestures = null
        glow = null
        lyricLine = null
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
                .size(dp(WidthRange.last), dp(HeightRange.last))
                .scale(Scale.FILL)
                .crossfade(false)
                .allowHardware(false)
                .build()
            val result = withContext(Dispatchers.IO) { imageLoader.execute(request) }
            ensureActive()
            loadingUri = null
            if (result is SuccessResult) {
                val drawable = result.image.asDrawable(resources)
                val image = gifView ?: return@launch
                finishGifTransition()
                stopAnimation()
                // Detach first so the old drawable keeps its new ImageView callback.
                image.setImageDrawable(null)
                val playing = isMusicPlaying.value && screenOn.value
                val animateSwap = playing && currentDrawable != null
                if (animateSwap) outgoingGifView?.setImageDrawable(currentDrawable)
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
                if (playing) (drawable as? Animatable)?.start() else stopAnimation()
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
        val content = activeDisplay?.content ?: return
        val next = content.rules.next(manual.value ?: content.uri) ?: return
        manual.value = next
        scope.launch(Dispatchers.IO) {
            try {
                dataStore.edit { prefs ->
                    val index = prefs.dynamicAnimeGifs().indexOf(next)
                    if (index >= 0) prefs[DynamicAnimeCurrentIndexKey] = index
                }
            } catch (error: IOException) {
                Timber.tag(LogTag).w(error, "Could not save Dynamic Island GIF index")
            }
        }
    }

    private fun skip(next: Boolean) {
        val service = music.value ?: return
        val cast = service.castConnectionHandler
        if (cast?.isCasting?.value == true) {
            if (next) cast.skipToNext() else cast.skipToPrevious()
        } else if (next) {
            service.transport.skipNext()
        } else if (service.player.hasPreviousMediaItem()) {
            service.transport.jumpTo { service.player.previousMediaItemIndex }
        }
    }

    private fun minimize(value: Boolean) {
        minimized.value = value
        startAsForeground()
    }

    private fun showIndicator(pill: WindowManager.LayoutParams) {
        val wm = windowManager ?: return
        val marker = indicator ?: FrameLayout(this).apply {
            contentDescription = getString(R.string.island_restore)
            addView(View(context).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(3).toFloat()
                    setColor(0xFFA4D7FF.toInt())
                    setStroke(dp(1), Color.BLACK)
                }
            }, FrameLayout.LayoutParams(dp(18), dp(6), Gravity.CENTER))
            setOnClickListener { minimize(false) }
        }.also { indicator = it }
        val params = buildLayoutParams().apply {
            width = dp(28)
            height = dp(16)
            x = pill.x
            y = pill.y + pill.height
        }
        runCatching {
            if (marker.parent == null) wm.addView(marker, params) else wm.updateViewLayout(marker, params)
        }.onFailure { Timber.tag(LogTag).w(it, "Could not show restore handle") }
    }

    private fun hideIndicator() {
        val marker = indicator ?: return
        if (marker.parent != null) runCatching { windowManager?.removeViewImmediate(marker) }
        indicator = null
    }

    private fun buildLayoutParams(): WindowManager.LayoutParams {
        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        return WindowManager.LayoutParams(
            0, 0, // Sized by positionOverlay before attaching.
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                setFitInsetsTypes(0)
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun buildOverlayView(): View {
        val pill = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.BLACK)
            }
            clipToOutline = true
            elevation = dp(6).toFloat()
            contentDescription = getString(R.string.dynamic_anime_title)
            setOnClickListener { openApp() }
        }
        gestures = IslandGestures(pill, ::selectNextGif, ::skip) { minimize(true) }
        pill.setOnTouchListener(gestures)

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

        val shade = Color.argb(112, 0, 0, 0)
        pill.addView(View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(shade, Color.TRANSPARENT, shade),
            )
        })
        val cover = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.BLACK)
            }
            clipToOutline = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        coverView = cover
        pill.addView(cover)
        val wave = PlaybackWave(this)
        waveView = wave
        pill.addView(wave)
        glow = IslandGlow(this, wave::tint).also { pill.addView(it) }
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
            .apply {
                if (minimized.value) {
                    val restore = PendingIntent.getService(
                        this@DynamicAnimeService, 1,
                        Intent(this@DynamicAnimeService, DynamicAnimeService::class.java).setAction(ActionRestore),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    )
                    addAction(R.drawable.music_note, getString(R.string.island_restore), restore)
                }
            }
            .build()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val LogTag = "DynamicAnime"
        private const val ChannelId = "dynamic_anime_island"
        private const val NotificationId = 4_722
        private const val ActionRestore = "com.mochyy.mochymusic.floating.RESTORE_ISLAND"
        private const val ActionStop = "com.mochyy.mochymusic.floating.DYNAMIC_ANIME_STOP"

        const val MinOffsetYDp = 0
        const val MaxOffsetYDp = 80
        const val DefaultOffsetYDp = 8

        const val PillWidthDp = 116
        const val PillHeightDp = 40
        val WidthRange = 96..208
        val HeightRange = 32..56

        private val preview = MutableStateFlow(false)

        fun setPreview(active: Boolean) {
            preview.value = active
        }

        private val music = MutableStateFlow<MusicService?>(null)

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

        fun onPlaybackChanged(context: MusicService, playing: Boolean) {
            music.value = context
            isMusicPlaying.value = playing
            if (!playing) return
            if (!Settings.canDrawOverlays(context)) return
            val enabled = PreferencesCache.current(context.dataStore)[DynamicAnimeEnabledKey] ?: false
            if (enabled) start(context)
        }

        fun onMusicServiceDestroyed() {
            music.value = null
            isMusicPlaying.value = false
        }
    }
}

// Decorative playback indicator. Only this small view redraws, at most 12.5 times per second.
private class PlaybackWave(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeCap = Paint.Cap.ROUND
    }
    private var running = false
    private val tick = Runnable { invalidate() }

    fun tint(color: Int) {
        if (paint.color == color) return
        paint.color = color
        invalidate()
    }

    fun start() {
        if (running) return
        running = true
        invalidate()
    }

    fun stop() {
        if (!running) return
        running = false
        removeCallbacks(tick)
        invalidate()
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val phase = if (running) SystemClock.uptimeMillis() / 160.0 else 0.0
        val spacing = width / 5f
        paint.strokeWidth = spacing * 0.58f
        for (bar in 0 until 5) {
            val x = (bar + 0.5f) * spacing
            val half = height * (0.26f + 0.15f * sin(phase + bar * 1.4).toFloat())
            canvas.drawLine(x, height / 2f - half, x, height / 2f + half, paint)
        }
        removeCallbacks(tick)
        if (running) postDelayed(tick, 80L)
    }
}
