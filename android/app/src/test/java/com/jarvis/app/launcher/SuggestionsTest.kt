package com.jarvis.app.launcher

import com.jarvis.app.launcher.Suggestions.Open
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FOR NOW (2026-09-25): the apps he opens at this hour, on this kind of day, where he is. */
class SuggestionsTest {
    private val zone = ZoneId.of("Africa/Nairobi")

    private fun at(month: Int, day: Int, h: Int, m: Int) = LocalDate.of(2026, month, day).atTime(h, m).atZone(zone).toInstant().toEpochMilli()

    private fun oct(day: Int, h: Int, m: Int) = at(10, day, h, m)

    /** Tuesday 6 October, 15:10. */
    private val tuesday = ZonedDateTime.of(2026, 10, 6, 15, 10, 0, 0, zone)

    @Test
    fun `an open is the app in front changing, and the screen going dark ends one`() {
        val front =
            listOf(
                "com.whatsapp" to 2000L, // unsorted on purpose
                "com.whatsapp" to 1000L, // its second screen: the same open
                "com.jarvis.app" to 3000L, // home
                "com.whatsapp" to 4000L, // back to it: a new open
                Suggestions.SCREEN_OFF to 5000L,
                "com.whatsapp" to 6000L, // the phone unlocked on it: another
                "com.android.chrome" to 7000L,
            )
        assertEquals(
            listOf(Open("com.whatsapp", 1000), Open("com.jarvis.app", 3000), Open("com.whatsapp", 4000), Open("com.whatsapp", 6000), Open("com.android.chrome", 7000)),
            Suggestions.opens(front),
        )
    }

    @Test
    fun `a habit at this hour is suggested — a night app, a one-off and the dock are not`() {
        val opens =
            listOf(30 to 9, 1 to 10, 2 to 10, 5 to 10).flatMap { (day, month) ->
                listOf(Open("com.notes", at(month, day, 15, 0)), Open("com.notes", at(month, day, 15, 20)), Open("com.game", at(month, day, 22, 0)), Open("com.dock", at(month, day, 15, 5)))
            } + Open("com.once", oct(6, 15, 0))
        val row = Suggestions.rank(opens, tuesday, exclude = setOf("com.dock"))
        assertEquals(listOf("com.notes"), row.map { it.packageName })
        assertEquals(8, row.single().opens)
        assertEquals("opened 8× around 15:10 lately", row.single().why)
    }

    @Test
    fun `weekday habits lead on a weekday and weekend ones on a weekend`() {
        fun three(pkg: String, day: Int) = listOf(Open(pkg, oct(day, 15, 0)), Open(pkg, oct(day, 15, 5)), Open(pkg, oct(day, 15, 15)))
        val opens = three("com.lectures", 1) + three("com.lectures", 2) + three("com.football", 3) + three("com.football", 4)
        assertEquals(listOf("com.lectures", "com.football"), Suggestions.rank(opens, tuesday).map { it.packageName })
        val saturday = ZonedDateTime.of(2026, 10, 10, 15, 10, 0, 0, zone)
        assertEquals(listOf("com.football"), Suggestions.rank(opens, saturday).map { it.packageName })
    }

    @Test
    fun `where he is counts — the gym's music at the gym, not in the hostel`() {
        val now = ZonedDateTime.of(2026, 10, 6, 17, 30, 0, 0, zone)
        val places = listOf(oct(2, 17, 0) to "GYM", oct(2, 19, 0) to "HOSTEL", oct(5, 17, 0) to "GYM", oct(5, 19, 0) to "HOSTEL")
        val opens = listOf(Open("com.music", oct(5, 17, 25)), Open("com.music", oct(2, 17, 35)))
        val atGym = Suggestions.rank(opens, now, places, placeNow = "GYM")
        assertEquals("opened 2× around 17:30 lately · 2 at gym", atGym.single().why)
        assertTrue("at the hostel it is not this moment's app", Suggestions.rank(opens, now, places, placeNow = "HOSTEL").isEmpty())
        assertEquals("no place known: time alone decides", listOf("com.music"), Suggestions.rank(opens, now).map { it.packageName })
    }

    @Test
    fun `the row is capped, ties go by name, and only the last three weeks count`() {
        val same = listOf("com.b", "com.a", "com.c").flatMap { pkg -> listOf(Open(pkg, oct(5, 15, 10)), Open(pkg, oct(2, 15, 10))) }
        assertEquals(listOf("com.a", "com.b"), Suggestions.rank(same, tuesday, size = 2).map { it.packageName })
        val old = listOf(Open("com.old", at(9, 1, 15, 10)), Open("com.old", at(9, 2, 15, 10)), Open("com.old", at(9, 3, 15, 10)))
        val future = listOf(Open("com.later", oct(6, 16, 0)), Open("com.later", oct(7, 15, 10)))
        assertTrue(Suggestions.rank(old + future, tuesday).isEmpty())
    }

    @Test
    fun `a place reading goes stale after half a day`() {
        val log = listOf(oct(5, 8, 0) to "CAMPUS")
        assertEquals("CAMPUS", Suggestions.placeAt(log, oct(5, 19, 59)))
        assertNull(Suggestions.placeAt(log, oct(5, 20, 1)))
        assertNull("nothing before it", Suggestions.placeAt(log, oct(5, 7, 0)))
    }
}
