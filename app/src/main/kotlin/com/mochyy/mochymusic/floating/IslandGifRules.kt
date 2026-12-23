package com.mochyy.mochymusic.floating

import java.time.ZonedDateTime

internal const val DayStart = 6
internal const val NightStart = 22

internal fun ZonedDateTime.isIslandNight() = hour !in DayStart until NightStart

internal fun ZonedDateTime.nextIslandChange(): ZonedDateTime {
    val date = if (hour >= NightStart) toLocalDate().plusDays(1) else toLocalDate()
    return date.atTime(if (isIslandNight()) DayStart else NightStart, 0).atZone(zone)
}

// Pins use stable IDs and URIs, so deleting or reordering a GIF cannot redirect a pin.
internal fun songPin(id: String) = "song:" + id
internal fun playlistPin(id: String) = "playlist:" + id
internal fun moodGif(mood: String, uri: String) = mood + '\n' + uri
internal fun Set<String>.pinnedTo(key: String): String? =
    firstOrNull { it.substringBeforeLast('\n') == key }?.substringAfterLast('\n')

internal fun Set<String>.withPin(key: String, uri: String?): Set<String> =
    filterTo(mutableSetOf()) { it.substringBeforeLast('\n') != key }.apply {
        if (uri != null) add(key + '\n' + uri)
    }

internal data class IslandGifRules(
    val gifs: List<String>,
    val index: Int,
    val scheduled: Boolean,
    val day: Set<String>,
    val night: Set<String>,
    val pins: Set<String>,
    val moodGifs: Set<String> = emptySet(),
) {
    fun pick(song: String?, playlist: String?, atNight: Boolean, manual: String?, mood: String? = null): String? {
        if (gifs.isEmpty()) return null
        if (manual != null && manual in gifs) return manual
        song?.let { pins.pinnedTo(songPin(it)) }?.takeIf { it in gifs }?.let { return it }
        playlist?.let { pins.pinnedTo(playlistPin(it)) }?.takeIf { it in gifs }?.let { return it }
        if (mood != null && moodGifs.isNotEmpty()) {
            val matching = gifs.filter { moodGif(mood, it) in moodGifs }
            if (matching.isNotEmpty()) return matching[Math.floorMod(song?.hashCode() ?: index, matching.size)]
        }
        if (scheduled) {
            val group = if (atNight) night else day
            val candidates = gifs.filter { it in group }
            if (candidates.isNotEmpty()) {
                // Stable on resume; different songs can use different GIFs from the group.
                return candidates[Math.floorMod(song?.hashCode() ?: index, candidates.size)]
            }
        }
        return gifs.getOrNull(index) ?: gifs.first()
    }

    fun next(displayed: String?): String? {
        if (gifs.size < 2) return null
        return gifs[(gifs.indexOf(displayed).takeIf { it >= 0 } ?: index).plus(1) % gifs.size]
    }
}
