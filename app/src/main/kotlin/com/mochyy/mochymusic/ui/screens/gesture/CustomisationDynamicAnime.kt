// CustomisationDynamicAnime.kt

package com.mochyy.mochymusic.ui.screens.gesture

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mochyy.mochymusic.LocalDatabase
import com.mochyy.mochymusic.LocalPlayerConnection
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.constants.DynamicAnimeDayKey
import com.mochyy.mochymusic.constants.DynamicAnimeNightKey
import com.mochyy.mochymusic.constants.DynamicAnimeScheduleKey
import com.mochyy.mochymusic.constants.DynamicAnimePinsKey
import com.mochyy.mochymusic.constants.GeminiMoodGifsKey
import com.mochyy.mochymusic.ai.GeminiClient
import com.mochyy.mochymusic.floating.moodGif
import com.mochyy.mochymusic.constants.DynamicAnimeLyricsKey
import com.mochyy.mochymusic.constants.DynamicAnimeAutoPositionKey
import com.mochyy.mochymusic.constants.DynamicAnimeEnabledKey
import com.mochyy.mochymusic.constants.DynamicAnimeCurrentIndexKey
import com.mochyy.mochymusic.constants.DynamicAnimeGifListKey
import com.mochyy.mochymusic.constants.DynamicAnimeGifUriKey
import com.mochyy.mochymusic.constants.DynamicAnimeHeightKey
import com.mochyy.mochymusic.constants.DynamicAnimeWidthKey
import com.mochyy.mochymusic.constants.DynamicAnimeOffsetYKey
import com.mochyy.mochymusic.floating.DynamicAnimeService
import com.mochyy.mochymusic.floating.dynamicAnimeGifs
import com.mochyy.mochymusic.floating.dynamicAnimeIndex
import com.mochyy.mochymusic.floating.pinnedTo
import com.mochyy.mochymusic.floating.playlistPin
import com.mochyy.mochymusic.floating.songPin
import com.mochyy.mochymusic.floating.withPin
import com.mochyy.mochymusic.ui.screens.audiolab.LabCard
import com.mochyy.mochymusic.ui.screens.audiolab.LabToggleRow
import com.mochyy.mochymusic.ui.theme.InterFontFamily
import com.mochyy.mochymusic.ui.theme.RoundedCornerShape
import com.mochyy.mochymusic.utils.PreferencesCache
import com.mochyy.mochymusic.utils.dataStore
import com.mochyy.mochymusic.utils.rememberAllowedSwitch
import com.mochyy.mochymusic.utils.rememberPreference
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONArray
import kotlin.math.roundToInt

