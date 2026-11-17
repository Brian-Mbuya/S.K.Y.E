package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Her receipts are only what she did herself, said in her words, newest first, never twice. */
class ReceiptsTest {
    private fun row(at: Long, type: String, ref: String?, vararg kv: Pair<String, Any?>) =
        EventRow(at = at, type = type, refId = ref, context = EventLog.json(mapOf(*kv)), outcome = null)

    @Test
    fun hersAreSaidAndHisAreLeftOut() {
        val rows =
            listOf(
                row(1, EventType.TASK_CREATED, null, "title" to "Open the project brief", "from" to "message"),
                row(2, EventType.TASK_CREATED, null, "title" to "Buy bread", "due" to null),
                row(3, EventType.TASK_CREATED, null, "title" to "Breakfast", "from" to "chat plan", "with" to "Peggy"),
                row(4, EventType.CLASS_CONFIRMED, "class:COSC 434:2026-11-17", "in" to "COSC 434 class", "via" to "model"),
                row(5, EventType.PLACE_NAMED, "HOME", "label" to "Westview", "via" to "map"),
                row(6, EventType.RECOVERY_VERIFIED, "RESTART", "check" to "LOCATION_STALE"),
            )
        val out = Receipts.of(rows)
        assertEquals(5, out.size)
        assertEquals("Fixed something myself: location stale", out[0].text)
        assertEquals("Named a place: Westview", out[1].text)
        assertEquals("Marked COSC 434 as on, from COSC 434 class", out[2].text)
        assertEquals("Made a task from Peggy's chat: Breakfast", out[3].text)
        assertEquals("Made a task from a message: Open the project brief", out[4].text)
        assertTrue(out.none { it.text.contains("Buy bread") })
    }

    @Test
    fun theSameDeedIsOneReceipt() {
        val rows = listOf(1L, 2L).map { row(it, EventType.TASK_CREATED, null, "title" to "Open the brief", "from" to "message") }
        assertEquals(1, Receipts.of(rows).size)
    }
}
