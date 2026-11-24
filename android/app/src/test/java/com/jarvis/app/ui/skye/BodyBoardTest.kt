package com.jarvis.app.ui.skye

import com.jarvis.app.ui.Body
import org.junit.Assert.assertEquals
import org.junit.Test

/** BODY's watch chip and verdict (v3 B1, B2). */
class BodyBoardTest {
    @Test fun watchChipSaysLinkedLostOrPhoneOnly() {
        val linked = Body(watchLinked = true, watchSyncedMinutes = 3, watchBattery = 64)
        assertEquals(BodyBoard.Watch.LINKED, BodyBoard.watch(linked))
        assertEquals("LINKED · 64%", BodyBoard.watchLabel(BodyBoard.Watch.LINKED, linked))
        val lost = Body(watchLinked = false, watchSyncedMinutes = 125)
        assertEquals(BodyBoard.Watch.LOST, BodyBoard.watch(lost))
        assertEquals("NOT SEEN 2H", BodyBoard.watchLabel(BodyBoard.Watch.LOST, lost))
        assertEquals(BodyBoard.Watch.NONE, BodyBoard.watch(Body()))
        assertEquals("PHONE ONLY", BodyBoard.watchLabel(BodyBoard.Watch.NONE, Body()))
    }

    @Test fun verdictIsOneLine() {
        assertEquals("Rested, but slept late.", BodyBoard.verdict(Body(sleepVerdict = "Rested, but slept late. Bed by 23:30 tonight.")))
        assertEquals("No sleep read for last night.", BodyBoard.verdict(Body()))
    }
}
