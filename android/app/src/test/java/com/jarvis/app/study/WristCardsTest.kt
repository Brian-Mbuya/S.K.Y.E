package com.jarvis.app.study

import com.jarvis.app.brain.Activity
import com.jarvis.app.brain.AttentionState
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 2026-10-11, Brian: "include the watch too". A card on the wrist only at a free moment. */
class WristCardsTest {
    private val now = 1_760_000_000_000L

    private val free =
        WristCards.Facts(
            nowMs = now,
            hour = 15,
            today = LocalDate.of(2026, 10, 11),
            enabled = true,
            watchLinked = true,
            shownToday = 0,
            lastShownAt = null,
            cardLive = false,
            wristBusy = false,
            quiet = false,
            activity = Activity.RESTING,
            asleep = false,
            attention = AttentionState.AVAILABLE,
            examSoon = true,
        )

    @Test
    fun `a free afternoon in exam season gets a card`() {
        assertNull(WristCards.due(free))
    }

    @Test
    fun `never in class, at church, at the gym, asleep, or over the wrist's own business`() {
        assertEquals("somewhere quiet", WristCards.due(free.copy(quiet = true)))
        assertEquals("busy: in_class", WristCards.due(free.copy(activity = Activity.IN_CLASS)))
        assertEquals("busy: exercising", WristCards.due(free.copy(activity = Activity.EXERCISING)))
        assertEquals("asleep", WristCards.due(free.copy(asleep = true)))
        assertEquals("not a good moment", WristCards.due(free.copy(attention = AttentionState.BUSY)))
        assertEquals("something else is on the wrist", WristCards.due(free.copy(wristBusy = true)))
        assertEquals("a card is up", WristCards.due(free.copy(cardLive = true)))
    }

    @Test
    fun `a few a day, far apart, in daylight, in exam season, his switch first`() {
        assertEquals("3 today already", WristCards.due(free.copy(shownToday = 3)))
        assertEquals("too soon after the last", WristCards.due(free.copy(lastShownAt = now - 30 * 60_000L)))
        assertNull(WristCards.due(free.copy(lastShownAt = now - 2 * 60 * 60_000L)))
        assertEquals("outside 08:00-21:00", WristCards.due(free.copy(hour = 22)))
        assertEquals("not exam season", WristCards.due(free.copy(examSoon = false)))
        assertEquals("off", WristCards.due(free.copy(enabled = false)))
        assertEquals("watch not linked", WristCards.due(free.copy(watchLinked = false)))
    }
}
