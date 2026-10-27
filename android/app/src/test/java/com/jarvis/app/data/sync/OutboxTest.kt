package com.jarvis.app.data.sync

import com.jarvis.app.data.local.OutboxDao
import com.jarvis.app.data.local.OutboxEvent
import com.jarvis.app.data.remote.JarvisApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

/**
 * Milestone 0 (2026-10-07): a 401 from the Dell used to be read as "the server refused this
 * payload" and deleted every queued task, reminder and completion. Scenario U.
 */
class OutboxTest {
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

    /** A Dell that answers every call with [code]. */
    private fun dellAnswering(code: Int): JarvisApi =
        java.lang.reflect.Proxy.newProxyInstance(JarvisApi::class.java.classLoader, arrayOf(JarvisApi::class.java)) { _, _, _ ->
            throw HttpException(Response.error<Any>(code, "".toResponseBody()))
        } as JarvisApi

    private suspend fun queued(): Pair<FakeDao, MutableList<Pair<String, String>>> {
        val dao = FakeDao()
        val drops = mutableListOf<Pair<String, String>>()
        val outbox = Outbox(dao, onDrop = { t, why -> drops += t to why })
        outbox.queueTask("chocolate for Tess")
        outbox.queueReminder("call Michelle", "2026-10-07T19:50:00+03:00", "Africa/Nairobi")
        outbox.queueTaskComplete("task-1")
        return dao to drops
    }

    @Test
    fun `a 401 keeps every queued write and asks him to sign in`() = runBlocking {
        for (code in listOf(401, 403)) {
            val dao = FakeDao()
            val outbox = Outbox(dao, clock = { 42L })
            outbox.queueTask("chocolate for Tess")
            outbox.queueReminder("call Michelle", "2026-10-07T19:50:00+03:00", "Africa/Nairobi")
            assertEquals(0, outbox.drain(dellAnswering(code), "Bearer old"))
            assertEquals("HTTP $code kept the queue", 2, dao.rows.size)
            assertEquals(42L, outbox.signInRefusedAt)
        }
    }

    @Test
    fun `a payload the Dell will never take is dropped, and the drop is recorded with its code`() = runBlocking {
        val (dao, drops) = queued()
        val outbox = Outbox(dao, onDrop = { t, why -> drops += t to why })
        outbox.drain(dellAnswering(422), "Bearer ok")
        assertEquals(0, dao.rows.size)
        assertEquals(listOf("task_create", "reminder_create", "task_complete"), drops.map { it.first })
        assertEquals("HTTP 422", drops.first().second)
        assertNotNull(outbox.lastRejections.firstOrNull { it.contains("HTTP 422") })
        assertNull(outbox.signInRefusedAt)
    }

    @Test
    fun `a slow or busy Dell is tried again later, not dropped`() = runBlocking {
        for (code in listOf(408, 429, 500, 503)) {
            val (dao, drops) = queued()
            Outbox(dao, onDrop = { t, why -> drops += t to why }).drain(dellAnswering(code), "Bearer ok")
            assertEquals("HTTP $code", 3, dao.rows.size)
            assertEquals(emptyList<Pair<String, String>>(), drops)
        }
    }

    @Test
    fun `what each status means`() {
        assertEquals(Outbox.Delivery.SIGN_IN, Outbox.of(401))
        assertEquals(Outbox.Delivery.SIGN_IN, Outbox.of(403))
        assertEquals(Outbox.Delivery.REJECTED, Outbox.of(400))
        assertEquals(Outbox.Delivery.REJECTED, Outbox.of(404))
        assertEquals(Outbox.Delivery.REJECTED, Outbox.of(409))
        assertEquals(Outbox.Delivery.UNREACHABLE, Outbox.of(429))
        assertEquals(Outbox.Delivery.UNREACHABLE, Outbox.of(502))
        assertEquals(Outbox.Delivery.FAILING, Outbox.of(500))
    }

    @Test
    fun `a payload the Dell keeps failing on is set aside, then dropped after a day`() {
        assertEquals(Outbox.Failing.STOP, Outbox.onFailing(1, 0))
        assertEquals(Outbox.Failing.STOP, Outbox.onFailing(2, Outbox.GIVE_UP_MS))
        assertEquals(Outbox.Failing.PARK, Outbox.onFailing(3, 60_000))
        assertEquals(Outbox.Failing.DROP, Outbox.onFailing(3, Outbox.GIVE_UP_MS))
    }

    @Test
    fun `a Dell failing on every write stops the queue at first, then goes round it, and keeps it`() = runBlocking {
        val dao = FakeDao()
        val drops = mutableListOf<Pair<String, String>>()
        val outbox = Outbox(dao, onDrop = { t, why -> drops += t to why }, clock = { 1_000L })
        outbox.queueTask("chocolate for Tess")
        outbox.queueReminder("call Michelle", "2026-10-07T19:50:00+03:00", "Africa/Nairobi")
        val dell = dellAnswering(500)
        // Two failures: the head is retried first, nothing behind it moves, nothing is lost.
        repeat(2) { assertEquals(0, outbox.drain(dell, "Bearer t")) }
        assertEquals(2, dao.rows.size)
        // The third: each is set aside for the run, and still kept (fresh, not a day old).
        assertEquals(0, outbox.drain(dell, "Bearer t"))
        assertEquals(2, dao.rows.size)
        assertEquals(emptyList<Pair<String, String>>(), drops)
    }

    @Test
    fun `a task made offline and deleted before it was sent never reaches the Dell`() = runBlocking {
        val dao = FakeDao()
        val outbox = Outbox(dao)
        outbox.queueTask("Buy airtime")
        outbox.queueTask("Laundry")
        outbox.queueTaskDelete("local:abc", "Buy airtime")
        // Only the other create is left: nothing for the next sync to bring back.
        assertEquals(listOf("task_create"), dao.pending().map { it.type })
        assertEquals(true, dao.pending().single().payload.contains("Laundry"))
    }

    @Test
    fun `a task made offline whose create already went is deleted on the Dell by its title`() = runBlocking {
        val dao = FakeDao()
        Outbox(dao).queueTaskDelete("local:abc", "Buy airtime")
        assertEquals(listOf("task_delete" to "title:Buy airtime"), dao.pending().map { it.type to it.payload })
        // Without a title there is nothing to find it by, so nothing is queued.
        val empty = FakeDao()
        Outbox(empty).queueTaskDelete("local:abc")
        assertEquals(0, empty.pending().size)
    }
}
