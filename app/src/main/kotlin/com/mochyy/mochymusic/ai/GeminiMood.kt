package com.mochyy.mochymusic.ai

import android.content.Context
import com.mochyy.mochymusic.constants.GeminiApiKey
import com.mochyy.mochymusic.constants.GeminiEnabledKey
import com.mochyy.mochymusic.constants.GeminiModelKey
import com.mochyy.mochymusic.constants.OfflineModeKey
import com.mochyy.mochymusic.models.MediaMetadata
import com.mochyy.mochymusic.utils.dataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Owned by MusicService, independent of whether the overlay is visible. */
internal class GeminiMood {
    private val result = MutableStateFlow<Pair<String, String>?>(null)
    val current = result.asStateFlow()

    fun observe(
        context: Context,
        scope: CoroutineScope,
        metadata: StateFlow<MediaMetadata?>,
        playing: StateFlow<Boolean>,
    ) {
        scope.launch(Dispatchers.IO) {
            val settings = context.dataStore.data.map {
                if (it[GeminiEnabledKey] == true) Triple(it[GeminiApiKey], it[GeminiModelKey], it[OfflineModeKey])
                else null
            }.distinctUntilChanged().catch { emit(null) }
            combine(metadata.distinctUntilChangedBy { it?.id }, playing, settings) { song, active, config ->
                song?.takeIf { config != null } to active
            }.collectLatest { (song, active) ->
                if (result.value?.first != song?.id) result.value = null
                if (!active || song == null || result.value != null) return@collectLatest
                try {
                    result.value = song.id to GeminiClient.forSong(context, song)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Keep manual pins and the existing schedule on network, key or storage failures.
                }
            }
        }
    }
}
