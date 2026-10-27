package com.jarvis.app.data.sync

import com.jarvis.app.data.local.OutboxDao
import com.jarvis.app.data.local.OutboxEvent
import com.jarvis.app.data.remote.JarvisApi
import com.jarvis.app.data.remote.TaskCreate
import com.jarvis.app.data.remote.TaskDto
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-10-27, the feature check (#5–#7): a task made on the phone and ticked or skipped before the Dell had it used to
 * be sent as "local:…", refused, dropped — and came back open. Now it carries its event id, and what is queued behind
 * its create is renumbered to the Dell's id once the create lands.
 */
class OutboxTaskIdsTest {
    private class FakeDao : OutboxDao {
        val rows = linkedMapOf<String, OutboxEvent>()

        override suspend fun enqueue(event: OutboxEvent) {
            rows.putIfAbsent(event.eventId, event)
        }

        override suspend fun pending(): List<OutboxEvent> = rows.values.sortedBy { it.createdAt }

        override fun observe(): Flow<List<OutboxEvent>> = flowOf(rows.values.toList())

        override suspend fun delete(eventId: String) {
            rows.remove(eventId)
        }
    }

    /** A Dell that numbers each create "dell-1", "dell-2"… and records every call by name and argument. */
    private class FakeDell {
        val calls = mutableListOf<String>()
        private var n = 0
        val api: JarvisApi =
            java.lang.reflect.Proxy.newProxyInstance(JarvisApi::class.java.classLoader, arrayOf(JarvisApi::class.java)) { _, m, args ->
                when (m.name) {
                    "createTask" -> {
                        val body = args[1] as TaskCreate
                        calls += "create ${body.title} event=${body.eventId != null}"
                        TaskDto(id = "dell-${++n}", title = body.title)
                    }
                    "completeTask" -> { calls += "complete ${args[1]}"; TaskDto(id = args[1] as String, title = "") }
                    "skipTask" -> { calls += "skip ${args[1]}"; TaskDto(id = args[1] as String, title = "") }
                    else -> error("unexpected ${m.name}")
                }
            } as JarvisApi
    }

    @Test
    fun `a task made and ticked offline stays ticked on the Dell`() = runBlocking {
        val dao = FakeDao()
        val renumbered = mutableListOf<Pair<String, String>>()
        val outbox = Outbox(dao, onNumbered = { l, s -> renumbered += l to s })
        val id = outbox.queueTask("Buy milk")
        outbox.queueTaskComplete(Outbox.localId(id))
        val dell = FakeDell()
        assertEquals(2, outbox.drain(dell.api, "Bearer ok"))
        assertEquals(listOf("create Buy milk event=true", "complete dell-1"), dell.calls)
        assertEquals(listOf(Outbox.localId(id) to "dell-1"), renumbered)
        assertTrue(dao.rows.isEmpty())
    }

    @Test
    fun `a skip made offline reaches the Dell after its create`() = runBlocking {
        val dao = FakeDao()
        val outbox = Outbox(dao)
        val id = outbox.queueTask("Read chapter 4")
        // The create already went in an earlier drain; the skip comes later, under the local id.
        val dell = FakeDell()
        outbox.drain(dell.api, "Bearer ok")
        outbox.queueTaskSkip(Outbox.localId(id))
        outbox.drain(dell.api, "Bearer ok")
        assertEquals(listOf("create Read chapter 4 event=true", "skip dell-1"), dell.calls)
    }

    @Test
    fun `skipping a task whose create never left withdraws both`() = runBlocking {
        val dao = FakeDao()
        val outbox = Outbox(dao)
        val id = outbox.queueTask("Call mum")
        outbox.queueTaskSkip(Outbox.localId(id))
        assertTrue("nothing reaches the Dell", dao.rows.isEmpty())
    }

    @Test
    fun `two tasks with the same words are two creates with their own ids`() = runBlocking {
        val dao = FakeDao()
        val outbox = Outbox(dao)
        val a = outbox.queueTask("Buy milk")
        val b = outbox.queueTask("Buy milk")
        assertTrue(a != b)
        outbox.queueTaskDelete(Outbox.localId(b), "Buy milk")
        // Only the second create is withdrawn; the first is still his.
        assertEquals(listOf(a), dao.rows.keys.toList())
    }
}
