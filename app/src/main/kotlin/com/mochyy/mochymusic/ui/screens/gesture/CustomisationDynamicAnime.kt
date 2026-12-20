// CustomisationDynamicAnime.kt

package com.mochyy.mochymusic.ui.screens.gesture

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.crossfade
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.constants.DynamicAnimeEnabledKey
import com.mochyy.mochymusic.constants.DynamicAnimeCurrentIndexKey
import com.mochyy.mochymusic.constants.DynamicAnimeGifListKey
import com.mochyy.mochymusic.constants.DynamicAnimeGifUriKey
import com.mochyy.mochymusic.constants.DynamicAnimeOffsetYKey
import com.mochyy.mochymusic.floating.DynamicAnimeService
import com.mochyy.mochymusic.floating.dynamicAnimeGifs
import com.mochyy.mochymusic.floating.dynamicAnimeIndex
import com.mochyy.mochymusic.ui.screens.audiolab.LabCard
import com.mochyy.mochymusic.ui.screens.audiolab.LabToggleRow
import com.mochyy.mochymusic.ui.theme.InterFontFamily
import com.mochyy.mochymusic.ui.theme.RoundedCornerShape
import com.mochyy.mochymusic.utils.PreferencesCache
import com.mochyy.mochymusic.utils.dataStore
import com.mochyy.mochymusic.utils.rememberAllowedSwitch
import com.mochyy.mochymusic.utils.rememberPreference
import java.io.IOException
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONArray
import kotlin.math.roundToInt

// Settings > Customise card for the floating Dynamic Island anime GIF overlay.
@Composable
internal fun DynamicAnimeSection(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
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
    val (offsetYDp, onOffsetYDp) = rememberPreference(
        DynamicAnimeOffsetYKey,
        defaultValue = DynamicAnimeService.DefaultOffsetYDp,
    )
    val clampedOffsetY = offsetYDp.coerceIn(DynamicAnimeService.MinOffsetYDp, DynamicAnimeService.MaxOffsetYDp)
    var lastTick by remember { mutableIntStateOf(clampedOffsetY / 4) }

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

    val rangeSpan = (DynamicAnimeService.MaxOffsetYDp - DynamicAnimeService.MinOffsetYDp).toFloat()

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
                                AsyncImage(
                                    model = remember(context, gif, previewSize) {
                                        ImageRequest.Builder(context)
                                            .data(gif.toUri())
                                            .size(previewSize)
                                            .crossfade(150)
                                            .allowHardware(false)
                                            .build()
                                    },
                                    contentDescription = fileName,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.matchParentSize(),
                                )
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
                if (gifs.size >= 2) Text(
                    text = stringResource(R.string.dynamic_anime_double_tap),
                    fontSize = 12.sp,
                    color = Color.White.copy(alpha = 0.7f),
                )
            }
        }

        Spacer(Modifier.height(11.dp))

        CustomiseSliderCard(
            title = stringResource(R.string.dynamic_anime_offset_y),
            valueText = stringResource(R.string.dynamic_anime_dp, clampedOffsetY),
            startLabel = stringResource(R.string.dynamic_anime_dp, DynamicAnimeService.MinOffsetYDp),
            endLabel = stringResource(R.string.dynamic_anime_dp, DynamicAnimeService.MaxOffsetYDp),
            fraction = (clampedOffsetY - DynamicAnimeService.MinOffsetYDp) / rangeSpan,
            onFractionChange = { fraction ->
                val next = (DynamicAnimeService.MinOffsetYDp + fraction * rangeSpan).roundToInt()
                    .coerceIn(DynamicAnimeService.MinOffsetYDp, DynamicAnimeService.MaxOffsetYDp)
                val tick = next / 4
                if (tick != lastTick) {
                    lastTick = tick
                    haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                }
                onOffsetYDp(next)
            },
            enabled = enabled,
        )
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
