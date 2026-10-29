package com.jarvis.app.sensors

import com.jarvis.app.brain.HealthCheck
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The watchdog's own record, outside the database, and a cache sweep that keeps what other work relies on (2026-10-28). */
class HealthRecordTest {
    private val now = 1_800_000_000_000L

    @Test
    fun `a self-check that failed twice or stopped is said, one blip is not`() {
        assertTrue(HealthRecord.problems(HealthRecord(at = now - 60_000L), now).isEmpty())
        assertTrue(HealthRecord.problems(HealthRecord(at = now, ok = false, error = "SQLiteException: disk I/O", failedRuns = 1), now).isEmpty())
        val failed = HealthRecord.problems(HealthRecord(at = now, ok = false, error = "SQLiteException: disk I/O", failedRuns = 2), now).single()
        assertEquals("SELF_CHECK", failed.first)
        assertTrue(failed.second.contains("disk I/O"))
        val stale = HealthRecord.problems(HealthRecord(at = now - 4 * 3_600_000L), now).single()
        assertTrue(stale.second.contains("hasn't run for 4 h"))
        assertTrue(HealthRecord.problems(null, now).isEmpty())
    }

    @Test
    fun `streaks count runs in a row and reset when a check is read`() {
        val next = HealthRecord.nextStreak(mapOf(HealthCheck.SYNC to 2, HealthCheck.STORAGE to 4), setOf(HealthCheck.SYNC, HealthCheck.WORKER))
        assertEquals(mapOf("SYNC" to 3, "WORKER" to 1), next)
        assertEquals(mapOf(HealthCheck.SYNC to 3, HealthCheck.WORKER to 1), HealthRecord(unknownStreak = next).streak())
    }

    @Test
    fun `cache cleanup keeps a staged update and the model's files`() {
        val cache = Files.createTempDirectory("cache").toFile()
        val old = System.currentTimeMillis() - 60 * 60_000L
        fun put(path: String) = File(cache, path).apply { parentFile?.mkdirs(); writeText("x".repeat(100)); setLastModified(old) }
        val update = put("updates/jarvis-0.2.local.522.apk")
        val model = put("gemma.xnnpack_cache")
        val face = put("watch/jarvis_face.png")
        val tmp = put("tmp123.tmp")
        val freshFace = File(cache, "watch/new.png").apply { writeText("y") }
        val freed = SelfHealing.freeCache(cache)
        assertTrue(update.exists())
        assertTrue(model.exists())
        assertFalse(face.exists())
        assertFalse(tmp.exists())
        assertTrue("touched in the last ten minutes", freshFace.exists())
        assertEquals(200L, freed)
        cache.deleteRecursively()
    }
}
