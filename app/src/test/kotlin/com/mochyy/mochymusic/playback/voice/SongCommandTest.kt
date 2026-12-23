package com.mochyy.mochymusic.playback.voice

import org.junit.Test

class SongCommandTest {
    @Test
    fun favorites() {
        check(parseSongCommand("Hãy thêm bài này vào mục yêu thích!") == SongCommand.Favorite)
        check(parseSongCommand("them bai nay vao danh sach yeu thich") == SongCommand.Favorite)
        check(parseSongCommand("Thả tim bài này") == SongCommand.Favorite)
        check(parseSongCommand("Add to favorites") == SongCommand.Favorite)
        check(parseSongCommand("♥") == SongCommand.Favorite)
    }

    @Test
    fun playlistNames() {
        check(parseSongCommand("Lưu vào playlist Đi đường") == SongCommand.Playlist("Đi đường"))
        check(parseSongCommand("thêm bài này vào danh sách [Nhạc Đêm]") == SongCommand.Playlist("Nhạc Đêm"))
        check(parseSongCommand("Thêm vào danh sách phát tên là Đi học") == SongCommand.Playlist("Đi học"))
        check(parseSongCommand("Cho bài này vào danh sách Đi đường giúp tôi nhé") == SongCommand.Playlist("Đi đường"))
        check(parseSongCommand("Lưu bài này vào playlist “Về nhà”") == SongCommand.Playlist("Về nhà"))
        check(parseSongCommand("Lưu vào playlist Về nhà") == SongCommand.Playlist("Về nhà"))
        check(parseSongCommand("Playlist") == SongCommand.Playlist(""))
        check(parseSongCommand("Save to playlist Road trip") == SongCommand.Playlist("Road trip"))
        check(parseSongCommand("Lưu bài vào playlist Yêu Thích") == SongCommand.Playlist("Yêu Thích"))
    }

    @Test
    fun matchOnlyUniqueNames() {
        check(listOf("Đi đường", "Chill").uniquePlaylist("di duong") { it } == "Đi đường")
        check(listOf("Chill", "CHILL").uniquePlaylist("Chill") { it } == null)
        check(listOf("Hạ", "Hà").uniquePlaylist("ha") { it } == null)
        check(listOf("Đi đường").uniquePlaylist("Đi") { it } == null)
    }

    @Test
    fun noUnintendedSaves() {
        check(parseSongCommand("Tìm bài Yêu thích") == SongCommand.Search("bài Yêu thích"))
        check(parseSongCommand("Đừng thêm bài này vào playlist Đi đường") == null)
        check(parseSongCommand("Không lưu vào yêu thích") == null)
        check(parseSongCommand("Xóa playlist Rock") == null)
        check(parseSongCommand("bài này hay quá") == null)
        check(parseSongCommand("") == null)
    }
}
