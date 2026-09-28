package com.jarvis.app.data.local

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The 9 → 10 migration on the phone's own SQLite (2026-09-28). CI runs the same step under
 * Robolectric against the host's SQLite; this is the one that says the phone agrees. It runs
 * in the debug app (`com.jarvis.app.debug`), never against his installed Jarvis or its data.
 */
@RunWith(AndroidJUnit4::class)
class DeviceMigrationTest {
    private val name = "device-migration-test.db"

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), JarvisDatabase::class.java)

    @Test
    fun nineToTenKeepsHisRowsAndAddsEndTimesAndErrands() {
        helper.createDatabase(name, 9).apply {
            execSQL(
                "INSERT INTO schedule_changes (unit, kind, date, time, venue, source, excerpt, confidence, status, createdAt, decidedAt) " +
                    "VALUES ('COSC 435', 'MOVED', '2026-09-28', '13:00', 'S303', 'EB1/CS/23', 'COSC 435 1-4pm S303', 0.8, 'accepted', 1, 2)",
            )
            execSQL("INSERT INTO events (at, type, refId, context, outcome) VALUES (5, 'ClassState', 'class:COSC 435:2026-09-28', NULL, 'in_class')")
            close()
        }
        val db = helper.runMigrationsAndValidate(name, 10, true, *JarvisDatabase.MIGRATIONS)
        db.query("SELECT unit, venue, status, endTime FROM schedule_changes").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("COSC 435", c.getString(0))
            assertEquals("S303", c.getString(1))
            assertEquals("accepted", c.getString(2))
            assertTrue(c.isNull(3))
        }
        db.execSQL("INSERT INTO errands (id, title, place, windowStart, windowEnd, createdAt, doneAt, nudgedAt) VALUES ('e1', 'buy charger', 'TOWN', NULL, NULL, 1, NULL, NULL)")
        db.query("SELECT COUNT(*) FROM events").use { c -> assertTrue(c.moveToFirst()); assertEquals(1, c.getInt(0)) }
        db.query("SELECT title FROM errands").use { c -> assertTrue(c.moveToFirst()); assertEquals("buy charger", c.getString(0)) }
        db.close()
    }
}
