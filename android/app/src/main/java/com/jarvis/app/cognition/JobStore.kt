package com.jarvis.app.cognition

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * The jobs on disk: one small JSON file behind a lock, like [com.jarvis.app.data.local.MessageMemory]
 * and for the same reason — a list this small does not need a Room table and its migration.
 */
class JobStore(private val file: File) {
    private val lock = Mutex()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val serializer = ListSerializer(Job.serializer())

    private suspend fun read(): List<Job> =
        withContext(Dispatchers.IO) { runCatching { if (file.exists()) json.decodeFromString(serializer, file.readText()) else emptyList() }.getOrDefault(emptyList()) }

    private suspend fun write(jobs: List<Job>) =
        withContext(Dispatchers.IO) {
            runCatching {
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(json.encodeToString(serializer, jobs))
                if (!tmp.renameTo(file)) {
                    file.delete()
                    tmp.renameTo(file)
                }
            }
        }

    suspend fun all(): List<Job> = lock.withLock { read() }

    /** Change the whole list at once, under the lock. */
    suspend fun change(f: (List<Job>) -> List<Job>): List<Job> =
        lock.withLock {
            val next = f(read())
            write(next)
            next
        }

    suspend fun update(id: String, f: (Job) -> Job) = change { jobs -> jobs.map { if (it.id == id) f(it) else it } }
}