// Settings > Customise card for the floating Dynamic Island anime GIF overlay.
@Composable
internal fun DynamicAnimeSection(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val (enabled, onEnabled) = rememberAllowedSwitch(
        key = DynamicAnimeEnabledKey,
        isAllowed = Settings::canDrawOverlays,
        ask = ::askForDynamicAnimeOverlay,
    )
    val store = context.dataStore
    val scope = rememberCoroutineScope()
    val gifSelection = remember(store) {
        store.data.map { prefs ->
            val gifs = prefs.dynamicAnimeGifs()
            gifs to gifs.getOrNull(prefs.dynamicAnimeIndex(gifs))
        }.distinctUntilChanged()
    }
    val initialSelection = remember(store) {
        val prefs = PreferencesCache.current(store)
        val gifs = prefs.dynamicAnimeGifs()
        gifs to gifs.getOrNull(prefs.dynamicAnimeIndex(gifs))
    }
    val selection by gifSelection.collectAsStateWithLifecycle(initialValue = initialSelection)
    val (gifs, selectedGif) = selection
    val previewSize = with(LocalDensity.current) { 56.dp.roundToPx() }

    fun updateGifs(update: (MutablePreferences) -> Unit) {
        scope.launch {
            try {
                store.edit { update(it) }
            } catch (_: IOException) {
                Toast.makeText(context, R.string.dynamic_anime_save_error, Toast.LENGTH_SHORT).show()
            }
        }
    }
    var preview by remember(enabled) { mutableStateOf(false) }
    if (enabled && preview) {
        LifecycleResumeEffect(Unit) {
            DynamicAnimeService.setPreview(true)
            onPauseOrDispose { DynamicAnimeService.setPreview(false) }
        }
    }

    LaunchedEffect(enabled) {
        if (enabled && Settings.canDrawOverlays(context)) {
            DynamicAnimeService.start(context)
        } else if (!enabled) {
            DynamicAnimeService.stop(context)
        }
    }

    val pickGifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        val added = uris.mapNotNull { uri ->
            try {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                uri.toString()
            } catch (_: SecurityException) {
                null
            }
        }
        if (added.size != uris.size) {
            Toast.makeText(context, R.string.dynamic_anime_read_error, Toast.LENGTH_SHORT).show()
        }
        if (added.isNotEmpty()) updateGifs { prefs ->
            val previous = prefs.dynamicAnimeGifs()
            prefs[DynamicAnimeGifListKey] = JSONArray((previous + added).distinct()).toString()
            prefs[DynamicAnimeCurrentIndexKey] = prefs.dynamicAnimeIndex(previous)
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        LabCard(padding = 20.dp) {
            LabToggleRow(
                title = stringResource(R.string.dynamic_anime_title),
                checked = enabled,
                onCheckedChange = { turnOn ->
                    onEnabled(turnOn)
                    if (!turnOn) {
                        DynamicAnimeService.stop(context)
                    } else if (Settings.canDrawOverlays(context)) {
                        DynamicAnimeService.start(context)
                    }
                },
            )
            Text(
                text = stringResource(R.string.dynamic_anime_desc),
                fontFamily = InterFontFamily,
                fontSize = 12.sp,
                color = Color.White.copy(alpha = 0.55f),
                modifier = Modifier.padding(top = 4.dp, bottom = 14.dp),
            )
            TextButton(
                onClick = {
                    try {
                        pickGifLauncher.launch(arrayOf("image/gif"))
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(context, R.string.dynamic_anime_picker_error, Toast.LENGTH_SHORT).show()
                    }
                },
            ) {
                Text(stringResource(R.string.dynamic_anime_add_gifs))
            }
            if (gifs.isEmpty()) {
                Text(
                    text = stringResource(R.string.dynamic_anime_no_gif),
                    fontSize = 12.sp,
                    color = Color.White.copy(alpha = 0.7f),
                )
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(gifs, key = { it }, contentType = { "gif" }) { gif ->
                        val selected = gif == selectedGif
                        val fileName = remember(gif) { gif.toUri().lastPathSegment ?: gif }
                        val shape = RoundedCornerShape(12.dp)
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(shape)
                                    .selectable(selected = selected, role = Role.RadioButton) {
                                        updateGifs { prefs ->
                                            val index = prefs.dynamicAnimeGifs().indexOf(gif)
                                            if (index >= 0) prefs[DynamicAnimeCurrentIndexKey] = index
                                        }
                                    }
                                    .then(if (selected) Modifier.border(2.dp, Color.White, shape) else Modifier),
                            ) {
                                val thumbnail by produceState<ImageBitmap?>(null, gif, previewSize) {
                                    value = withContext(Dispatchers.IO) {
                                        readGifThumbnail(context, gif, previewSize)
                                    }
                                }
                                val frame = thumbnail
                                if (frame != null) {
                                    Image(
                                        bitmap = frame,
                                        contentDescription = fileName,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.matchParentSize(),
                                    )
                                } else {
                                    Icon(
                                        painter = painterResource(R.drawable.image),
                                        contentDescription = fileName,
                                        tint = Color.White,
                                        modifier = Modifier.align(Alignment.Center),
                                    )
                                }
                                if (selected) {
                                    Icon(
                                        painter = painterResource(R.drawable.check),
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(16.dp),
                                    )
                                }
                            }
                            IconButton(
                                onClick = {
                                    updateGifs { prefs ->
                                        val previous = prefs.dynamicAnimeGifs()
                                        val oldIndex = prefs.dynamicAnimeIndex(previous)
                                        val removedIndex = previous.indexOf(gif)
                                        if (removedIndex >= 0) {
                                            val remaining = previous - gif
                                            val nextIndex = if (removedIndex < oldIndex) oldIndex - 1 else oldIndex
                                            prefs[DynamicAnimeGifListKey] = JSONArray(remaining).toString()
                                            prefs[DynamicAnimeCurrentIndexKey] = nextIndex.coerceAtMost(remaining.lastIndex).coerceAtLeast(0)
                                            prefs[DynamicAnimeDayKey] = prefs[DynamicAnimeDayKey].orEmpty() - gif
                                            prefs[DynamicAnimeNightKey] = prefs[DynamicAnimeNightKey].orEmpty() - gif
                                            prefs[DynamicAnimePinsKey] = prefs[DynamicAnimePinsKey].orEmpty()
                                                .filterNot { it.substringAfterLast('\n') == gif }.toSet()
                                            prefs[GeminiMoodGifsKey] = prefs[GeminiMoodGifsKey].orEmpty()
                                                .filterNot { it.substringAfterLast('\n') == gif }.toSet()
                                            // Preserve the legacy key for older app versions without reviving a deleted GIF.
                                            if (prefs[DynamicAnimeGifUriKey] == gif) {
                                                prefs[DynamicAnimeGifUriKey] = remaining.firstOrNull().orEmpty()
                                            }
                                        }
                                    }
                                },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.close),
                                    contentDescription = stringResource(R.string.dynamic_anime_remove_gif, fileName),
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
                GifAssignments(selectedGif, ::updateGifs)
                if (gifs.size >= 2) Text(
                    text = stringResource(R.string.dynamic_anime_double_tap),
                    fontSize = 12.sp,
                    color = Color.White.copy(alpha = 0.7f),
                )
            }
        }

        Spacer(Modifier.height(11.dp))

        val (autoPosition, setAutoPosition) = rememberPreference(DynamicAnimeAutoPositionKey, true)
        LabCard(padding = 20.dp) {
            LabToggleRow(
                title = stringResource(R.string.dynamic_anime_preview),
                checked = preview,
                onCheckedChange = { preview = it },
                enabled = enabled,
            )
            val (lyrics, setLyrics) = rememberPreference(DynamicAnimeLyricsKey, false)
            LabToggleRow(
                title = stringResource(R.string.island_synced_line),
                checked = lyrics,
                onCheckedChange = setLyrics,
                enabled = enabled,
            )
            Text(
                text = stringResource(R.string.island_gestures),
                color = Color.White.copy(alpha = 0.75f),
                fontSize = 12.sp,
                modifier = Modifier.padding(vertical = 8.dp),
            )
            LabToggleRow(
                title = stringResource(R.string.dynamic_anime_auto_position),
                checked = autoPosition,
                onCheckedChange = setAutoPosition,
                enabled = enabled,
            )
        }
        IslandSlider(
            stringResource(R.string.dynamic_anime_width), DynamicAnimeWidthKey,
            DynamicAnimeService.PillWidthDp, DynamicAnimeService.WidthRange, enabled,
        )
        IslandSlider(
            stringResource(R.string.dynamic_anime_height), DynamicAnimeHeightKey,
            DynamicAnimeService.PillHeightDp, DynamicAnimeService.HeightRange, enabled,
        )
        if (!autoPosition) {
            IslandSlider(
                stringResource(R.string.dynamic_anime_offset_y), DynamicAnimeOffsetYKey,
                DynamicAnimeService.DefaultOffsetYDp,
                DynamicAnimeService.MinOffsetYDp..DynamicAnimeService.MaxOffsetYDp, enabled,
            )
        }
    }
}

