package com.mochyy.mochymusic.playback.voice

import java.text.Normalizer

/** These are the only operations the assistant can propose. The UI confirms the target. */
internal sealed interface SongCommand {
    data object Favorite : SongCommand
    data class Playlist(val name: String) : SongCommand
    data class Search(val query: String) : SongCommand
}

private val marks = Regex("\\p{M}+")
private val spaces = Regex("\\s+")
private val search = Regex("^(?:(?:hay|please) )?(?:tim(?: kiem)?|search(?: for)?|find) (.+)$")
private val playlist = Regex("""(?:^| )(?:playlist|play list|danh sach(?: phat)?)(?: (?:ten la|ten|named|called))?(?: (.*))?$""")
private val add = Regex("""(?:^| )(?:them|luu|bo vao|cho vao|cho bai nay vao|cho bai hat nay vao|dua|add|save|put)(?: |$)""")
private val negative = Regex("""(?:^| )(?:khong|dung|xoa|huy|go bo|remove|delete|do not|don't)(?: |$)""")
private val politeEnding = Regex("""(?:,? )(?:giup toi|giup minh|cho toi|cho minh|please)(?: nhe| nha)?$| nhe$""")
private val shortLike = setOf("♥", "like", "like this song", "thich bai nay", "yeu thich", "tha tim", "tha tim bai nay")
private val liked = Regex("""(?:^| )(?:yeu thich|da thich|favorites?|favourites?|liked songs)(?: (?:nhe|nha|giup toi|cho toi|please))?$""")

internal fun String.songKey(): String =
    Normalizer.normalize(trim().lowercase(), Normalizer.Form.NFD)
        .replace(marks, "").replace('đ', 'd').replace(spaces, " ")

// Never select the first of several similarly spelled playlists.
internal fun <T> Iterable<T>.uniquePlaylist(needle: String, title: (T) -> String): T? {
    val key = needle.songKey()
    if (key.isBlank()) return null
    return singleOrNull { title(it).songKey() == key }
}

internal fun parseSongCommand(raw: String): SongCommand? {
    val text = Normalizer.normalize(raw.trim(), Normalizer.Form.NFC)
        .replace(spaces, " ").trimEnd('.', '?', '!').trim()
    val key = text.songKey()
    // Recover the original spelling of a title or playlist, including Vietnamese accents.
    fun suffix(group: MatchGroup, length: Int = text.length): String =
        text.substring(group.range.first.coerceAtMost(text.length)).take(length).trim().trim('"', '“', '”', '[', ']').trim()

    search.matchEntire(key)?.let {
        val query = suffix(it.groups[1]!!)
        return if (query.isNotEmpty()) SongCommand.Search(query) else null
    }
    val list = playlist.find(key)
    val prefix = if (list == null) key else key.take(list.range.first)
    if (negative.containsMatchIn(prefix)) return null
    if (list != null && (prefix.isBlank() || add.containsMatchIn(prefix))) {
        val name = list.groups[1]?.let { target ->
            val end = politeEnding.find(target.value)?.range?.first ?: text.length
            suffix(target, end)
        }.orEmpty()
        if (name.songKey() == "yeu thich" && list.value.trimStart().startsWith("danh sach ")) {
            return SongCommand.Favorite
        }
        return SongCommand.Playlist(name)
    }
    if (key in shortLike ||
        (add.containsMatchIn(key) && liked.containsMatchIn(key))
    ) return SongCommand.Favorite
    return null
}
