package com.mochyy.mochymusic.floating

import androidx.datastore.preferences.core.Preferences
import com.mochyy.mochymusic.constants.DynamicAnimeCurrentIndexKey
import com.mochyy.mochymusic.constants.DynamicAnimeGifListKey
import com.mochyy.mochymusic.constants.DynamicAnimeGifUriKey
import com.mochyy.mochymusic.constants.DynamicAnimeDayKey
import com.mochyy.mochymusic.constants.DynamicAnimeNightKey
import com.mochyy.mochymusic.constants.DynamicAnimePinsKey
import com.mochyy.mochymusic.constants.DynamicAnimeScheduleKey
import com.mochyy.mochymusic.constants.GeminiMoodGifsKey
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

internal fun Preferences.islandRules(): IslandGifRules {
    val gifs = dynamicAnimeGifs()
    return IslandGifRules(
        gifs, dynamicAnimeIndex(gifs), this[DynamicAnimeScheduleKey] == true,
        this[DynamicAnimeDayKey].orEmpty(), this[DynamicAnimeNightKey].orEmpty(), this[DynamicAnimePinsKey].orEmpty(),
        this[GeminiMoodGifsKey].orEmpty(),
    )
}