@Composable
private fun GifAssignments(selected: String?, edit: ((MutablePreferences) -> Unit) -> Unit) {
    val uri = selected ?: return
    val (schedule, setSchedule) = rememberPreference(DynamicAnimeScheduleKey, false)
    val pins by rememberPreference(DynamicAnimePinsKey, emptySet())
    val player = LocalPlayerConnection.current
    val song = player?.mediaMetadata?.collectAsStateWithLifecycle()?.value
    val playlist = player?.activePlaylistId?.collectAsStateWithLifecycle()?.value
    val database = LocalDatabase.current
    val playlistName = playlist?.let { id ->
        remember(database, id) { database.playlist(id).map { it?.title }.distinctUntilChanged() }
            .collectAsStateWithLifecycle(initialValue = null).value
    }

    LabToggleRow(
        title = stringResource(R.string.island_schedule),
        subtitle = stringResource(R.string.island_schedule_hint),
        checked = schedule,
        onCheckedChange = setSchedule,
    )
    if (schedule) {
        val day by rememberPreference(DynamicAnimeDayKey, emptySet())
        val night by rememberPreference(DynamicAnimeNightKey, emptySet())
        LabToggleRow(
            title = stringResource(R.string.island_day),
            checked = uri in day,
            onCheckedChange = { checked ->
                edit { prefs ->
                    val old = prefs[DynamicAnimeDayKey].orEmpty()
                    prefs[DynamicAnimeDayKey] = if (checked) old + uri else old - uri
                }
            },
        )
        LabToggleRow(
            title = stringResource(R.string.island_night),
            checked = uri in night,
            onCheckedChange = { checked ->
                edit { prefs ->
                    val old = prefs[DynamicAnimeNightKey].orEmpty()
                    prefs[DynamicAnimeNightKey] = if (checked) old + uri else old - uri
                }
            },
        )
    }

    var showMoods by remember { mutableStateOf(false) }
    TextButton(onClick = { showMoods = !showMoods }) {
        Text(stringResource(if (showMoods) R.string.gemini_collapse else R.string.gemini_groups))
    }
    if (showMoods) {
        Text(stringResource(R.string.gemini_group_hint))
        val groups by rememberPreference(GeminiMoodGifsKey, emptySet())
        GeminiClient.moods.forEach { (mood, label) ->
            val entry = moodGif(mood, uri)
            LabToggleRow(
                title = stringResource(label),
                checked = entry in groups,
                onCheckedChange = { checked ->
                    edit { prefs ->
                        val old = prefs[GeminiMoodGifsKey].orEmpty()
                        prefs[GeminiMoodGifsKey] = if (checked) old + entry else old - entry
                    }
                },
            )
        }
    }

    fun pin(key: String?, active: Boolean) {
        if (key == null) return
        edit { it[DynamicAnimePinsKey] = it[DynamicAnimePinsKey].orEmpty().withPin(key, uri.takeIf { active }) }
    }
    val trackKey = song?.id?.let(::songPin)
    val listKey = playlist?.let(::playlistPin)
    LabToggleRow(
        title = stringResource(R.string.island_song_pin),
        subtitle = song?.title ?: stringResource(R.string.island_play_song),
        enabled = trackKey != null,
        checked = trackKey != null && pins.pinnedTo(trackKey) == uri,
        onCheckedChange = { pin(trackKey, it) },
    )
    LabToggleRow(
        title = stringResource(R.string.island_playlist_pin),
        subtitle = playlistName ?: playlist ?: stringResource(R.string.island_play_playlist),
        enabled = listKey != null,
        checked = listKey != null && pins.pinnedTo(listKey) == uri,
        onCheckedChange = { pin(listKey, it) },
    )
}

