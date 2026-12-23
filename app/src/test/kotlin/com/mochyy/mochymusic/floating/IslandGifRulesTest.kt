package com.mochyy.mochymusic.floating

import java.time.ZonedDateTime
import org.junit.Test

class IslandGifRulesTest {
    private val pins = emptySet<String>().withPin(songPin("1"), "d").withPin(playlistPin("1"), "c")
    private val rules = IslandGifRules(listOf("a", "b", "c", "d"), 0, true, setOf("b"), setOf("a"), pins)

    @Test
    fun precedence() {
        val mood = rules.copy(moodGifs = setOf(moodGif("happy", "c"), moodGif("focus", "a")))
        check(mood.pick("1", "1", false, "b", "happy") == "b")
        check(mood.pick("1", "1", false, null, "happy") == "d")
        check(mood.pick("2", "1", false, null, "focus") == "c")
        check(mood.pick("2", null, false, null, "happy") == "c")
        check(mood.pick("2", null, false, null, "sad_rain") == "b")
        check(mood.copy(gifs = listOf("a", "b")).pick("2", null, false, null, "happy") == "b")
        check(rules.pick("1", "1", false, "b") == "b")
        check(rules.pick("1", "1", false, null) == "d")
        check(rules.pick("2", "1", true, null) == "c")
        check(rules.pick("2", null, false, null) == "b")
        check(rules.pick("2", null, true, null) == "a")
        check(rules.copy(scheduled = false).pick("2", null, false, null) == "a")
        check(rules.copy(day = emptySet()).pick("2", null, false, null) == "a")
        check(rules.copy(gifs = listOf("a", "b")).pick("1", "1", false, "deleted") == "b")
        check(rules.copy(gifs = emptyList()).pick("1", "1", false, null) == null)
    }

    @Test
    fun pinsAndDoubleTap() {
        val updated = pins.withPin(songPin("1"), "b")
        check(updated.size == 2 && updated.pinnedTo(songPin("1")) == "b")
        check(updated.withPin(songPin("1"), null).pinnedTo(playlistPin("1")) == "c")
        check(updated.withPin(songPin("1"), null).pinnedTo(songPin("1")) == null)
        check(rules.next("d") == "a")
        check(rules.next("b") == "c")
        check(rules.copy(gifs = listOf("a")).next("a") == null)
    }

    @Test
    fun localBoundaries() {
        val dawn = ZonedDateTime.parse("2026-12-31T06:00:00+07:00[Asia/Ho_Chi_Minh]")
        val late = dawn.withHour(22)
        check(dawn.minusSeconds(1).isIslandNight())
        check(dawn.minusSeconds(1).nextIslandChange() == dawn)
        check(!dawn.isIslandNight() && dawn.nextIslandChange() == late)
        check(!late.minusSeconds(1).isIslandNight())
        check(late.isIslandNight() && late.nextIslandChange() == dawn.plusDays(1))
        check(late.plusHours(3).nextIslandChange() == dawn.plusDays(1))
    }
}
