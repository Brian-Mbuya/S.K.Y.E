package com.jarvis.app.data.local

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Every migration run for real (2026-09-28): the database at the old version, as its
 * exported schema says, with his rows in it; then the step; then Room's own check that
 * the result is exactly the new schema. A migration that would crash the launcher on
 * open fails here, not on his phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class MigrationTest {
    private val name = "migration-test.db"

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), JarvisDatabase::class.java)

    @Test
    fun `9 to 10 keeps his changes and events, and adds end times and errands`() {
        helper.createDatabase(name, 9).apply {
            execSQL(
                "INSERT INTO schedule_changes (unit, kind, date, time, venue, source, excerpt, confidence, status, createdAt, decidedAt) " +
                    "VALUES ('COSC 434', 'CANCELLED', '2026-09-28', NULL, NULL, 'EB1/CS/23: Silvia', 'No 1pm class cosc 434', 0.8, 'accepted', 1, 2)",
            )
            execSQL("INSERT INTO events (at, type, refId, context, outcome) VALUES (5, 'ClassState', 'class:COSC 434:2026-09-28', NULL, 'missed')")
            close()
        }
        val db = helper.runMigrationsAndValidate(name, 10, true, *JarvisDatabase.MIGRATIONS)
        db.query("SELECT unit, status, endTime FROM schedule_changes").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("COSC 434", c.getString(0))
            assertEquals("accepted", c.getString(1))
            assertTrue("no end was said", c.isNull(2))
        }
        db.query("SELECT COUNT(*) FROM events").use { c -> assertTrue(c.moveToFirst()); assertEquals(1, c.getInt(0)) }
        db.query("SELECT COUNT(*) FROM errands").use { c -> assertTrue(c.moveToFirst()); assertEquals(0, c.getInt(0)) }
        db.close()
    }

    @Test
    fun `10 to 11 keeps his errands and events, and adds what the P4 made of his days`() {
        helper.createDatabase(name, 10).apply {
            execSQL("INSERT INTO errands (id, title, place, windowStart, windowEnd, createdAt, doneAt, nudgedAt) VALUES ('e1', 'Buy bread', 'TOWN', NULL, NULL, 1, NULL, NULL)")
            execSQL("INSERT INTO events (at, type, refId, context, outcome) VALUES (5, 'PlaceChanged', 'HILLSIDE', NULL, NULL)")
            close()
        }
        val db = helper.runMigrationsAndValidate(name, 11, true, *JarvisDatabase.MIGRATIONS)
        db.query("SELECT title FROM errands").use { c -> assertTrue(c.moveToFirst()); assertEquals("Buy bread", c.getString(0)) }
        db.query("SELECT COUNT(*) FROM events").use { c -> assertTrue(c.moveToFirst()); assertEquals(1, c.getInt(0)) }
        db.execSQL("INSERT INTO reflections VALUES ('digest:2026-10-13', '2026-10-13', 'You were at Hillside.', '[]', '2026-10-14T09:00:00+00:00', 'm', 1)")
        db.query("SELECT summary FROM reflections").use { c -> assertTrue(c.moveToFirst()); assertEquals("You were at Hillside.", c.getString(0)) }
        db.close()
    }

    @Test
    fun `11 to 12 keeps what the P4 read, and adds its records`() {
        helper.createDatabase(name, 11).apply {
            execSQL("INSERT INTO reflections VALUES ('digest:2026-10-13', '2026-10-13', 'You were at Hillside.', '[]', '2026-10-14T09:00:00+00:00', 'm', 1)")
            close()
        }
        val db = helper.runMigrationsAndValidate(name, 12, true, *JarvisDatabase.MIGRATIONS)
        db.query("SELECT summary FROM reflections").use { c -> assertTrue(c.moveToFirst()); assertEquals("You were at Hillside.", c.getString(0)) }
        db.execSQL("INSERT INTO records VALUES ('r1', 'digest:2026-10-13', 'place:KINGS', 'preference', 'Kings: Hanging out', 'Hanging out', 'proposed', 2, '2026-10-14T09:00:00+00:00', 'm', 1)")
        db.query("SELECT value FROM records").use { c -> assertTrue(c.moveToFirst()); assertEquals("Hanging out", c.getString(0)) }
        db.close()
    }
}
