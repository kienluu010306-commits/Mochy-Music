package com.mochyy.mochymusic.floating

import androidx.datastore.preferences.core.Preferences
import com.mochyy.mochymusic.constants.DynamicAnimeCurrentIndexKey
import com.mochyy.mochymusic.constants.DynamicAnimeGifListKey
import com.mochyy.mochymusic.constants.DynamicAnimeGifUriKey
import org.json.JSONArray
import org.json.JSONException

internal fun Preferences.dynamicAnimeGifs(): List<String> {
    // A saved empty array takes precedence after the last GIF is removed.
    this[DynamicAnimeGifListKey]?.let { encoded ->
        try {
            val array = JSONArray(encoded)
            return List(array.length()) { array.optString(it) }.filter { it.isNotBlank() }.distinct()
        } catch (_: JSONException) {
            // Recover the legacy selection if the saved list is malformed.
        }
    }
    return listOfNotNull(this[DynamicAnimeGifUriKey]?.takeIf { it.isNotBlank() })
}

internal fun Preferences.dynamicAnimeIndex(gifs: List<String>): Int =
    (this[DynamicAnimeCurrentIndexKey] ?: 0).takeIf { it in gifs.indices } ?: 0
