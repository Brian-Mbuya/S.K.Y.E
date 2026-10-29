package com.jarvis.app.data.sync

import com.jarvis.app.data.local.CachedTask
import com.jarvis.app.data.local.OutboxEvent
import org.junit.Assert.assertEquals
import org.junit.Test

/** Audit 2 N4 (2026-10-27): a sync with writes still queued must not undo them. */
class TaskMergeTest {
    private fun task(id: String, title: String, status: String = "pending") = CachedTask(id, title, null, status, 0L)

    private fun queued(type: String, payload: String) = OutboxEvent(eventId = payload.hashCode().toString(), type = type, payload = payload, createdAt = 0L)

    @Test
    fun `nothing queued is the Dell's list`() {
        val dell = listOf(task("t1", "buy airtime"))
        assertEquals(dell, TaskMerge.merge(dell, listOf(task("t9", "old")), emptyList()))
    }

    @Test
    fun `a task made here and still queued stays on the list`() {
        val local = listOf(task("local:e1", "posters for the session"))
        val out = TaskMerge.merge(listOf(task("t1", "buy airtime")), local, listOf(queued("task_create", """{"title":"posters for the session","event_id":"e1"}""")))
        assertEquals(listOf("t1", "local:e1"), out.map { it.id })
    }

    @Test
    fun `a tick still queued is not undone by the Dell's old copy`() {
        val local = listOf(task("t1", "buy airtime", status = "done"))
        val out = TaskMerge.merge(listOf(task("t1", "buy airtime")), local, listOf(queued("task_complete", """{"task_id":"t1"}""")))
        assertEquals("done", out.single().status)
    }

    @Test
    fun `a delete still queued keeps it gone`() {
        val out = TaskMerge.merge(listOf(task("t1", "buy airtime"), task("t2", "laundry")), listOf(task("t2", "laundry")), listOf(queued("task_delete", """{"task_id":"t1"}""")))
        assertEquals(listOf("t2"), out.map { it.id })
    }

    @Test
    fun `a local row whose create already landed is not kept twice`() {
        val out = TaskMerge.merge(listOf(task("t1", "buy airtime")), listOf(task("local:e1", "buy airtime")), listOf(queued("reading", """{"x":"y"}""")))
        assertEquals(listOf("t1"), out.map { it.id })
    }
}