@Composable
private fun IslandSlider(
    title: String,
    key: androidx.datastore.preferences.core.Preferences.Key<Int>,
    defaultDp: Int,
    range: IntRange,
    enabled: Boolean,
) {
    val (saved, save) = rememberPreference(key, defaultDp)
    val value = saved.coerceIn(range)
    val span = (range.last - range.first).toFloat()
    val haptic = LocalHapticFeedback.current
    Spacer(Modifier.height(11.dp))
    CustomiseSliderCard(
        title = title,
        valueText = stringResource(R.string.dynamic_anime_dp, value),
        startLabel = stringResource(R.string.dynamic_anime_dp, range.first),
        endLabel = stringResource(R.string.dynamic_anime_dp, range.last),
        fraction = (value - range.first) / span,
        onFractionChange = { fraction ->
            val next = (range.first + fraction * span).roundToInt().coerceIn(range)
            if (next / 4 != value / 4) haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
            save(next)
        },
        enabled = enabled,
    )
}

// Decode just the first frame so a row of saved GIFs never animates in settings.
private fun readGifThumbnail(context: Context, gif: String, size: Int): ImageBitmap? {
    val uri = gif.toUri()
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    return try {
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        options.inJustDecodeBounds = false
        val ratio = maxOf(options.outWidth, options.outHeight) / size.coerceAtLeast(1)
        options.inSampleSize = Integer.highestOneBit(ratio.coerceAtLeast(1))
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)?.asImageBitmap()
        }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
}

private fun askForDynamicAnimeOverlay(context: Context): Boolean {
    Toast.makeText(context, R.string.dynamic_anime_permission, Toast.LENGTH_LONG).show()
    val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${context.packageName}".toUri())
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching { context.startActivity(intent) }.recoverCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }.isSuccess
}
