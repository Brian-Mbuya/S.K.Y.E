package com.jarvis.app.data.local

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * His data survives an update (2026-09-25). The phone's learning — the event
 * log, travel, interventions, workouts, the ledger — lives only in Room, so a
 * schema bump without a migration would wipe it on the phone. This fails the
 * build first. Runs from the module directory, where Room exports the schemas.
 */
class SchemaGuardTest {
    private val schemas = File("schemas/com.jarvis.app.data.local.JarvisDatabase")

    @Test
    fun `the current schema is exported and kept in the repo`() {
        assertTrue(
            "app/schemas/.../${JarvisDatabase.VERSION}.json is missing: build once (the Screens workflow commits it) before shipping version ${JarvisDatabase.VERSION}",
            File(schemas, "${JarvisDatabase.VERSION}.json").isFile,
        )
    }

    @Test
    fun `every step up from the first kept version has its migration and its schema`() {
        for (v in (JarvisDatabase.FIRST_KEPT + 1)..JarvisDatabase.VERSION) {
            assertTrue("no migration ${v - 1} → $v: this update would wipe his data", JarvisDatabase.MIGRATIONS.any { it.startVersion == v - 1 && it.endVersion == v })
            assertTrue("schema $v.json is not kept", File(schemas, "$v.json").isFile)
        }
    }

    @Test
    fun `nothing kept is ever wiped, and the steps are in order`() {
        val wiped = JarvisDatabase.wipedFrom().toSet()
        assertTrue("a wiped version must come before the first kept one", wiped.all { it < JarvisDatabase.FIRST_KEPT })
        assertTrue("a migration may not start at a wiped version", JarvisDatabase.MIGRATIONS.none { it.startVersion in wiped })
        assertTrue("each migration is one step", JarvisDatabase.MIGRATIONS.all { it.endVersion == it.startVersion + 1 })
    }
}
